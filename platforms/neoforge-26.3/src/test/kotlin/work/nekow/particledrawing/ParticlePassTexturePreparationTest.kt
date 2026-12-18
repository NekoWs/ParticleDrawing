package work.nekow.particledrawing

import net.minecraft.resources.Identifier
import work.nekow.particledrawing.core.client.OrientedQuadRenderState
import work.nekow.particledrawing.core.client.particleLayer
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** RenderPearl rejects lazy texture uploads while a render pass is active. */
class ParticlePassTexturePreparationTest {
    private val textureLookup = "getTexture"
    private val openPass = "createRenderPass"

    private fun relevantCalls(className: String, methodName: String): List<String> {
        val path = "/work/nekow/particledrawing/core/client/$className.class"
        val calls = arrayListOf<String>()
        var found = false
        val bytecode = assertNotNull(javaClass.getResourceAsStream(path), path)
        bytecode.use {
            ClassReader(it).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                                         exceptions: Array<out String>?): MethodVisitor? {
                    if (methodName != name) return null
                    found = true
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String,
                                                     isInterface: Boolean) {
                            when {
                                owner == "net/minecraft/client/renderer/texture/TextureManager" && name == textureLookup ->
                                    calls.add(textureLookup)
                                // 26.4 的合成通道省略深度参数，Kotlin 通过默认参数桥调用适配器。
                                name == openPass || (name == "${openPass}\$default" &&
                                    owner == "work/nekow/particledrawing/core/client/SceneParticleGraphicsKt") ->
                                    calls.add(openPass)
                            }
                        }
                    }
                }
            }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
        assertTrue(found, "$className.$methodName")
        return calls
    }

    @Test
    fun stateOnlyExposesLayersWithGeometryInTheCurrentFrame() {
        val state = OrientedQuadRenderState()
        val first = particleLayer(Identifier.fromNamespaceAndPath("particledrawing", "test/old"), true, false)
        val second = particleLayer(Identifier.fromNamespaceAndPath("particledrawing", "test/new"), true, false)
        fun add(layer: net.minecraft.client.particle.SingleQuadParticle.Layer) {
            state.add(layer, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 1f, 0f, 1f, 0f, 1f, -1, 0)
        }
        add(first)
        assertEquals(setOf(first), state.layers())
        state.clear()
        assertTrue(state.layers().isEmpty())
        add(second)
        assertEquals(setOf(second), state.layers())
        add(first)
        assertEquals(setOf(first, second), state.layers())
        state.clear()
        assertTrue(state.layers().isEmpty())
    }

    @Test
    fun sceneMaterialsBindOnlyAlreadyResolvedTextures() {
        assertEquals(listOf(openPass), relevantCalls("SceneParticlePass", "renderMaterials"))
        assertEquals(listOf(textureLookup), relevantCalls("SceneParticlePass", "render"))
    }

    @Test
    fun otherParticlePassesResolveTexturesBeforeOpeningThePass() {
        assertEquals(listOf(textureLookup, openPass), relevantCalls("SceneParticlePass", "renderOpaqueWorld"))
        assertEquals(listOf(textureLookup, openPass), relevantCalls("ParticleInstancePass", "render"))
        assertEquals(listOf(textureLookup, openPass, openPass), relevantCalls("ParticleOitPass", "render"))
    }
}
