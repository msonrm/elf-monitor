package elf.proto

import elf.proto.ElfProto.hexToBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Web 版 elfproto.js と同じバイト列ができるかを、正解データ(tools/make_golden.js の出力)と比べる */
class ElfProtoTest {

    private val golden: Map<String, String> =
        javaClass.getResourceAsStream("/golden.txt")!!.bufferedReader().readLines()
            .filter { it.isNotBlank() }
            .associate { line -> line.substringBefore(' ') to line.substringAfter(' ') }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun check(name: String, b: ByteArray) = assertEquals(golden.getValue(name), hex(b), name)

    private val avcc = hexToBytes("01640028ffe1000a676400281234567890ab01000468ee3c80")
    private val sdat = hexToBytes("0000000965888400aabbccddee")
    private val ref = 0x00007e1f00020000L
    private val big = "ffff000012345678".toULong(16).toLong()

    @Test fun packets() {
        check("ping", ElfProto.PING)
        check("cwpa", ElfProto.cwpaPacket(0x00007e1f00000010L, 0x00007e1f00010000L))
        check("cvrp", ElfProto.cvrpPacket(0x00007e1f00000020L, 0x00007e1f00020000L, 240, 296, avcc))
        check("clok", ElfProto.clokPacket(big, 0x00007e1f00000020L))
        check("time", ElfProto.timePacket(big, 0x00007e1f00000030L))
        check("sprp_obey", ElfProto.sprpObey(big))
        check("sprp_render", ElfProto.sprpRender(big))
        check("tbas", ElfProto.tbasPacket(big, 0x00007e1f00030000L))
        check("tjmp", ElfProto.tjmpPacket(big))
        check("srat", ElfProto.sratPacket(big))
    }

    @Test fun feed() {
        val fd = ElfProto.videoFormatDescription(240, 296, avcc)
        check("fdsc", fd)
        check("feed_key", ElfProto.feedPacket(ref, sdat, 1234567890L, 240, 296, true, fd, 30))
        check("feed_delta", ElfProto.feedPacket(ref, sdat, 1267901223L, 240, 296, false, null, 30))
        check("feed_still", ElfProto.feedPacket(big, sdat, 0L, 240, 304, true,
                                                ElfProto.videoFormatDescription(240, 304, avcc), 1))
        assertEquals(golden.getValue("describe_feed"),
                     ElfProto.describe(ElfProto.feedPacket(ref, sdat, 0L, 240, 296, true, null, 30)))
    }

    @Test fun normalize() {
        check("normalize4", ElfProto.normalizeSample(hexToBytes("00000003060102" + "0000000465888400" + "000000020910"), 4))
        check("normalize2", ElfProto.normalizeSample(hexToBytes("0002" + "0910" + "0003" + "418800"), 2))
        assertEquals(4, ElfProto.avccLengthSize(avcc))
    }

    @Test fun displaySize() {
        val hpd1 = hexToBytes(golden.getValue("hpd1"))
        assertEquals("asyn/hpd1", ElfProto.describe(hpd1))
        val d = ElfProto.parseDisplaySize(hpd1)!!
        assertEquals(golden.getValue("hpd1_size"), "${d.width.toInt()}x${d.height.toInt()}")
    }

    // ここから下は Android 版だけの部品(MediaCodec の Annex-B 出力の変換)
    @Test fun annexB() {
        // AUD + SPS + PPS + SEI + IDR(3 バイトの区切りも混ぜる)
        val stream = hexToBytes(
            "000000010910" + "00000001676400281234" + "0000000168ee3c80" + "000001060102" + "0000000165888400aabb")
        val nals = ElfProto.splitAnnexB(stream)
        assertEquals(listOf("0910", "676400281234", "68ee3c80", "060102", "65888400aabb"), nals.map(::hex))
        // feed に入れるのは IDR だけ。Web 版で同じものを長さ付きにして normalize した結果と同じになる
        assertEquals("0000000665888400aabb", hex(ElfProto.annexBToSample(stream)))
        val lengthPrefixed = ElfProto.concat(nals.map { ElfProto.concat(java.nio.ByteBuffer.allocate(4).putInt(it.size).array(), it) })
        assertEquals(hex(ElfProto.normalizeSample(lengthPrefixed, 4)), hex(ElfProto.annexBToSample(stream)))
    }

    @Test fun avccFromConfig() {
        val config = hexToBytes("00000001676400281234" + "0000000168ee3c80")
        val a = ElfProto.avccFromAnnexB(config)
        assertEquals("01640028ffe10006676400281234010004" + "68ee3c80", hex(a))
        assertEquals(4, ElfProto.avccLengthSize(a))
        assertTrue(a.size == 6 + 2 + 6 + 3 + 4)
    }
}
