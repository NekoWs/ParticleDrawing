package work.nekow.particledrawing.mixin

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.spongepowered.asm.mixin.MixinEnvironment.Side
import java.io.IOException
import java.io.UncheckedIOException
import java.net.URI
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class IrisMixinRegistrationTest {
    private fun resource(read: () -> ByteArray): URL =
        URL.of(URI.create("test:/class"), object : URLStreamHandler() {
            override fun openConnection(url: URL) = object : URLConnection(url) {
                override fun connect() {}
                override fun getInputStream() = read().inputStream()
            }
        })

    private val api = resource { error("Only the Iris API resource name should be inspected") }

    @Test
    fun dedicatedServerDoesNotProbeClientClasses() {
        assertEquals(emptyList(), ParticleDrawingMixinPlugin.irisMixins(Side.SERVER) { error("Unexpected lookup") })
    }

    @Test
    fun missingIrisOrTargetIsSkipped() {
        assertEquals(emptyList(), ParticleDrawingMixinPlugin.irisMixins(Side.CLIENT) { name ->
            assertEquals(ParticleDrawingMixinPlugin.IRIS_API, name)
            null
        })
        assertEquals(emptyList(), ParticleDrawingMixinPlugin.irisMixins(Side.CLIENT) { name ->
            if (name == ParticleDrawingMixinPlugin.IRIS_API) api else null
        })
    }

    @Test
    fun onlySupportedFinalPassSignatureRegistersTheMixin() {
        for (descriptor in listOf("()V", "(I)V")) {
            val writer = ClassWriter(0)
            val className = ParticleDrawingMixinPlugin.IRIS_FINAL_PASS.removeSuffix(".class")
            writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null)
            val method = writer.visitMethod(Opcodes.ACC_PUBLIC, "renderFinalPass", descriptor, null, null)
            method.visitCode()
            method.visitInsn(Opcodes.RETURN)
            method.visitMaxs(0, if (descriptor == "()V") 1 else 2)
            method.visitEnd()
            writer.visitEnd()
            val renderer = resource { writer.toByteArray() }

            val mixins = ParticleDrawingMixinPlugin.irisMixins(Side.CLIENT) { name ->
                when (name) {
                    ParticleDrawingMixinPlugin.IRIS_API -> api
                    ParticleDrawingMixinPlugin.IRIS_FINAL_PASS -> renderer
                    else -> error("Unexpected lookup: $name")
                }
            }
            assertEquals(if (descriptor == "()V") listOf("IrisFinalPassMixin") else emptyList(), mixins)
        }
    }

    @Test
    fun unreadableBytecodeIsReported() {
        assertFailsWith<UncheckedIOException> {
            ParticleDrawingMixinPlugin.irisMixins(Side.CLIENT) { name ->
                if (name == ParticleDrawingMixinPlugin.IRIS_API) api
                else resource { throw IOException("Injected read error") }
            }
        }
    }
}
