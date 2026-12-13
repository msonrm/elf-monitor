// FrameEncoder.kt
// Bitmap を H.264 にする(MediaCodec)。時計のように 1 秒に 1 枚くらいの絵を、1 枚ずつ確実に出す用途。
//   - 全フレームをキーフレームにする(どこから受け取っても表示できる。240x296 なら 1 枚数 KB)
//   - 入力は YUV(getInputImage)。Surface 入力より、1 枚入れて 1 枚出るまでが読みやすい
package elf.monitor

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import elf.proto.ElfException
import elf.proto.ElfProto
import java.io.Closeable

class FrameEncoder private constructor(
    private val codec: MediaCodec,
    val width: Int,
    val height: Int,
    val codecName: String,
) : Closeable {

    class Frame(val sample: ByteArray, val keyframe: Boolean, val bytes: Int)

    companion object {
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        // 試す順: パネルと同じ 240x296 → 16 の倍数に寄せたもの(モニタが拡大縮小する)
        private val SIZES = listOf(240 to 296, 240 to 304, 256 to 320, 480 to 592)

        /** 使える H.264 エンコーダと大きさを選んで作る。ハードウェアを先に試す */
        fun create(fps: Int = 1, bitrate: Int = 400_000): FrameEncoder {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MIME, ignoreCase = true) } }
                .sortedBy { if (it.isHardwareAccelerated) 0 else 1 }
            val tried = ArrayList<String>()
            for ((w, h) in SIZES) for (info in infos) {
                val caps = info.getCapabilitiesForType(MIME)
                if (!caps.videoCapabilities.isSizeSupported(w, h)) continue
                if (MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible !in caps.colorFormats) continue
                val codec = MediaCodec.createByCodecName(info.name)
                try {
                    codec.configure(format(w, h, fps, bitrate), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    codec.start()
                    AppLog.add("エンコーダ: ${info.name} ${w}x$h" + if (info.isHardwareAccelerated) "(ハードウェア)" else "(ソフトウェア)")
                    return FrameEncoder(codec, w, h, info.name)
                } catch (e: Exception) {
                    tried += "${info.name} ${w}x$h: ${e.message}"
                    codec.release()
                }
            }
            throw ElfException("H.264 のエンコーダが使えません ${tried.joinToString("; ")}")
        }

        private fun format(w: Int, h: Int, fps: Int, bitrate: Int) =
            MediaFormat.createVideoFormat(MIME, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)     // 0 = 全部キーフレーム
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                setInteger(MediaFormat.KEY_PRIORITY, 0)             // 実時間
                if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
    }

    /** SPS/PPS から作った avcC。最初のフレームを出したあとに決まる */
    var avcc: ByteArray? = null
        private set

    private val argb = IntArray(width * height)
    private val info = MediaCodec.BufferInfo()

    /** 1 枚エンコードする。出てくるまで待つ(最大 timeoutMs) */
    fun encode(bmp: Bitmap, ptsUs: Long, timeoutMs: Long = 2000): Frame {
        require(bmp.width == width && bmp.height == height)
        codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        val idx = codec.dequeueInputBuffer(timeoutMs * 1000)
        if (idx < 0) throw ElfException("エンコーダの入力が空きません")
        val image = codec.getInputImage(idx) ?: throw ElfException("エンコーダの入力画像が得られません")
        bmp.getPixels(argb, 0, width, 0, 0, width, height)
        fillYuv(image)
        codec.queueInputBuffer(idx, 0, width * height * 3 / 2, ptsUs, 0)

        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < end) {
            val o = codec.dequeueOutputBuffer(info, 50_000)
            when {
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    val sps = f.getByteBuffer("csd-0")
                    val pps = f.getByteBuffer("csd-1")
                    if (sps != null && pps != null && avcc == null) {
                        avcc = ElfProto.avccFromAnnexB(ElfProto.concat(bytes(sps), bytes(pps)))
                    }
                }
                o >= 0 -> {
                    val data = ByteArray(info.size)
                    codec.getOutputBuffer(o)!!.apply { position(info.offset); get(data) }
                    val flags = info.flags
                    codec.releaseOutputBuffer(o, false)
                    if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        if (avcc == null) avcc = ElfProto.avccFromAnnexB(data)
                        continue
                    }
                    // SPS/PPS がフレームの中にだけ入っている場合
                    if (avcc == null) avcc = runCatching { ElfProto.avccFromAnnexB(data) }.getOrNull()
                    val key = flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    return Frame(ElfProto.annexBToSample(data), key, data.size)
                }
            }
        }
        throw ElfException("エンコーダから出力が来ません(${timeoutMs}ms)")
    }

    private fun bytes(b: java.nio.ByteBuffer) = ByteArray(b.remaining()).also { b.duplicate().get(it) }

    /** ARGB → YUV 4:2:0(BT.709、限定範囲。FormatDescription で宣言しているのと同じ行列) */
    private fun fillYuv(image: android.media.Image) {
        val (yP, uP, vP) = image.planes
        val yBuf = yP.buffer; val yRow = yP.rowStride; val yPix = yP.pixelStride
        for (y in 0 until height) {
            val base = y * width
            for (x in 0 until width) {
                val c = argb[base + x]
                val r = (c shr 16) and 0xff; val g = (c shr 8) and 0xff; val b = c and 0xff
                yBuf.put(y * yRow + x * yPix, ((47 * r + 157 * g + 16 * b + 4096 + 128) shr 8).toByte())
            }
        }
        val uBuf = uP.buffer; val uRow = uP.rowStride; val uPix = uP.pixelStride
        val vBuf = vP.buffer; val vRow = vP.rowStride; val vPix = vP.pixelStride
        for (y in 0 until height / 2) for (x in 0 until width / 2) {
            var r = 0; var g = 0; var b = 0
            for (dy in 0..1) for (dx in 0..1) {
                val c = argb[(y * 2 + dy) * width + x * 2 + dx]
                r += (c shr 16) and 0xff; g += (c shr 8) and 0xff; b += c and 0xff
            }
            r = r shr 2; g = g shr 2; b = b shr 2
            uBuf.put(y * uRow + x * uPix, ((-26 * r - 87 * g + 112 * b + 32768 + 128) shr 8).toByte())
            vBuf.put(y * vRow + x * vPix, ((112 * r - 102 * g - 10 * b + 32768 + 128) shr 8).toByte())
        }
    }

    override fun close() {
        try { codec.stop() } catch (_: Exception) {}
        codec.release()
    }
}
