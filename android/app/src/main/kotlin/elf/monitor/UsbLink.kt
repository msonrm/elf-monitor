// UsbLink.kt
// モニタとの bulk 転送(Android の USB Host API)。ElfSession の Transport として使う。
package elf.monitor

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import elf.proto.ElfException
import elf.proto.Transport
import java.io.IOException

class UsbLink private constructor(
    private val conn: UsbDeviceConnection,
    private val intf: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
) : Transport {

    companion object {
        const val VID = 0x05ac
        const val PID = 0x12ad

        fun find(um: UsbManager): UsbDevice? =
            um.deviceList.values.firstOrNull { it.vendorId == VID && it.productId == PID }

        fun open(um: UsbManager, dev: UsbDevice): UsbLink {
            if (!um.hasPermission(dev)) throw ElfException("USB の許可がありません")
            val intf = dev.getInterface(0)
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (i in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(i)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
            }
            if (epIn == null || epOut == null) throw ElfException("bulk のエンドポイントが見つかりません")
            val conn = um.openDevice(dev) ?: throw ElfException("モニタを開けません")
            if (!conn.claimInterface(intf, true)) {
                conn.close()
                throw ElfException("インターフェースを確保できません")
            }
            AppLog.add("つながった: ${dev.productName ?: "?"} / ${dev.manufacturerName ?: "?"} " +
                       "(IN 0x${"%02x".format(epIn.address)}, OUT 0x${"%02x".format(epOut.address)})")
            return UsbLink(conn, intf, epIn, epOut)
        }
    }

    @Volatile private var closed = false

    override fun write(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            val n = conn.bulkTransfer(epOut, data, off, minOf(data.size - off, 16384), 2000)
            if (n < 0) throw IOException("送信に失敗しました")
            off += n
        }
    }

    override fun read(buf: ByteArray, timeoutMs: Int): Int {
        if (closed) return -1
        // bulkTransfer は時間切れでも失敗でも -1 を返す。切断は送信の失敗と USB の取り外しの知らせで見る
        val n = conn.bulkTransfer(epIn, buf, buf.size, timeoutMs)
        return if (n < 0) 0 else n
    }

    override fun close() {
        closed = true
        try { conn.releaseInterface(intf) } catch (_: Exception) {}
        conn.close()
    }
}
