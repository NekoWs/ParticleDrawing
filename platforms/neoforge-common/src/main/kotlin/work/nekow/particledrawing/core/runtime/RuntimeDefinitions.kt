package work.nekow.particledrawing.core.runtime

import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.CommandResultCallback
import net.minecraft.commands.CommandSourceStack
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.storage.LevelResource
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.command.CommandPlatform
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.command.CommandFailureReporter
import work.nekow.particledrawing.command.CommandParticleRecipes
import work.nekow.particledrawing.core.server.ServerParticleSources
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.diagnosticSummary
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
import java.util.concurrent.ConcurrentHashMap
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
    private val registeredRecipes = ConcurrentHashMap<ResourceId, ParticleRecipe>()
    private var dirty = false

    fun registerRecipe(id: ResourceId, recipe: ParticleRecipe): RuntimeError? {
        val snapshot = ServerParticleSources.freeze(recipe)
        snapshot.validate()
        return if (registeredRecipes.putIfAbsent(id, snapshot) == null) null else RuntimeError.exists(id.toString())
    }

    fun registeredRecipeReference(id: ResourceId): DefinitionSource.Reference? =
        if (registeredRecipes.containsKey(id)) DefinitionSource.Reference(REGISTERED_RECIPE, id.toString()) else null

    fun revision(): Int = store.revision()

    fun get(id: ResourceId): Definition? = store.get(id)

    fun names(): List<ResourceId> = store.names()

    fun all(): List<Definition> = store.all()

    fun save(definition: Definition): RuntimeError? {
        store.put(definition)?.let { return it }
        dirty = true
        return null
    }

    fun validateSave(definition: Definition): RuntimeError? = store.validatePut(definition)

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
        if (server.tickCount % SAVE_INTERVAL == 0) flush(server)
    }

    fun flush(server: MinecraftServer) {
        if (dirty) saveToDisk(server)
    }

    /**
     * 解析定义对应的粒子配方：
     * - RECIPE/BINDING 引用 `emitter` 命名草稿时取该草稿的配方副本；
     * - `registered_recipe` 引用从模组注册表按资源 ID 查找；
     * - 其它来源返回 null，交由调用方报告依赖缺失。
     */
    fun recipeFor(level: ServerLevel, id: ResourceId): ParticleRecipe? {
        val definition = store.get(id) ?: return null
        val source = definition.source
        if (source !is DefinitionSource.Reference) return null
        return when (source.kind.lowercase()) {
            "emitter" -> CommandParticleRecipes.find(ParticleUtils.dimensionUUID(level), source.key)?.copyDraft()?.recipe
            REGISTERED_RECIPE -> ResourceId.tryParse(source.key)?.let(registeredRecipes::get)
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
            lastReplayFailures = 0
            return null
        }
        val definitions = try {
            RuntimeJson.decodeDefinitions(path.readText())
        } catch (error: Exception) {
            logger.error("{} {}", translation("log.runtime.definition_read", path).resolve(), error)
            return RuntimeError(RuntimeErrorCode.INVALID_ARGUMENT, path.toString(), detail = error.message)
        }
        store.replaceAll(definitions)?.let { return it }
        lastReplayFailures = replayCommands(server)
        dirty = false
        return null
    }

    /** 最近一次加载/重载里回放失败的 COMMAND 定义数；0 表示全部成功。 */
    fun replayFailureCount(): Int = lastReplayFailures

    /** 只重读磁盘定义并整体替换（`/pdraw runtime definition reload`）。 */
    fun reload(server: MinecraftServer): RuntimeError? = load(server)

    /** 写盘；失败返回错误并保留 dirty，让下一次自动保存重试。 */
    fun saveToDisk(server: MinecraftServer): RuntimeError? {
        val path = file(server)
        return try {
            Files.createDirectories(path.parent)
            val temporary = path.resolveSibling(path.fileName.toString() + ".tmp")
            Files.writeString(temporary, RuntimeJson.encodeDefinitions(store.loadOrder()))
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
            dirty = false
            null
        } catch (error: Exception) {
            dirty = true
            logger.error("{} {}", translation("log.runtime.definition_write", path).resolve(), error)
            RuntimeError(RuntimeErrorCode.INTERNAL, path.toString(), detail = error.diagnosticSummary())
        }
    }

    /** 按依赖顺序回放 COMMAND 定义；单条失败只记录并计数，不阻塞其它定义。返回失败条数。 */
    private fun replayCommands(server: MinecraftServer): Int {
        val source = requireNotNull(server.createCommandSourceStack())
        var failures = 0
        for (definition in store.loadOrder()) {
            val command = (definition.source as? DefinitionSource.Command)?.command ?: continue
            if (!executeCommand(definition.id, source, command)) failures++
        }
        return failures
    }

    fun executeCommand(id: ResourceId, source: CommandSourceStack, command: String): Boolean {
        val operation = "runtime definition $id"
        val result = try {
            // 内部命令不能提前回调外层的 return run 或 execute store。
            val isolated = source.withCallback(CommandResultCallback.EMPTY)
            CommandPlatform.execute(command, isolated)
        } catch (error: CommandSyntaxException) {
            CommandFailureReporter.report(source, operation, command, error)
            return false
        } catch (error: RuntimeException) {
            CommandFailureReporter.report(source, operation, command, error)
            return false
        }
        if (result != 0) return true
        CommandFailureReporter.report(source, operation, command,
            LocalizedArgumentException(translation("error.runtime.definition_command_zero", id)))
        return false
    }

    private fun file(server: MinecraftServer): Path =
        server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("particledrawing").resolve("definitions.json")

    private const val REGISTERED_RECIPE = "registered_recipe"
    private const val SAVE_INTERVAL = 200
    private var lastReplayFailures = 0
}
