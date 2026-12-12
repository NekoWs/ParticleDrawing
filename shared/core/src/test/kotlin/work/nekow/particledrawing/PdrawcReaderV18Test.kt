package work.nekow.particledrawing

import work.nekow.particledrawing.animation.PdrawcReader
import work.nekow.particledrawing.animation.TrackPr
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.api.ParticleTrailGeometry
import work.nekow.particledrawing.api.ParticleTrailProfile
import work.nekow.particledrawing.api.ParticleTrailStyle
import java.io.ByteArrayOutputStream
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.NamedParameterSpec
import java.util.zip.Deflater
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * v18 读取端：最小 v18 字节流里，音频的 5 个播放属性按 f32/varint 顺序解出，
 * 轨道引用 kind=5 解析成 a:<资产 id>。
 */
class PdrawcReaderV18Test {

    @Test
    fun `reads v18 audio playback props and audio track ref`() {
        val anim = PdrawcReader.parse(buildV18(vol = 1.75f, speed = 2.5f, pan = -0.5f, fadeIn = 300, fadeOut = 450))

        assertEquals(1, anim.audioAssets.size)
        val a = anim.audioAssets[0]
        assertEquals("aud1", a.id)
        assertEquals("bgm", a.name)
        assertEquals(0, a.fmt)
        assertEquals(100, a.st)
        assertEquals(4000, a.durMs)
        assertEquals(1.75, a.vol, 1e-6)
        assertEquals(2.5, a.speed, 1e-6)
        assertEquals(-0.5, a.pan, 1e-6)
        assertEquals(300, a.fadeIn)
        assertEquals(450, a.fadeOut)
        // 新字段之后的旧字段不能错位
        assertEquals(4, a.hopCount)
        assertEquals(128.0, a.bpm, 1e-6)
        assertEquals(0.5, a.onsetMax, 1e-6)
        assertEquals(listOf(0, 469), a.beats)
        assertContentEquals(byteArrayOf(1, 2, 3, 4), a.data)
    }

    @Test
    fun `kind 5 resolves to audio owner id and the track keeps its pr`() {
        val anim = PdrawcReader.parse(buildV18(vol = 1f, speed = 1f, pan = 0f, fadeIn = 0, fadeOut = 0))

        assertEquals(1, anim.tracks.size)
        val tr = anim.tracks[0]
        assertEquals(TrackPr.VOL, tr.pr)
        assertEquals(listOf("a:aud1"), tr.ids)
        assertEquals(1, tr.keyframes.size)
        assertEquals(500, tr.keyframes[0].ms)
        assertEquals(1.5, tr.keyframes[0].value, 1e-6)
    }

    @Test
    fun `audio track ref out of range is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            PdrawcReader.parse(buildV18(vol = 1f, speed = 1f, pan = 0f, fadeIn = 0, fadeOut = 0, audioRef = 3))
        }
    }

    @Test
    fun `各版粒子的外观布局与缺省拖尾相容`() {
        assertEquals(ParticleRenderOptions.DEFAULT, particleOptions(18) {})
        assertEquals(ParticleRenderOptions(trailTicks = 8), particleOptions(19) { u8(4); u8(8) })
        assertEquals(ParticleRenderOptions(trailTicks = 8, trailSides = 6), particleOptions(20) { u8(12); u8(8); u8(6) })
        assertEquals(ParticleRenderOptions.DEFAULT, particleOptions(21) { u8(16); u8(0) })
        assertEquals(ParticleTrailStyle(headWidth = 0f), particleOptions(21) { u8(16); u8(4); f32(0f) }.trailStyle)
    }

    @Test
    fun `拒绝旧版的新增位和越界或截断的拖尾字段`() {
        assertFailsWith<IllegalArgumentException> { particleOptions(19) { u8(8) } }
        assertFailsWith<IllegalArgumentException> { particleOptions(20) { u8(16) } }
        assertFailsWith<IllegalArgumentException> { particleOptions(21) { u8(32) } }
        assertFailsWith<IllegalArgumentException> { particleOptions(21) { u8(16); u8(32) } }
        assertFailsWith<IllegalArgumentException> { particleOptions(21) { u8(16); u8(1); varint(201) } }
        assertFailsWith<IllegalArgumentException> { particleOptions(21) { u8(16); u8(2); f32(Float.NaN) } }
        assertFailsWith<IllegalArgumentException> { particleOptions(21) { u8(16); u8(4); f32(9f) } }
        assertFailsWith<IllegalArgumentException> { particleOptions(21) { u8(16); u8(8); repeat(4) { f32(2f) } } }
        assertFailsWith<IllegalArgumentException> { particleOptions(21) { u8(16); u8(16); f32(1f) } }
    }

    @Test
    fun `v24 几何可独立于端点样式并保留开放截面`() {
        for (v in 22..23) {
            assertEquals(ParticleRenderOptions(trailTicks = 8), particleOptions(v) { u8(4); u8(8) })
        }
        val style = particleOptions(24) {
            u8(132); u8(8); u8(2); f32(3600f); f32(0f); u8(2)
            f32(-1f); f32(2f); f32(3f); f32(-4f)
        }.trailStyle
        val profile = ParticleTrailProfile(listOf(
            ParticleTrailProfile.Point(-1f, 2f), ParticleTrailProfile.Point(3f, -4f),
        ), closed = false)
        assertEquals(ParticleTrailStyle(geometry = ParticleTrailGeometry(profile, 3600f)), style)
        assertEquals(ParticleTrailGeometry(hideHead = true), particleOptions(24) {
            u8(132); u8(8); u8(1); f32(0f); f32(0f)
        }.trailStyle.geometry)
    }

    @Test
    fun `拒绝无拖尾的几何与非法截面`() {
        fun bad(version: Int = 24, ticks: Int = 8, flags: Int = 0, twist: Float = 0f, length: Float = 0f,
                extra: BodyWriter.() -> Unit = {}) {
            assertFailsWith<IllegalArgumentException> {
                particleOptions(version) {
                    u8(132); u8(ticks); u8(flags); f32(twist); f32(length); extra()
                }
            }
        }
        bad(version = 23)
        bad(ticks = 0)
        bad(flags = 8)
        bad(flags = 4)
        bad(twist = 3601f)
        bad(length = Float.NaN)
        bad(length = -1f)
        bad(flags = 2) { u8(17) }
        bad(flags = 6) { u8(2); f32(0f); f32(1f); f32(1f); f32(0f) }
        bad(flags = 6) { u8(3); repeat(3) { f32((it % 2).toFloat()); f32(0f) } }
        bad(flags = 2) { u8(2); f32(5f); f32(0f); f32(0f); f32(0f) }
    }

    private fun particleOptions(version: Int, options: BodyWriter.() -> Unit): ParticleRenderOptions {
        val body = BodyWriter().apply {
            u8(0); varint(0); varint(1)
            repeat(4) { u8(255) }
            repeat(3) { f32(1f) }
            u8(0); u8(0)
            repeat(6) { f32(0f) }
            varint(0)
            options()
            repeat(7) { varint(0) }
        }
        return PdrawcReader.parse(signedBody(version, body)).particles.single().renderOptions
    }

    /** 最小 v18 .pdrawc：无贴图/粒子/组/函数对象，一条音频 + 一条指向它的 VOL 轨道。 */
    private fun buildV18(
        vol: Float,
        speed: Float,
        pan: Float,
        fadeIn: Int,
        fadeOut: Int,
        audioRef: Int = 0,
    ): ByteArray {
        val body = BodyWriter()
        body.u8(0)                    // loop = false
        body.varint(0)                // 贴图表
        body.varint(0)                // 粒子
        body.varint(0)                // 组
        body.varint(0)                // 组 UV
        body.varint(0)                // 函数对象
        body.varint(0)                // 摄像机
        body.varint(0)                // 文字对象

        body.varint(1)                // 音频资产
        body.str("aud1")
        body.str("bgm")
        body.u8(0)                    // fmt = ogg
        body.varint(100)              // st
        body.varint(4000)             // durMs
        body.f32(vol)                 // v18
        body.f32(speed)
        body.f32(pan)
        body.varint(fadeIn)
        body.varint(fadeOut)
        body.varint(4)                // hopCount
        body.f32(128f)                // bpm
        body.f32(0f)                  // beatOffsetMs
        body.f32(0.5f)                // onsetMax
        body.varint(2)                // beats
        body.varint(0)
        body.varint(469)
        body.varint(4)                // dataLen
        body.bytes(byteArrayOf(1, 2, 3, 4))
        body.shorts(ShortArray(4) { 0 })              // rms
        body.shorts(ShortArray(4) { 0 })              // peak
        body.shorts(ShortArray(4) { 0 })              // centroid
        body.bytes(ByteArray(4))                      // onset
        body.bytes(ByteArray(4))                      // rolloff
        body.bytes(ByteArray(4 * 16))                 // bands

        body.varint(1)                // 轨道
        body.u8(TrackPr.VOL.ordinal)
        body.u8(0)                    // SET
        body.varint(1)                // 引用数
        body.u8(5)                    // kind = 音频对象
        body.varint(audioRef)         // 资产索引
        body.varint(1)                // 关键帧数
        body.varint(500)
        body.f32(1.5f)
        body.u8(2)                    // 缓动 = none

        return signedBody(18, body)
    }

    private fun signedBody(version: Int, body: BodyWriter): ByteArray {
        val (pub, priv) = keyPair()
        val unsigned = BodyWriter().apply {
            bytes(byteArrayOf(0x50, 0x44, 0x43, 0x31))
            varint(version)
            bytes(pub)
            bytes(deflate(body.toByteArray()))
        }.toByteArray()

        val signer = Signature.getInstance("Ed25519")
        signer.initSign(priv)
        signer.update(unsigned)
        return unsigned + signer.sign()
    }

    /** 公钥取 RFC 8032 压缩点（= Ed25519 SPKI 末尾 32 字节）+ 私钥种子，供 Ed25519 签名。 */
    private fun keyPair(): Pair<ByteArray, java.security.PrivateKey> {
        val gen = KeyPairGenerator.getInstance("Ed25519")
        gen.initialize(NamedParameterSpec.ED25519)
        val kp = gen.generateKeyPair()
        // SPKI 末尾 32 字节始终是 Ed25519 压缩点；手写拼压缩点在 y 首字节为 0 时会错位
        val encoded = kp.public.encoded
        return encoded.copyOfRange(encoded.size - 32, encoded.size) to kp.private
    }

    private fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(bytes)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        return out.toByteArray()
    }

    /** 只写了读取端实际会消费的字节写入器。 */
    private class BodyWriter {
        private val out = ByteArrayOutputStream()

        fun u8(v: Int) { out.write(v and 0xff) }
        fun f32(v: Float) { bytes(java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(v).array()) }
        fun bytes(v: ByteArray) { out.write(v) }
        fun shorts(v: ShortArray) { bytes(java.nio.ByteBuffer.allocate(v.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> for (s in v) b.putShort(s) }.array()) }
        fun varint(value: Int) {
            var v = value
            while (true) {
                if (v and 0x7f.inv() == 0) { u8(v); return }
                u8((v and 0x7f) or 0x80)
                v = v ushr 7
            }
        }
        fun str(s: String) { val b = s.toByteArray(Charsets.UTF_8); varint(b.size); bytes(b) }
        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
