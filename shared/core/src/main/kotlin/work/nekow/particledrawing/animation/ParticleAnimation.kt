package work.nekow.particledrawing.animation

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.animation.script.Keyframe
import work.nekow.particledrawing.core.easing.EasingType

// 解析后的粒子动画（对应网页编辑器导出的 .pdrawc 播放文件）。
class ParticleAnimation(
    val loop: Boolean,
    val particles: List<AnimParticle>,
    val tracks: List<AnimTrack>,
    val groups: Map<String, List<String>>,
    val functions: List<FunctionObject> = emptyList(),
    val textures: List<String> = emptyList(),
    val groupUV: Map<String, UvData> = emptyMap(),
    val texData: Map<String, ByteArray> = emptyMap(),
    val groupSpinSpace: Map<String, Boolean> = emptyMap(),
    val groupRotSpace: Map<String, Boolean> = emptyMap(),
    val cameras: List<AnimCamera> = emptyList(),
    val texts: List<TextObject> = emptyList(),
    val audioAssets: List<AudioAsset> = emptyList()
)

// 函数对象：公式代码块 + 变量，客户端实时求值生成派生粒子。
// st 之前派生粒子隐藏；uv 为函数对象级 UV（无贴图时渲染纯色方块）。
class FunctionObject(
    val id: String,
    val name: String,
    val center: DoubleArray,
    val source: String,
    val seed: Int,
    val vars: Map<String, FunctionVar>,
    val duration: Int,
    val uv: UvData? = null,
    val st: Int = 0,
    val ent: Entrance? = null,
    val fastMath: Boolean = false,
    val spinLocal: Boolean = false,
    val rotLocal: Boolean = false,
    /** true=派生粒子按渲染帧精确同步（无 50ms 延迟）；false=按 game tick 同步，与普通粒子渲染一致。 */
    val frameSync: Boolean = false,
    /** true=加法混合（编辑器 blend=additive，容器 flags bit7）；渲染端选 ADDITIVE_PARTICLE 管线。 */
    val additive: Boolean = false,
    val renderOptions: ParticleRenderOptions = ParticleRenderOptions.DEFAULT,
)

/** 函数对象变量：数值基值 + 关键帧（关键帧非空时按时间轴插值，忽略基值）。base/kf 可变，支持服务端下发变量更新。 */
class FunctionVar(
    var base: Double,
    var kf: List<Keyframe>
)

/** 入场表现预设（粒子/函数对象的 ent 字段）。st 之前粒子完全不存在于渲染管线（隐藏门控，与 alpha 无关）；preset 目前支持 "fade"（出场后 dur 毫秒内 alpha 线性 0→1）。 */
data class Entrance(val preset: String, val dur: Int = 5)

/** 动画中的单个粒子。scale=[长, 宽, sz]：渲染只用前两项（四边形自己的两条边长），sz 不参与渲染；
 *  函数对象派生粒子的 ParticleState.scale[2] 装的是对象整体缩放的 z 分量，渲染端同样不读。
 *  st 之前隐藏；ent 入场预设；life 为寿命毫秒（-1 无限）。
 *  billboard=false 时四边形静止朝世界 +Z 并按 spin 轨道旋转；spinLocal=自转空间（true=local）。 */
class AnimParticle(
    val id: String,
    val color: Color,
    val scale: FloatArray,
    val glowing: Boolean,
    val lightLevel: Int,
    val pos: Vec3,
    val vel: Vec3,
    val uv: UvData? = null,
    val st: Int = 0,
    val ent: Entrance? = null,
    val life: Int = -1,
    val billboard: Boolean = true,
    val spinLocal: Boolean = true,
    val renderOptions: ParticleRenderOptions = ParticleRenderOptions.DEFAULT,
)

/** 一条分量轨道，作用于一组目标（按 id / "g:name" / "f:fxId"）的某个分量。SET=绝对值，OP=增量。 */
class AnimTrack(
    val pr: TrackPr,
    val ids: List<String>,
    val keyframes: List<AnimKeyframe>,
    val mode: Mode
) {
    enum class Mode { SET, OP }
}

/** 单个关键帧。ms 为触发时刻（毫秒）；value 目标值（rot 为度，渲染转弧度）；easing 到下一关键帧的缓动。 */
class AnimKeyframe(
    val ms: Int,
    val value: Double,
    val easing: EasingType
)

// 摄像机对象（.pdrawc 内嵌）：pos/target 世界坐标，roll 绕视线翻滚角（度），fov 视场角（度），rotLocal 公转空间（true=局部）。
// 关键帧走 AnimTrack（轨道 id "c:<id>"）；播放端不自动改玩家相机，仅提供数据供查询。
class AnimCamera(
    val id: String,
    val name: String,
    val pos: DoubleArray,
    val target: DoubleArray,
    val roll: Double,
    val fov: Double,
    val rotLocal: Boolean = true
)

// 文字对象（.pdrawc texts section）：编辑器像素文字生成器的源记录，粒子本体已按普通粒子烘焙，
// 播放端不做光栅化；脚本经 this.get(名称) 只读访问（chars/每字符粒子列表）。
// id 是内部键（轨道属主 "t:<id>"、编解码索引），脚本侧不暴露，查找只认 name。
// 文字对象不建组：对象级轨道属主 "t:<id>"，成员 = chars[].particles 并集。
class TextObject(
    val id: String,
    val name: String,
    val text: String,
    val font: String,
    val fontSize: Int,
    val weight: String,
    val italic: Boolean,
    val color: Color,
    val strokeColor: Color?,
    val strokeWidth: Int,
    val align: String,
    val lineHeight: Double,
    val letterSpacing: Double,
    val st: Int,
    val life: Int,
    val chars: List<TextChar>,
    val spinLocal: Boolean = true,
    val rotLocal: Boolean = true,
    val billboard: Boolean = true,
) {
    /** 全部成员粒子 id（字符粒子并集）。 */
    fun memberIds(): List<String> {
        val ids = ArrayList<String>()
        for (c in chars) ids.addAll(c.particles)
        return ids
    }
}

// 单个字符：index 文本序号（不含换行）、code Unicode 码点、pos 字符盒中心世界坐标、
// size 字符盒世界尺寸、particles 该字符覆盖的粒子 id（可为空）。
class TextChar(
    val index: Int,
    val code: Int,
    val pos: Vec3,
    val size: DoubleArray,
    val particles: List<String>
)

// 音频资产：原始音频字节（OGG/WAV）+ 量化特征列 + 拍点表 + 5 个播放属性基础值。
// 列与编辑器逐位一致（u16/u8 小端）；fmt：0=ogg, 1=wav。
// vol/speed/pan/fadeIn/fadeOut 既作基础值（无轨道时用），也被 'a:<id>' 属主的同名分量轨道覆盖。
class AudioAsset(
    val id: String,
    val name: String,
    val fmt: Int,
    val data: ByteArray,
    val st: Int,
    val durMs: Int,
    val hopCount: Int,
    val bpm: Double,
    val beatOffsetMs: Double,
    val onsetMax: Double,
    val beats: List<Int>,
    val rms: ShortArray,
    val peak: ShortArray,
    val centroid: ShortArray,
    val onset: ByteArray,
    val rolloff: ByteArray,
    val bands: ByteArray,
    val vol: Double = 1.0,
    val speed: Double = 1.0,
    val pan: Double = 0.0,
    val fadeIn: Int = 0,
    val fadeOut: Int = 0,
)

// 动画时间轴长度（毫秒，与编辑器 maxMs 一致）：轨道最大关键帧毫秒、粒子 st/life 上界、函数对象 st+extent。
// 服务端与客户端共用，保证进度口径一致。
fun ParticleAnimation.timelineLength(): Int {
    var max = tracks.flatMap { it.keyframes }.maxOfOrNull { it.ms }?.toDouble() ?: 0.0
    for (p in particles) {
        if (p.st > max) max = p.st.toDouble()
        if (p.life >= 0) {
            val end = p.st.toLong() + p.life + p.renderOptions.trailLingerMs
            if (end > max) max = end.toDouble()
        }
    }
    for (fx in functions) {
        var extent = fx.duration.toDouble()
        if (fx.duration > 0) extent += fx.renderOptions.trailLingerMs
        for (v in fx.vars.values) {
            val kfMax = v.kf.maxOfOrNull { it.ms } ?: continue
            if (kfMax > extent) extent = kfMax
        }
        if (fx.st + extent > max) max = fx.st + extent
    }
    for (tx in texts) {
        if (tx.st > max) max = tx.st.toDouble()
        if (tx.life >= 0) {
            val end = tx.st.toLong() + tx.life.toLong()
            if (end > max) max = end.toDouble()
        }
    }
    for (a in audioAssets) {
        if (a.st > max) max = a.st.toDouble()
        // 内容按倍速折算到时间轴长度（倍速越快，所需时间越短）；倍速口径与播放端一致
        val dur = a.durMs / maxOf(0.25, minOf(a.speed, 4.0))
        if (a.st + dur > max) max = a.st + dur
    }
    return max.toInt()
}
