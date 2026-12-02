package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.platform.LoaderPlatform

/** Immersive Portals applies its own transform for each nested camera. */
object ImmersivePortalView {
    private val isRendering by lazy {
        if (!LoaderPlatform.isModLoaded("immersive_portals")) return@lazy null
        try {
            Class.forName("qouteall.imm_ptl.core.render.context_management.PortalRendering")
                .getMethod("isRendering")
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic
    fun active(): Boolean = try {
        isRendering?.invoke(null) == true
    } catch (_: ReflectiveOperationException) {
        false
    }
}
