package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.platform.LoaderPlatform
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.config.ParticleDrawingConfig
import java.lang.reflect.Method

/** 查询可选的 Iris，并按渲染帧固定自定义粒子提交方式。 */
object ShaderCompat {
    private val LOGGER = LogManager.getLogger("ParticleDrawing")
    private const val IRIS_API = "net.irisshaders.iris.api.v0.IrisApi"
    private val iris: Resolved? by lazy {
        if (LoaderPlatform.isModLoaded("iris")) resolve() else null
    }

    @Volatile
    private var active = false

    private class Resolved(val instance: Any, val inUse: Method, val shadowPass: Method)

    @Volatile
    private var legacyFrame = false

    @Volatile
    private var postShaderFrame = false
    private var sortedFrame = false
    internal var bloomMode = ParticleBloomMode.AUTO
        private set

    /** 同一帧的几何提取、绘制与区块线程共用一份兼容状态。 */
    fun refreshFrame() {
        val config = ParticleDrawingConfig.CLIENT
        val current = iris?.let { api ->
            try {
                api.inUse.invoke(api.instance) == true
            } catch (_: ReflectiveOperationException) {
                false
            }
        } ?: false
        if (current && !active) LOGGER.info("[PD-compat] Iris shader pack enabled")
        active = current
        // 已提交的实例等下一次原版队列接管后一起切换，暂停中继续显示当前端点。
        legacyFrame = config.forceLegacyPipelines.get() && ClientParticleEngine.instance()?.recipeInstances == null
        ParticleRoutes.session?.refresh(legacyFrame)
        postShaderFrame = config.shaderCompat.get() && !legacyFrame && current
        bloomMode = ParticleBloomMode.fromKey(config.bloomMode.get()) ?: ParticleBloomMode.AUTO
        sortedFrame = !legacyFrame && (ClientParticleSources.hasTranslucentRibbon() ||
            config.sceneMaterials.get() && config.particleBloom.get() && ClientParticleEngine.instance()?.hasBloomEmitter() == true)
        IrisParticlePrograms.refresh(postShaderFrame)
        DistantTerrainDepth.beginFrame()
    }

    fun legacyPipelines(): Boolean = legacyFrame

    fun postShaderParticles(): Boolean = postShaderFrame

    internal fun needsSortedGeometry(): Boolean = sortedFrame

    fun useLightPools(): Boolean = ParticleDrawingConfig.CLIENT.shaderLightPools.get() &&
        (postShaderFrame || legacyFrame)

    fun shaderpackActive(): Boolean = active

    internal fun renderingShadowPass(): Boolean {
        val api = iris ?: return false
        return active && api.shadowPass.invoke(api.instance) == true
    }

    private fun resolve(): Resolved? {
        return try {
            val api = Class.forName(IRIS_API)
            val instance = api.getMethod("getInstance").invoke(null) ?: return null
            Resolved(instance, api.getMethod("isShaderPackInUse"), api.getMethod("isRenderingShadowPass"))
        } catch (e: ReflectiveOperationException) {
            LOGGER.warn("[PD-compat] Cannot access Iris shader pack state", e)
            null
        } catch (e: LinkageError) {
            LOGGER.warn("[PD-compat] Cannot link Iris API", e)
            null
        }
    }
}
