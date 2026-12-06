package com.vebotv.box.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.vebotv.box.R
import com.vebotv.box.data.AppPrefs
import com.vebotv.box.model.MatchItem

class MatchAdapter(
    private val onMatchClick: (MatchItem) -> Unit
) : RecyclerView.Adapter<MatchAdapter.MatchViewHolder>() {

    private val items = mutableListOf<MatchItem>()
    private var baseUrl: String = AppPrefs.DEFAULT_BASE_URL

    fun submitList(newItems: List<MatchItem>, currentBaseUrl: String) {
        baseUrl = currentBaseUrl
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MatchViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_match_card, parent, false)
        return MatchViewHolder(view)
    }

    override fun onBindViewHolder(holder: MatchViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class MatchViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvLeagueName: TextView = itemView.findViewById(R.id.tvLeagueName)
        private val tvMatchBadge: TextView = itemView.findViewById(R.id.tvMatchBadge)
        private val ivHomeLogo: ImageView = itemView.findViewById(R.id.ivHomeLogo)
        private val tvHomeName: TextView = itemView.findViewById(R.id.tvHomeName)
        private val tvScoreOrVs: TextView = itemView.findViewById(R.id.tvScoreOrVs)
        private val tvKickoffTime: TextView = itemView.findViewById(R.id.tvKickoffTime)
        private val ivAwayLogo: ImageView = itemView.findViewById(R.id.ivAwayLogo)
        private val tvAwayName: TextView = itemView.findViewById(R.id.tvAwayName)
        private val tvMatchTitle: TextView = itemView.findViewById(R.id.tvMatchTitle)

        fun bind(item: MatchItem) {
            tvLeagueName.text = item.leagueName
            tvHomeName.text = item.homeName
            tvAwayName.text = item.awayName
            tvScoreOrVs.text = item.scoreOrVs
            tvKickoffTime.text = item.timeText
            tvMatchTitle.text = item.title

            if (item.isLive) {
                tvMatchBadge.text = "● TRỰC TIẾP"
                tvMatchBadge.setBackgroundResource(R.drawable.bg_badge_live)
                tvScoreOrVs.setTextColor(ContextCompat.getColor(itemView.context, R.color.accent_green))
            } else {
                tvMatchBadge.text = item.timeText.ifEmpty { "Sắp đá" }
                tvMatchBadge.setBackgroundResource(R.drawable.bg_badge_time)
                tvScoreOrVs.setTextColor(ContextCompat.getColor(itemView.context, R.color.accent_gold))
            }

            loadTeamLogo(ivHomeLogo, item.homeLogo)
            loadTeamLogo(ivAwayLogo, item.awayLogo)

            itemView.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.04f else 1.0f
                v.animate().scaleX(scale).scaleY(scale).setDuration(140).start()
            }

            itemView.setOnClickListener {
                onMatchClick(item)
            }
        }

        private fun loadTeamLogo(target: ImageView, url: String) {
            if (url.isBlank()) {
                target.setImageResource(R.drawable.ic_shield_placeholder)
                return
            }
            val model: Any = if (url.startsWith("http")) {
                GlideUrl(
                    url,
                    LazyHeaders.Builder()
                        .addHeader("User-Agent", AppPrefs.DESKTOP_USER_AGENT)
                        .addHeader("Referer", "$baseUrl/")
                        .build()
                )
            } else {
                url
            }
            Glide.with(target.context)
                .load(model)
                .placeholder(R.drawable.ic_shield_placeholder)
                .error(R.drawable.ic_shield_placeholder)
                .into(target)
        }
    }
}
