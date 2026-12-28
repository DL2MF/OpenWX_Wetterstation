package de.phoenixsdr.platform

import java.nio.ByteBuffer

/**
 * An opened USB device for the shared Kotlin drivers (Airspy, HackRF): vendor
 * control transfers and a queue of bulk IN transfers. Android: UsbDeviceConnection
 * + UsbRequest; Windows: libusb (WinUSB) in phoenixdsp.dll.
 */
interface UsbPort {
    /** Platform name of the device, for logs. */
    val name: String
    /** Address of the bulk IN endpoint (e.g. 0x81). */
    val bulkIn: Int

    /** As UsbDeviceConnection.controlTransfer: bytes transferred, < 0 on failure. */
    fun control(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int

    /** CLEAR_FEATURE(ENDPOINT_HALT) on the bulk IN endpoint. */
    fun clearHalt()

    /** [count] bulk IN transfers of [size] bytes, all queued at once. */
    fun openBulkIn(count: Int, size: Int): BulkInQueue

    fun close()
}

/** Queued bulk IN transfers (the UsbRequest pattern). One thread uses it. */
interface BulkInQueue {
    /**
     * Waits for the next finished transfer. The buffer holds its data from 0 to position().
     * Throws [java.util.concurrent.TimeoutException] after [timeoutMs]; null = transfer failed.
     */
    fun next(timeoutMs: Int): ByteBuffer?

    /** Queues a finished buffer again (cleared first). */
    fun requeue(buf: ByteBuffer): Boolean

    /** Cancels what is still queued and waits until every transfer is back; returns how many were not. */
    fun close(): Int
}
