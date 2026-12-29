package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.CommandFormulaNames

import work.nekow.particledrawing.animation.recipe.ParticleBlockReader.Token
import work.nekow.particledrawing.animation.recipe.ParticleBlockReader.TokenSink
import work.nekow.particledrawing.api.ParticleEmitterPhases
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling

/** Authoring grammar for birth, fixed-tick simulation, and read-only frame presentation. */
object ParticleEmitterBlock {
    data class Plan(
        val burst: Boolean,
        val seedCount: Int,
        val rate: Int,
        val maxAlive: Int,
        val life: Int,
        val state: Map<String, Double>,
        val birth: Map<String, String>,
        val motion: Map<String, String>,
        val phases: ParticleEmitterPhases,
        val appearance: Map<String, String>,
        val dryRun: Boolean,
    ) {
        /** Compiles the parsed declaration into the same validated recipe used by the command. */
        fun toRecipe(): ParticleRecipe = ParticleRecipe(
            seeds = ParticleSampling.countSequence(seedCount), lifetime = life, rate = rate, maxAlive = maxAlive,
            state = state, birth = birth, motion = motion, phases = phases, visual = ParticleBlockLook.visual(appearance),
        ).also { it.validate() }
    }

    fun parse(body: String): Plan = parse(body, null)

    internal fun parse(body: String, tokens: TokenSink?): Plan {
        require(body.length <= 32_000) { "emitter block: body is too long" }
        return Parser(body, tokens).parse()
    }

    internal fun completion(text: String): Pair<Int, List<String>>? =
        ParticleBlockReader.complete(text) { suggest -> Parser(text, null, suggest).parse() }

    internal val visualOutputs = setOf(
        "pos", "pos.x", "pos.y", "pos.z", "color", "color.r", "color.g", "color.b", "color.a", "scale",
    )
    private val fixed = mapOf("sample.index" to "sample.ordinal")
    private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]{0,47}")
    private val randomCall = Regex("(?<![A-Za-z0-9_.])rand01\\s*\\(\\s*([0-9]+)\\s*\\)")

    private data class Assignment(val name: String, val source: String, val local: Boolean = false)
    private data class Emit(val burst: Boolean, val count: Int, val rate: Int, val max: Int)

    private class Parser(
        body: String, tokens: TokenSink?, private val suggest: ((Int, Collection<String>) -> Unit)? = null,
    ) : ParticleBlockReader(body, "emitter block", tokens) {
        private val appearance = linkedMapOf<String, String>()

        fun parse(): Plan {
            var emit: Emit? = null
            var life = 80
            val blocks = linkedMapOf<String, List<Assignment>>()
            val seen = hashSetOf<String>()
            expect("{")
            while (!take("}")) {
                val section = word()
                if (!seen.add(section)) fail("duplicate section '$section'")
                when (section) {
                    "emit" -> emit = when (val mode = word()) {
                        "burst" -> {
                            expect("count")
                            val count = number(ParticleRecipe.MAX_RATE)
                            Emit(true, count, count, count)
                        }
                        "stream" -> {
                            expect("rate")
                            val rate = number(ParticleRecipe.MAX_RATE)
                            expect("max")
                            Emit(false, 1, rate, number(ParticleRecipe.MAX_ALIVE))
                        }
                        else -> fail("expected 'burst' or 'stream', found '$mode'")
                    }
                    "life" -> {
                        life = number(ParticleRecipe.MAX_LIFETIME)
                        expect("ticks")
                    }
                    "init", "state", "tick", "frame", "look" -> blocks[section] = section(section)
                    else -> fail("unknown section '$section'")
                }
            }
            val dryRun = take("dryrun")
            if (!endOfInput()) fail("expected end of command")
            val launch = emit ?: fail("missing 'emit' section")
            val init = lower("init", blocks["init"].orEmpty(), fixed, visualOutputs)
            val stateNames = blocks["state"].orEmpty().mapTo(linkedSetOf()) { it.name }
            for (name in stateNames) if (name in init.userNames) fail("'$name' is already an init let")
            val state = lower("state", blocks["state"].orEmpty(), init.symbols, stateNames)
            val tick = lower("tick", blocks["tick"].orEmpty(), init.symbols, stateNames)
            val display = lower("look", blocks["look"].orEmpty(), init.symbols, ParticleBlockLook.dynamicFields)
            val frame = lower("frame", blocks["frame"].orEmpty(), init.symbols, visualOutputs)
            val fallback = linkedMapOf<String, String>()
            val frameLets = LinkedHashMap(display.lets)
            display.outputs["color"]?.let { formula ->
                if ("color" !in frame.outputs) {
                    val name = "__pd_look_rgb"
                    frameLets[name] = formula
                    for ((key, part) in listOf("color.r" to "x", "color.g" to "y", "color.b" to "z")) {
                        if (key !in frame.outputs) fallback[key] = "$name.$part"
                    }
                }
            }
            for ((key, target) in listOf("alpha" to "color.a", "scale" to "scale")) {
                display.outputs[key]?.let { if (target !in frame.outputs) fallback[target] = it }
            }
            val outputs = fallback + frame.outputs
            return Plan(launch.burst, launch.count, launch.rate, launch.max, life,
                stateNames.associateWith { 0.0 }, init.outputs + state.outputs, tick.outputs,
                ParticleEmitterPhases(init.lets, tick.lets, frameLets + frame.lets, outputs),
                appearance, dryRun)
        }

        private fun section(section: String): List<Assignment> {
            expect("{")
            val list = mutableListOf<Assignment>()
            val keys = hashSetOf<String>()
            val locals = hashSetOf<String>()
            while (!take("}")) {
                if (section == "look") {
                    suggest?.invoke(nextOffset(), (ParticleBlockLook.staticFields + ParticleBlockLook.dynamicFields + "let") - keys)
                }
                val local = section != "state" && take("let")
                val static = !local && section == "look" && peek() in ParticleBlockLook.staticFields
                val key = word(if (static) Token.KEYWORD else Token.VARIABLE)
                if (!(if (local) locals else keys).add(key)) fail("duplicate '$key' in $section")
                if (local || section == "state") {
                    if (!identifier.matches(key) || key.startsWith("__pd") ||
                        key == "let" || key in CommandFormulaNames.fixedConstants) fail("invalid identifier '$key'")
                }
                if (static) {
                    appearance[key] = ParticleBlockLook.read(this, key, suggest)
                } else {
                    expect("=")
                    list += Assignment(key, expression(), local)
                }
            }
            if ("texture" in appearance && "style" in appearance) fail("'texture' and 'style' cannot both appear in one look")
            return list
        }

        private data class Lowered(
            val lets: Map<String, String>, val outputs: Map<String, String>, val symbols: Map<String, String>,
            val userNames: Set<String>,
        )

        private fun lower(phase: String, items: List<Assignment>, scope: Map<String, String>, allowed: Set<String>): Lowered {
            val symbols = scope.toMutableMap()
            val lets = linkedMapOf<String, String>()
            val outputs = linkedMapOf<String, String>()
            val names = hashSetOf<String>()
            for ((key, source, local) in items) {
                val formula = randomCall.replace(ParticleComposition.expressionAliases(source, symbols)) { call ->
                    val channel = call.groupValues[1].toIntOrNull() ?: fail("rand01 channel must be in 0..2147483647")
                    "fract(sin((sample.ordinal+1)*12.9898+($channel+1)*78.233)*43758.5453)"
                }
                if (local) {
                    val id = "__pd_" + phase + "_" + lets.size
                    lets[id] = formula
                    symbols[key] = id
                    names += key
                } else {
                    if (key !in allowed) fail("'$key' is not writable in $phase")
                    outputs[key] = formula
                }
            }
            if (phase == "init" || phase == "frame") {
                for ((root, fields) in listOf("pos" to "xyz", "color" to "rgb")) {
                    if (root in outputs && fields.any { "$root.$it" in outputs }) {
                        fail("cannot mix '$root' with its component assignments in $phase")
                    }
                }
            }
            return Lowered(lets, outputs, symbols, names)
        }

        private fun number(max: Int): Int =
            word(Token.NUMBER).toIntOrNull()?.takeIf { it in 1..max } ?: fail("expected integer in 1..$max")
    }
}
