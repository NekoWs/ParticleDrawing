package work.nekow.particledrawing.api

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.LevelHeightAccessor
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunk
import work.nekow.particledrawing.math.Vec3
import kotlin.math.abs
import kotlin.math.floor

/** Captures loaded collision surfaces for client-side visual placement. */
object ClientParticleTerrain {
    const val MAX_VERTICAL_RANGE = 64

    /**
     * Call on the client thread with its current [level]. The source blocks range from
     * floor(origin.y) - [below] through floor(origin.y) + [above], clipped to build height.
     */
    @JvmStatic
    fun snapshot(level: ClientLevel, origin: Vec3, yaw: Double, reach: Int, below: Int, above: Int): ParticleTerrainSnapshot {
        val client = Minecraft.getInstance()
        check(client.isSameThread && client.level === level) { "Terrain capture requires the current level on the client thread" }
        require(below in 0..MAX_VERTICAL_RANGE && above in 0..MAX_VERTICAL_RANGE) { "Invalid terrain capture height" }

        val view = LoadedBlocks(level, floor(origin.x).toInt(), floor(origin.z).toInt(), reach)
        val baseY = floor(origin.y).toInt()
        val lowY = maxOf(view.bottomY.toLong(), baseY.toLong() - below)
        val highY = minOf(view.bottomY.toLong() + view.height - 1, baseY.toLong() + above)
        val pos = BlockPos.MutableBlockPos()
        var total = 0
        return ParticleTerrainSnapshot.capture(origin, yaw, reach) { x, z ->
            if (lowY > highY) return@capture emptyList()
            val chunk = view.chunkAt(x shr 4, z shr 4) ?: return@capture null
            val boxes = ArrayList<ParticleTerrainTop>()
            var fullTop = Double.NEGATIVE_INFINITY
            view.missing = false
            var y = highY.toInt()
            while (y >= lowY) {
                val section = chunk.getSection(level.getSectionIndex(y))
                if (section.hasOnlyAir()) {
                    y = (y and -16) - 1
                    continue
                }
                val state = section.getBlockState(x and 15, y and 15, z and 15)
                if (!state.isAir) {
                    pos.set(x, y, z)
                    val shape = state.getCollisionShape(view, pos)
                    if (view.missing) return@capture null
                    shape.forAllBoxes { x0, _, z0, x1, y1, z1 ->
                        val top = y + y1
                        // A higher box covering this whole column already supplies its top.
                        val insideColumn = x0 >= 0.0 && z0 >= 0.0 && x1 <= 1.0 && z1 <= 1.0
                        if (top > fullTop || !insideColumn) {
                            require(boxes.size < ParticleTerrainSnapshot.MAX_BOXES - total) {
                                "Terrain capture exceeds " + ParticleTerrainSnapshot.MAX_BOXES + " boxes"
                            }
                            boxes += ParticleTerrainTop(x + x0, z + z0, x + x1, z + z1, top)
                        }
                        if (x0 <= 0.0 && z0 <= 0.0 && x1 >= 1.0 && z1 >= 1.0) fullTop = maxOf(fullTop, top)
                    }
                }
                y--
            }
            total += boxes.size
            boxes
        }
    }

    private class LoadedBlocks(
        private val level: ClientLevel,
        private val centerX: Int,
        private val centerZ: Int,
        private val reach: Int,
    ) : BlockGetter, LevelHeightAccessor by level {
        private val chunks = HashMap<Long, LevelChunk?>()
        val bottomY = level.getSectionYFromSectionIndex(0) * 16
        var missing = false

        fun chunkAt(x: Int, z: Int): LevelChunk? {
            val key = (x.toLong() shl 32) or (z.toLong() and 0xffffffffL)
            if (!chunks.containsKey(key)) chunks[key] = level.chunkSource.getChunkNow(x, z)
            return chunks[key]
        }

        private fun chunkAt(pos: BlockPos): LevelChunk? {
            if (level.isOutsideBuildHeight(pos)) return null
            if (abs(pos.x.toLong() - centerX) > reach + 3 || abs(pos.z.toLong() - centerZ) > reach + 3) {
                missing = true
                return null
            }
            val chunk = chunkAt(pos.x shr 4, pos.z shr 4)
            if (chunk == null) missing = true
            return chunk
        }

        override fun getBlockState(pos: BlockPos) = chunkAt(pos)?.getBlockState(pos) ?: Blocks.AIR.defaultBlockState()
        override fun getFluidState(pos: BlockPos) = getBlockState(pos).fluidState
        override fun getBlockEntity(pos: BlockPos) = chunkAt(pos)?.let { chunk ->
            // Looking up a pending block entity through LevelChunk.getBlockEntity can materialize it.
            val entity = chunk.getBlockEntities()[pos]?.takeUnless { it.isRemoved }
            if (entity == null && chunk.getBlockState(pos).hasBlockEntity()) missing = true
            entity
        }
    }
}
