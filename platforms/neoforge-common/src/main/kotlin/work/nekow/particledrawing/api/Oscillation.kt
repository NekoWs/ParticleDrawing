package work.nekow.particledrawing.api

/** 组缩放的作用通道。写入一个通道不会停止另一个通道的当前动作。 */
enum class OscillationChannel(internal val mask: Int) {
    BOTH(3), SIZE(1), DISTANCE(2),
}

/** 半周期从 1 到峰值，后半周期沿原曲线返回。 */
enum class OscillationWave { TRIANGLE, SINE, SMOOTH }
