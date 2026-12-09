package work.nekow.particledrawing

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import work.nekow.particledrawing.animation.recipe.ParticleBlockReader
import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CommandParityTest {
    // Mirrored in ParticleViewer. Positions are relative to the command anchor.
    private val cases = checkNotNull(javaClass.getResourceAsStream("/command-parity.json"))
        .bufferedReader(Charsets.UTF_8).use { reader ->
            JsonParser.parseReader(reader).asJsonArray.map { it.asJsonObject }
        }

    @Test
    fun composeAcceptsAndEvaluatesTheSharedCases() {
        for (case in cases.filter { it["kind"].asString == "compose" }) {
            val id = case["id"].asString
            val source = case["source"].asString
            when (val rejection = case["reject"]?.asString) {
                "reservedName" -> {
                    val failure = assertFailsWith<ParticleBlockReader.ParseFailure>(id) { ParticleComposition.parse(source) }
                    val name = id.removePrefix("compose-let-")
                    assertTrue(failure.message.orEmpty().contains("invalid composition identifier '$name'"), "$id: ${failure.message}")
                }
                null -> {
                    val plan = ParticleComposition.parse(source)
                    val batch = plan.batches.single()
                    val recipe = ParticleRecipe(
                        ParticleSampling.countSequence(batch.count),
                        lifetime = plan.lifetime,
                        lets = batch.lets,
                        motion = batch.outputs,
                    )
                    assertPosition(case, recipe, birth = false)
                }
                else -> error("$id: unknown rejection '$rejection'")
            }
        }
    }

    @Test
    fun legacyEmitterValidatesLetNamesAndEvaluatesTheSharedCases() {
        for (case in cases.filter { it["kind"].asString == "emitter" }) {
            val id = case["id"].asString
            val name = case["letName"].asString
            // The full legacy command is a host command; test its fixed fixture shape
            // at the shared recipe boundary rather than depending on a Minecraft instance.
            val (letName, value, output) = checkNotNull(legacyFixture.matchEntire(case["source"].asString)) {
                "$id: malformed legacy emitter fixture"
            }.destructured
            assertEquals(name, letName, id)
            val recipe = ParticleRecipe(
                ParticleSampling.countSequence(1),
                lifetime = 20,
                lets = mapOf(letName to value),
                birth = mapOf("pos.x" to output),
                motion = mapOf("pos.x" to output),
            )
            when (val rejection = case["reject"]?.asString) {
                "reservedName" -> {
                    val failure = assertFailsWith<LocalizedArgumentException>(id) { RecipeExpressions(recipe) }
                    assertEquals("particledrawing.error.expression.reserved_name", failure.text.key, id)
                    assertEquals(listOf("let", name), failure.text.arguments, id)
                }
                null -> assertPosition(case, recipe, birth = true)
                else -> error("$id: unknown rejection '$rejection'")
            }
        }
    }

    private fun assertPosition(case: JsonObject, recipe: ParticleRecipe, birth: Boolean) {
        val expressions = RecipeExpressions(recipe)
        expressions.prepare(
            emptyMap(), 0.0, recipe.seeds.size.toDouble(), 0.0, 0.0, 1.0,
            0.0, recipe.lifetime.toDouble(), 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, emptyMap(),
        )
        val output = expressions.evaluateInto(if (birth) expressions.birth else expressions.motion, linkedMapOf())
        val expected = case["expected"].asJsonArray
        for ((index, axis) in "xyz".withIndex()) {
            val channel = "pos.$axis"
            assertEquals(expected[index].asDouble, output[channel] ?: 0.0, 1e-12, "${case["id"].asString}: $channel")
        }
    }

    private companion object {
        val legacyFixture = Regex(
            """pdraw particle emitter parity at ~ ~ ~ sample count 1 let \{ (\w+) = ([^;]+); } both \{ pos\.x = ([^;]+); } life 20 burst instanced""",
        )
    }
}
