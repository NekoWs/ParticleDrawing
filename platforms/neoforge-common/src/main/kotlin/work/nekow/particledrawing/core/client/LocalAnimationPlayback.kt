package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.animation.AnimParticle
import work.nekow.particledrawing.animation.FunctionObject
import work.nekow.particledrawing.animation.FunctionVar
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.UvData
import java.util.UUID

/** Each local playback owns its mutable variables and its embedded texture names. */
internal fun ParticleAnimation.localPlaybackCopy(playbackId: UUID): ParticleAnimation {
    val aliases = texData.keys.withIndex().associate { (index, name) ->
        name to "pd-local-animation/$playbackId/$index"
    }
    fun remapUv(uv: UvData?): UvData? {
        uv ?: return null
        val alias = aliases[uv.texture] ?: return uv
        return UvData(alias, uv.mode, uv.texSize, uv.uvStart, uv.uvSize, uv.uvStep,
            uv.fps, uv.maxFrame, uv.loop, uv.uvStartExpr, uv.uvSizeExpr,
            uv.uvStepExpr, uv.fpsExpr, uv.maxFrameExpr)
    }
    return ParticleAnimation(
        loop = loop,
        particles = if (aliases.isEmpty()) particles else particles.map { p ->
            val uv = remapUv(p.uv)
            if (uv === p.uv) p else AnimParticle(p.id, p.color, p.scale, p.glowing, p.lightLevel, p.pos, p.vel,
                uv, p.st, p.ent, p.life, p.billboard, p.spinLocal, p.renderOptions)
        },
        tracks = tracks,
        groups = groups,
        functions = functions.map { fx ->
            val uv = remapUv(fx.uv)
            if (fx.vars.isEmpty() && uv === fx.uv) fx else FunctionObject(fx.id, fx.name, fx.center, fx.source, fx.seed,
                fx.vars.mapValues { (_, v) -> FunctionVar(v.base, v.kf) },
                fx.duration, uv, fx.st, fx.ent, fx.fastMath, fx.spinLocal,
                fx.rotLocal, fx.frameSync, fx.additive, fx.renderOptions)
        },
        textures = textures.map { aliases[it] ?: it },
        groupUV = groupUV.mapValues { (_, uv) -> checkNotNull(remapUv(uv)) },
        texData = texData.mapKeys { (name, _) -> aliases.getValue(name) },
        groupSpinSpace = groupSpinSpace,
        groupRotSpace = groupRotSpace,
        cameras = cameras,
        texts = texts,
        audioAssets = audioAssets,
    )
}
