package work.nekow.particledrawing.core.network

import net.minecraft.network.FriendlyByteBuf
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.api.ParticleUvGrid
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.VelocityStretch
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.api.ParticleTrailGeometry
import work.nekow.particledrawing.api.ParticleTrailProfile
import work.nekow.particledrawing.api.ParticleTrailStyle
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.light.LightFalloff
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.core.TextureRegistry

/**
 * 逐粒子外观的协议编解码：只写非默认字段，全默认时只占 1 字节。
 *
 * 全默认外观与「没有外观」编码相同，解码后统一为 null，两者语义一致。
 * 贴图按 id 引用（登记时分配，见 [TextureRegistry]），服务端未登记该名字时退回内联名字。
 * 光源形状也通过 [ParticleLightShapePayload] 同步。
 */
internal object ParticleVisualCodec {

    private const val FLAG_TEXTURE = 1 shl 0
    private const val FLAG_UV_RECT = 1 shl 1
    private const val FLAG_ANISO = 1 shl 2
    private const val FLAG_WORLD_UNITS = 1 shl 3
    private const val FLAG_FIXED_ORIENT = 1 shl 4
    private const val FLAG_SPIN = 1 shl 5
    private const val FLAG_SPIN_WORLD = 1 shl 6
    private const val FLAG_ADDITIVE = 1 shl 7
    private const val FLAG_INLINE_NAME = 1 shl 8
    private const val FLAG_LIGHT_INTENSITY = 1 shl 9
    private const val FLAG_EMITS_LIGHT = 1 shl 10
    private const val FLAG_LIGHT_ONLY = 1 shl 11
    private const val FLAG_LIGHT_SHAPE = 1 shl 12
    private const val FLAG_ALIGN_VELOCITY = 1 shl 13
    private const val FLAG_SOFT_FADE = 1 shl 14

    private const val FLAG_TRAIL = 1 shl 15
    private const val FLAG_TRAIL_SIDES = 1 shl 16
    private const val FLAG_MODEL = 1 shl 17
    private const val FLAG_SCENE_MATERIAL = 1 shl 18
    private const val FLAG_TRAIL_STYLE = 1 shl 19
    private const val FLAG_THROUGH_BLOCKS = 1 shl 20
    private const val FLAG_TRAIL_GEOMETRY = 1 shl 21
    private const val FLAG_UV_GRID = 1 shl 22
    private const val FLAG_ORDERED_ALPHA = 1 shl 23
    private const val FLAG_VELOCITY_AXIS_Y = 1 shl 24

    fun write(buf: FriendlyByteBuf, visual: ParticleVisual?) {
        if (visual == null) {
            buf.writeVarInt(0)
            return
        }

        val name = visual.texture
        val entry = if (name != null) TextureRegistry.byName(name) else null
        val spin = visual.spinXDeg != 0.0 || visual.spinYDeg != 0.0 || visual.spinZDeg != 0.0

        var flags = 0
        if (name != null) {
            flags = flags or FLAG_TEXTURE
            if (entry == null) flags = flags or FLAG_INLINE_NAME
        }
        if (visual.uvRect != null) flags = flags or FLAG_UV_RECT
        if (visual.hasAniso()) {
            flags = flags or FLAG_ANISO
            if (visual.worldUnits) flags = flags or FLAG_WORLD_UNITS
        }
        if (!visual.billboard) flags = flags or FLAG_FIXED_ORIENT
        if (spin) {
            flags = flags or FLAG_SPIN
            if (!visual.spinLocal) flags = flags or FLAG_SPIN_WORLD
        }
        if (visual.additive) flags = flags or FLAG_ADDITIVE
        if (visual.orderedAlpha) flags = flags or FLAG_ORDERED_ALPHA
        if (visual.throughBlocks) flags = flags or FLAG_THROUGH_BLOCKS
        if (visual.lightIntensity != 1f) flags = flags or FLAG_LIGHT_INTENSITY
        if (visual.emitsLight) flags = flags or FLAG_EMITS_LIGHT
        if (visual.lightOnly) flags = flags or FLAG_LIGHT_ONLY
        if (visual.lightShape != null) flags = flags or FLAG_LIGHT_SHAPE
        if (visual.alignVelocity) {
            flags = flags or FLAG_ALIGN_VELOCITY
            if (visual.velocityAxis == VelocityStretch.Axis.Y) flags = flags or FLAG_VELOCITY_AXIS_Y
        }
        if (visual.softFade > 0.0) flags = flags or FLAG_SOFT_FADE

        if (visual.trailTicks > 0) flags = flags or FLAG_TRAIL
        if (visual.trailSides > 0) flags = flags or FLAG_TRAIL_SIDES
        if (visual.model != null) flags = flags or FLAG_MODEL
        if (visual.sceneMaterial != ParticleSceneMaterial.NONE) flags = flags or FLAG_SCENE_MATERIAL
        if (visual.trailStyle != ParticleTrailStyle.DEFAULT) flags = flags or FLAG_TRAIL_STYLE
        val trailGeometry = visual.trailStyle.geometry
        if (trailGeometry != ParticleTrailGeometry.DEFAULT) flags = flags or FLAG_TRAIL_GEOMETRY

        if (visual.uvGrid != null) flags = flags or FLAG_UV_GRID

        buf.writeVarInt(flags)
        if (flags == 0) return

        if (name != null) {
            if (entry != null) buf.writeVarInt(entry.id) else buf.writeUtf(name)
        }
        visual.uvRect?.let {
            buf.writeFloat(it[0]); buf.writeFloat(it[1]); buf.writeFloat(it[2]); buf.writeFloat(it[3])
        }
        if (visual.hasAniso()) {
            buf.writeFloat(visual.scaleW)
            buf.writeFloat(visual.scaleH)
        }
        if (spin) {
            buf.writeFloat(visual.spinXDeg.toFloat())
            buf.writeFloat(visual.spinYDeg.toFloat())
            buf.writeFloat(visual.spinZDeg.toFloat())
        }
        if (visual.lightIntensity != 1f) buf.writeFloat(visual.lightIntensity)
        visual.lightShape?.let { writeLightShape(buf, it) }
        if (visual.alignVelocity) buf.writeFloat(visual.stretch.toFloat())
        if (visual.softFade > 0.0) buf.writeFloat(visual.softFade.toFloat())
        if (visual.trailTicks > 0) buf.writeVarInt(visual.trailTicks)
        if (visual.trailSides > 0) buf.writeByte(visual.trailSides)
        visual.model?.let { buf.writeUtf(it.toString(), ParticleVisual.MAX_MODEL_ID) }
        if (visual.sceneMaterial != ParticleSceneMaterial.NONE) {
            writeSceneMaterial(buf, visual.sceneMaterial)
        }
        if (flags and FLAG_TRAIL_STYLE != 0) {
            writeTrailStyle(buf, visual.trailStyle)
        }
        if (flags and FLAG_TRAIL_GEOMETRY != 0) writeTrailGeometry(buf, trailGeometry)
        visual.uvGrid?.let { buf.writeByte(it.x); buf.writeByte(it.y); buf.writeByte(it.z) }
    }

    fun read(buf: FriendlyByteBuf): ParticleVisual? {
        val flags = buf.readVarInt()
        if (flags == 0) return null

        val visual = ParticleVisual()
        if (flags and FLAG_TEXTURE != 0) {
            visual.texture = if (flags and FLAG_INLINE_NAME != 0) {
                buf.readUtf()
            } else {
                // 未知 id：贴图尚未下发到本机，回落纯白方块但不丢粒子
                TextureRegistry.nameOf(buf.readVarInt())
            }
        }
        if (flags and FLAG_UV_RECT != 0) {
            visual.uvRect = floatArrayOf(buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat())
        }
        if (flags and FLAG_ANISO != 0) {
            visual.scaleW = buf.readFloat()
            visual.scaleH = buf.readFloat()
            visual.worldUnits = flags and FLAG_WORLD_UNITS != 0
        }
        visual.billboard = flags and FLAG_FIXED_ORIENT == 0
        if (flags and FLAG_SPIN != 0) {
            visual.spinXDeg = buf.readFloat().toDouble()
            visual.spinYDeg = buf.readFloat().toDouble()
            visual.spinZDeg = buf.readFloat().toDouble()
            visual.spinLocal = flags and FLAG_SPIN_WORLD == 0
        }
        visual.additive = flags and FLAG_ADDITIVE != 0
        visual.orderedAlpha = flags and FLAG_ORDERED_ALPHA != 0
        visual.throughBlocks = flags and FLAG_THROUGH_BLOCKS != 0
        if (flags and FLAG_LIGHT_INTENSITY != 0) {
            val intensity = buf.readFloat()
            visual.lightIntensity = if (intensity.isFinite() && intensity >= 0f) intensity else 1f
        }
        visual.emitsLight = flags and FLAG_EMITS_LIGHT != 0
        visual.lightOnly = flags and FLAG_LIGHT_ONLY != 0
        if (flags and FLAG_LIGHT_SHAPE != 0) visual.lightShape = readLightShape(buf)
        if (flags and FLAG_ALIGN_VELOCITY != 0) {
            visual.alignVelocity = true
            if (flags and FLAG_VELOCITY_AXIS_Y != 0) visual.velocityAxis = VelocityStretch.Axis.Y
            val stretch = buf.readFloat().toDouble()
            ParticleRenderOptions.validateStretch(stretch)
            visual.stretch = stretch
        }
        if (flags and FLAG_SOFT_FADE != 0) {
            val softFade = buf.readFloat().toDouble()
            ParticleRenderOptions.validateSoftFade(softFade)
            visual.softFade = softFade
        }
        if (flags and FLAG_TRAIL != 0) {
            val trailTicks = buf.readVarInt()
            ParticleRenderOptions.validateTrail(trailTicks)
            visual.trailTicks = trailTicks
        }
        if (flags and FLAG_TRAIL_SIDES != 0) {
            val trailSides = buf.readUnsignedByte().toInt()
            ParticleRenderOptions.validateTrailSides(trailSides)
            visual.trailSides = trailSides
        }
        if (flags and FLAG_MODEL != 0) visual.model = ResourceId.parse(buf.readUtf(ParticleVisual.MAX_MODEL_ID))
        if (flags and FLAG_SCENE_MATERIAL != 0) visual.sceneMaterial = readSceneMaterial(buf)
        if (flags and FLAG_TRAIL_STYLE != 0) {
            visual.trailStyle = readTrailStyle(buf)
        }
        if (flags and FLAG_TRAIL_GEOMETRY != 0) {
            visual.trailStyle = visual.trailStyle.copy(geometry = readTrailGeometry(buf))
        }
        if (flags and FLAG_UV_GRID != 0) {
            visual.uvGrid = ParticleUvGrid(buf.readUnsignedByte().toInt(), buf.readUnsignedByte().toInt(), buf.readUnsignedByte().toInt())
        }
        return visual
    }

    fun writeTrailStyle(buf: FriendlyByteBuf, style: ParticleTrailStyle) {
        buf.writeVarInt(style.lingerTicks)
        buf.writeFloat(style.tailWidth)
        buf.writeFloat(style.headWidth)
        writeColor(buf, style.tailColor)
        writeColor(buf, style.headColor)
    }

    fun readTrailStyle(buf: FriendlyByteBuf) =
        ParticleTrailStyle(buf.readVarInt(), buf.readFloat(), buf.readFloat(), readColor(buf), readColor(buf))

    fun writeTrailGeometry(buf: FriendlyByteBuf, geometry: ParticleTrailGeometry) {
        buf.writeFloat(geometry.twistDegrees)
        buf.writeFloat(geometry.maxLength)
        buf.writeBoolean(geometry.hideHead)
        val profile = geometry.profile
        buf.writeByte(profile?.points?.size ?: 0)
        if (profile != null) {
            buf.writeBoolean(profile.closed)
            for ((x, y) in profile.points) {
                buf.writeFloat(x)
                buf.writeFloat(y)
            }
        }
    }

    fun readTrailGeometry(buf: FriendlyByteBuf): ParticleTrailGeometry {
        val twist = buf.readFloat()
        val length = buf.readFloat()
        val hideHead = buf.readBoolean()
        val count = buf.readUnsignedByte().toInt()
        val profile = if (count == 0) null else {
            val closed = buf.readBoolean()
            val min = if (closed) 3 else 2
            requireLocalized(count in min..ParticleTrailProfile.MAX_POINTS) {
                translation("error.visual.trail_profile_count", min, ParticleTrailProfile.MAX_POINTS)
            }
            ParticleTrailProfile(List(count) { ParticleTrailProfile.Point(buf.readFloat(), buf.readFloat()) }, closed)
        }
        return ParticleTrailGeometry(profile, twist, length, hideHead)
    }

    private fun writeColor(buf: FriendlyByteBuf, color: Color?) {
        buf.writeBoolean(color != null)
        if (color != null) {
            buf.writeFloat(color.r); buf.writeFloat(color.g); buf.writeFloat(color.b); buf.writeFloat(color.a)
        }
    }

    private fun readColor(buf: FriendlyByteBuf): Color? =
        if (buf.readBoolean()) ParticleTrailStyle.readColor(buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat()) else null

    fun writeLightShape(buf: FriendlyByteBuf, shape: LightShape) {
        buf.writeDouble(shape.range)
        buf.writeDouble(shape.outerDeg)
        buf.writeDouble(shape.innerDeg)
        buf.writeDouble(shape.edge)
        buf.writeDouble(shape.yawDeg)
        buf.writeDouble(shape.pitchDeg)
        buf.writeVarInt(shape.falloff.ordinal)
    }

    fun readLightShape(buf: FriendlyByteBuf): LightShape {
        val range = buf.readDouble()
        val outer = buf.readDouble()
        val inner = buf.readDouble()
        val edge = buf.readDouble()
        val yaw = buf.readDouble()
        val pitch = buf.readDouble()
        val falloffIndex = buf.readVarInt()
        val falloff = LightFalloff.entries.getOrNull(falloffIndex)
            ?: throw work.nekow.particledrawing.i18n.LocalizedArgumentException(
                work.nekow.particledrawing.i18n.translation("error.command.light_falloff", falloffIndex)
            )
        return LightShape(range, outer, inner, edge, yaw, pitch, falloff).validated()
    }
    internal fun writeSceneMaterial(buf: FriendlyByteBuf, material: ParticleSceneMaterial) {
        buf.writeFloat(material.depthFade)
        buf.writeFloat(material.distortion)
        buf.writeFloat(material.dispersion)
        buf.writeFloat(material.refractionTint)
        buf.writeFloat(material.emission)
        buf.writeByte(material.bloom.ordinal)
    }

    internal fun readSceneMaterial(buf: FriendlyByteBuf) = ParticleSceneMaterial(
        buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(),
        ParticleBloomMode.entries.getOrNull(buf.readUnsignedByte().toInt())
            ?: throw LocalizedArgumentException(translation("error.visual.bloom")),
    )

}
