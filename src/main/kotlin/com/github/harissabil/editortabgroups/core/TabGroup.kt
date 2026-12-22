package com.github.harissabil.editortabgroups.core

/** In the order they are picked for new groups. */
enum class TabGroupColor {
    BLUE, PURPLE, CYAN, ORANGE, YELLOW, PINK, GREEN, GRAY, RED
}

/** [files] are VirtualFile URLs in strip order. */
data class TabGroup(
    val id: String,
    val label: String,
    val color: TabGroupColor,
    val collapsed: Boolean,
    val files: List<String>,
)

data class SavedTabGroup(
    val group: TabGroup,
    val savedAt: Long,
)
