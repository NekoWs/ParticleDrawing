package work.nekow.particledrawing.core.runtime

import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.storage.LevelResource
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.command.CommandParticleRecipes
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.runtime.Definition
import work.nekow.particledrawing.runtime.DefinitionSource
import work.nekow.particledrawing.runtime.DefinitionStore
import work.nekow.particledrawing.runtime.DefinitionType
import work.nekow.particledrawing.runtime.RuntimeError
import work.nekow.particledrawing.runtime.RuntimeErrorCode
import work.nekow.particledrawing.runtime.RuntimeJson
import work.nekow.particledrawing.util.ParticleUtils
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * 定义仓库的宿主实现（CP-09）。
 *
 * 定义落盘到 `<存档>/data/particledrawing/definitions.json`；服务器启动时按依赖顺序加载，
 * `COMMAND` 类型定义回放到命令分发器，把现有命令资产纳入同一套定义身份。
 * 运行实例状态不在这里保存（CP-10 由 RuntimeInstances 负责）。
 */
internal object RuntimeDefinitions {
    private val logger = LogManager.getLogger("ParticleDrawing")
    private val store = DefinitionStore()
    private var dirty = false

    fun revision(): Int = store.revision()

    fun get(id: ResourceId): Definition? = store.get(id)

    fun names(): List<ResourceId> = store.names()

    fun all(): List<Definition> = store.all()

    fun save(definition: Definition): RuntimeError? {
        store.put(definition)?.let { return it }
        dirty = true
        return null
    }

    fun remove(id: ResourceId): RuntimeError? {
        store.remove(id)?.let { return it }
        dirty = true
        return null
    }

    /** 清空内存定义（停服/清世界时调用，不动磁盘）。 */
    fun clearMemory() {
        store.clear()
        dirty = false
    }

    fun markDirty() {
        dirty = true
    }

    fun tick(server: MinecraftServer) {
        if (!dirty) return
        if (server.tickCount % SAVE_INTERVAL != 0) return
        saveToDisk(server)
    }

    /**
     * 解析定义对应的粒子配方：
     * - RECIPE/BINDING 引用 `emitter` 命名草稿时取该草稿的配方副本；
     * - RECIPE 引用 `template` 暂不支持（模板需要命令源解析锚点）；
     * - 其它类型返回 null，交由调用方报告依赖缺失。
     */
    fun recipeFor(level: ServerLevel, id: ResourceId): ParticleRecipe? {
        val definition = store.get(id) ?: return null
        val source = definition.source
        if (source !is DefinitionSource.Reference) return null
        return when (source.kind.lowercase()) {
            "emitter" -> CommandParticleRecipes.find(ParticleUtils.dimensionUUID(level), source.key)?.copyDraft()?.recipe
            else -> null
        }
    }

    /** 定义可被实例绑定时需要的基本校验。 */
    fun validateForBinding(level: ServerLevel, id: ResourceId): RuntimeError? {
        val definition = store.get(id) ?: return RuntimeError.notFound(id.toString())
        if (definition.type == DefinitionType.COMMAND || definition.type == DefinitionType.POINTSET) {
            return RuntimeError(RuntimeErrorCode.UNSUPPORTED, id.toString(), detail = definition.type.label)
        }
        return null
    }

    // ── 持久化 ─────────────────────────────────────────────────────────────

    fun load(server: MinecraftServer): RuntimeError? {
        val path = file(server)
        if (!path.exists()) {
            store.clear()
            return null
        }
        val definitions = try {
            RuntimeJson.decodeDefinitions(path.readText())
        } catch (error: RuntimeException) {
            logger.error("{} {}", translation("log.runtime.definition_read").resolve(), path, error)
            return RuntimeError(RuntimeErrorCode.INVALID_ARGUMENT, path.toString(), detail = error.message)
        }
        store.replaceAll(definitions)?.let { return it }
        replayCommands(server)
        dirty = false
        return null
    }

    /** 只重读磁盘定义并整体替换（`/pdraw runtime definition reload`）。 */
    fun reload(server: MinecraftServer): RuntimeError? = load(server)

    fun saveToDisk(server: MinecraftServer) {
        val path = file(server)
        try {
            Files.createDirectories(path.parent)
            val temporary = path.resolveSibling(path.fileName.toString() + ".tmp")
            Files.writeString(temporary, RuntimeJson.encodeDefinitions(store.loadOrder()))
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
            dirty = false
        } catch (error: RuntimeException) {
            logger.error("{} {}", translation("log.runtime.definition_write").resolve(), path, error)
        }
    }

    /** 按依赖顺序回放 COMMAND 定义；失败只记录，不阻塞其它定义。 */
    private fun replayCommands(server: MinecraftServer) {
        val source = server.createCommandSourceStack()
        for (definition in store.loadOrder()) {
            val command = (definition.source as? DefinitionSource.Command)?.command ?: continue
            try {
                server.commands.dispatcher.execute(command, source)
            } catch (error: RuntimeException) {
                logger.error(
                    "{} {} ({})", translation("log.runtime.definition_replay").resolve(), definition.id, error.message,
                )
            }
        }
    }

    private fun file(server: MinecraftServer): Path =
        server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("particledrawing").resolve("definitions.json")

    private const val SAVE_INTERVAL = 200
}
