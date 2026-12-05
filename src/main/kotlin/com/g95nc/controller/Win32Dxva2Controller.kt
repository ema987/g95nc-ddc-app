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

    /**
     * Used only when no DXVA2 connection answers. DXVA2 only reaches outputs on the Windows
     * desktop, and the G95NC's DisplayPort 2.1 link doesn't answer DDC/CI outside PBP, so a desktop
     * showing only that link leaves DXVA2 nothing. NVAPI also reaches a connected output that is
     * off the desktop, such as a second cable on HDMI.
     */
    private var nvApiChannel: NvApiChannel? = null
    private val nvApi: NvApi? by lazy { NvApi.load() }

    /** When monitors were last enumerated and probed; see [REDISCOVER_MIN_INTERVAL_MS]. */
    private var lastDiscoveryMs: Long? = null

    companion object {
        /** E2 reads per connection when choosing one; see [chooseConnection]. */
        const val E2_PROBE_READS = 3

        /**
         * Minimum time between monitor rediscoveries. During a layout switch Windows re-enumerates
         * the displays and every read fails for a few seconds; rediscovering (enumerate + probe
         * each connection) on each of those failures made every poll take several DDC round trips,
         * and the app looked stuck. Within this interval a failed read just fails, and the
         * caller's polling retries it.
         */
        const val REDISCOVER_MIN_INTERVAL_MS = 1_500L

        private fun nowMs() = System.nanoTime() / 1_000_000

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

    /** Whether the G95NC has been found at least once this session, so a later failure to find it
     * (e.g. mid-switch) isn't reported as "not found". */
    private var everFound = false

    /** Layout and pane-source writes wait for the monitor's readback (see LayoutWriter.Confirm). */
    override val confirmsWrites: Boolean get() = true

    override suspend fun isToolAvailable(): Boolean {
        // Since we rely on Windows DLLs, it's true if we are on Windows and dxva2 is loaded
        return Platform.detect() == Platform.WINDOWS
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

    private fun e2ProbeScore(handle: Pointer): Int {
        var score = 0
        repeat(E2_PROBE_READS) {
            val curRef = IntByReference()
            if (Dxva2.INSTANCE.GetVCPFeatureAndVCPFeatureReply(handle, 0xE2.toByte(), null, curRef, null) &&
                DdcStatusReader.decodeE2(curRef.value) != null
            ) {
                score++
            }
        }
        return score
    }

    private fun nvApiProbeScore(channel: NvApiChannel): Int =
        (1..E2_PROBE_READS).count { channel.get(0xE2)?.let { DdcStatusReader.decodeE2(it) } != null }

    private fun findNvApiChannel(): NvApiChannel? {
        val api = nvApi ?: return null
        return api.connectedDisplayIds()
            .mapNotNull { api.output(it) }
            .map { NvApiChannel(api, it) }
            .map { it to nvApiProbeScore(it) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun hasConnection(): Boolean = cachedHandle != null || nvApiChannel != null

    /** Finds the G95NC; afterwards [cachedHandle] or [nvApiChannel] is set if it was found. */
    private fun findG95Nc(forceRefresh: Boolean = false) {
        if (!forceRefresh && hasConnection()) return
        val now = nowMs()
        lastDiscoveryMs?.let { last ->
            // Too soon to rediscover: keep what we have (possibly stale or nothing), and let
            // the caller's retry/poll loop come back later.
            if (now - last < REDISCOVER_MIN_INTERVAL_MS) return
        }
        lastDiscoveryMs = now
        releaseCachedHandle()
        nvApiChannel = null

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
        val candidates = handles.indices.map { i ->
            val id = hardwareIds[i]
            id to (if (couldBeG95nc(id)) e2ProbeScore(handles[i]) else 0)
        }
        val selected = chooseConnection(candidates)?.let { handles[it] }
        handles.filter { it != selected }.forEach { Dxva2.INSTANCE.DestroyPhysicalMonitor(it) }
        cachedHandle = selected
        if (selected == null) nvApiChannel = findNvApiChannel()

        when {
            hasConnection() -> everFound = true
            everFound -> LastControllerError.record(
                RuntimeException("The monitor isn't answering right now (it may still be switching). Try again in a moment.")
            )
            else -> LastControllerError.record(
                RuntimeException("G95NC not found: no Samsung monitor answered with a PBP status. Check the monitor is on and its cable is connected to this PC, then try again.")
            )
        }
    }

    private fun readOnce(vcp: Int): Int? {
        cachedHandle?.let { handle ->
            val curRef = IntByReference()
            return if (Dxva2.INSTANCE.GetVCPFeatureAndVCPFeatureReply(handle, vcp.toByte(), null, curRef, null)) curRef.value else null
        }
        return nvApiChannel?.get(vcp)
    }

    private fun writeOnce(vcp: Int, value: Int): Boolean {
        cachedHandle?.let { return Dxva2.INSTANCE.SetVCPFeature(it, vcp.toByte(), value) }
        return nvApiChannel?.set(vcp, value) == true
    }

    private suspend fun getVcpValue(vcp: Int): Int? = withContext(Dispatchers.IO) {
        findG95Nc()
        if (!hasConnection()) return@withContext null
        readOnce(vcp)?.let { return@withContext it }

        // Connection may have gone stale (monitor sleep/reconnect, or Windows re-enumerating
        // displays after a layout change) - rediscover once and retry.
        findG95Nc(forceRefresh = true)
        readOnce(vcp)
    }

    private suspend fun setVcpValue(vcp: Int, value: Int): Boolean = withContext(Dispatchers.IO) {
        findG95Nc()
        if (!hasConnection()) return@withContext false
        if (writeOnce(vcp, value)) return@withContext true

        findG95Nc(forceRefresh = true)
        writeOnce(vcp, value)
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

    override suspend fun setRawVcp(vcp: String, value: Int): Boolean =
        parseVcpCode(vcp)?.let { setVcpValue(it, value) } ?: false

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
