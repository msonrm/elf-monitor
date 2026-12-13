// ElfSession.kt
// モニタとの 1 回分のやりとり: 受信の見張り → 握手 → 映像(feed)の送信。
// 手順は Web 版 index.html の start() と同じ。USB の部分は Transport で差し替えられる。
package elf.proto

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** bulk 転送の口。Android では USB Host API、テストでは偽のモニタ */
interface Transport : Closeable {
    /** 全部送る。失敗したら例外 */
    fun write(data: ByteArray)

    /** 読めたバイト数を返す。timeoutMs のあいだ何も来なければ 0。切れたら -1 */
    fun read(buf: ByteArray, timeoutMs: Int): Int
}

class ElfException(message: String) : Exception(message)

class ElfSession(
    private val transport: Transport,
    private val log: (String) -> Unit = {},
) : Closeable {

    companion object {
        // 送り手(こちら)が決める識別番号。値に意味はなく、モニタは返事でそのまま使う
        const val CORR_AUDIO = 0x00007E1F00000010L
        const val CORR_VIDEO = 0x00007E1F00000020L
        const val CORR_TIME = 0x00007E1F00000030L
        const val DEV_AUDIO_CLOCK = 0x00007E1F00010000L
        const val DEV_VIDEO_CLOCK = 0x00007E1F00020000L
        const val TIMEBASE_REF = 0x00007E1F00030000L
    }

    @Volatile private var reading = false
    @Volatile var closedReason: String? = null
        private set
    private var reader: Thread? = null
    private val rplyQ = ConcurrentHashMap<Long, LinkedBlockingQueue<ByteArray>>()
    private val writeLock = Any()

    /** モニタが hpd1 で名乗った表示サイズ */
    @Volatile var displaySize: ElfProto.Size? = null
        private set
    @Volatile var needCount = 0L
        private set

    private var videoRef = 0L
    private var width = 0
    private var height = 0
    private var fps = 30
    private var formatDescription: ByteArray? = null
    private var firstSent = false

    val isOpen: Boolean get() = reading

    /** 受信の見張りを始める */
    fun start() {
        reading = true
        reader = Thread({ readLoop() }, "elf-reader").apply { isDaemon = true; start() }
    }

    private fun readLoop() {
        val chunk = ByteArray(16384)
        var buf = ByteArray(0)
        while (reading) {
            val n = try { transport.read(chunk, 200) } catch (e: Exception) { -1 }
            if (n < 0) {
                if (reading) closedReason = "モニタとの通信が切れました"
                reading = false
                break
            }
            if (n == 0) continue
            buf = ElfProto.concat(buf, chunk.copyOf(n))
            while (buf.size >= 4) {
                val len = ElfProto.readU32(buf, 0)
                if (len < 8 || len > (16 shl 20)) {
                    log("区切りがずれました: ${ElfProto.hex(buf)}")
                    buf = ByteArray(0)
                    break
                }
                if (buf.size < len) break
                onPacket(buf.copyOfRange(0, len.toInt()))
                buf = buf.copyOfRange(len.toInt(), buf.size)
            }
        }
    }

    private fun onPacket(p: ByteArray) {
        val k = ElfProto.describe(p)
        if (k == "asyn/need") { needCount++; return }
        log("受信 ${p.size}B [$k] ${ElfProto.hex(p, 32)}")
        when (k) {
            "asyn/hpd1" -> displaySize = ElfProto.parseDisplaySize(p)
            "rply" -> if (p.size >= 16) {
                rplyQ.getOrPut(ElfProto.readU64(p, 8)) { LinkedBlockingQueue() }.add(p)
            }
        }
    }

    private fun send(bytes: ByteArray, label: String?) {
        if (!reading) throw ElfException(closedReason ?: "モニタとつながっていません")
        if (label != null) log("送信 ${bytes.size}B [${ElfProto.describe(bytes)}] $label")
        synchronized(writeLock) { transport.write(bytes) }
    }

    /** sync を送って rply を待つ。rply に clockRef が入っていれば返す */
    private fun sync(bytes: ByteArray, label: String, timeoutMs: Long = 3000): Long? {
        val corr = ElfProto.readU64(bytes, 20)
        val q = rplyQ.getOrPut(corr) { LinkedBlockingQueue() }
        send(bytes, label)
        val r = q.poll(timeoutMs, TimeUnit.MILLISECONDS)
            ?: throw ElfException("$label への返事(rply)が来ません")
        return if (r.size == 28) ElfProto.readU64(r, 20) else null
    }

    /**
     * 握手する。avcc はエンコーダの SPS/PPS から作ったもの。
     * 終わると feed を送れる状態になる。
     */
    fun handshake(width: Int, height: Int, avcc: ByteArray, fps: Int = 30) {
        this.width = width
        this.height = height
        this.fps = fps
        rplyQ.clear()
        send(ElfProto.PING, "ping")
        sync(ElfProto.cwpaPacket(CORR_AUDIO, DEV_AUDIO_CLOCK), "cwpa")
        Thread.sleep(300)   // hpd1 を受け取る
        formatDescription = ElfProto.videoFormatDescription(width, height, avcc)
        videoRef = sync(ElfProto.cvrpPacket(CORR_VIDEO, DEV_VIDEO_CLOCK, width, height, avcc), "cvrp (${width}x$height)")
            ?: throw ElfException("cvrp の返事に宛先がありません")
        log("video_ref = 0x${videoRef.toString(16)}")
        send(ElfProto.sprpObey(videoRef), "sprp ObeyEmptyMediaMarkers")
        send(ElfProto.sprpRender(videoRef), "sprp RenderEmptyMedia")
        val clockRef = sync(ElfProto.clokPacket(videoRef, CORR_VIDEO), "clok")
            ?: throw ElfException("clok の返事に宛先がありません")
        sync(ElfProto.timePacket(clockRef, CORR_TIME), "time")
        send(ElfProto.tbasPacket(videoRef, TIMEBASE_REF), "tbas")
        send(ElfProto.tjmpPacket(videoRef), "tjmp")
        send(ElfProto.sratPacket(videoRef), "srat")
        firstSent = false
    }

    /**
     * 1 フレーム送る。sample は 4 バイト長さ付き NAL の並び(ElfProto.annexBToSample の出力)。
     * 最初の 1 枚はキーフレームでなければならない(そうでなければ捨てて false を返す)。
     */
    fun sendFrame(sample: ByteArray, ptsNs: Long, keyframe: Boolean): Boolean {
        if (videoRef == 0L) throw ElfException("握手が済んでいません")
        if (!firstSent && !keyframe) return false
        val pkt = ElfProto.feedPacket(videoRef, sample, ptsNs, width, height, keyframe,
                                      if (firstSent) null else formatDescription, fps)
        send(pkt, null)
        firstSent = true
        return true
    }

    override fun close() {
        reading = false
        reader?.join(1000)
        reader = null
        try { transport.close() } catch (_: Exception) {}
    }
}
