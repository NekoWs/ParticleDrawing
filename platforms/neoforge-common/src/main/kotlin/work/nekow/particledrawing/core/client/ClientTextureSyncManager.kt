package work.nekow.particledrawing.core.client

import net.minecraft.client.Minecraft
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import work.nekow.particledrawing.api.ParticleStyle
import work.nekow.particledrawing.core.TextureRegistry
import work.nekow.particledrawing.core.network.ParticleTexturePayload
import java.io.ByteArrayOutputStream
import java.util.UUID
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 客户端程序化贴图接收：按 id 累积分块，收齐后解码注册进 [TextureCache]。
 *
 * 只学到「id → 名字」也算数：同 id 的粒子在字节到齐前渲染成纯白方块，不丢粒子；
 * 名字先登记，是为了让本地按名登记的贴图也能被 id 引用命中。
 */
object ClientTextureSyncManager {

    private val LOGGER: Logger = LogManager.getLogger("ParticleDrawing")

    /** 同时处于接收状态的贴图上限，避免对端用大量 id 拖住客户端内存。 */
    private const val MAX_PENDING = 256

    /** 正在累积的贴图（id → 字节流）。 */
    private val pending = LinkedHashMap<Int, ByteArrayOutputStream>()

    private class LocalTexture(val key: String, val bytes: ByteArray)
    private val localTextures = hashMapOf<String, LocalTexture>()

    /** 本地程序化贴图不参加数字 ID 分配，集成服开局域网时也不会对外同步。 */
    internal fun registerPrivate(name: String, bytes: ByteArray): String? {
        checkLocalized(Minecraft.getInstance().isSameThread) { translation("error.manager.client_thread") }
        if (!TextureRegistry.isValidName(name) || bytes.isEmpty() || bytes.size > TextureRegistry.MAX_BYTES) return null
        localTextures[name]?.let { return it.key }
        if (localTextures.size >= TextureRegistry.MAX_ENTRIES) return null
        val key = "pd_local:" + UUID.randomUUID()
        if (!loadLocal(key, bytes)) return null
        localTextures[name] = LocalTexture(key, bytes.copyOf())
        return key
    }

    internal fun reloadPrivate(): Int = localTextures.values.count { loadLocal(it.key, it.bytes) }

    /** 接收一个贴图块。 */
    @JvmStatic
    fun onChunk(payload: ParticleTexturePayload) {
        TextureRegistry.declare(payload.id, payload.name)
        if (pending.size >= MAX_PENDING && payload.id !in pending) {
            LOGGER.warn(translation("log.texture.limit", MAX_PENDING).resolve())
            return
        }
        val out = pending.getOrPut(payload.id) { ByteArrayOutputStream() }
        if (out.size() + payload.data.size > TextureRegistry.MAX_BYTES) {
            LOGGER.warn(translation("log.texture.size").resolve(), payload.name)
            pending.remove(payload.id)
            return
        }
        out.write(payload.data)
        if (!payload.eof) return

        pending.remove(payload.id)
        val bytes = out.toByteArray()
        if (loadLocal(payload.name, bytes)) {
            // 留一份字节，`/pdraw reload` 清空缓存后能就地重载
            TextureRegistry.storeBytes(payload.id, bytes)
        } else {
            LOGGER.warn(translation("log.texture.decode").resolve(), payload.name)
        }
    }

    /**
     * 从任意线程登记本机贴图：GPU 解码/注册一律排到客户端主线程。
     *
     * 单机服务端线程也会走这里，不能直接碰 `TextureManager`。
     */
    @JvmStatic
    fun enqueueLocal(name: String, bytes: ByteArray) {
        val mc = Minecraft.getInstance()
        if (mc.isSameThread) {
            loadLocal(name, bytes)
        } else {
            mc.execute { loadLocal(name, bytes) }
        }
    }

    /** 内置贴图的生成也必须落在客户端主线程。 */
    @JvmStatic
    fun enqueueBuiltins() {
        val mc = Minecraft.getInstance()
        if (mc.isSameThread) {
            ensureBuiltins()
        } else {
            mc.execute { ensureBuiltins() }
        }
    }

    /**
     * 本机直接解码注册（只能从客户端主线程调用；网络块与主线程服务端登记都经 [enqueueLocal]）。
     * @return 解码并注册成功为 true
     */
    private fun loadLocal(name: String, bytes: ByteArray): Boolean {
        return try {
            TextureCache.load(name, bytes) != null
        } catch (e: Exception) {
            LOGGER.warn(translation("log.texture.register").resolve(), name, e.message)
            false
        }
    }

    /** 重新加载全部有字节的登记（贴图缓存被清空后调用）。 */
    @JvmStatic
    fun reloadAll(): Int {
        var loaded = reloadPrivate()
        for (entry in TextureRegistry.allWithBytes()) {
            val bytes = entry.bytes ?: continue
            if (loadLocal(entry.name, bytes)) loaded++
        }
        return loaded
    }

    /** 就地生成全部内置形状贴图（幂等）；返回可用的内置贴图数。 */
    private fun ensureBuiltins(): Int {
        var count = 0
        for (style in ParticleStyle.entries) {
            val name = style.textureName ?: continue
            if (TextureCache.get(name) != null) count++
        }
        return count
    }

    /** 换连接：丢掉未收齐的块与从服务器学来的 id → 名字映射；各服务器的 id 空间独立。 */
    @JvmStatic
    fun clearRemote() {
        pending.clear()
        TextureRegistry.clearDeclared()
    }
}

/** 客户端生命周期：换服务器时清掉上一台服务器的贴图 id 映射。 */
@Suppress("unused")
object ClientTextureLifecycle {
    @JvmStatic
    fun onLoggingIn() {
        ClientTextureSyncManager.clearRemote()
        // 换服务器：旧服的贴图与特效字节都作废
        TextureCache.clear()
        ClientTextureSyncManager.reloadPrivate()
        ClientAnimationManager.clearNetworkCaches()
    }
    @JvmStatic
    fun onLoggingOut() {
        ClientAnimationManager.clearNetworkCaches()
    }
}
