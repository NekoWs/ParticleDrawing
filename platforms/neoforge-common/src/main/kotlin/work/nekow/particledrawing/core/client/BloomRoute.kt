package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.api.ParticleSceneMaterial

/** 在配置外观时区分普通粒子和必须在光影合成后绘制的效果。 */
internal enum class BloomRoute {
    OFF, CUSTOM, AUTO, AUTO_SCENE, NATIVE, NATIVE_SCENE;

    fun native(mode: ParticleBloomMode, pack: Boolean): Boolean = when (this) {
        AUTO -> mode == ParticleBloomMode.NATIVE || mode == ParticleBloomMode.AUTO && pack
        AUTO_SCENE -> mode == ParticleBloomMode.NATIVE
        NATIVE, NATIVE_SCENE -> true
        OFF, CUSTOM -> false
    }

    fun nativePass(mode: ParticleBloomMode, pack: Boolean): Boolean =
        pack && (this == NATIVE || this == AUTO && mode != ParticleBloomMode.CUSTOM)

    fun resolve(material: ParticleSceneMaterial, mode: ParticleBloomMode, pack: Boolean): ParticleSceneMaterial =
        if (native(mode, pack)) material.nonEmissive ?: ParticleSceneMaterial.NONE else material

    companion object {
        fun of(material: ParticleSceneMaterial, scene: Boolean): BloomRoute {
            if (material.emission <= 0f) return OFF
            val post = scene || material.depthFade > 0f || material.distortion > 0f
            return when (material.bloom) {
                ParticleBloomMode.AUTO -> if (post) AUTO_SCENE else AUTO
                ParticleBloomMode.NATIVE -> if (post) NATIVE_SCENE else NATIVE
                ParticleBloomMode.CUSTOM -> CUSTOM
            }
        }
    }
}
