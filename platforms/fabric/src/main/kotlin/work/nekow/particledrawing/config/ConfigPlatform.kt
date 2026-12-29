package work.nekow.particledrawing.config

import net.fabricmc.loader.api.FabricLoader
import org.apache.logging.log4j.LogManager
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.function.Supplier

internal object ConfigPlatform {
    private val logger = LogManager.getLogger("ParticleDrawing")
    private val configDir get() = FabricLoader.getInstance().configDir
    private val server = Settings()
    private val client = Settings()

    fun serverBuilder(): ParticleConfigBuilder = Builder(server)
    fun clientBuilder(): ParticleConfigBuilder = Builder(client)

    fun loadClient() = load(client, "particledrawing-client.properties")
    fun loadServer(worldDir: Path? = null) = load(server, "particledrawing-server.properties", worldDir)

    private fun load(settings: Settings, name: String, worldDir: Path? = null) {
        // 初始化定义后才生成配置，确保写出所有缺省选项。
        ParticleDrawingConfig.SERVER
        val defaults = configDir.resolve(name)
        if (Files.notExists(defaults)) {
            try {
                Files.createDirectories(configDir)
                Files.newOutputStream(defaults).use { settings.defaults.store(it, "ParticleDrawing") }
            } catch (error: Exception) {
                logger.warn("Could not write ParticleDrawing config {}", defaults, error)
            }
        }
        val values = Properties()
        for (path in listOfNotNull(defaults, worldDir?.resolve("serverconfig")?.resolve(name))) {
            if (Files.notExists(path)) continue
            try {
                val file = Properties()
                Files.newInputStream(path).use(file::load)
                values.putAll(file)
            } catch (error: Exception) {
                logger.warn("Could not read ParticleDrawing config {}", path, error)
            }
        }
        settings.reload.forEach { it(values) }
    }

    private class Settings {
        val defaults = Properties()
        val reload = ArrayList<(Properties) -> Unit>()
    }

    private class Setting<T>(@Volatile var value: T) : Supplier<T> {
        override fun get(): T = value
    }

    private class Builder(private val settings: Settings) : ParticleConfigBuilder {
        private val sections = ArrayDeque<String>()
        override fun push(section: String) { sections.addLast(section) }
        override fun pop() { sections.removeLast() }
        override fun comment(text: String) = this

        override fun defineInRange(name: String, default: Int, min: Int, max: Int) =
            setting(name, default) { it.toIntOrNull()?.takeIf { value -> value in min..max } }

        override fun defineInRange(name: String, default: Double, min: Double, max: Double) =
            setting(name, default) { it.toDoubleOrNull()?.takeIf { value -> value in min..max } }

        override fun define(name: String, default: Boolean) =
            setting(name, default, String::toBooleanStrictOrNull)

        override fun defineChoice(name: String, default: String, values: List<String>) =
            setting(name, default) { it.takeIf(values::contains) }

        private fun <T : Any> setting(name: String, default: T, parse: (String) -> T?): Supplier<T> {
            val key = (sections + name).joinToString(".")
            settings.defaults.setProperty(key, default.toString())
            val value = Setting(default)
            settings.reload += { values -> value.value = values.getProperty(key)?.let(parse) ?: default }
            return value
        }
    }
}
