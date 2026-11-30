package com.aatorque.stats

/** Menu direction is intentionally independent of dashboard rotation. */
internal object QuickMenuNavigation {
    fun initialIndex(page: String, returning: Boolean, mainSize: Int): Int =
        if (page == "main" && returning) mainSize - 1 else 0

    fun rotate(index: Int, legacyDirection: Int, count: Int): Int =
        Math.floorMod(index - legacyDirection, count)
}
