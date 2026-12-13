package elf.proto

import elf.proto.ElfProto.asynPacket
import elf.proto.ElfProto.concat
import elf.proto.ElfProto.magic
import elf.proto.ElfProto.u32
import elf.proto.ElfProto.u64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 本物のモニタと同じように返事をする偽物(cwpa には rply と hpd1、cvrp・clok には clockRef 入りの rply) */
private class FakeMonitor(private val answer: Boolean = true) : Transport {
    val sent = ArrayList<ByteArray>()
    private val toHost = LinkedBlockingQueue<ByteArray>()
    @Volatile var closed = false

    companion object {
        const val VIDEO_REF = 0x0000600000001234L
        const val CLOCK_REF = 0x0000600000005678L
    }

    private fun rply(corr: Long, clockRef: Long?) =
        if (clockRef == null) concat(u32(24), magic("rply"), u64(corr), u32(0), u32(0))
        else concat(u32(28), magic("rply"), u64(corr), u32(0), u64(clockRef))

    override fun write(data: ByteArray) {
        synchronized(sent) { sent.add(data) }
        if (!answer) return
        when (ElfProto.describe(data)) {
            "sync/cwpa" -> {
                toHost.add(rply(ElfProto.readU64(data, 20), null))
                toHost.add(asynPacket("hpd1", 1, ElfProto.serializeDict(listOf(
                    "DisplaySize" to listOf<Pair<Any, Any>>(
                        "Width" to ElfProto.Num.f64(1920.0), "Height" to ElfProto.Num.f64(1080.0))))
                    .let { it.copyOfRange(8, it.size) }))
            }
            "sync/cvrp" -> toHost.add(rply(ElfProto.readU64(data, 20), VIDEO_REF))
            "sync/clok" -> toHost.add(rply(ElfProto.readU64(data, 20), CLOCK_REF))
            "sync/time" -> toHost.add(rply(ElfProto.readU64(data, 20), null))
        }
        // need は毎回届く(数えるだけ)
        toHost.add(asynPacket("need", VIDEO_REF))
    }

    override fun read(buf: ByteArray, timeoutMs: Int): Int {
        if (closed) return -1
        // 2 つのパケットを 1 回の読み取りで返すこともある(区切りの処理を確かめる)
        val a = toHost.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: return 0
        val b = toHost.peek()?.takeIf { a.size + it.size <= buf.size }?.also { toHost.poll() }
        val all = if (b != null) concat(a, b) else a
        all.copyInto(buf)
        return all.size
    }

    override fun close() { closed = true }
}

class ElfSessionTest {
    private val avcc = ElfProto.hexToBytes("01640028ffe1000a676400281234567890ab01000468ee3c80")

    @Test fun handshakeAndFeed() {
        val m = FakeMonitor()
        val s = ElfSession(m)
        s.start()
        s.handshake(240, 296, avcc, fps = 1)
        val kinds = synchronized(m.sent) { m.sent.map(ElfProto::describe) }
        assertEquals(listOf("ping", "sync/cwpa", "sync/cvrp", "asyn/sprp", "asyn/sprp", "sync/clok",
                            "sync/time", "asyn/tbas", "asyn/tjmp", "asyn/srat"), kinds)
        // clok は cvrp の返事の clockRef 宛て、time は clok の返事の clockRef 宛て
        assertEquals(FakeMonitor.VIDEO_REF, ElfProto.readU64(m.sent[5], 8))
        assertEquals(FakeMonitor.CLOCK_REF, ElfProto.readU64(m.sent[6], 8))
        assertEquals(1920.0, s.displaySize!!.width)

        val sample = ElfProto.hexToBytes("0000000465888400")
        assertFalse(s.sendFrame(sample, 0, keyframe = false))        // 最初の差分フレームは捨てる
        assertTrue(s.sendFrame(sample, 0, keyframe = true))
        assertTrue(s.sendFrame(sample, 1_000_000_000, keyframe = true))
        val feeds = synchronized(m.sent) { m.sent.filter { ElfProto.describe(it) == "asyn/feed" } }
        assertEquals(2, feeds.size)
        assertEquals(FakeMonitor.VIDEO_REF, ElfProto.readU64(feeds[0], 8))
        // 映像の形式(fdsc)は最初の 1 枚だけに付く
        val fdsc = magic("fdsc")
        fun has(b: ByteArray) = (0..b.size - 4).any { i -> (0 until 4).all { b[i + it] == fdsc[it] } }
        assertTrue(has(feeds[0]))
        assertFalse(has(feeds[1]))
        assertTrue(s.needCount > 0)
        s.close()
        assertTrue(m.closed)
    }

    @Test fun noAnswer() {
        val s = ElfSession(FakeMonitor(answer = false))
        s.start()
        val e = assertFailsWith<ElfException> { s.handshake(240, 296, avcc) }
        assertTrue(e.message!!.contains("cwpa"))
        s.close()
    }
}
