package com.vebotv.box.data

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.vebotv.box.model.MatchCategory
import com.vebotv.box.model.MatchItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class VeboWebScraper(
    private val context: Context,
    private val hiddenContainer: ViewGroup
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeWebView: WebView? = null

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun fetchMatches(baseUrl: String, fetchSchedulePage: Boolean): List<MatchItem> {
        val targetUrl = if (fetchSchedulePage) {
            "$baseUrl/lich-thi-dau"
        } else {
            baseUrl
        }

        // 1. Ưu tiên dùng WebView thực thi JavaScript để lấy đầy đủ thẻ trận đấu SPA từ vebotv.to
        val webViewMatches = extractViaRenderedWebView(targetUrl, baseUrl)
        if (webViewMatches.isNotEmpty()) {
            return webViewMatches
        }

        // 2. Nếu trang lịch thi đấu dùng đường dẫn khác, quét trang chủ
        if (fetchSchedulePage) {
            val fallbackHome = extractViaRenderedWebView(baseUrl, baseUrl)
            if (fallbackHome.isNotEmpty()) return fallbackHome
        }

        // 3. Dự phòng Jsoup tĩnh nếu WebView trên Box cũ gặp sự cố
        return extractViaJsoupFallback(targetUrl, baseUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun extractViaRenderedWebView(
        pageUrl: String,
        baseUrl: String
    ): List<MatchItem> = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            cleanupWebView()

            val webView = WebView(context)
            activeWebView = webView
            hiddenContainer.removeAllViews()
            hiddenContainer.addView(webView, ViewGroup.LayoutParams(1280, 720))

            var finished = false
            fun finishOnce(result: List<MatchItem>) {
                if (!finished) {
                    finished = true
                    cleanupWebView()
                    if (cont.isActive) cont.resume(result)
                }
            }

            val settings = webView.settings
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadsImagesAutomatically = false
            settings.mediaPlaybackRequiresUserGesture = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = AppPrefs.DESKTOP_USER_AGENT

            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun onMatchesExtracted(jsonString: String?) {
                    val parsed = parseExtractedJson(jsonString.orEmpty(), baseUrl)
                    if (parsed.isNotEmpty()) {
                        mainHandler.post { finishOnce(parsed) }
                    }
                }
            }, "AndroidBridge")

            val pollRunnable = object : Runnable {
                var attempts = 0
                override fun run() {
                    if (finished) return
                    attempts++
                    webView.evaluateJavascript(JS_DOM_EXTRACTOR, null)
                    if (attempts < 8) {
                        mainHandler.postDelayed(this, 1100L)
                    } else {
                        webView.evaluateJavascript(JS_DOM_EXTRACTOR_FORCE, null)
                        mainHandler.postDelayed({ finishOnce(emptyList()) }, 900L)
                    }
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    view?.evaluateJavascript(JS_FETCH_INTERCEPTOR, null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.evaluateJavascript(JS_FETCH_INTERCEPTOR, null)
                    view?.evaluateJavascript(
                        "window.scrollTo(0, 900); setTimeout(function(){ window.scrollTo(0, 0); }, 300);",
                        null
                    )
                    mainHandler.removeCallbacks(pollRunnable)
                    mainHandler.postDelayed(pollRunnable, 1200L)
                }

                @SuppressLint("WebViewClientOnReceivedSslError")
                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    handler?.proceed()
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = false
            }

            mainHandler.postDelayed({
                finishOnce(emptyList())
            }, 13500L)

            cont.invokeOnCancellation {
                mainHandler.post { cleanupWebView() }
            }

            webView.loadUrl(pageUrl)
        }
    }

    private fun cleanupWebView() {
        mainHandler.removeCallbacksAndMessages(null)
        activeWebView?.let { wv ->
            try {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                hiddenContainer.removeAllViews()
                wv.destroy()
            } catch (_: Exception) {
            }
        }
        activeWebView = null
    }

    private suspend fun extractViaJsoupFallback(
        targetUrl: String,
        baseUrl: String
    ): List<MatchItem> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", AppPrefs.DESKTOP_USER_AGENT)
                .build()
            val html = okHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                resp.body?.string().orEmpty()
            }
            val doc = Jsoup.parse(html, baseUrl)
            val list = mutableListOf<MatchItem>()
            val seenUrls = mutableSetOf<String>()

            val links = doc.select("a[href*=/truc-tiep], a[href*=/tran-dau], a[href*=/xem-bong-da], a[href*=/match], div.match-item a, div.card-match a")
            for (el in links) {
                val url = el.absUrl("href").trim()
                if (url.isEmpty() || !seenUrls.add(url)) continue
                val card = el.closest(".match-item, .card-match, .game-item, .item") ?: el
                val imgs = card.select("img")
                val homeLogo = imgs.getOrNull(0)?.let {
                    it.absUrl("data-src").ifEmpty { it.absUrl("src") }
                }.orEmpty()
                val awayLogo = imgs.getOrNull(1)?.let {
                    it.absUrl("data-src").ifEmpty { it.absUrl("src") }
                }.orEmpty()

                val teamEls = card.select(".team-name, .name, .club-name, .home-name, .away-name")
                var homeName = teamEls.getOrNull(0)?.text()?.trim().orEmpty()
                var awayName = teamEls.getOrNull(1)?.text()?.trim().orEmpty()

                if (homeName.isEmpty() || awayName.isEmpty()) {
                    val titleAttr = el.attr("title").ifEmpty { card.text() }
                    val parts = titleAttr.split(Regex("\\s+(vs|VS|-|–)\\s+"))
                    if (parts.size >= 2) {
                        homeName = parts[0].takeLast(32).trim()
                        awayName = parts[1].take(32).trim()
                    }
                }
                if (homeName.isEmpty() || awayName.isEmpty()) continue

                val league = card.select(".league, .tournament, .competition").firstOrNull()?.text()?.trim()
                    ?.ifEmpty { "Bóng đá trực tuyến" } ?: "Bóng đá trực tuyến"
                val rawText = card.text()
                val isLive = rawText.contains("LIVE", ignoreCase = true) ||
                    rawText.contains("Trực tiếp", ignoreCase = true) ||
                    rawText.contains("Đang đá", ignoreCase = true) ||
                    rawText.contains("Hiệp ", ignoreCase = true)
                val timeMatch = Regex("\\b([01]?\\d|2[0-3]):[0-5]\\d\\b").find(rawText)?.value ?: ""
                val dateMatch = Regex("\\b\\d{1,2}[/-]\\d{1,2}\\b").find(rawText)?.value ?: ""
                val timeDisplay = listOf(timeMatch, dateMatch).filter { it.isNotEmpty() }.joinToString(" ")
                val scoreMatch = Regex("\\b(\\d{1,2})\\s*[-:]\\s*(\\d{1,2})\\b")
                    .findAll(rawText)
                    .firstOrNull { it.value != timeMatch && !it.value.contains("/") }
                    ?.value

                val category = classifyMatch(isLive, timeMatch, dateMatch)
                list.add(
                    MatchItem(
                        id = url,
                        title = "$homeName vs $awayName",
                        leagueName = league,
                        homeName = homeName,
                        awayName = awayName,
                        homeLogo = homeLogo,
                        awayLogo = awayLogo,
                        scoreOrVs = if (isLive && scoreMatch != null) scoreMatch else "VS",
                        timeText = if (isLive && timeDisplay.isEmpty()) "Đang diễn ra" else timeDisplay.ifEmpty { "Hôm nay" },
                        matchUrl = url,
                        isLive = isLive,
                        category = category
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseExtractedJson(jsonStr: String, baseUrl: String): List<MatchItem> {
        if (jsonStr.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(jsonStr)
            val result = mutableListOf<MatchItem>()
            val seen = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val obj: JSONObject = arr.optJSONObject(i) ?: continue
                var matchUrl = obj.optString("url").trim()
                if (matchUrl.startsWith("/")) matchUrl = baseUrl + matchUrl
                if (matchUrl.isEmpty() || !seen.add(matchUrl)) continue

                val homeName = obj.optString("homeName").trim()
                val awayName = obj.optString("awayName").trim()
                if (homeName.isEmpty() || awayName.isEmpty()) continue

                val leagueName = obj.optString("league").trim().ifEmpty { "Giải Đấu Bóng Đá" }
                val homeLogo = resolveUrl(obj.optString("homeLogo"), baseUrl)
                val awayLogo = resolveUrl(obj.optString("awayLogo"), baseUrl)
                val isLive = obj.optBoolean("isLive", false)
                val score = obj.optString("score").trim()
                val timeStr = obj.optString("time").trim()
                val dateStr = obj.optString("date").trim()
                val sectionHint = obj.optString("sectionHint").lowercase()

                val category = when {
                    isLive || sectionHint.contains("đang diễn ra") || sectionHint.contains("live") -> MatchCategory.LIVE
                    sectionHint.contains("sắp diễn ra") || sectionHint.contains("tâm điểm") || sectionHint.contains("hot") -> MatchCategory.UPCOMING
                    else -> classifyMatch(isLive, timeStr, dateStr)
                }

                val displayTime = listOf(timeStr, dateStr).filter { it.isNotEmpty() }.joinToString(" - ")
                result.add(
                    MatchItem(
                        id = matchUrl,
                        title = "$homeName vs $awayName",
                        leagueName = leagueName,
                        homeName = homeName,
                        awayName = awayName,
                        homeLogo = homeLogo,
                        awayLogo = awayLogo,
                        scoreOrVs = if (score.isNotEmpty() && (isLive || score != "VS")) score else "VS",
                        timeText = displayTime.ifEmpty { if (isLive) "Đang đá" else "Lịch đấu" },
                        matchUrl = matchUrl,
                        isLive = isLive || category == MatchCategory.LIVE,
                        category = category
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun resolveUrl(raw: String, baseUrl: String): String {
        val t = raw.trim()
        return when {
            t.isEmpty() || t.startsWith("data:image/gif") -> ""
            t.startsWith("//") -> "https:$t"
            t.startsWith("/") -> "$baseUrl$t"
            else -> t
        }
    }

    private fun classifyMatch(isLive: Boolean, timeStr: String, dateStr: String): MatchCategory {
        if (isLive) return MatchCategory.LIVE
        try {
            val now = Calendar.getInstance()
            val todayDay = now.get(Calendar.DAY_OF_MONTH)
            val todayMonth = now.get(Calendar.MONTH) + 1

            var isToday = true
            if (dateStr.isNotEmpty()) {
                val parts = dateStr.split("/", "-")
                if (parts.size >= 2) {
                    val d = parts[0].toIntOrNull()
                    val m = parts[1].toIntOrNull()
                    if (d != null && m != null) {
                        isToday = (d == todayDay && m == todayMonth)
                    }
                }
            }

            if (timeStr.contains(":")) {
                val tp = timeStr.split(":")
                val h = tp[0].toIntOrNull() ?: return MatchCategory.SCHEDULE
                val min = tp[1].toIntOrNull() ?: 0
                val matchCal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, h)
                    set(Calendar.MINUTE, min)
                    set(Calendar.SECOND, 0)
                }
                if (!isToday) {
                    return MatchCategory.SCHEDULE
                }
                val diffMinutes = (matchCal.timeInMillis - now.timeInMillis) / (60 * 1000)
                return when {
                    diffMinutes in -115..0 -> MatchCategory.LIVE
                    diffMinutes in 1..480 -> MatchCategory.UPCOMING
                    else -> MatchCategory.SCHEDULE
                }
            }
        } catch (_: Exception) {
        }
        return MatchCategory.UPCOMING
    }

    companion object {
        // ES5-compatible JS: hỗ trợ cả Android System WebView đời cũ trên Android 7.0 Box
        private val JS_FETCH_INTERCEPTOR = """
            (function() {
                if (window.__veboHooked) return;
                window.__veboHooked = true;
                window.__veboApiMatches = [];
                function inspectJson(data) {
                    try {
                        var list = Array.isArray(data) ? data : (data && (data.data || data.matches || data.list || data.items));
                        if (Array.isArray(list)) {
                            for (var i = 0; i < list.length; i++) {
                                var m = list[i];
                                if (!m) continue;
                                var home = m.home || m.home_team || m.team_a || {};
                                var away = m.away || m.away_team || m.team_b || {};
                                var hName = home.name || home.short_name || m.home_name || '';
                                var aName = away.name || away.short_name || m.away_name || '';
                                if (hName && aName) {
                                    var leagueObj = m.tournament || m.league || {};
                                    var league = (leagueObj.unique_tournament && leagueObj.unique_tournament.name) || leagueObj.name || m.league_name || '';
                                    var slug = m.slug || m.id || '';
                                    var link = m.url || m.link || (slug ? ('/truc-tiep/' + slug) : '');
                                    var isLive = (m.match_status === 'live' || m.is_live === true || m.status === 1 || (m.parse_data && m.parse_data.status === 'live'));
                                    var scores = m.scores || {};
                                    var scoreTxt = (scores.home !== undefined && scores.away !== undefined && isLive) ? (scores.home + ' - ' + scores.away) : 'VS';
                                    var ts = m.timestamp || m.start_time || 0;
                                    var tStr = '', dStr = '';
                                    if (ts > 1000000000) {
                                        var dt = new Date(ts < 10000000000 ? ts * 1000 : ts);
                                        tStr = ('0' + dt.getHours()).slice(-2) + ':' + ('0' + dt.getMinutes()).slice(-2);
                                        dStr = ('0' + dt.getDate()).slice(-2) + '/' + ('0' + (dt.getMonth() + 1)).slice(-2);
                                    }
                                    window.__veboApiMatches.push({
                                        url: link,
                                        league: league,
                                        homeName: hName,
                                        awayName: aName,
                                        homeLogo: home.logo || home.avatar || m.home_logo || '',
                                        awayLogo: away.logo || away.avatar || m.away_logo || '',
                                        isLive: !!isLive,
                                        score: scoreTxt,
                                        time: tStr,
                                        date: dStr,
                                        sectionHint: isLive ? 'live' : ''
                                    });
                                }
                            }
                        }
                    } catch(e) {}
                }
                var origFetch = window.fetch;
                if (origFetch) {
                    window.fetch = function() {
                        return origFetch.apply(this, arguments).then(function(res) {
                            try { res.clone().json().then(inspectJson)['catch'](function(){}); } catch(e){}
                            return res;
                        });
                    };
                }
                var origOpen = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function() {
                    this.addEventListener('load', function() {
                        try {
                            if (this.responseText && this.responseText.charAt(0) === '{') {
                                inspectJson(JSON.parse(this.responseText));
                            }
                        } catch(e){}
                    });
                    return origOpen.apply(this, arguments);
                };
            })();
        """.trimIndent()

        private fun buildDomExtractorScript(forceSend: Boolean): String = """
            (function() {
                var results = [];
                var seen = {};

                if (window.__veboApiMatches && window.__veboApiMatches.length > 0) {
                    for (var k = 0; k < window.__veboApiMatches.length; k++) {
                        var item = window.__veboApiMatches[k];
                        if (item.url && !seen[item.url]) {
                            seen[item.url] = true;
                            results.push(item);
                        }
                    }
                }

                function getImgUrl(img) {
                    if (!img) return '';
                    var s = img.currentSrc || img.getAttribute('data-src') || img.getAttribute('data-lazy-src') || img.getAttribute('src') || '';
                    if (s.indexOf('data:image/gif') === 0 || s.indexOf('1x1') !== -1) {
                        s = img.getAttribute('data-src') || img.getAttribute('srcset') || '';
                    }
                    if (s.indexOf(' ') !== -1) s = s.split(' ')[0];
                    return s;
                }

                var nodeList = document.querySelectorAll(
                    'a[href*="/truc-tiep"], a[href*="/tran-dau"], a[href*="/xem-bong-da"], a[href*="/live/"], a[href*="/match"], .match-card, .card-match, .match-item, .game-item, [class*="match-card"], [class*="MatchCard"], [class*="item-match"]'
                );

                for (var i = 0; i < nodeList.length; i++) {
                    var node = nodeList[i];
                    try {
                        var anchor = (node.tagName === 'A') ? node : node.querySelector('a[href]');
                        if (!anchor && node.closest) anchor = node.closest('a[href]');
                        if (!anchor) continue;
                        var href = anchor.href || anchor.getAttribute('href') || '';
                        if (!href || href.indexOf('javascript:') === 0 || href === window.location.href || href.slice(-1) === '#') continue;
                        if (seen[href]) continue;

                        var card = (node.closest && node.closest('[class*="match"], [class*="card"], [class*="item"]')) || node;

                        var rawImgs = card.querySelectorAll('img');
                        var imgs = [];
                        for (var j = 0; j < rawImgs.length; j++) {
                            var im = rawImgs[j];
                            var cls = (im.className || '').toLowerCase();
                            if (cls.indexOf('icon') !== -1 || cls.indexOf('banner') !== -1 || cls.indexOf('avatar-blv') !== -1) continue;
                            var w = im.naturalWidth || im.width || 32;
                            if (w >= 18) imgs.push(im);
                        }

                        var teamNodes = card.querySelectorAll(
                            '.team-name, .club-name, .home-name, .away-name, [class*="teamName"], [class*="team-name"], [class*="name-team"], .team span, .team p'
                        );
                        var homeName = '', awayName = '';
                        var cleanNames = [];
                        for (var tIdx = 0; tIdx < teamNodes.length; tIdx++) {
                            var tn = teamNodes[tIdx];
                            var t = (tn.innerText || tn.textContent || '').trim();
                            if (t && t.length >= 2 && t.length <= 42 && !/^[0-9]+$/.test(t) && t.toUpperCase() !== 'VS' && cleanNames.indexOf(t) === -1) {
                                cleanNames.push(t);
                            }
                        }
                        if (cleanNames.length >= 2) {
                            homeName = cleanNames[0];
                            awayName = cleanNames[1];
                        } else if (imgs.length >= 2 && imgs[0].alt && imgs[1].alt && imgs[0].alt !== imgs[1].alt) {
                            homeName = imgs[0].alt.trim();
                            awayName = imgs[1].alt.trim();
                        } else {
                            var titleAttr = (anchor.getAttribute('title') || '').trim();
                            var parts = titleAttr.split(/\s+(?:vs|VS|-|–)\s+/);
                            if (parts.length >= 2) {
                                homeName = parts[0].replace(/^.*?:/, '').trim();
                                awayName = parts[1].trim();
                            }
                        }

                        if (!homeName || !awayName || homeName === awayName) continue;

                        var leagueNode = card.querySelector('.league, .league-name, .tournament, .competition, [class*="league"], [class*="tournament"], .card-header span');
                        var league = leagueNode ? (leagueNode.innerText || '').trim() : '';
                        if (!league && card.closest) {
                            var prevHeader = card.closest('section, .league-group, .box-league');
                            if (prevHeader) {
                                var h = prevHeader.querySelector('h2, h3, .title-league, [class*="league-title"]');
                                if (h) league = (h.innerText || '').trim();
                            }
                        }
                        league = league.split('\n')[0].trim();

                        var fullText = (card.innerText || '').replace(/\s+/g, ' ');
                        var isLive = /\b(LIVE|TRỰC TIẾP|ĐANG DIỄN RA|ĐANG ĐÁ|HIỆP 1|HIỆP 2|HT)\b/i.test(fullText) ||
                                     !!card.querySelector('.live, .is-live, [class*="live-badge"], [class*="status-live"]');

                        var timeMatch = fullText.match(/\b([01]?\d|2[0-3]):[0-5]\d\b/);
                        var dateMatch = fullText.match(/\b(\d{1,2}[\/-]\d{1,2})\b/);
                        var timeStr = timeMatch ? timeMatch[0] : '';
                        var dateStr = dateMatch ? dateMatch[0] : '';

                        var score = 'VS';
                        var scoreEl = card.querySelector('.score, [class*="score"]');
                        if (scoreEl) {
                            var sm = (scoreEl.innerText || '').replace(/\s+/g, ' ').match(/(\d{1,2})\s*[-:]\s*(\d{1,2})/);
                            if (sm && sm[0] !== timeStr) score = sm[1] + ' - ' + sm[2];
                        }

                        var sectionEl = card.closest ? card.closest('section, [class*="section"]') : null;
                        var sectionHint = sectionEl ? ((sectionEl.querySelector('h1,h2,h3') || {}).innerText || '') : '';

                        seen[href] = true;
                        results.push({
                            url: href,
                            league: league || 'Bóng Đá Trực Tuyến',
                            homeName: homeName,
                            awayName: awayName,
                            homeLogo: imgs.length >= 1 ? getImgUrl(imgs[0]) : '',
                            awayLogo: imgs.length >= 2 ? getImgUrl(imgs[imgs.length - 1]) : '',
                            isLive: isLive,
                            score: score,
                            time: timeStr,
                            date: dateStr,
                            sectionHint: sectionHint
                        });
                    } catch(e) {}
                }

                if (results.length > 0 || ${if (forceSend) "true" else "false"}) {
                    if (window.AndroidBridge && window.AndroidBridge.onMatchesExtracted) {
                        window.AndroidBridge.onMatchesExtracted(JSON.stringify(results));
                    }
                }
                return results.length;
            })();
        """.trimIndent()

        val JS_DOM_EXTRACTOR = buildDomExtractorScript(forceSend = false)
        val JS_DOM_EXTRACTOR_FORCE = buildDomExtractorScript(forceSend = true)
    }
}
