package com.g95nc.controller

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.platform.win32.WinUser.HMONITOR
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface Dxva2 : Library {
    companion object {
        val INSTANCE = Native.load("dxva2", Dxva2::class.java) as Dxva2
    }

    @Structure.FieldOrder("hPhysicalMonitor", "szPhysicalMonitorDescription")
    class PHYSICAL_MONITOR : Structure() {
        @JvmField var hPhysicalMonitor: Pointer? = null
        @JvmField var szPhysicalMonitorDescription: CharArray = CharArray(128)
    }

    fun GetNumberOfPhysicalMonitorsFromHMONITOR(hMonitor: HMONITOR, pdwNumberOfPhysicalMonitors: IntByReference): Boolean
    fun GetPhysicalMonitorsFromHMONITOR(hMonitor: HMONITOR, dwPhysicalMonitorArraySize: Int, pPhysicalMonitorArray: Array<PHYSICAL_MONITOR>): Boolean
    fun GetVCPFeatureAndVCPFeatureReply(hMonitor: Pointer, bVCPCode: Byte, pvct: IntByReference?, pdwCurrentValue: IntByReference, pdwMaximumValue: IntByReference?): Boolean
    fun SetVCPFeature(hMonitor: Pointer, bVCPCode: Byte, dwNewValue: Int): Boolean
    fun DestroyPhysicalMonitor(hMonitor: Pointer): Boolean
}

/** User32 functions JNA's User32 mapping doesn't include. EnumDisplayDevicesW reads each monitor's
 * hardware ID (e.g. "SAM747C", where SAM = Samsung) from the display device interface name. */
interface User32Ext : StdCallLibrary {
    companion object {
        val INSTANCE = Native.load("user32", User32Ext::class.java) as User32Ext
        const val EDD_GET_DEVICE_INTERFACE_NAME = 0x00000001
    }

    @Structure.FieldOrder("cb", "DeviceName", "DeviceString", "StateFlags", "DeviceID", "DeviceKey")
    class DISPLAY_DEVICE : Structure() {
        @JvmField var cb: Int = 0
        @JvmField var DeviceName: CharArray = CharArray(32)
        @JvmField var DeviceString: CharArray = CharArray(128)
        @JvmField var StateFlags: Int = 0
        @JvmField var DeviceID: CharArray = CharArray(128)
        @JvmField var DeviceKey: CharArray = CharArray(128)

        init {
            cb = size()
        }
    }

    fun EnumDisplayDevicesW(lpDevice: WString?, iDevNum: Int, lpDisplayDevice: DISPLAY_DEVICE, dwFlags: Int): Boolean

    /** Lets another process bring its window to the front; only the foreground process may. */
    fun AllowSetForegroundWindow(dwProcessId: Int): Boolean
}

// JNA + Windows-only: there is no automated test coverage for this controller (unlike
// DdcutilController/BetterDisplayCliController, which are exercised via FakeCommandRunner) since
// exercising it means either loading the real dxva2.dll on a Windows box or mocking the JNA
// interface itself. Correctness here currently relies on manual testing on real Windows hardware.
// (The connection-choosing rule is pure and unit-tested: see [chooseConnection].)
class Win32Dxva2Controller : MonitorController {

    // GetPhysicalMonitorsFromHMONITOR hands out OS handles that must be released with
    // DestroyPhysicalMonitor. The previous implementation re-enumerated and re-opened handles on
    // every single VCP read/write and never released any of them - a handle leak on every poll.
    // We now discover the handle once and reuse it, only re-discovering on failure.
    private var cachedHandle: Pointer? = null

    /** When monitors were last enumerated and probed; see [REDISCOVER_MIN_INTERVAL_MS]. */
    private var lastDiscoveryMs: Long? = null

    internal data class ProbeOutcome(val hardwareId: String?, val score: Int, val lastError: Int)

    companion object {
        /** E2 reads per connection when choosing one; see [chooseConnection]. */
        const val E2_PROBE_READS = 3

        /**
         * Minimum spacing between consecutive DXVA2 I2C calls. The DDC/CI spec requires ~40-50 ms
         * between transactions; firing unthrottled DXVA2 calls on Windows has been observed to
         * wedge the monitor / USB-C DP-to-HDMI adapter I2C bridge (0xC0262582).
         */
        const val MIN_COMMAND_GAP_MS = 50L

        /**
         * Extra read attempts on the existing handle when DXVA2 reports a transient DDC/CI data
         * error (such as 0xC0262585, observed intermittently on real hardware). Absorbing those
         * in-place avoids tearing down a valid handle and flooding the bus with rediscovery probes.
         */
        const val SAME_HANDLE_READ_RETRIES = 2

        /**
         * Minimum time between monitor rediscoveries. During a layout switch Windows re-enumerates
         * the displays and every read fails for a few seconds; rediscovering (enumerate + probe
         * each connection) on each of those failures made every poll take several DDC round trips,
         * and the app looked stuck. Within this interval a failed read just fails, and the
         * caller's polling retries it.
         */
        const val REDISCOVER_MIN_INTERVAL_MS = 1_500L

        // Standard Windows DXVA2 / DDC/CI error codes (from winerror.h).
        const val ERROR_GRAPHICS_I2C_ERROR_TRANSMITTING_DATA = 0xC0262582.toInt()
        const val ERROR_GRAPHICS_I2C_ERROR_RECEIVING_DATA = 0xC0262583.toInt()
        const val ERROR_GRAPHICS_DDCCI_INVALID_DATA = 0xC0262585.toInt()
        const val ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_COMMAND = 0xC0262589.toInt()
        const val ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_LENGTH = 0xC026258A.toInt()
        const val ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_CHECKSUM = 0xC026258B.toInt()

        private fun nowMs() = System.nanoTime() / 1_000_000

        internal fun formatWin32Error(code: Int): String =
            "0x" + code.toUInt().toString(16).uppercase().padStart(8, '0')

        /** True when a Win32 DXVA2 error is commonly a transient bus glitch worth retrying on the
         * same physical monitor handle before discarding the handle and re-enumerating. */
        internal fun isTransientReadError(code: Int): Boolean = when (code) {
            ERROR_GRAPHICS_DDCCI_INVALID_DATA,
            ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_LENGTH,
            ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_CHECKSUM,
            ERROR_GRAPHICS_I2C_ERROR_RECEIVING_DATA -> true
            else -> false
        }

        /** Human-readable diagnostic when monitor discovery finds no responding G95NC handle. */
        internal fun formatDiscoveryFailure(probes: List<ProbeOutcome>, everFound: Boolean): String {
            val samsungProbes = probes.filter { it.hardwareId != null && couldBeG95nc(it.hardwareId) }
            val representative = samsungProbes.firstOrNull { it.lastError != 0 }
                ?: probes.firstOrNull { couldBeG95nc(it.hardwareId) && it.lastError != 0 }

            if (representative != null) {
                val idLabel = representative.hardwareId?.let { " ($it)" } ?: ""
                val hex = formatWin32Error(representative.lastError)
                return when (representative.lastError) {
                    ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_COMMAND ->
                        "Samsung monitor$idLabel rejected DDC/CI reads ($hex: invalid message command). " +
                            "This happens on DisplayPort 2.1 at high refresh rates (try DP 1.4 in the monitor OSD or an auxiliary HDMI cable) " +
                            "and on some Intel iGPU native HDMI ports (try a USB-C or DisplayPort output/adapter)."

                    ERROR_GRAPHICS_I2C_ERROR_TRANSMITTING_DATA,
                    ERROR_GRAPHICS_I2C_ERROR_RECEIVING_DATA ->
                        if (everFound) {
                            "Samsung monitor$idLabel isn't answering on I2C right now ($hex). " +
                                "Wait a moment if it's still switching, or replug the video cable / power-cycle the monitor."
                        } else {
                            "Samsung monitor$idLabel isn't responding on I2C ($hex). " +
                                "Check the video cable or adapter (some docks/KVMs block DDC/CI), or try power-cycling the monitor."
                        }

                    ERROR_GRAPHICS_DDCCI_INVALID_DATA,
                    ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_LENGTH,
                    ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_CHECKSUM ->
                        "Samsung monitor$idLabel returned invalid DDC/CI data ($hex). " +
                            "The bus may still be settling - try again in a moment."

                    else ->
                        "Samsung monitor$idLabel failed DDC/CI reads (Win32 error $hex). " +
                            "Check the cable connection or try again in a moment."
                }
            }

            if (everFound) {
                return "The monitor isn't answering right now (it may still be switching). Try again in a moment."
            }
            if (samsungProbes.isNotEmpty()) {
                val ids = samsungProbes.mapNotNull { it.hardwareId }.distinct().joinToString(", ")
                return "Samsung monitor ($ids) didn't answer with a PBP status. Ensure it's on firmware 1009.2 and try again."
            }
            return "G95NC not found: no Samsung monitor answered with a PBP status. Check the monitor is on and its cable is connected to this PC, then try again."
        }

        /**
         * Which physical monitor to use, given each one's hardware ID (null if Windows didn't
         * report one) and how many of [E2_PROBE_READS] E2 reads came back as a G95NC status
         * (0x39xx). Returns its index, or null if none qualifies.
         *
         * Never falls back to "the first monitor": E2/E3 are vendor-specific codes, so writing
         * them to another monitor could change something else on it. A known non-Samsung ID is
         * excluded outright. The G95NC appears once per cable connected to this PC, and one
         * connection can answer less reliably than the other (seen on real hardware), so the
         * best score wins; ties go to the first listed.
         */
        internal fun chooseConnection(candidates: List<Pair<String?, Int>>): Int? {
            var best: Int? = null
            var bestScore = 0
            candidates.forEachIndexed { index, (hardwareId, score) ->
                if (couldBeG95nc(hardwareId) && score > bestScore) {
                    best = index
                    bestScore = score
                }
            }
            return best
        }

        /**
         * An array for GetPhysicalMonitorsFromHMONITOR. JNA only passes a structure array whose
         * elements sit in one contiguous block of memory, which [Structure.toArray] allocates;
         * separately created structures are rejected once there are 2 or more. That happens with
         * PBP off, when Windows puts both of the G95NC's cables on the same display.
         */
        @Suppress("UNCHECKED_CAST")
        internal fun physicalMonitorArray(count: Int): Array<Dxva2.PHYSICAL_MONITOR> =
            Dxva2.PHYSICAL_MONITOR().toArray(count) as Array<Dxva2.PHYSICAL_MONITOR>

        /** A Samsung hardware ID, or none reported. The ID changes with the layout (SAM747C,
         * SAM73D4, ...), so only the manufacturer prefix is checked. */
        internal fun couldBeG95nc(hardwareId: String?): Boolean =
            hardwareId == null || hardwareId.startsWith("SAM", ignoreCase = true)
    }

    /** Serializes all DXVA2 I2C calls and handle lifecycle so concurrent UI actions/debug reads
     * never race on [cachedHandle] or flood the I2C bus. */
    private val ddcLock = Any()

    /** Monotonic timestamp of the last DXVA2 I2C call; see [paceCommand]. */
    private var lastCommandMs: Long = 0L

    /** Whether the G95NC has been found at least once this session, so a later failure to find it
     * (e.g. mid-switch) isn't reported as "not found". */
    private var everFound = false

    /** Layout and pane-source writes wait for the monitor's readback (see LayoutWriter.Confirm). */
    override val confirmsWrites: Boolean get() = true

    override suspend fun isToolAvailable(): Boolean {
        // Since we rely on Windows DLLs, it's true if we are on Windows and dxva2 is loaded
        return Platform.detect() == Platform.WINDOWS
    }

    private fun paceCommand() {
        val elapsed = nowMs() - lastCommandMs
        val remaining = MIN_COMMAND_GAP_MS - elapsed
        if (remaining > 0) {
            try {
                Thread.sleep(remaining)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        lastCommandMs = nowMs()
    }

    private fun releaseCachedHandle() {
        cachedHandle?.let { Dxva2.INSTANCE.DestroyPhysicalMonitor(it) }
        cachedHandle = null
    }

    /** The hardware ID (e.g. "SAM747C") of the [index]th monitor on display output [hMonitor]. */
    private fun hardwareIdOf(hMonitor: HMONITOR, index: Int): String? = try {
        val info = WinUser.MONITORINFOEX()
        if (!User32.INSTANCE.GetMonitorInfo(hMonitor, info).booleanValue()) {
            null
        } else {
            val device = User32Ext.DISPLAY_DEVICE()
            val deviceName = Native.toString(info.szDevice)
            if (User32Ext.INSTANCE.EnumDisplayDevicesW(WString(deviceName), index, device, User32Ext.EDD_GET_DEVICE_INTERFACE_NAME)) {
                // e.g. \\?\DISPLAY#SAM747C#5&1234abcd&0&UID4352#{e6f07b5f-...}
                Native.toString(device.DeviceID).split('#').getOrNull(1)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
    } catch (e: Throwable) {
        null
    }

    private fun probeHandleE2(handle: Pointer): Pair<Int, Int> {
        var score = 0
        var lastError = 0
        repeat(E2_PROBE_READS) {
            paceCommand()
            val curRef = IntByReference()
            if (Dxva2.INSTANCE.GetVCPFeatureAndVCPFeatureReply(handle, 0xE2.toByte(), null, curRef, null)) {
                if (DdcStatusReader.decodeE2(curRef.value) != null) {
                    score++
                }
            } else {
                lastError = Native.getLastError()
            }
        }
        return score to lastError
    }

    private fun findG95NChandle(forceRefresh: Boolean = false): Pointer? {
        if (!forceRefresh && cachedHandle != null) return cachedHandle
        val now = nowMs()
        lastDiscoveryMs?.let { last ->
            // Too soon to rediscover: hand back what we have (possibly stale or null), and let
            // the caller's retry/poll loop come back later.
            if (now - last < REDISCOVER_MIN_INTERVAL_MS) return cachedHandle
        }
        lastDiscoveryMs = now
        releaseCachedHandle()

        val handles = mutableListOf<Pointer>()
        val hardwareIds = mutableListOf<String?>()

        val callback = WinUser.MONITORENUMPROC { hMonitor, _, _, _ ->
            val countRef = IntByReference()
            if (Dxva2.INSTANCE.GetNumberOfPhysicalMonitorsFromHMONITOR(hMonitor, countRef) && countRef.value > 0) {
                val array = physicalMonitorArray(countRef.value)
                if (Dxva2.INSTANCE.GetPhysicalMonitorsFromHMONITOR(hMonitor, countRef.value, array)) {
                    array.forEachIndexed { index, pm ->
                        val handle = pm.hPhysicalMonitor ?: return@forEachIndexed
                        handles.add(handle)
                        hardwareIds.add(hardwareIdOf(hMonitor, index))
                    }
                }
            }
            1 // Keep enumerating so every handle we open gets tracked for cleanup
        }
        User32.INSTANCE.EnumDisplayMonitors(null, null, callback, null)

        // Only probe monitors that could be the G95NC (Samsung or unidentified).
        val probes = handles.indices.map { i ->
            val id = hardwareIds[i]
            if (couldBeG95nc(id)) {
                val (score, err) = probeHandleE2(handles[i])
                ProbeOutcome(id, score, err)
            } else {
                ProbeOutcome(id, 0, 0)
            }
        }
        val selected = chooseConnection(probes.map { it.hardwareId to it.score })?.let { handles[it] }
        handles.filter { it != selected }.forEach { Dxva2.INSTANCE.DestroyPhysicalMonitor(it) }

        if (selected != null) {
            everFound = true
        } else {
            LastControllerError.record(RuntimeException(formatDiscoveryFailure(probes, everFound)))
        }
        cachedHandle = selected
        return selected
    }

    private fun readOnHandleWithTransientRetries(handle: Pointer, vcp: Int): Int? {
        val curRef = IntByReference()
        repeat(1 + SAME_HANDLE_READ_RETRIES) { attempt ->
            paceCommand()
            if (Dxva2.INSTANCE.GetVCPFeatureAndVCPFeatureReply(handle, vcp.toByte(), null, curRef, null)) {
                return curRef.value
            }
            val err = Native.getLastError()
            if (attempt == SAME_HANDLE_READ_RETRIES || !isTransientReadError(err)) {
                return null
            }
        }
        return null
    }

    private suspend fun getVcpValue(vcp: Int): Int? = withContext(Dispatchers.IO) {
        synchronized(ddcLock) {
            val handle = findG95NChandle() ?: return@withContext null
            readOnHandleWithTransientRetries(handle, vcp)?.let { return@withContext it }

            // Handle may have gone stale (monitor sleep/reconnect, or Windows re-enumerating displays
            // after a layout change) - rediscover once and retry, unless rediscovery was throttled
            // and handed back the same handle we just retried on.
            val refreshed = findG95NChandle(forceRefresh = true)
            if (refreshed == null || refreshed == handle) return@withContext null
            readOnHandleWithTransientRetries(refreshed, vcp)
        }
    }

    private suspend fun setVcpValue(vcp: Int, value: Int): Boolean = withContext(Dispatchers.IO) {
        synchronized(ddcLock) {
            val handle = findG95NChandle() ?: return@withContext false
            paceCommand()
            if (Dxva2.INSTANCE.SetVCPFeature(handle, vcp.toByte(), value)) return@withContext true

            val refreshed = findG95NChandle(forceRefresh = true)
            if (refreshed == null || refreshed == handle) return@withContext false
            paceCommand()
            Dxva2.INSTANCE.SetVCPFeature(refreshed, vcp.toByte(), value)
        }
    }

    private fun parseVcpCode(vcp: String): Int? = vcp.removePrefix("0x").toIntOrNull(16)

    override suspend fun getStatus(): MonitorStatus? {
        // The native DXVA2 path is faster/more direct than the CLI tools, but the monitor's DDC
        // bus can still echo a stale value right after a source/layout switch - use the same
        // validating retry loop as the other platforms, just with a shorter budget.
        LastControllerError.clear()
        return DdcStatusReader.readStatus(
            DdcStatusReader.PollingConfig(maxAttempts = 6, pollDelayMs = 300, zeroConfirmations = 2)
        ) { vcp -> parseVcpCode(vcp)?.let { getVcpValue(it) } }
    }

    override suspend fun getRawVcp(vcp: String): Int? = parseVcpCode(vcp)?.let { getVcpValue(it) }

    override suspend fun setLayout(layout: Layout): Boolean {
        return LayoutWriter.setLayout(
            layout,
            LayoutWriter.Confirm(),
            write = { code -> setVcpValue(0xE2, code) },
            readE2 = { getVcpValue(0xE2) }
        )
    }

    override suspend fun setMainSource(sourceCode: SourceCode): Boolean {
        return setVcpValue(0x60, sourceCode.mccsCode)
    }

    override suspend fun setSource(channel: PaneChannel, sourceCode: SourceCode): Boolean {
        return PaneSourceWriter.setSource(
            channel,
            sourceCode,
            write = { value -> setVcpValue(0xE3, value) },
            readE2 = { getVcpValue(0xE2) },
            readE3 = { getVcpValue(0xE3) }
        )
    }

    override suspend fun setAudioSource(audioCode: Int): Boolean {
        return AudioSourceWriter.setAudioSource(
            audioCode,
            write = { setVcpValue(0xE8, audioCode) },
            read = { getVcpValue(0xE8) }
        )
    }
}
