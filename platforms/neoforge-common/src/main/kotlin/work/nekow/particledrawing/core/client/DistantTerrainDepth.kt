package work.nekow.particledrawing.core.client

import com.seibel.distanthorizons.api.DhApi
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange
import com.seibel.distanthorizons.api.methods.events.DhApiEventRegister
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderCleanupEvent
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam
import org.apache.logging.log4j.LogManager
import org.joml.Matrix4f
import work.nekow.particledrawing.platform.LoaderPlatform

/** Borrow the terrain depth and its matching projection only for the frame in which DH drew it. */
internal object DistantTerrainDepth {
    data class Frame(
        val textureId: Int, val textureView: Any?, val projection: Matrix4f,
        val reversed: Boolean, val zeroToOne: Boolean, val textureObject: Any? = null,
    )

    val installed by lazy { LoaderPlatform.isModLoaded("distanthorizons") }
    private val registered by lazy {
        try {
            installed && DhDepthEvents.register()
        } catch (error: LinkageError) {
            LogManager.getLogger("ParticleDrawing").warn("[PD-compat] Cannot link the installed Distant Horizons API", error)
            false
        }
    }
    @Volatile
    var enabled = false
        private set

    fun beginFrame() {
        if (registered) enabled = DhDepthEvents.beginFrame()
    }

    fun current(): Frame? = if (enabled) DhDepthEvents.current() else null

    /** The depth merge shader always reconstructs distance from a forward projection. */
    fun forwardProjection(matrix: Matrix4f, reversed: Boolean, zeroToOne: Boolean): Matrix4f {
        if (!reversed || matrix.m32() <= 0f) return matrix
        // For a reversed window depth, z' = w - z in [0,1] and z' = -z in [-1,1].
        val w = if (zeroToOne) 1f else 0f
        return Matrix4f(matrix).apply {
            m02(w * matrix.m03() - matrix.m02())
            m12(w * matrix.m13() - matrix.m12())
            m22(w * matrix.m23() - matrix.m22())
            m32(w * matrix.m33() - matrix.m32())
        }
    }
}

// Keep all DH types out of the entry points that run in clients without the optional mod.
private object DhDepthEvents : DhApiBeforeRenderCleanupEvent() {
    private val projection = Matrix4f()
    private var terrainDrawn = false
    private val multiBackend by lazy {
        DhApi.getApiMajorVersion() > 7 || (DhApi.getApiMajorVersion() == 7 && DhApi.getApiMinorVersion() >= 2)
    }

    fun register(): Boolean {
        val result = DhApiEventRegister.on(DhApiBeforeRenderCleanupEvent::class.java, this)
        if (!result.success) LogManager.getLogger("ParticleDrawing").warn("[PD-compat] DH depth event: {}", result.message)
        return result.success
    }

    fun beginFrame(): Boolean {
        terrainDrawn = false
        return DhApi.Delayed.configs?.graphics()?.renderingEnabled()?.value == true &&
            (!ShaderCompat.shaderpackActive() || DhApi.Delayed.renderProxy?.deferTransparentRendering == true)
    }

    override fun beforeCleanup(event: DhApiEventParam<DhApiRenderParam>) {
        if (ShaderCompat.renderingShadowPass()) return
        val m = event.value.dhProjectionMatrix
        // DH matrices use row/column field names, JOML uses column/row.
        if (m.m32 != -1f || m.m33 != 0f || m.m23 == 0f) return
        projection.set(
            m.m00, m.m10, m.m20, m.m30, m.m01, m.m11, m.m21, m.m31,
            m.m02, m.m12, m.m22, m.m32, m.m03, m.m13, m.m23, m.m33,
        )
        terrainDrawn = projection.isFinite
    }

    @Suppress("DEPRECATION")
    fun current(): DistantTerrainDepth.Frame? {
        if (!terrainDrawn) return null
        val proxy = DhApi.Delayed.renderProxy ?: return null
        // Iris only composites DH for a participating pack and enables the deferred terrain pass for it.
        if (ShaderCompat.shaderpackActive() && !proxy.deferTransparentRendering) return null
        if (!multiBackend) {
            val texture = proxy.dhDepthTextureId.payload ?: return null
            return if (texture > 0) DistantTerrainDepth.Frame(texture, null, projection, false, false) else null
        }
        val reversed = proxy.depthDirection == EDhApiDepthDirection.REVERSE_Z
        val zeroToOne = proxy.depthRange == EDhApiDepthRange.ZERO_TO_POS_ONE
        val forward = DistantTerrainDepth.forwardProjection(projection, reversed, zeroToOne)
        if (proxy.isNativeRenderer) {
            val texture = proxy.dhDepthTextureGlId.payload ?: return null
            return if (texture > 0) DistantTerrainDepth.Frame(texture, null, forward, reversed, zeroToOne) else null
        }
        val wrapped = proxy.dhDepthTextureBlazeWrapper.payload?.wrappedMcObject as? Array<*>
        val texture = wrapped?.firstOrNull()
        if (texture != null) return DistantTerrainDepth.Frame(-1, wrapped.getOrNull(1), forward, reversed, zeroToOne, texture)
        return if (ShaderCompat.shaderpackActive()) IrisDistantDepth.current() else null
    }
}

/** Iris 1.12 owns the depth attachment when it supplies DH's render definition. */
private object IrisDistantDepth {
    private val logger = LogManager.getLogger("ParticleDrawing")

    private class Access {
        private val renderer = Class.forName("net.irisshaders.iris.compat.dh.DHCompatInternal")
        private val current = renderer.getMethod("current")
        private val enabled = renderer.getMethod("hasRenderingEnabled")
        private val depth = renderer.getMethod("getDepthTexture", Boolean::class.javaPrimitiveType)
        private val projection = Class.forName("net.irisshaders.iris.compat.dh.DHCompat").getMethod("getProjection")

        fun frame(): DistantTerrainDepth.Frame? {
            if (enabled.invoke(null) != true) return null
            val instance = current.invoke(null) ?: return null
            val view = depth.invoke(instance, false) ?: return null
            val matrix = projection.invoke(null) as? Matrix4f ?: return null
            // Iris stores reversed window depth, with a matching forward OpenGL projection for shader reconstruction.
            return DistantTerrainDepth.Frame(-1, view, matrix, reversed = true, zeroToOne = false)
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

    fun current(): DistantTerrainDepth.Frame? = try {
        access?.frame()
    } catch (error: ReflectiveOperationException) {
        logger.debug("Cannot borrow Iris's Distant Horizons depth view", error)
        null
    }
}
