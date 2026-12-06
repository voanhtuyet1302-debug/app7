package com.vebotv.box.model

enum class MatchCategory {
    LIVE,
    UPCOMING,
    SCHEDULE
}

data class MatchItem(
    val id: String,
    val title: String,
    val leagueName: String,
    val homeName: String,
    val awayName: String,
    val homeLogo: String,
    val awayLogo: String,
    val scoreOrVs: String,
    val timeText: String,
    val matchUrl: String,
    val isLive: Boolean,
    val category: MatchCategory
)
