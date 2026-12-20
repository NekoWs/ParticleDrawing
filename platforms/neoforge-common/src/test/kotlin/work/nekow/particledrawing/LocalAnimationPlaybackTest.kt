package work.nekow.particledrawing

import work.nekow.particledrawing.animation.FunctionObject
import work.nekow.particledrawing.animation.FunctionVar
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.UvData
import work.nekow.particledrawing.core.client.localPlaybackCopy
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class LocalAnimationPlaybackTest {
    @Test
    fun localPlaybacksHaveIndependentVariablesAndEmbeddedTextures() {
        val uv = UvData("embedded", UvData.Mode.STATIC, intArrayOf(1, 1), intArrayOf(0, 0),
            intArrayOf(1, 1), intArrayOf(1, 1), 0f, 1, false)
        val function = FunctionObject("fx", "fx", doubleArrayOf(0.0, 0.0, 0.0), "", 0,
            mapOf("speed" to FunctionVar(1.0, emptyList())), 0, uv = uv)
        val model = ParticleAnimation(false, emptyList(), emptyList(), emptyMap(), listOf(function),
            listOf("embedded", "resource"), mapOf("group" to uv), mapOf("embedded" to byteArrayOf(1, 2, 3)))
        val first = model.localPlaybackCopy(UUID.randomUUID())
        val second = model.localPlaybackCopy(UUID.randomUUID())
        first.functions.single().vars.getValue("speed").base = 2.0
        assertEquals(1.0, model.functions.single().vars.getValue("speed").base)
        assertEquals(1.0, second.functions.single().vars.getValue("speed").base)
        val texture = first.functions.single().uv?.texture
        assertNotEquals("embedded", texture)
        assertNotEquals(texture, second.functions.single().uv?.texture)
        assertEquals(texture, first.groupUV.getValue("group").texture)
        assertEquals(texture, first.textures.first())
        assertEquals("resource", first.textures.last())
        assertContentEquals(byteArrayOf(1, 2, 3), first.texData.getValue(checkNotNull(texture)))
    }
}
