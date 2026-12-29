package work.nekow.particledrawing.config

import net.neoforged.neoforge.common.ModConfigSpec
import java.util.function.Supplier

internal object ConfigPlatform {
    private val server = ModConfigSpec.Builder()
    private val client = ModConfigSpec.Builder()

    fun serverBuilder(): ParticleConfigBuilder = Builder(server)
    fun clientBuilder(): ParticleConfigBuilder = Builder(client)

    val serverSpec: ModConfigSpec by lazy {
        ParticleDrawingConfig.SERVER
        server.build()
    }
    val clientSpec: ModConfigSpec by lazy {
        ParticleDrawingConfig.CLIENT
        client.build()
    }

    private class Builder(private val delegate: ModConfigSpec.Builder) : ParticleConfigBuilder {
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
