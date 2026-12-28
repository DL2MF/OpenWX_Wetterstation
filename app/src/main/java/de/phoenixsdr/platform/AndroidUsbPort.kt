package de.phoenixsdr.platform

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeoutException

/** [UsbPort] on Android's USB host API (UsbDeviceConnection + UsbRequest). */
class AndroidUsbPort private constructor(
    private val device: UsbDevice,
    private val conn: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val endpoint: UsbEndpoint,
) : UsbPort {
    override val name: String get() = device.deviceName
    override val bulkIn: Int get() = endpoint.address

    override fun control(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int =
        conn.controlTransfer(requestType, request, value, index, data, length, timeoutMs)

    override fun clearHalt() {
        conn.controlTransfer(0x02, 0x01, 0, endpoint.address, null, 0, 500)
    }

    override fun openBulkIn(count: Int, size: Int): BulkInQueue = Queue(count, size)

    override fun close() {
        runCatching { conn.releaseInterface(iface) }
        conn.close()
    }

    private inner class Queue(count: Int, size: Int) : BulkInQueue {
        private val requests = ArrayList<UsbRequest>(count)
        private val queued = HashSet<UsbRequest>()          // requests the kernel still holds
        // identity: ByteBuffer.equals / hashCode follow the content, which changes with every transfer
        private val byBuffer = java.util.IdentityHashMap<ByteBuffer, UsbRequest>()

        init {
            repeat(count) {
                val req = UsbRequest()
                if (!req.initialize(conn, endpoint)) throw IllegalStateException("USB request init failed")
                val buf = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
                req.clientData = buf
                if (!req.queue(buf)) throw IllegalStateException("USB request queue failed")
                requests += req
                queued += req
                byBuffer[buf] = req
            }
        }

        override fun next(timeoutMs: Int): ByteBuffer? {
            val done = conn.requestWait(timeoutMs.toLong()) ?: return null     // TimeoutException passes through
            queued -= done
            return done.clientData as ByteBuffer
        }

        override fun requeue(buf: ByteBuffer): Boolean {
            val req = byBuffer[buf] ?: return false
            buf.clear()
            if (!req.queue(buf)) return false
            queued += req
            return true
        }

        override fun close(): Int {
            requests.forEach { runCatching { it.cancel() } }
            // Cancelled requests must be reaped before they are closed: otherwise the next
            // reader's requestWait() can be handed an already freed request (libusbhost crash).
            val pending = HashSet<UsbRequest>(queued)
            var idle = 0
            while (pending.isNotEmpty() && idle < 10) {
                val r = try {
                    conn.requestWait(50)
                } catch (_: TimeoutException) {
                    idle++
                    continue
                } catch (_: Exception) {
                    break
                }
                if (r == null) break
                pending.remove(r)
            }
            requests.forEach { runCatching { it.close() } }
            return pending.size
        }
    }

    companion object {
        /** Opens [device] (permission granted), claims interface 0 and finds its bulk IN endpoint. */
        fun open(manager: UsbManager, device: UsbDevice): AndroidUsbPort {
            val iface = device.getInterface(0)
            var ep: UsbEndpoint? = null
            for (i in 0 until iface.endpointCount) {
                val e = iface.getEndpoint(i)
                if (e.type == UsbConstants.USB_ENDPOINT_XFER_BULK && e.direction == UsbConstants.USB_DIR_IN) ep = e
            }
            requireNotNull(ep) { "bulk IN endpoint not found" }
            val conn = manager.openDevice(device) ?: throw IllegalStateException("cannot open the USB device")
            if (!conn.claimInterface(iface, true)) {
                conn.close()
                throw IllegalStateException("cannot claim the USB interface")
            }
            return AndroidUsbPort(device, conn, iface, ep)
        }
    }
}
