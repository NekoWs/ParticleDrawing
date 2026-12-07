package work.nekow.particledrawing.core.client

import com.mojang.logging.LogUtils
import org.joml.Vector2fc
import java.lang.ref.WeakReference
import java.util.Optional

/** 读取 Iris 已针对当前维度、选项和预设展开的程序。光影重载时重新解析。 */
internal object IrisParticlePrograms {
    private val logger = LogUtils.getLogger()
    private var previous = WeakReference<Any>(null)
    private var previousDimension: Any? = null
    private var viewport = ShaderDepthViewport.full
    private var viewportUniforms: ShaderDepthViewport.Uniforms? = null
    private var viewportReported = false
    var finalColor = -1
        private set

    private class Access {
        private val iris = Class.forName("net.irisshaders.iris.Iris")
        val pack = iris.getMethod("getCurrentPack")
        val dimension = iris.getMethod("getCurrentDimension")
        private val id = Class.forName("net.irisshaders.iris.shaderpack.loading.ProgramId")
        private val programSet = Class.forName("net.irisshaders.iris.shaderpack.programs.ProgramSet")
        private val get = programSet.getMethod("get", id)
        private val source = Class.forName("net.irisshaders.iris.shaderpack.programs.ProgramSource")
        private val vertex = source.getMethod("getVertexSource")
        private val fragment = source.getMethod("getFragmentSource")

        fun update(pack: Any, dimensionId: Any) {
            val programs = pack.javaClass.getMethod("getProgramSet", dimension.returnType).invoke(pack, dimensionId)
            fun program(name: String) = (get.invoke(programs, id.getField(name).get(null)) as Optional<*>).orElse(null)
            for (name in listOf("TerrainSolid", "Terrain")) {
                val terrain = program(name) ?: continue
                val text = (vertex.invoke(terrain) as Optional<*>).orElse(null) as? String ?: continue
                viewport = ShaderDepthViewport.terrainScale(text)
                viewportUniforms = ShaderDepthViewport.terrainUniforms(text)
                break
            }
            program("Final")?.let {
                val text = (fragment.invoke(it) as Optional<*>).orElse(null) as? String
                if (text != null) finalColor = IrisFinalParticles.lensColor(text)
            }
        }
    }

    private val access by lazy {
        try {
            Access()
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    private class UniformAccess {
        private val iris = Class.forName("net.irisshaders.iris.Iris")
        private val pipelineManager = iris.getMethod("getPipelineManager")
        private val pipeline = pipelineManager.returnType.getMethod("getPipelineNullable")
        private val uniformGetter = Class.forName("net.irisshaders.iris.pipeline.IrisRenderingPipeline")
            .getMethod("getCustomUniforms")
        private val variable = uniformGetter.returnType.getMethod("getVariable", String::class.java)
        private val resultType = Class.forName("kroppeb.stareval.function.FunctionReturn")
        private val write = Class.forName("net.irisshaders.iris.uniforms.custom.cached.CachedUniform")
            .getMethod("writeTo", resultType)
        private val value = resultType.getField("objectReturn")
        private val result = resultType.getConstructor().newInstance()

        fun mapping(names: ShaderDepthViewport.Uniforms): ShaderDepthViewport.Mapping? {
            val active = pipeline.invoke(pipelineManager.invoke(null)) ?: return null
            if (!uniformGetter.declaringClass.isInstance(active)) return null
            val uniforms = uniformGetter.invoke(active)
            fun read(name: String): ShaderDepthViewport.Scale? {
                val input = variable.invoke(uniforms, name) ?: return null
                if (!write.declaringClass.isInstance(input)) return null
                value.set(result, null)
                write.invoke(input, result)
                val vec = value.get(result) as? Vector2fc ?: return null
                return ShaderDepthViewport.Scale(vec.x(), vec.y())
            }
            val scale = read(names.scale) ?: return null
            val jitter = read(names.jitter) ?: return null
            return ShaderDepthViewport.fromUniforms(scale, jitter, names.scaleJitter)
        }
    }

    private val uniformAccess by lazy {
        try {
            UniformAccess()
        } catch (e: ReflectiveOperationException) {
            logger.debug("Cannot read Iris depth viewport uniforms", e)
            null
        } catch (_: LinkageError) {
            null
        }
    }

    // Read values after Iris has updated its uniforms for the world pass.
    fun depthMapping(): ShaderDepthViewport.Mapping {
        viewportUniforms?.let { names ->
            try {
                uniformAccess?.mapping(names)?.let { mapping ->
                    if (!viewportReported && mapping.scale != ShaderDepthViewport.full) reportScale(mapping.scale)
                    return mapping
                }
            } catch (e: ReflectiveOperationException) {
                viewportUniforms = null
                logger.debug("Cannot read Iris depth viewport uniforms", e)
            }
        }
        return ShaderDepthViewport.Mapping(viewport)
    }

    private fun reportScale(scale: ShaderDepthViewport.Scale) {
        viewportReported = true
        logger.info("[PD-compat] Shader depth viewport {} x {}", scale.x, scale.y)
    }

    fun refresh(active: Boolean) {
        if (!active) {
            previous.clear()
            previousDimension = null
            viewport = ShaderDepthViewport.full
            viewportUniforms = null
            viewportReported = false
            finalColor = -1
            return
        }
        val api = access ?: return
        try {
            val pack = (api.pack.invoke(null) as Optional<*>).orElse(null)
            val dim = api.dimension.invoke(null)
            if (pack === previous.get() && dim == previousDimension) return
            previous = WeakReference(pack)
            previousDimension = dim
            viewport = ShaderDepthViewport.full
            viewportUniforms = null
            viewportReported = false
            finalColor = -1
            if (pack != null && dim != null) api.update(pack, dim)
            if (viewport != ShaderDepthViewport.full) reportScale(viewport)
            if (finalColor >= 0) logger.info("[PD-compat] Particle lens input colortex{}", finalColor)
        } catch (e: ReflectiveOperationException) {
            viewport = ShaderDepthViewport.full
            viewportUniforms = null
            finalColor = -1
            logger.debug("Cannot read Iris particle programs", e)
        }
    }
}
