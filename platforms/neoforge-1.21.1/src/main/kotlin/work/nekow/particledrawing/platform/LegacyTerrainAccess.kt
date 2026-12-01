package work.nekow.particledrawing.platform

import net.minecraft.core.BlockPos
import net.minecraft.world.level.BlockAndTintGetter
import net.minecraft.world.level.block.state.BlockState

internal fun legacyModelOffset(state: BlockState, level: BlockAndTintGetter, pos: BlockPos) = state.getOffset(level, pos)
