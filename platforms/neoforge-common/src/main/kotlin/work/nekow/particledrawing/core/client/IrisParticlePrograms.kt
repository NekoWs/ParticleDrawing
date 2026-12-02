package work.nekow.particledrawing.core.client

import com.mojang.logging.LogUtils
import java.lang.ref.WeakReference
import java.util.Optional

/** 读取 Iris 已针对当前维度、选项和预设展开的程序。光影重载时重新解析。 */
internal object IrisParticlePrograms {
    private val logger = LogUtils.getLogger()
    private var previous = WeakReference<Any>(null)
    private var previousDimension: Any? = null
    var viewport = ShaderDepthViewport.full
        private set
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

    fun refresh(active: Boolean) {
        if (!active) {
            previous.clear()
            previousDimension = null
            viewport = ShaderDepthViewport.full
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
            finalColor = -1
            if (pack != null && dim != null) api.update(pack, dim)
            if (ShaderDepthViewport.scaled()) logger.info("[PD-compat] Shader depth viewport {} x {}", viewport.x, viewport.y)
            if (finalColor >= 0) logger.info("[PD-compat] Particle lens input colortex{}", finalColor)
        } catch (e: ReflectiveOperationException) {
            viewport = ShaderDepthViewport.full
            finalColor = -1
            logger.debug("Cannot read Iris particle programs", e)
        }
    }
}
