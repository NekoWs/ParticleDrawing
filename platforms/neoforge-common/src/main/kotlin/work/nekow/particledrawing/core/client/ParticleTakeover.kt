package work.nekow.particledrawing.core.client

/**
 * 位置和外观的直写归属随粒子生灭。track、锚点、配方只接管位置，保留寿命曲线；
 * 动画直写接管最终外观，组程序重新写入基础外观时再交还曲线。
 */
internal enum class ParticleTakeover(val hasPosition: Boolean, val hasAppearance: Boolean) {
    NONE(false, false),
    POSITION(true, false),
    APPEARANCE(true, true),
}
