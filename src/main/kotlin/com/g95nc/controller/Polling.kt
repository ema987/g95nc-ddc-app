package com.g95nc.controller

import kotlinx.coroutines.delay

/**
 * The poll loops the confirming writers share. Every loop is bounded twice: by the sum of its
 * poll intervals (what tests on virtual time see) and by [nowMs] (so slow reads while the monitor
 * is busy can't stretch a wait into minutes).
 */
object Polling {
    val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 }

    /** Reads every [pollMs] until [done] holds for [hitsNeeded] reads in a row (a null read breaks
     * the run). False once [timeoutMs] passes. */
    suspend fun <T> until(
        pollMs: Long,
        timeoutMs: Long,
        nowMs: () -> Long,
        read: suspend () -> T?,
        hitsNeeded: Int = 2,
        done: (T) -> Boolean
    ): Boolean {
        var hits = 0
        return repeatUntil(pollMs, timeoutMs, nowMs) {
            val value = read()
            hits = if (value != null && done(value)) hits + 1 else 0
            hits >= hitsNeeded
        }
    }

    /** Retries [attempt] every [pollMs] until it returns true; false once [timeoutMs] passes. */
    suspend fun repeatUntil(pollMs: Long, timeoutMs: Long, nowMs: () -> Long, attempt: suspend () -> Boolean): Boolean {
        val start = nowMs()
        var waited = 0L
        while (waited < timeoutMs && nowMs() - start < timeoutMs) {
            delay(pollMs)
            waited += pollMs
            if (attempt()) return true
        }
        return false
    }
}
