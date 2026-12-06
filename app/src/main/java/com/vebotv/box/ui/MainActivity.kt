package com.vebotv.box.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vebotv.box.R
import com.vebotv.box.data.AppPrefs
import com.vebotv.box.data.VeboWebScraper
import com.vebotv.box.model.MatchCategory
import com.vebotv.box.model.MatchItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var btnTabLive: TextView
    private lateinit var btnTabUpcoming: TextView
    private lateinit var btnTabSchedule: TextView
    private lateinit var btnRefresh: TextView
    private lateinit var btnDomainSettings: TextView
    private lateinit var progressLoading: ProgressBar
    private lateinit var tvStatusInfo: TextView
    private lateinit var tvEmptyState: TextView
    private lateinit var rvMatches: RecyclerView
    private lateinit var hiddenScraperContainer: ViewGroup

    private lateinit var scraper: VeboWebScraper
    private lateinit var adapter: MatchAdapter

    private var currentTab: MatchCategory = MatchCategory.LIVE
    private var homeMatches: List<MatchItem> = emptyList()
    private var scheduleMatches: List<MatchItem> = emptyList()
    private var fetchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnTabLive = findViewById(R.id.btnTabLive)
        btnTabUpcoming = findViewById(R.id.btnTabUpcoming)
        btnTabSchedule = findViewById(R.id.btnTabSchedule)
        btnRefresh = findViewById(R.id.btnRefresh)
        btnDomainSettings = findViewById(R.id.btnDomainSettings)
        progressLoading = findViewById(R.id.progressLoading)
        tvStatusInfo = findViewById(R.id.tvStatusInfo)
        tvEmptyState = findViewById(R.id.tvEmptyState)
        rvMatches = findViewById(R.id.rvMatches)
        hiddenScraperContainer = findViewById(R.id.hiddenScraperContainer)

        scraper = VeboWebScraper(this, hiddenScraperContainer)

        val spanCount = if (resources.displayMetrics.widthPixels >= 900) 3 else 2
        rvMatches.layoutManager = GridLayoutManager(this, spanCount)
        adapter = MatchAdapter { match ->
            openMatchPlayer(match)
        }
        rvMatches.adapter = adapter

        btnTabLive.setOnClickListener { switchTab(MatchCategory.LIVE) }
        btnTabUpcoming.setOnClickListener { switchTab(MatchCategory.UPCOMING) }
        btnTabSchedule.setOnClickListener { switchTab(MatchCategory.SCHEDULE) }

        btnRefresh.setOnClickListener {
            loadMatches()
        }
        btnDomainSettings.setOnClickListener {
            showDomainSettingsDialog()
        }

        updateTabSelectionUI()
        btnTabLive.requestFocus()
        loadMatches()
    }

    private fun switchTab(category: MatchCategory) {
        currentTab = category
        updateTabSelectionUI()
        if (category == MatchCategory.SCHEDULE && scheduleMatches.isEmpty()) {
            loadMatches()
        } else {
            renderCurrentTab()
        }
    }

    private fun updateTabSelectionUI() {
        btnTabLive.isSelected = (currentTab == MatchCategory.LIVE)
        btnTabUpcoming.isSelected = (currentTab == MatchCategory.UPCOMING)
        btnTabSchedule.isSelected = (currentTab == MatchCategory.SCHEDULE)
    }

    private fun loadMatches() {
        fetchJob?.cancel()
        fetchJob = lifecycleScope.launch {
            val baseUrl = AppPrefs.getBaseUrl(this@MainActivity)
            progressLoading.visibility = View.VISIBLE
            val isScheduleTab = (currentTab == MatchCategory.SCHEDULE)
            tvStatusInfo.text = "Đang kéo dữ liệu trận đấu từ $baseUrl ..."

            val fetched = scraper.fetchMatches(baseUrl, fetchSchedulePage = isScheduleTab)
            if (isScheduleTab) {
                scheduleMatches = fetched
                if (homeMatches.isEmpty()) homeMatches = fetched
            } else {
                homeMatches = fetched
            }

            progressLoading.visibility = View.GONE
            renderCurrentTab()
        }
    }

    private fun renderCurrentTab() {
        val baseUrl = AppPrefs.getBaseUrl(this)
        val allHome = homeMatches
        val liveCount = allHome.count { it.isLive || it.category == MatchCategory.LIVE }
        val upcomingCount = allHome.count { !it.isLive && it.category == MatchCategory.UPCOMING }

        btnTabLive.text = if (liveCount > 0) "🔴 Đang diễn ra ($liveCount)" else "🔴 Đang diễn ra"
        btnTabUpcoming.text = if (upcomingCount > 0) "⏳ Sắp diễn ra ($upcomingCount)" else "⏳ Sắp diễn ra"

        val filtered = when (currentTab) {
            MatchCategory.LIVE -> {
                val live = allHome.filter { it.isLive || it.category == MatchCategory.LIVE }
                live.ifEmpty { allHome.take(12) }
            }
            MatchCategory.UPCOMING -> {
                val up = allHome.filter { !it.isLive && it.category == MatchCategory.UPCOMING }
                up.ifEmpty { allHome.filter { !it.isLive } }
            }
            MatchCategory.SCHEDULE -> {
                scheduleMatches.ifEmpty { allHome }
            }
        }

        adapter.submitList(filtered, baseUrl)
        if (filtered.isEmpty()) {
            tvEmptyState.visibility = View.VISIBLE
            tvStatusInfo.text = "Không tìm thấy trận đấu từ $baseUrl. Kiểm tra kết nối mạng hoặc tên miền."
        } else {
            tvEmptyState.visibility = View.GONE
            val tabTitle = when (currentTab) {
                MatchCategory.LIVE -> "Đang diễn ra"
                MatchCategory.UPCOMING -> "Sắp diễn ra"
                MatchCategory.SCHEDULE -> "Lịch trình thi đấu"
            }
            tvStatusInfo.text = "$tabTitle: ${filtered.size} trận đấu • Nguồn: $baseUrl"
        }
    }

    private fun openMatchPlayer(match: MatchItem) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_MATCH_TITLE, "${match.leagueName}: ${match.title}")
            putExtra(PlayerActivity.EXTRA_MATCH_URL, match.matchUrl)
        }
        startActivity(intent)
    }

    private fun showDomainSettingsDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_domain_settings, null)
        val etUrl = dialogView.findViewById<EditText>(R.id.etDomainUrl)
        etUrl.setText(AppPrefs.getBaseUrl(this))
        etUrl.setSelection(etUrl.text.length)

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Lưu & Tải lại") { _, _ ->
                AppPrefs.setBaseUrl(this, etUrl.text.toString())
                homeMatches = emptyList()
                scheduleMatches = emptyList()
                loadMatches()
            }
            .setNeutralButton("Mặc định (vebotv.to)") { _, _ ->
                AppPrefs.setBaseUrl(this, AppPrefs.DEFAULT_BASE_URL)
                homeMatches = emptyList()
                scheduleMatches = emptyList()
                loadMatches()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }
}
