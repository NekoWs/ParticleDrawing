package work.nekow.particledrawing

import work.nekow.particledrawing.animation.AnimParticle
import work.nekow.particledrawing.animation.FunctionObject
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.UvData
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.client.TextureCache
import work.nekow.particledrawing.core.client.animationTextureNames
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.toMinecraft
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

class AnimationTextureLifetimeTest {
    private fun entry(name: String, embedded: Boolean) =
        TextureCache.Entry(ResourceId("test", name).toMinecraft(), 16, 16).apply {
            animationOnly = embedded
        }

    private fun uv(name: String) =
        UvData(name, UvData.Mode.STATIC, intArrayOf(16, 16), intArrayOf(0, 0),
            intArrayOf(16, 16), intArrayOf(0, 0), 0f, 1, false)

    @Test
    fun stoppedAnimationsReleaseOnlyUnreferencedEmbeddedTextures() {
        val animation = ParticleAnimation(
            loop = true,
            particles = listOf(AnimParticle("p", Color.WHITE, floatArrayOf(1f, 1f, 1f),
                false, 0, Vec3.ZERO, Vec3.ZERO, uv("particle-uv"))),
            tracks = emptyList(),
            groups = emptyMap(),
            functions = listOf(FunctionObject("fx", "fx", DoubleArray(3), "", 0, emptyMap(), 0, uv("function-uv"))),
            textures = listOf("embedded-asset"),
            groupUV = mapOf("g" to uv("group-uv")),
        )
        val active = animationTextureNames(animation)
        assertEquals(setOf("embedded-asset", "particle-uv", "function-uv", "group-uv"), active)

        val cache = ConcurrentHashMap<String, TextureCache.Entry>()
        for (name in active) cache[name] = entry(name, embedded = true)
        cache["retired"] = entry("retired", embedded = true)
        cache["programmatic"] = entry("programmatic", embedded = false)

        val released = mutableListOf<TextureCache.Entry>()
        TextureCache.evictUnusedEmbedded(cache, cache.keys.toSet(), active) { released.add(it) }
        assertEquals(active + "programmatic", cache.keys)
        assertEquals(listOf("test:retired"), released.map { it.id.toString() })

        TextureCache.evictUnusedEmbedded(cache, cache.keys.toSet(), emptySet()) { released.add(it) }
        assertEquals(setOf("programmatic"), cache.keys)
        assertEquals(active.size + 1, released.size)
    }

    @Test
    fun sequentialDistinctAssetsDoNotAccumulateCacheEntries() {
        val cache = ConcurrentHashMap<String, TextureCache.Entry>()
        var released = 0
        repeat(2000) { i ->
            cache["asset-$i"] = entry("asset-$i", embedded = true)
            if (i != 0) TextureCache.evictUnusedEmbedded(cache, setOf("asset-${i - 1}"), emptySet()) { released++ }
            assertEquals(1, cache.size)
        }
        TextureCache.evictUnusedEmbedded(cache, setOf("asset-1999"), emptySet()) { released++ }
        assertEquals(0, cache.size)
        assertEquals(2000, released)
    }

    @Test
    fun nonAnimationLookupsKeepAnExistingEmbeddedEntryShared() {
        @Suppress("UNCHECKED_CAST")
        val cache = TextureCache::class.java.getDeclaredField("entries").apply { isAccessible = true }
            .get(TextureCache) as ConcurrentHashMap<String, TextureCache.Entry>
        val registered = "registered-lifetime-probe"
        val shared = "shared-lifetime-probe"
        val registeredEntry = entry(registered, embedded = true)
        val sharedEntry = entry(shared, embedded = true)
        try {
            cache[registered] = registeredEntry
            cache[shared] = sharedEntry
            assertSame(registeredEntry, TextureCache.load(registered, ByteArray(0)))
            assertSame(sharedEntry, TextureCache.getShared(shared))
            assertFalse(registeredEntry.animationOnly)
            assertFalse(sharedEntry.animationOnly)
        } finally {
            cache.remove(registered, registeredEntry)
            cache.remove(shared, sharedEntry)
        }
    }
}
