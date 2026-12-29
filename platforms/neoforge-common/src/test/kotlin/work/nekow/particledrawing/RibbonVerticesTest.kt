package work.nekow.particledrawing

import com.mojang.blaze3d.vertex.VertexConsumer
import org.joml.Vector3d
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.api.ParticleTrailGeometry
import work.nekow.particledrawing.api.ParticleTrailStyle
import work.nekow.particledrawing.core.client.ParticleGeometryBudget
import work.nekow.particledrawing.core.client.RibbonVertices
import work.nekow.particledrawing.core.client.SceneParticleVertices
import work.nekow.particledrawing.core.client.SceneQuadReceiver
import work.nekow.particledrawing.core.client.TextureCache
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.RibbonHistory
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RibbonVerticesTest {
    @Test fun `持续使用同一图层时回收大数组且重新写入仍保留顺序`() {
        val buffer = RibbonVertices(compactScene = true)
        val v = Vector3d()
        fun segment() = buffer.addCenterline(v, v, v, v, 0.0, 0.0, 0.0, 1f, 1f, 0.5f, 0f, 1f,
            -1, -1, 0, 17, mitered = true)
        fun quad() = repeat(4) { buffer.addVertex(it.toDouble(), 1.0, 2.0, 0f, 1f, -1, 0) }
        fun capacity(name: String) = (buffer.javaClass.getDeclaredField(name).apply {
            isAccessible = true
        }.get(buffer) as IntArray).size
        segment()
        quad()
        val expected = read(buffer)
        buffer.clear()
        repeat(12_000) { segment(); quad() }
        buffer.clear()
        val large = capacity("sections") to capacity("colors")
        assertTrue(large.first > 262144 && large.second > 32768)
        repeat(120) { frame ->
            TextureCache.beginRenderFrame()
            segment()
            quad()
            buffer.clear()
            if (frame == 118) assertEquals(large, capacity("sections") to capacity("colors"))
        }
        assertTrue(capacity("sections") < large.first && capacity("colors") < large.second)
        segment()
        quad()
        assertEquals(expected, read(buffer))
    }

    /** 记录实际提交的顶点，逐位检查坐标、UV、颜色、光照和绕序。 */
    private fun read(vertices: RibbonVertices): List<Int> {
        val words = mutableListOf<Int>()
        val type = VertexConsumer::class.java
        val consumer = Proxy.newProxyInstance(type.classLoader, arrayOf(type, SceneQuadReceiver::class.java)) { proxy, method, args ->
            when (method.name) {
                "addVertex", "setUv", "uv" -> args.forEach { words.add((it as Float).toRawBits()) }
                "vertex" -> args.forEach { words.add((it as Double).toFloat().toRawBits()) }
                "setColor", "setLight", "color", "uv2" -> words.add(args.single() as Int)
                "setUv1", "overlayCoords", "endVertex" -> Unit
                "ribbon" -> {
                    val buffer = args[0] as IntArray
                    val start = args[1] as Int
                    val kind = buffer[start + 3]
                    if (kind == 4) {
                        // 对应 scene_particle.vsh 的四角解码。
                        for (i in 0..3) {
                            for (axis in 0..2) words.add(buffer[start + i * 4 + axis])
                            words.add(buffer[start + if (i < 2) 16 else 17])
                            words.add(buffer[start + if (i == 0 || i == 3) 19 else 18])
                            words.add(buffer[start + if (i < 2) 7 else 11])
                            words.add(buffer[start + 15])
                        }
                    } else {
                        check(kind == 2 || kind == 3)
                        words.add(kind)
                        words.add(buffer[start + 27])
                    }
                }
                else -> error(method.name)
            }
            proxy
        } as VertexConsumer
        vertices.writeTo(if (vertices.compactScene) SceneParticleVertices(consumer, ParticleSceneMaterial.NONE) else consumer)
        return words
    }

    @Test fun `带状拖尾与逐段提交在镜头共线重复点限长和缓存复用时一致`() {
        val origin = Vec3(29_999_987.125, 0.0, -29_999_987.875)
        val path = RibbonHistory(5, Vec3.ZERO)
        val head = origin.add(0.0, 3.5, 0.0)
        for (y in listOf(-2.0, -1.0, 0.0, 1.0, 1.0, 2.0, 4.0)) path.record(origin.add(0.0, y, 0.0))
        val outputs = listOf(RibbonVertices(), RibbonVertices(compactScene = true))
        val color = 0x99664422.toInt()
        val light = 0xF000F0
        val style = ParticleTrailStyle(tailWidth = 0.065f, headWidth = 0.4488f)
        for (camera in listOf(head, origin.add(0.0, 9.0, 0.0), origin.add(4.0, 2.0, -1.0))) {
            for (look in listOf(ParticleTrailStyle.DEFAULT, style,
                style.copy(tailColor = Color.BLUE, geometry = ParticleTrailGeometry(maxLength = 2.75f)))) {
                val expected = RibbonVertices()
                fun edge(e: RibbonHistory.Edge, reverse: Boolean) {
                    val u = 0.05f + (0.9f - 0.05f) * e.progress
                    val tint = if (look.tailColor == null) {
                        ((153 * e.progress * 0.6f).toInt() shl 24) or 0x664422
                    } else {
                        val c = look.colorAt(Color.ofInt(102, 68, 34, 153), e.progress)
                        RibbonVertices.color(c.r, c.g, c.b, c.a * 0.6f)
                    }
                    if (!reverse) expected.addVertex(e.left, camera, u, 0.8f, tint, light)
                    expected.addVertex(e.right, camera, u, 0.1f, tint, light)
                    if (reverse) expected.addVertex(e.left, camera, u, 0.8f, tint, light)
                }
                path.forEachSegment(head, camera, 0.18f, 0.75f, look) { a, b ->
                    edge(a, false)
                    edge(b, true)
                }
                assertTrue(!expected.isEmpty)
                for (actual in outputs) {
                    val budget = ParticleGeometryBudget.remaining
                    actual.append(path, head.x, head.y, head.z, camera, 0.18f, 0.75f, 0.05f, 0.9f, 0.1f, 0.8f, color, light,
                        style = look, opacity = 0.6f)
                    assertEquals(budget - (path.size - 1), ParticleGeometryBudget.remaining)
                    assertEquals(read(expected), read(actual))
                    actual.clear()
                    assertTrue(actual.isEmpty)
                }
            }
        }
    }

    @Test fun `长短实例记录和普通顶点混排时扩容与清空都保留提交顺序`() {
        val head = Vec3(0.0, 2.0, 0.0)
        val path = RibbonHistory(2, Vec3.ZERO).apply { record(Vec3(0.0, 1.0, 0.0)); record(head) }
        val camera = Vec3(3.0, 2.0, -7.0)
        val compact = RibbonVertices(true)
        val raw = RibbonVertices()
        val v = Vector3d()
        for (count in listOf(50, 2)) {
            val expected = mutableListOf<Int>()
            repeat(count) { i ->
                for (output in listOf(compact, raw)) {
                    output.append(path, head.x, head.y, head.z, camera, 0.18f, 0.5f, 0f, 1f, 0f, 1f, -1, 0xF000F0 + i)
                }
                expected.addAll(read(raw))
                raw.clear()
                compact.addCenterline(v, v, v, v, 0.0, 0.0, 0.0, 1f, 1f, 0.5f, 0f, 1f,
                    -1, -1, 0, i, mitered = i % 2 == 0)
                expected.add(if (i % 2 == 0) 3 else 2)
                expected.add(i)
                for (output in listOf(compact, raw)) {
                    output.append(path, head.x, head.y, head.z, camera, 0.18f, 0.5f, 0f, 1f, 0f, 1f, -1, i, sides = 3)
                }
                expected.addAll(read(raw))
                raw.clear()
            }
            assertEquals(expected, read(compact))
            compact.clear()
        }
    }
}
