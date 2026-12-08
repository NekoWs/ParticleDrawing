package work.nekow.particledrawing.api

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId

/** Partitions the texture of a parent cube along its model axes. Z advances first. */
data class ParticleUvGrid(val x: Int, val y: Int, val z: Int) {
    init {
        requireLocalized(x in 1..16 && y in 1..16 && z in 1..16) { translation("error.recipe.uv_grid_size") }
    }

    private val size = x * y * z
    private val dimensions = ((x - 1) shl 12) or ((y - 1) shl 16) or ((z - 1) shl 20)

    /** Six four-bit values fit exactly in one float; zero means the entire texture. */
    internal fun cell(index: Int): Int {
        if (size == 1) return 0
        val i = index.mod(size)
        return (dimensions or (i / (y * z)) or ((i / z % y) shl 4) or ((i % z) shl 8)) + 1
    }

    companion object {
        internal val CUBE = ResourceId.parse("particledrawing:builtin/cube")
    }
}
