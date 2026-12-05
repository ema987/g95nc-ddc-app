package com.g95nc.controller

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference

/**
 * NVIDIA's driver API, used for raw I2C access to a display output. Unlike DXVA2 it also reaches
 * outputs that are connected but not part of the Windows desktop.
 */
class NvApi private constructor(private val queryInterface: Function) {
    data class Output(val gpu: Pointer, val outputMask: Int)

    private fun fn(id: Int): Function {
        val pointer = queryInterface.invokePointer(arrayOf(id))
            ?: throw IllegalStateException("NVAPI function 0x${id.toUInt().toString(16)} is not available")
        return Function.getFunction(pointer, Function.C_CONVENTION)
    }

    private val enumPhysicalGpus = fn(ID_ENUM_PHYSICAL_GPUS)
    private val getConnectedDisplayIds = fn(ID_GET_CONNECTED_DISPLAY_IDS)
    private val getGpuAndOutputId = fn(ID_GET_GPU_AND_OUTPUT_ID_FROM_DISPLAY_ID)
    private val i2cRead = fn(ID_I2C_READ)
    private val i2cWrite = fn(ID_I2C_WRITE)

    fun connectedDisplayIds(): List<Int> {
        val gpus = Memory(MAX_GPUS * POINTER_SIZE)
        val gpuCount = IntByReference()
        if (enumPhysicalGpus.invokeInt(arrayOf(gpus, gpuCount)) != 0) return emptyList()

        val result = mutableListOf<Int>()
        for (g in 0 until gpuCount.value) {
            val gpu = gpus.getPointer(g * POINTER_SIZE)
            val count = IntByReference()
            if (getConnectedDisplayIds.invokeInt(arrayOf(gpu, null, count, FLAG_UNCACHED)) != 0 || count.value == 0) continue

            val ids = Memory(count.value.toLong() * DISPLAY_IDS_SIZE)
            ids.clear()
            for (i in 0 until count.value) ids.setInt(i * DISPLAY_IDS_SIZE, version(DISPLAY_IDS_SIZE, 3))
            if (getConnectedDisplayIds.invokeInt(arrayOf(gpu, ids, count, FLAG_UNCACHED)) != 0) continue

            for (i in 0 until count.value) {
                val base = i * DISPLAY_IDS_SIZE
                if ((ids.getInt(base + 12) and FLAG_CONNECTED) != 0) result += ids.getInt(base + 8)
            }
        }
        return result
    }

    fun output(displayId: Int): Output? {
        val gpu = PointerByReference()
        val mask = IntByReference()
        if (getGpuAndOutputId.invokeInt(arrayOf(displayId, gpu, mask)) != 0) return null
        return Output(gpu.value ?: return null, mask.value)
    }

    fun ddcWrite(output: Output, frame: ByteArray): Boolean = transfer(i2cWrite, output, DdcCiFrame.HOST_ADDRESS, frame)

    fun ddcRead(output: Output, buffer: ByteArray): Boolean = transfer(i2cRead, output, null, buffer)

    private fun transfer(fn: Function, output: Output, register: Int?, buffer: ByteArray): Boolean {
        val data = Memory(buffer.size.toLong())
        data.write(0, buffer, 0, buffer.size)
        val reg = Memory(1)
        reg.setByte(0, (register ?: 0).toByte())

        val info = Memory(I2C_INFO_SIZE)
        info.clear()
        info.setInt(0, version(I2C_INFO_SIZE, 3))
        info.setInt(4, output.outputMask)
        info.setByte(8, 1)
        info.setByte(9, DdcCiFrame.DISPLAY_ADDRESS.toByte())
        info.setPointer(16, if (register != null) reg else null)
        info.setInt(24, if (register != null) 1 else 0)
        info.setPointer(32, data)
        info.setInt(40, buffer.size)
        info.setInt(44, I2C_SPEED_DEFAULT)

        val ok = fn.invokeInt(arrayOf(output.gpu, info)) == 0
        if (ok) data.read(0, buffer, 0, buffer.size)
        return ok
    }

    companion object {
        // Function ids from NVIDIA's public nvapi_interface.h; they are stable across drivers.
        private const val ID_INITIALIZE = 0x0150E828
        private const val ID_ENUM_PHYSICAL_GPUS = 0xE5AC921F.toInt()
        private const val ID_GET_CONNECTED_DISPLAY_IDS = 0x0078DBA2
        private const val ID_GET_GPU_AND_OUTPUT_ID_FROM_DISPLAY_ID = 0x112BA1A5
        private const val ID_I2C_READ = 0x2FDE12C5
        private const val ID_I2C_WRITE = 0xE812EB07.toInt()

        private const val MAX_GPUS = 64L
        private const val POINTER_SIZE = 8L
        private const val DISPLAY_IDS_SIZE = 16L
        // NV_I2C_INFO_V3 as laid out by a 64-bit compiler: the offsets in transfer() depend on it.
        private const val I2C_INFO_SIZE = 64L
        private const val I2C_SPEED_DEFAULT = 0xFFFF
        private const val FLAG_UNCACHED = 0x1
        private const val FLAG_CONNECTED = 1 shl 6

        private fun version(size: Long, version: Int): Int = size.toInt() or (version shl 16)

        fun load(): NvApi? = try {
            val queryInterface = NativeLibrary.getInstance("nvapi64").getFunction("nvapi_QueryInterface")
            val init = queryInterface.invokePointer(arrayOf(ID_INITIALIZE))
            if (init == null || Function.getFunction(init, Function.C_CONVENTION).invokeInt(emptyArray()) != 0) {
                null
            } else {
                NvApi(queryInterface)
            }
        } catch (e: UnsatisfiedLinkError) {
            null
        } catch (e: IllegalStateException) {
            null
        }
    }
}
