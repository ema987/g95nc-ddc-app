package com.g95nc.controller

import kotlinx.coroutines.delay

/**
 * Shared "apply a target layout/sources/audio" sequence, used for both preset application and
 * safety-countdown revert. Centralized so a protocol-timing fix only needs to be made once.
 */
object MonitorActions {
    // Fixed delays, still used on Linux/macOS (controllers that don't confirm their writes). The
    // Windows controller confirms every layout/source write from the monitor's readback instead
    // (see MonitorController.confirmsWrites), so none of these apply there.
    // TODO: the g95nc-ddc protocol notes call out 3-way PBP transitions as briefly dropping DDC
    // while the monitor re-enumerates; real Windows timings are in docs/PROTOCOL.md, but these
    // Linux/macOS values stay unchanged until they're tested on real hardware.
    const val LAYOUT_SETTLE_DELAY_MS = 4000L
    const val SOURCE_SETTLE_DELAY_MS = 4000L

    /** Windows: full status reads tried after a confirmed layout change before any input or audio
     * is written (each getStatus() already retries for ~2s), with this pause between them. */
    const val STATUS_AFTER_LAYOUT_ATTEMPTS = 4
    const val STATUS_AFTER_LAYOUT_RETRY_MS = 2_000L

    /** Returns whether every write actually attempted (targets already matching are skipped and
     * don't count against this) reported success - the caller decides how to surface a failure. */
    suspend fun applyTarget(
        controller: MonitorController,
        currentStatus: MonitorStatus?,
        targetLayout: Layout?,
        targetPaneSources: Map<PaneChannel, SourceCode>,
        targetAudioSource: Int? = null
    ): Boolean {
        var allSucceeded = true
        var status = currentStatus
        var skipTheRest = false

        // setLayout() handles getting there from Off or PiP itself (see LayoutWriter).
        if (targetLayout != null && targetLayout != currentStatus?.layout) {
            if (!controller.setLayout(targetLayout)) allSucceeded = false
            if (controller.confirmsWrites) {
                if (targetPaneSources.isNotEmpty() || targetAudioSource != null) {
                    // The switch is confirmed from E2, but the monitor can still be busy: after
                    // PiP -> Large-1 / Small-2 on real hardware (2026-11-30), E2 answered while
                    // every other code failed, the DP pane was black and the monitor's own menu
                    // didn't respond for a while. So wait for a full status read before writing
                    // inputs or audio - it also shows which panes already have the right input -
                    // and leave them alone if the monitor never answers. getStatus() clears the
                    // last error, so a layout failure's reason is kept for the caller.
                    val layoutFailure = if (allSucceeded) null else LastControllerError.message
                    val fresh = RecoveryPoller.pollUntilRecovered(
                        STATUS_AFTER_LAYOUT_ATTEMPTS, STATUS_AFTER_LAYOUT_RETRY_MS
                    ) { controller.getStatus() }
                    if (fresh != null) {
                        status = fresh
                    } else {
                        skipTheRest = true
                        allSucceeded = false
                    }
                    when {
                        layoutFailure != null -> LastControllerError.record(RuntimeException(layoutFailure))
                        skipTheRest -> LastControllerError.record(
                            RuntimeException(
                                "The layout changed, but the monitor stopped answering afterwards, so the " +
                                    "inputs and audio weren't changed. Apply it again once the picture is back."
                            )
                        )
                    }
                }
            } else {
                delay(LAYOUT_SETTLE_DELAY_MS)
            }
        }

        if (skipTheRest) return false

        val pendingSourceWrites = targetPaneSources.entries
            .filter { (channel, source) -> status?.paneSources?.get(channel) != source }

        pendingSourceWrites.forEachIndexed { index, (channel, source) ->
            val wroteOk = if (targetLayout == Layout.OFF && channel == PaneChannel.PANE_1) {
                controller.setMainSource(source)
            } else {
                controller.setSource(channel, source)
            }
            if (!wroteOk) allSucceeded = false
            // No settle delay after the final write: getStatus() already polls/waits for the
            // DDC bus to stabilize before returning, so a blind sleep here is pure dead time.
            if (index != pendingSourceWrites.lastIndex && !controller.confirmsWrites) {
                delay(SOURCE_SETTLE_DELAY_MS)
            }
        }

        if (targetAudioSource != null && currentStatus?.audioSource != targetAudioSource) {
            if (!controller.setAudioSource(targetAudioSource)) allSucceeded = false
        }

        return allSucceeded
    }
}
