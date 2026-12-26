package com.aatorque.stats

/** A quit request alone never proves an active Torque connection was released. */
internal class TorqueHandoff(private val start: Long, private val hadBinder: Boolean) {
    enum class Action { WAIT, OPEN, ABORT, DONE }
    private var released: Long? = null
    private var done = false

    @Synchronized fun poll(now: Long, disconnected: Boolean, blocked: Boolean): Action {
        if (done) return Action.DONE
        val age = now - start
        if (blocked || age !in 0L..12000L) {
            done = true
            return Action.ABORT
        }
        if (disconnected && released == null) released = now
        val ready = released?.let { now-it >= 750L } ?: (!hadBinder && age >= 3000L)
        if (!ready) return Action.WAIT
        done = true
        return Action.OPEN
    }
}
