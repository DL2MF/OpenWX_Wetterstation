package de.phoenixsdr.desktop

import de.phoenixsdr.platform.BulkInQueue
import de.phoenixsdr.platform.UsbPort
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeoutException

/** [UsbPort] on libusb (WinUSB) in phoenixdsp.dll: control transfers and queued bulk IN transfers. */
class WinUsbPort private constructor(private val h: Long, override val name: String, override val bulkIn: Int) : UsbPort {
    @Volatile private var closed = false
    /** Bulk transfers in flight: a clear-halt (WinUsb_ResetPipe) would abort them. */
    @Volatile private var streaming = false

    override fun control(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int =
        if (closed) -1 else nativeControl(h, requestType, request, value, index, data, length, timeoutMs)

    override fun clearHalt() {
        // Android sends CLEAR_FEATURE without touching queued requests; WinUSB resets the pipe and
        // aborts them, so only while nothing is queued.
        if (!closed && !streaming) nativeClearHalt(h, bulkIn)
    }

    override fun openBulkIn(count: Int, size: Int): BulkInQueue = Queue(count, size)

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        nativeClose(h)
    }

    private inner class Queue(count: Int, size: Int) : BulkInQueue {
        private val buffers = Array(count) { ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN) }
        // identity: ByteBuffer.equals / hashCode follow the content, which changes with every transfer
        private val index = java.util.IdentityHashMap<ByteBuffer, Int>().apply { buffers.forEachIndexed { i, b -> put(b, i) } }
        private val q = nativeQueueOpen(h, bulkIn, buffers).also { if (it == 0L) throw IllegalStateException("USB transfers could not be queued") }
        private var open = true.also { streaming = true }
        private var failures = 0
        /**
         * Submitted on the first next(), i.e. after the driver switched the device to streaming:
         * the order of libairspy. With transfers pending before that, WinUSB reported a stall.
         */
        private var started = false

        override fun next(timeoutMs: Int): ByteBuffer? {
            if (!started) {
                started = true
                if (nativeQueueStart(q) == 0) return null
            }
            val r = nativeQueueNext(q, timeoutMs)
            if (r == -1L) throw TimeoutException()
            if (r < 0) {
                // As libairspy / Android's UsbRequest: a failed transfer (stall before the receiver runs,
                // a short error) comes back empty and is queued again; only a lost device ends the stream.
                val status = (-r - 100).toInt()
                val i = nativeQueueLastFailed(q)
                if (status == LIBUSB_NO_DEVICE || ++failures > 200) return null
                if (failures <= 3 || failures % 50 == 0) de.phoenixsdr.platform.Log.w("WinUsbPort", "bulk transfer status $status ($failures)")
                return buffers[i].also { it.clear() }
            }
            failures = 0
            val buf = buffers[(r ushr 32).toInt()]
            buf.clear()
            buf.position((r and 0xffffffffL).toInt())
            return buf
        }

        override fun requeue(buf: ByteBuffer): Boolean {
            val i = index[buf] ?: return false
            buf.clear()
            val ok = nativeQueueResubmit(q, i)
            if (!ok) de.phoenixsdr.platform.Log.w("WinUsbPort", "resubmit failed: libusb ${nativeLastSubmitError()}")
            return ok
        }

        override fun close(): Int {
            if (!open) return 0
            open = false
            return nativeQueueClose(q).also { streaming = false }
        }
    }

    companion object {
        init {
            NativeLibs.load()
        }

        /** Opens the device of [e] and claims interface 0 (bulk IN endpoint 0x81 on Airspy and HackRF). */
        fun open(e: WinUsb.Entry, bulkIn: Int = 0x81): WinUsbPort {
            val h = nativeOpen(e.vendorId, e.productId, e.bus, e.address)
            if (h == 0L) throw IllegalStateException("USB device ${e.id} cannot be opened: WinUSB driver missing (Zadig) or in use by another program")
            return WinUsbPort(h, e.id, bulkIn)
        }

        @JvmStatic private external fun nativeOpen(vid: Int, pid: Int, bus: Int, address: Int): Long
        @JvmStatic private external fun nativeClose(h: Long)
        @JvmStatic private external fun nativeControl(h: Long, type: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int
        @JvmStatic private external fun nativeClearHalt(h: Long, endpoint: Int): Boolean
        @JvmStatic private external fun nativeQueueOpen(h: Long, endpoint: Int, buffers: Array<ByteBuffer>): Long
        @JvmStatic private external fun nativeQueueNext(q: Long, timeoutMs: Int): Long
        @JvmStatic private external fun nativeQueueResubmit(q: Long, index: Int): Boolean
        @JvmStatic private external fun nativeQueueClose(q: Long): Int
        @JvmStatic private external fun nativeQueueLastFailed(q: Long): Int
        @JvmStatic private external fun nativeQueueStart(q: Long): Int
        @JvmStatic private external fun nativeLastSubmitError(): Int
        private const val LIBUSB_NO_DEVICE = 5
    }
}
