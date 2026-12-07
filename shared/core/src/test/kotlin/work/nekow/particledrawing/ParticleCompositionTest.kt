package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ParticleCompositionTest {
    @Test
    fun armillaryMatchesOriginalPositionAndLookAtEverySample() {
        val plan = ParticleComposition.parse(armillary)
        val batch = plan.batches.single()
        assertEquals(128, plan.lifetime)
        assertEquals(1458, batch.count)
        assertEquals(81, batch.strand)
        assertEquals("particledrawing:builtin/keyframe_glow", batch.look["texture"])
        val recipe = expressions(batch)
        for (ms in listOf(0.0, 310.0, 1430.0, 6180.0)) {
            val t = ms / 1000
            for (i in 0 until batch.count) {
                val ring = i / 243
                val rail = i / 81 % 3 - 1
                val u = i % 81 / 80.0
                val radius = (2.30 + 0.62 * ring) * (0.69 + 0.31 * smooth(0.10, 1.20, t))
                val tilt = 0.31 + 0.41 * ring + 0.20 * sin(0.76 * t + ring)
                val yaw = t * (if (ring % 2 == 0) -0.33 else 0.40) + 1.10 * ring
                val theta = 2 * PI * u
                val radial = radius + 0.095 * rail
                val x0 = radial * cos(theta)
                val y0 = 0.083 * rail
                val z0 = radial * sin(theta)
                val z1 = y0 * sin(tilt) + z0 * cos(tilt)
                val heat = (0.5 + 0.5 * cos(2 * PI * (3 * u - 0.64 * t) + ring)).pow(10)
                val expected = mapOf(
                    "pos.x" to x0 * cos(yaw) + z1 * sin(yaw),
                    "pos.y" to y0 * cos(tilt) - z0 * sin(tilt),
                    "pos.z" to z1 * cos(yaw) - x0 * sin(yaw),
                    "color.r" to lerp(0.53 + 0.47 * ring / 5, 0.87, 0.57 * heat),
                    "color.g" to lerp(0.32 + 0.53 * ring / 5, 0.98, 0.57 * heat),
                    "color.b" to lerp(1 - 0.51 * ring / 5, 1.0, 0.57 * heat),
                    "color.a" to smooth(0.10, 0.68, t) * (1 - smooth(5.64, 6.34, t)) *
                        (if (rail == 0) 0.34 + 0.58 * heat else 0.17 + 0.32 * heat),
                    "scale" to if (rail == 0) 1.0 else 0.64,
                )
                val output = evaluate(recipe, i, batch.count, ms)
                for ((field, value) in expected) {
                    assertEquals(value, output.getValue(field), 1e-9, "$field sample $i, time $ms")
                }
            }
        }
        val edited = ParticleComposition.parse(armillary.replace("repeat 6 as ring", "repeat 8 as ring")
            .replace("repeat 3 as rail", "repeat 5 as rail")).batches.single()
        assertEquals(3240, edited.count)
        assertEquals(81, edited.strand)
        assertEquals(1.0, evaluate(expressions(edited), (7 * 5 + 2) * 81, edited.count, 1000.0).getValue("scale"))
    }

    @Test
    fun pathAttachmentsKeepPerMarkProgressAndIndependentStrands() {
        val plan = ParticleComposition.parse("""
            {
              repeat 2 as ring {
                let radius = 2 + ring.index;
                path circle radius (radius)
                along path count 4 as mark {
                  let reach = mark.index == 0 ? 0.5 : 0.25;
                  draw line radial from 0 to (reach)
                    offset local.tangent (sample.u * 0.125)
                    render ribbon samples 5
                  look { color = vec3(mark.u, sample.u, ring.u); }
                }
                draw curve (vec3(0, time.s, radius)) render points samples 1
              }
            } dryrun
        """.trimIndent())
        assertTrue(plan.dryRun)
        assertEquals(listOf(40, 2), plan.batches.map { it.count })
        val (ticks, stars) = plan.batches
        assertEquals(5, ticks.strand)
        val recipe = expressions(ticks)
        val firstTip = evaluate(recipe, 4, ticks.count, 0.0)
        assertEquals(2.5, firstTip.getValue("pos.x"))
        assertEquals(0.125, firstTip.getValue("pos.z"))
        val secondRoot = evaluate(recipe, 5, ticks.count, 0.0)
        assertEquals(0.0, secondRoot.getValue("pos.x"), 1e-9)
        assertEquals(2.0, secondRoot.getValue("pos.z"))
        assertEquals(0.25, secondRoot.getValue("color.r"))
        assertEquals(0.0, secondRoot.getValue("color.g"))
        assertEquals(3.0, evaluate(recipe, 20, ticks.count, 0.0).getValue("pos.x"))
        assertEquals(1.0, evaluate(expressions(stars), 1, stars.count, 1000.0).getValue("pos.y"))
    }

    @Test
    fun directPathDrawsUseNearestGuideUnwrappedTurnsAndScopedLooks() {
        val plan = ParticleComposition.parse("""
            {
              path circle radius 100;
              look { color = rgb(0.2,0.4,0.6); alpha = 0.8; texture example:beam; }
              repeat 2 as ring {
                path circle plane xy radius (ring.index + 2);
                transform rotate_y(PI/2);
                draw path at (time.s + 1) offset local.normal 1 render points samples 1 {
                  look { alpha = 0.2; }
                }
                draw path from (1.25) to (-0.25) render ribbon samples 5 {
                  look { color = rgb(sample.u, (path.u + 0.25)/1.5, 0.9); size 0.4; }
                }
              }
            }
        """.trimIndent())
        val (star, tail) = plan.batches
        assertEquals(listOf(2, 10), plan.batches.map { it.count })
        assertEquals(listOf(0, 5), plan.batches.map { it.strand })
        val point = evaluate(expressions(star), 1, 2, 250.0)
        assertEquals(1.0, point.getValue("pos.x"), 1e-10)
        assertEquals(3.0, point.getValue("pos.y"), 1e-10)
        assertEquals(0.2, point.getValue("color.r"))
        assertEquals(0.2, point.getValue("color.a"))
        val batch = expressions(tail)
        val angles = listOf(1.25, 0.875, 0.5, 0.125, -0.25)
        for (i in 0 until 10) {
            val pointOnTail = evaluate(batch, i, 10, 0.0)
            val turn = angles[i % 5]
            val radius = (2 + i / 5).toDouble()
            assertEquals(radius * sin(2 * PI * turn), pointOnTail.getValue("pos.y"), 1e-10)
            assertEquals(-radius * cos(2 * PI * turn), pointOnTail.getValue("pos.z"), 1e-10)
            assertEquals(i % 5 / 4.0, pointOnTail.getValue("color.r"))
            assertEquals((turn + 0.25) / 1.5, pointOnTail.getValue("color.g"), 1e-10)
            assertEquals(0.8, pointOnTail.getValue("color.a"))
        }
        assertEquals("example:beam", tail.look["texture"])
        assertEquals("0.4", tail.look["size"])
    }

    @Test
    fun invalidQuantitiesAndUnavailableGuideAreRejected() {
        for (source in listOf(
            "{ repeat 33 as a { draw circle radius 3 render ribbon samples 256 } }",
            "{ along path count 3 as a { draw circle radius 3 render points samples 4 } }",
            "{ draw line radial from 0 to 1 render points samples 4 }",
            "{ draw path at (0) render points samples 1 }",
            "{ path circle radius 2 draw path at (0) render ribbon samples 2 }",
            "{ draw curve (vec3(1,2,3)) render points samples 1 seam duplicate }",
            "{ draw circle radius 3 render ribbon samples 1 }",
            "{ draw circle radius 3 render points samples 4 look { style line texture pd:test } }",
        )) assertFailsWith<IllegalArgumentException>(source) { ParticleComposition.parse(source) }
    }

    private fun expressions(batch: ParticleComposition.Batch) = RecipeExpressions(
        ParticleRecipe(ParticleSampling.count(batch.count), lets = batch.lets, birth = batch.outputs, motion = batch.outputs),
    )

    private fun evaluate(recipe: RecipeExpressions, index: Int, count: Int, ms: Double): Map<String, Double> {
        recipe.prepare(emptyMap(), index.toDouble(), count.toDouble(), index.toDouble() / maxOf(1, count - 1),
            ms, 1.0, 0.0, 128.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, emptyMap())
        return recipe.evaluateInto(recipe.birth, linkedMapOf())
    }

    private fun smooth(a: Double, b: Double, x: Double): Double {
        val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    private fun lerp(a: Double, b: Double, u: Double) = a + (b - a) * u

    private val armillary = """
        {
          let sec = time.ms / 1000;
          let grow = 0.69 + 0.31 * smoothstep(0.10, 1.20, sec);
          let fade = smoothstep(0.10, 0.68, sec) * (1 - smoothstep(5.64, 6.34, sec));

          repeat 6 as ring {
            let k = ring.index;
            let radius = (2.30 + 0.62 * k) * grow;
            let tilt = 0.31 + 0.41 * k + 0.20 * sin(0.76 * sec + k);
            let yaw = sec * (k % 2 == 0 ? -0.33 : 0.40) + 1.10 * k;
            let base = mix(rgb(0.53, 0.32, 1), rgb(1, 0.85, 0.49), ring.u);
            transform rotate_x(tilt), then rotate_y(yaw)

            repeat 3 as rail {
              let side = rail.index - (rail.count - 1) / 2;
              let center = side == 0;
              draw circle plane xz radius (radius + 0.095 * side)
                offset local.y (0.083 * side)
                render ribbon samples 81 seam duplicate
              look {
                let hot = pow(0.5 + 0.5 * cos(2 * PI * (3 * sample.u - 0.64 * sec) + k), 10);
                color = mix(base, rgb(0.87, 0.98, 1), 0.57 * hot);
                alpha = fade * (center ? 0.34 + 0.58 * hot : 0.17 + 0.32 * hot);
                scale = center ? 1 : 0.64;
                texture particledrawing:builtin/keyframe_glow
                size 0.270
                glow additive
              }
            }
          }
          life 128
          burst instanced
        }
    """.trimIndent()
}
