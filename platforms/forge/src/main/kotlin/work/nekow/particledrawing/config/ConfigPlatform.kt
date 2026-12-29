package work.nekow.particledrawing.config

import net.minecraftforge.common.ForgeConfigSpec
import java.util.function.Supplier

internal object ConfigPlatform {
    private val server = ForgeConfigSpec.Builder()
    private val client = ForgeConfigSpec.Builder()

    fun serverBuilder(): ParticleConfigBuilder = Builder(server)
    fun clientBuilder(): ParticleConfigBuilder = Builder(client)

    val serverSpec: ForgeConfigSpec by lazy {
        ParticleDrawingConfig.SERVER
        server.build()
    }
    val clientSpec: ForgeConfigSpec by lazy {
        ParticleDrawingConfig.CLIENT
        client.build()
    }

    private class Builder(private val delegate: ForgeConfigSpec.Builder) : ParticleConfigBuilder {
        override fun push(section: String) { delegate.push(section) }
        override fun pop() { delegate.pop() }
        override fun comment(text: String) = apply { delegate.comment(text) }
        override fun defineInRange(name: String, default: Int, min: Int, max: Int): Supplier<Int> =
            delegate.defineInRange(name, default, min, max)
        override fun defineInRange(name: String, default: Double, min: Double, max: Double): Supplier<Double> =
            delegate.defineInRange(name, default, min, max)
        override fun define(name: String, default: Boolean): Supplier<Boolean> = delegate.define(name, default)
        override fun defineChoice(name: String, default: String, values: List<String>): Supplier<String> =
            delegate.defineInList(name, default, values)
    }
}
