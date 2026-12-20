package work.nekow.particledrawing.core

import net.minecraft.world.level.material.Fluid

/** 26.4 将静止与流动合并为同一个 Fluid 的不同状态，移除了 Fluid.isSame。 */
internal fun Fluid.isSame(other: Fluid): Boolean = this === other
