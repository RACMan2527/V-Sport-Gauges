package com.aatorque.stats

/** Prefer the connected background API; never inspect the fallback while it is healthy. */
internal object FuelSourcePolicy {
    enum class Owner { BACKGROUND, DASHBOARD_FALLBACK, NONE }
    data class Selection<T>(val owner: Owner, val source: T?)

    fun <T : Any> select(background: () -> T?, dashboard: () -> T?): Selection<T> {
        background()?.let { return Selection(Owner.BACKGROUND, it) }
        dashboard()?.let { return Selection(Owner.DASHBOARD_FALLBACK, it) }
        return Selection(Owner.NONE, null)
    }
}
