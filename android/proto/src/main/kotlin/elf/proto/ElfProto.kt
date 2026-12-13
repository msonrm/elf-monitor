// ElfProto.kt
// モニタ(Elfcast 05ac:12ad)に映像を送るための、USB 通信のパケットを組み立てる部品。
// Web 版の elfproto.js を Kotlin に移したもの。同じ入力から同じバイト列を作る(テストで確認)。
//
//   要素 = 長さ(4, ヘッダ 8 バイト込み・LE) + 4 文字タグ(逆順) + 中身
//   数値はすべてリトルエンディアン。64 ビット値は Long で扱う(符号なしの値もビット列として)。
package elf.proto

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object ElfProto {

    fun concat(vararg parts: ByteArray): ByteArray = concat(parts.asList())

    fun concat(parts: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream(parts.sumOf { it.size })
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    /** 読める 4 文字を線上の並び(逆順)にする */
    fun magic(s: String): ByteArray {
        require(s.length == 4) { "タグは 4 文字: $s" }
        return byteArrayOf(s[3].code.toByte(), s[2].code.toByte(), s[1].code.toByte(), s[0].code.toByte())
    }

    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    fun u16(v: Int): ByteArray = le(2).putShort(v.toShort()).array()
    fun u32(v: Long): ByteArray = le(4).putInt(v.toInt()).array()
    fun u32(v: Int): ByteArray = u32(v.toLong())
    fun u64(v: Long): ByteArray = le(8).putLong(v).array()
    fun i64(v: Long): ByteArray = u64(v)
    fun f32(v: Float): ByteArray = le(4).putFloat(v).array()
    fun f64(v: Double): ByteArray = le(8).putDouble(v).array()

    fun element(tag: String, payload: ByteArray): ByteArray =
        concat(u32(8 + payload.size), magic(tag), payload)

    // --- 辞書 ----------------------------------------------------------------
    // 値に使える型: Boolean / Num / String / ByteArray(datv) / Raw(そのまま入れる) / List<Pair>(入れ子の辞書)
    // キーは String(strk) か Int(idxk)

    class Num(val raw: ByteArray) {
        companion object {
            fun u32(v: Long) = Num(concat(byteArrayOf(3), ElfProto.u32(v)))
            fun u64(v: Long) = Num(concat(byteArrayOf(4), ElfProto.u64(v)))
            fun f64(v: Double) = Num(concat(byteArrayOf(6), ElfProto.f64(v)))
        }
    }

    class Raw(val data: ByteArray)

    private fun serializeKey(k: Any): ByteArray = when (k) {
        is Int -> element("idxk", u16(k))
        is String -> element("strk", k.toByteArray(Charsets.UTF_8))
        else -> throw IllegalArgumentException("辞書のキーにできない型: $k")
    }

    private fun serializeValue(v: Any): ByteArray = when (v) {
        is Boolean -> element("bulv", byteArrayOf(if (v) 1 else 0))
        is Num -> element("nmbv", v.raw)
        is String -> element("strv", v.toByteArray(Charsets.UTF_8))
        is ByteArray -> element("datv", v)
        is Raw -> v.data
        is List<*> -> {
            @Suppress("UNCHECKED_CAST")
            serializeDict(v as List<Pair<Any, Any>>)
        }
        else -> throw IllegalArgumentException("辞書に入れられない型: $v")
    }

    fun serializeDict(entries: List<Pair<Any, Any>>, tag: String = "dict"): ByteArray =
        element(tag, concat(entries.map { (k, v) -> element("keyv", concat(serializeKey(k), serializeValue(v))) }))

    // --- CMTime --------------------------------------------------------------
    const val NS = 1_000_000_000

    fun cmtime(value: Long, scale: Int = NS, flags: Int = 1, epoch: Long = 0): ByteArray =
        concat(i64(value), u32(scale), u32(flags), i64(epoch))

    val CMTIME_INVALID: ByteArray = cmtime(0, 0, 0, 0)

    private fun cmtimeDict(value: Long, scale: Int): List<Pair<Any, Any>> = listOf(
        "flags" to Num.u32(1), "value" to Num.u64(value),
        "timescale" to Num.u32(scale.toLong()), "epoch" to Num.u64(0),
    )

    // --- 映像の FormatDescription -------------------------------------------
    fun videoFormatDescription(width: Int, height: Int, avcc: ByteArray): ByteArray {
        val extensions: List<Pair<Any, Any>> = listOf(
            80 to "ITU_R_709_2",          // 色の原色
            75 to "IEC_sRGB",             // 伝達関数
            49 to listOf<Pair<Any, Any>>(105 to avcc),   // SampleDescriptionExtensionAtoms: avcC
            52 to "H.264",
            71 to "ITU_R_709_2",          // YCbCr 行列
            84 to true,
        )
        return element("fdsc", concat(
            element("mdia", magic("vide")),
            element("vdim", concat(u32(width), u32(height))),
            element("codc", magic("avc1")),
            serializeDict(extensions, "extn"),
        ))
    }

    // --- パケット ------------------------------------------------------------
    const val EMPTY_CF_TYPE = 1L

    fun syncPacket(subtype: String, clockRef: Long, corr: Long, payload: ByteArray = ByteArray(0)): ByteArray =
        concat(u32(28 + payload.size), magic("sync"), u64(clockRef), magic(subtype), u64(corr), payload)

    fun asynPacket(subtype: String, header: Long, payload: ByteArray = ByteArray(0)): ByteArray =
        concat(u32(20 + payload.size), magic("asyn"), u64(header), magic(subtype), payload)

    /** 接続直後にモニタへ返す ping */
    val PING: ByteArray = byteArrayOf(0x10, 0, 0, 0, 0x67, 0x6e, 0x69, 0x70, 1, 0, 0, 0, 1, 0, 0, 0)

    fun cwpaPacket(corr: Long, deviceClockRef: Long) =
        syncPacket("cwpa", EMPTY_CF_TYPE, corr, u64(deviceClockRef))

    fun cvrpPacket(corr: Long, deviceClockRef: Long, width: Int, height: Int, avcc: ByteArray): ByteArray {
        val d = serializeDict(listOf(
            "PreparedQueueHighWaterLevel" to cmtimeDict(5, 30),
            "PreparedQueueLowWaterLevel" to cmtimeDict(3, 30),
            "FormatDescription" to Raw(videoFormatDescription(width, height, avcc)),
        ))
        return syncPacket("cvrp", EMPTY_CF_TYPE, corr, concat(u64(deviceClockRef), d))
    }

    fun clokPacket(clockRef: Long, corr: Long) = syncPacket("clok", clockRef, corr)
    fun timePacket(clockRef: Long, corr: Long) = syncPacket("time", clockRef, corr)

    // cvrp の直後に送る表示設定
    private fun dictBody(entries: List<Pair<Any, Any>>) = serializeDict(entries).let { it.copyOfRange(8, it.size) }
    fun sprpObey(ref: Long) = asynPacket("sprp", ref, dictBody(listOf("ObeyEmptyMediaMarkers" to true)))
    fun sprpRender(ref: Long) = asynPacket("sprp", ref, dictBody(listOf("RenderEmptyMedia" to false)))
    fun tbasPacket(ref: Long, timebaseRef: Long) = asynPacket("tbas", ref, u64(timebaseRef))

    private val TJMP_PAYLOAD: ByteArray = hexToBytes(
        "0000000000000000000000000000000001000000010000000000000000000000" +
            "000000000000000001000000010000000000000000000000")
    fun tjmpPacket(ref: Long) = asynPacket("tjmp", ref, TJMP_PAYLOAD)
    fun sratPacket(ref: Long) = asynPacket("srat", ref, concat(f32(1f), f32(1f), cmtime(0)))

    /** 映像 1 フレーム。sdat は長さ 4 バイト付き NAL の並び(AVCC 形式) */
    fun feedPacket(
        videoRef: Long, sdat: ByteArray, ptsNs: Long, width: Int, height: Int,
        keyframe: Boolean, formatDescription: ByteArray?, fps: Int,
    ): ByteArray {
        val w = width.toDouble()
        val h = height.toDouble()
        val sizeDict: List<Pair<Any, Any>> = listOf(46 to Num.f64(w), 47 to Num.f64(h), 45 to Num.f64(0.0), 44 to Num.f64(0.0))
        val attachments: List<Pair<Any, Any>> = listOf(
            28 to listOf<Pair<Any, Any>>(46 to Num.f64(w), 47 to Num.f64(w)),
            29 to Num.u32(0),
            26 to sizeDict,
            27 to sizeDict,
        )
        val sampleAttachments: List<Pair<Any, Any>> =
            if (keyframe) listOf(4 to false) else listOf(0 to true, 4 to true)
        val pts = cmtime(ptsNs)
        val body = concat(
            element("opts", pts),
            element("stia", concat(cmtime(1, fps), pts, CMTIME_INVALID)),
            element("sdat", sdat),
            element("nsmp", u32(1)),
            element("ssiz", u32(sdat.size)),
            formatDescription ?: ByteArray(0),
            serializeDict(attachments, "satt"),
            element("sary", serializeDict(sampleAttachments)),
        )
        return asynPacket("feed", videoRef, element("sbuf", body))
    }

    // --- 受信パケットの読み取り ---------------------------------------------
    fun fourcc(b: ByteArray, off: Int): String =
        String(charArrayOf(b[off + 3].toInt().toChar(), b[off + 2].toInt().toChar(),
                           b[off + 1].toInt().toChar(), b[off].toInt().toChar()))

    fun describe(b: ByteArray): String {
        if (b.size < 8) return "?"
        val k = fourcc(b, 4)
        return if ((k == "sync" || k == "asyn") && b.size >= 20) k + "/" + fourcc(b, 16) else k
    }

    fun readU32(b: ByteArray, off: Int): Long =
        ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL

    fun readU64(b: ByteArray, off: Int): Long =
        ByteBuffer.wrap(b, off, 8).order(ByteOrder.LITTLE_ENDIAN).long

    data class Size(val width: Double, val height: Double)

    /** hpd1 から DisplaySize を読む(見つからなければ null) */
    fun parseDisplaySize(b: ByteArray): Size? {
        fun find(key: String): Double? {
            val k = key.toByteArray(Charsets.UTF_8)
            var i = 0
            while (i + k.size < b.size) {
                var ok = true
                for (j in k.indices) if (b[i + j] != k[j]) { ok = false; break }
                if (ok && i + k.size + 17 <= b.size && fourcc(b, i + k.size + 4) == "nmbv" && b[i + k.size + 8].toInt() == 6) {
                    return ByteBuffer.wrap(b, i + k.size + 9, 8).order(ByteOrder.LITTLE_ENDIAN).double
                }
                i++
            }
            return null
        }
        val w = find("Width")
        val h = find("Height")
        return if (w != null && h != null && w != 0.0 && h != 0.0) Size(w, h) else null
    }

    // --- H.264 ---------------------------------------------------------------
    /** avcC の長さフィールドの大きさ */
    fun avccLengthSize(avcc: ByteArray): Int = (avcc[4].toInt() and 3) + 1

    private fun keepNal(nal: ByteArray): Boolean {
        if (nal.isEmpty()) return false
        val t = nal[0].toInt() and 0x1f
        return !(t == 6 || t == 7 || t == 8 || t == 9)   // SEI / SPS / PPS / AUD は落とす
    }

    private fun withLength(nals: List<ByteArray>): ByteArray =
        concat(nals.flatMap { listOf(ByteBuffer.allocate(4).putInt(it.size).array(), it) })

    /** 長さ付き NAL の並びを、4 バイト長さの並びに直す。SEI/SPS/PPS/AUD は落とす */
    fun normalizeSample(data: ByteArray, lengthSize: Int): ByteArray {
        val out = ArrayList<ByteArray>()
        var pos = 0
        while (pos + lengthSize <= data.size) {
            var n = 0
            for (i in 0 until lengthSize) n = n * 256 + (data[pos + i].toInt() and 0xff)
            pos += lengthSize
            val nal = data.copyOfRange(pos, minOf(pos + n, data.size))
            pos += n
            if (keepNal(nal)) out.add(nal)
        }
        return withLength(out)
    }

    /** Annex-B(00 00 01 / 00 00 00 01 区切り)を NAL の並びに分ける。Android の MediaCodec の出力はこの形 */
    fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val starts = ArrayList<Int>()   // NAL の中身の開始位置
        val ends = ArrayList<Int>()     // 直前の NAL の終わり(区切りの開始位置)
        var i = 0
        while (i + 3 <= data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                ends.add(if (i > 0 && data[i - 1].toInt() == 0) i - 1 else i)
                starts.add(i + 3)
                i += 3
            } else i++
        }
        val nals = ArrayList<ByteArray>()
        for (k in starts.indices) {
            val end = if (k + 1 < starts.size) ends[k + 1] else data.size
            if (end > starts[k]) nals.add(data.copyOfRange(starts[k], end))
        }
        return nals
    }

    /** Annex-B の 1 フレームを、feed に入れる形(4 バイト長さ付き、SEI/SPS/PPS/AUD なし)にする */
    fun annexBToSample(data: ByteArray): ByteArray = withLength(splitAnnexB(data).filter(::keepNal))

    /** SPS と PPS から avcC(AVCDecoderConfigurationRecord)を作る。長さフィールドは 4 バイト */
    fun buildAvcc(sps: ByteArray, pps: ByteArray): ByteArray = concat(
        byteArrayOf(1, sps[1], sps[2], sps[3], 0xff.toByte(), 0xe1.toByte()),
        byteArrayOf((sps.size shr 8).toByte(), sps.size.toByte()), sps,
        byteArrayOf(1, (pps.size shr 8).toByte(), pps.size.toByte()), pps,
    )

    /** MediaCodec の設定バッファ(Annex-B の SPS と PPS)から avcC を作る */
    fun avccFromAnnexB(config: ByteArray): ByteArray {
        val nals = splitAnnexB(config)
        val sps = nals.firstOrNull { (it[0].toInt() and 0x1f) == 7 } ?: error("SPS がありません")
        val pps = nals.firstOrNull { (it[0].toInt() and 0x1f) == 8 } ?: error("PPS がありません")
        return buildAvcc(sps, pps)
    }

    fun hexToBytes(s: String): ByteArray =
        ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun hex(b: ByteArray, n: Int = 48): String =
        b.take(n).joinToString(" ") { "%02x".format(it) } + if (b.size > n) " …" else ""
}
