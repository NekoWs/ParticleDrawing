package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.math.Vec3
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
    fun largeComposeKeepsLetOrderAndClampsAnimatedAppearance() {
        val lets = (0 until 700).joinToString("\n") { i ->
            val previous = if (i == 0) "time.s" else "v${i - 1}"
            "let v$i = $previous + ${" ".repeat(36)}0.125;"
        }
        val plan = ParticleComposition.parse("""
            { $lets
              draw curve vec3(v699, sample.u, 0) render ribbon samples 2 {
                look { let tint = rgb(-0.2, sample.u, 1.4); color = tint; alpha = 1.2; }
              }
              life 40
            }
        """.trimIndent())
        val batch = plan.batches.single()
        assertEquals(40, plan.lifetime)
        assertEquals(2, batch.count)
        assertEquals(2, batch.strand)
        ParticleRecipe(ParticleSampling.count(batch.count), lets = batch.lets, motion = batch.outputs).validate()
        val recipe = expressions(batch)
        for (index in 0 until batch.count) {
            val out = evaluate(recipe, index, batch.count, 500.0)
            assertEquals(88.0, out.getValue("pos.x"))
            assertEquals(index.toDouble(), out.getValue("pos.y"))
            assertEquals(listOf(0.0, index.toDouble(), 1.0, 1.0), listOf("r", "g", "b", "a").map { out.getValue("color.$it") })
        }
    }

    @Test
    fun armillaryMatchesOriginalPositionAndLookAtEverySample() {
        val plan = ParticleComposition.parse(armillary)
        val batch = plan.batches.single()
        assertEquals(128, plan.lifetime)
        assertEquals(1458, batch.count)
        assertEquals(81, batch.strand)
        assertEquals("particledrawing:builtin/keyframe_glow", batch.look["texture"])
        val seeds = batch.resolveSeeds { error("Armillary does not use point sets") }
        val compiled = checkNotNull(batch.toRecipe(plan.lifetime, seeds))
        assertEquals(seeds.size, compiled.rate)
        assertEquals(81, compiled.strandSamples)
        assertEquals("particledrawing:builtin/keyframe_glow", compiled.visual.texture)
        assertTrue(compiled.visual.glowing)
        assertTrue(compiled.visual.additive)
        val recipe = RecipeExpressions(compiled)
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
    fun largeDrawsShareTheBurstBudgetWithoutAFixedBatchLimit() {
        val draw = "draw dot render points samples 1;"
        val source = "{ " + draw.repeat(40) +
            " repeat 1024 as ring { draw circle radius 3 render ribbon samples 1023 } }"
        val plan = ParticleComposition.parse(source)
        assertEquals(41, plan.batches.size)
        assertEquals(1_047_592, plan.batches.sumOf { it.count })
        assertEquals(1023, plan.batches.last().strand)
        assertEquals(ParticleComposition.MAX_SAMPLES, ParticleComposition.parse(
            "{ draw circle radius 3 render ribbon samples 1048576 }",
        ).batches.single().strand)
    }

    @Test
    fun invalidQuantitiesAndUnavailableGuideAreRejected() {
        for (source in listOf(
            "{ repeat 1025 as a { draw circle radius 3 render ribbon samples 1024 } }",
            "{ draw circle radius 3 render ribbon samples 1048576 draw dot render points samples 1 }",
            "{ along path count 3 as a { draw circle radius 3 render points samples 4 } }",
            "{ draw line radial from 0 to 1 render points samples 4 }",
            "{ draw path at (0) render points samples 1 }",
            "{ path circle radius 2 draw path at (0) render ribbon samples 2 }",
            "{ draw curve (vec3(1,2,3)) render points samples 1 seam duplicate }",
            "{ draw circle radius 3 render ribbon samples 1 }",
            "{ look { additive maybe }; draw circle radius 3 render ribbon samples 2 }",
            "{ draw circle radius 3 render points samples 4 look { style line texture pd:test } }",
        )) assertFailsWith<IllegalArgumentException>(source) { ParticleComposition.parse(source) }
    }

    @Test
    fun ribbonGlowInheritsAndOverridesAtEachDraw() {
        val line = "draw line from 0 0 0 to 1 0 0 render ribbon samples 3"
        fun blendModes(body: String): List<Pair<Boolean, Boolean>> {
            val plan = ParticleComposition.parse(body)
            return plan.batches.map { batch ->
                val recipe = checkNotNull(batch.toRecipe(plan.lifetime, batch.resolveSeeds { error(it) }))
                assertEquals(3, recipe.strandSamples)
                recipe.visual.glowing to recipe.visual.additive
            }
        }

        assertEquals(listOf(true to false, true to true, false to false), blendModes("""
            { look { glow normal; }
              $line;
              $line { look { glow additive; } }
              $line { look { glow none; } }
              burst instanced;
            }
        """.trimIndent()))
        assertEquals(listOf(true to true, true to false, true to false), blendModes("""
            { $line;
              $line { look { additive false; } }
              $line { look { additive false; glow additive; } }
            }
        """.trimIndent()))
        assertEquals(listOf(true to false, true to true, false to false), blendModes("""
            { look { glow additive; additive false; }
              $line;
              $line { look { glow additive; } }
              $line { look { glow none; } }
            }
        """.trimIndent()))
    }

    @Test
    fun bareAndGroupedCurvesCompileBeforeOffsetsAndRender() {
        for ((shape, formula) in listOf(
            "curve" to "vec3(sample.u * 4, 0, sample.index)",
            "curve" to "(vec3(sample.u * 4, 0, sample.index))",
            "curve" to "(vec3(sample.u * 2, 0, sample.index / 2)) * 2",
            "expr" to "vec3(sample.u * 4, 0, sample.index)",
        )) {
            val batch = ParticleComposition.parse("""
                { draw $shape $formula offset local.y (2 * sample.u) render ribbon samples 3 }
            """.trimIndent()).batches.single()
            assertEquals(3, batch.count)
            assertEquals(3, batch.strand)
            val recipe = expressions(batch)
            for (i in 0..2) {
                val output = evaluate(recipe, i, batch.count, 0.0)
                assertEquals(2.0 * i, output.getValue("pos.x"))
                assertEquals(i.toDouble(), output.getValue("pos.y"))
                assertEquals(i.toDouble(), output.getValue("pos.z"))
            }
        }
    }

    @Test
    fun figureSamplesUseSeedCoordinatesBeforePerCopyOffsets() {
        val batch = ParticleComposition.parse("""
            { repeat 2 as row {
                draw line from 1 0 0 to 5 0 0 offset local.y (4 * row.index + 2 * sample.u) render points samples 3
              } }
        """.trimIndent()).batches.single()
        assertEquals("line", batch.figure?.shape)
        assertEquals(6, batch.count)
        assertEquals(3, batch.samples)
        val recipe = expressions(batch)
        for (i in 0 until 6) {
            val seed = Vec3(1.0 + 2 * (i % 3), 0.0, 0.0)
            val output = evaluate(recipe, i, batch.count, 0.0, seed)
            assertEquals(seed.x, output.getValue("pos.x"))
            assertEquals((4 * (i / 3) + i % 3).toDouble(), output.getValue("pos.y"))
            assertEquals(0.0, output.getValue("pos.z"))
        }
    }

    @Test
    fun legacyFigureArgumentsKeepQuotedNumbersAndUnquotedPunctuation() {
        val (helix, text) = ParticleComposition.parse("""
            { draw helix radius "2" height 4 turns 1 render points samples 3;
              draw text text A,B render points samples 3 }
        """.trimIndent()).batches
        val helixPoints = checkNotNull(helix.figure).seeds(helix.samples, helix.count) { error("pointset not expected") }
            .map { it.position }
        assertEquals(listOf(2.0, -2.0, 2.0), helixPoints.map { it.x })
        assertEquals(listOf(-2.0, 0.0, 2.0), helixPoints.map { it.y })
        val textPoints = checkNotNull(text.figure).seeds(text.samples, text.count) { error("pointset not expected") }
            .map { it.position }
        assertTextPoints(listOf(13 to 11, -11 to -1, 1 to -7), 12.0, textPoints)
    }

    @Test
    fun composedTextUsesTheSameMultilineGlyphCoordinatesAsTheViewer() {
        val batch = ParticleComposition.parse("""
            { draw text text "A猫\n😀" render points samples 6 }
        """.trimIndent()).batches.single()
        val points = checkNotNull(batch.figure).seeds(batch.samples, batch.count) { error("pointset not expected") }
            .map { it.position }
        assertTextPoints(listOf(10 to 28, 14 to 20, 4 to 10, 14 to 4, -6 to -16, 4 to -24), 33.0, points)
        val blank = ParticleComposition.parse("""{ draw text text "\t \n" render points samples 1 }""").batches.single()
        assertFailsWith<IllegalArgumentException> {
            checkNotNull(blank.figure).seeds(blank.samples, blank.count) { error("pointset not expected") }
        }
    }

    private fun assertTextPoints(expected: List<Pair<Int, Int>>, divisor: Double, points: List<Vec3>) {
        assertEquals(expected.size, points.size)
        for ((target, point) in expected.zip(points)) {
            assertEquals(target.first / divisor, point.x, 1e-12)
            assertEquals(target.second / divisor, point.y, 1e-12)
            assertEquals(0.0, point.z)
        }
    }

    @Test
    fun shapeCompletionWorksInsideTheDrawStatement() {
        val prefix = "{ repeat 2 as ring { draw "
        val full = ParticleComposition.completion(prefix)
        assertEquals(prefix.length, full?.first)
        assertEquals(listOf("dot", "field", "line", "beam", "helix", "circle", "disc", "triangle", "hexagram", "rect",
            "sphere", "cuboid", "text", "sin", "expr", "pointset", "curve", "path", "grid"), full?.second)
        assertEquals(prefix.length to listOf("cuboid", "curve"), ParticleComposition.completion(prefix + "cu"))
        assertEquals(null, ParticleComposition.completion("{ draw"))
        assertEquals(null, ParticleComposition.completion("{ draw curve vec3("))
        val afterFormula = "{ draw curve vec3(0) "
        assertEquals(afterFormula.length to listOf("render"), ParticleComposition.completion(afterFormula + "r"))
        assertEquals(afterFormula.length to listOf("offset"), ParticleComposition.completion(afterFormula + "o"))
        assertEquals(afterFormula.length to listOf("where"), ParticleComposition.completion(afterFormula + "w"))
    }

    @Test
    fun adaptiveCurveKeepsOrderedParametersInBirthAppearanceAndMotion() {
        val plan = ParticleComposition.parse("""{
            let u0 = sample.u;
            draw curve polar(1, 2 * PI * u0 * u0, time.s) where (sample.index >= 1)
                render points max_gap 0.2 { look { color = rgb(sample.u, 0, 1); alpha = 0.5; } };
            life 20;
        }""")
        val batch = plan.batches.single()
        val seeds = batch.resolveSeeds { error("pointset not expected") }
        val parameters = seeds.map { it.u }
        assertEquals(20, plan.lifetime)
        assertEquals((1 until batch.samples).toList(), seeds.map { it.localIndex })
        assertEquals(1.0, parameters.last())
        assertTrue(parameters.zipWithNext().all { (a, b) ->
            a < b && 2 * PI * (b * b - a * a) < 0.2001
        })
        assertTrue(parameters.zipWithNext().map { (a, b) -> b - a }.distinct().size > 1)
        val recipe = checkNotNull(batch.toRecipe(plan.lifetime, seeds))
        assertEquals(20, recipe.lifetime)
        for (fast in listOf(false, true)) {
            val runtime = RecipeRuntime(recipe, burst = true, preferFast = fast)
            runtime.tick()
            assertEquals(seeds.size, runtime.particles.size)
            for ((particle, u) in runtime.particles.zip(parameters)) {
                assertEquals(cos(2 * PI * u * u), particle.x, 1e-9)
                assertEquals(sin(2 * PI * u * u), particle.z, 1e-9)
                assertEquals(u, particle.value("color.r"), 1e-9)
                assertEquals(0.5, particle.value("color.a"), 1e-9)
            }
            repeat(3) { runtime.tick() }
            assertTrue(runtime.particles.all { it.y > 0.0 })
            assertEquals(parameters, runtime.particles.map { it.seed.u })
        }
    }

    @Test
    fun adaptiveCopiesKeepTheirLocalIndexAndUseTheSameLayout() {
        val batch = batch("""{
            repeat 2 as row {
                draw expr vec3(8 * sample.u * sample.u, time.deltaTicks, 0)
                    offset local.z (row.index)
                    where (sample.index >= 1 && sample.u <= 0.5 && sample.pos.y == 1)
                    render points max_gap 0.25 { look { scale = sample.index; } }
            }
        }""")
        val seeds = batch.resolveSeeds { error("pointset not expected") }
        assertEquals(seeds, batch.copy().resolveSeeds { error("pointset not expected") })
        val runtime = runtime(batch)
        runtime.tick()
        val copies = runtime.particles.chunked(seeds.size / 2)
        assertEquals(copies[0].map { it.seed.u }, copies[1].map { it.seed.u })
        for ((copy, particles) in copies.withIndex()) for ((i, particle) in particles.withIndex()) {
            assertEquals(batch.samples * copy + i + 1, particle.seed.localIndex)
            assertEquals((i + 1).toDouble(), particle.value("scale"))
            assertEquals(copy.toDouble(), particle.z)
            assertEquals(1.0, particle.y)
        }
    }

    @Test
    fun adaptiveCurveRejectsInvalidGapAndNonContinuousInputs() {
        for (gap in listOf("0", "-1", "1e999", "0x1p2", "NaN")) {
            assertFailsWith<IllegalArgumentException> { batch("{ draw curve vec3(0) render points max_gap $gap }") }
        }
        val invalid = listOf(
            "sample.index", "sample.ordinal", "sample.count", "world.pos.x",
            "random()", "rand(1)", "rand01()", "math.random()", "math.rand(1)",
        )
        for (term in invalid) {
            assertFailsWith<IllegalArgumentException> {
                batch("{ repeat 2 as row { let v = $term; draw curve vec3(v,0,0) render points max_gap 0.2 } }")
            }
        }
        assertFailsWith<IllegalArgumentException> {
            batch("{ repeat 32769 as row { draw curve vec3(0) render points max_gap 1 } }")
        }
        assertFailsWith<IllegalArgumentException> {
            batch("{ repeat 32768 as row { draw curve vec3(sample.u,0,0) render points max_gap 0.5 } }")
        }
        val ribbon = batch("{ draw curve vec3(sample.u,0,0) render ribbon max_gap 0.25 }")
        assertEquals(33, ribbon.strand)
        val prefix = "{ draw curve vec3(0) render points "
        assertEquals(prefix.length to listOf("samples", "max_gap"), ParticleComposition.completion(prefix))
        assertEquals(prefix.length to listOf("max_gap"), ParticleComposition.completion(prefix + "ma"))
    }

    @Test
    fun copyDependentAdaptivePointsCanExceedThePerCurveLimitInAggregate() {
        val points = batch("{ repeat 2000 as row { draw curve vec3(row.count * 0, 0, 0) render points max_gap 1; } }")
        val seeds = points.resolveSeeds { error("pointset not expected") }
        assertEquals(66_000, seeds.size)
        assertEquals(0.0, seeds[65_967].u)
        assertEquals(1.0, seeds.last().u)
        assertEquals(32, seeds.last().localIndex)
        assertEquals(1999, seeds.last().member)
    }

    @Test
    fun cartesianAndDirectionalOffsetsKeepTheirOwnFrames() {
        val plan = ParticleComposition.parse("""
            { path circle radius (2);
              draw path at (0.25) offset local.x (3) offset local.radial (4) render points samples 1;
              draw circle radius (2) offset local.tangent (3) render points samples 3 }
        """.trimIndent())
        val point = evaluate(expressions(plan.batches[0]), 0, 1, 0.0)
        assertEquals(3.0, point.getValue("pos.x"), 1e-9)
        assertEquals(6.0, point.getValue("pos.z"), 1e-9)
        val circle = evaluate(expressions(plan.batches[1]), 1, 3, 0.0)
        assertEquals(-2.0, circle.getValue("pos.x"), 1e-9)
        assertEquals(-3.0, circle.getValue("pos.z"), 1e-9)
    }

    @Test
    fun conditionalRingBakesItsLocalMaskOnce() {
        val batch = batch("""{
            draw grid from -4 0 -4 to 4 0 4 step 0.2
                where (length(sample.pos) >= 2 && length(sample.pos) <= 4)
                render points { look { alpha = sample.u; } }
        }""")
        val seeds = batch.resolveSeeds { error("pointset not expected") }
        assertEquals(1681, batch.count)
        val expected = ParticleSampling.gridSequence(Vec3(-4.0, 0.0, -4.0), Vec3(4.0, 0.0, 4.0), 0.2)
            .filter { it.position.length() in 2.0..4.0 }
        assertEquals(expected, seeds)
        assertEquals(listOf(20, 55, 56), seeds.take(3).map { it.localIndex })
        val runtime = runtime(batch)
        runtime.tick()
        assertEquals(expected.map { it.position }, runtime.particles.map { it.position })
        for ((particle, seed) in runtime.particles.zip(seeds)) {
            assertEquals(seed.u, particle.value("color.a"), 1e-12)
        }
        assertEquals("true", runtime.recipe.where)
    }

    @Test
    fun filteredCurvesKeepTheirFirstFrameSelectionAndOriginalLocalMetadata() {
        val source = """{
            repeat 2 as row {
                let chosen = row.index + 1;
                draw curve vec3(sample.index + 10 * time.s, 0, 0)
                    offset local.y (10 * row.index)
                    where (sample.pos.x == chosen && sample.ordinal == sample.index)
                    render points samples 4 { look { alpha = sample.u; scale = sample.count; } }
            }
        }"""
        for (fast in listOf(false, true)) {
            val runtime = runtime(batch(source), fast)
            runtime.tick()
            assertEquals(listOf(1, 6), runtime.particles.map { it.seed.localIndex })
            assertEquals(listOf(Vec3(1.0, 0.0, 0.0), Vec3(2.0, 10.0, 0.0)), runtime.particles.map { it.position })
            for (step in 1..5) runtime.tick()
            assertEquals(listOf(1, 6), runtime.particles.map { it.seed.localIndex })
            assertTrue(runtime.particles.first().x > 2.0) // the rejected samples have not been swapped in
            val (first, second) = runtime.particles
            assertEquals(1 / 3.0, first.value("color.a"), 1e-12)
            assertEquals(2 / 3.0, second.value("color.a"), 1e-12)
            assertEquals(4.0, first.value("scale"))
        }
    }

    @Test
    fun gridNativeCardinalityOrderAndSparseSelectionsStayProcedural() {
        val regular = batch("{ draw grid from 0 0 0 to 0.7 1 1 step 0.5 render points }")
        val actual = regular.resolveSeeds { error("pointset not expected") }
        assertTrue(actual is ProceduralSamples.Grid)
        assertEquals(18, actual.size)
        assertEquals(listOf(Vec3.ZERO, Vec3(0.5, 0.0, 0.0), Vec3(0.0, 0.5, 0.0)),
            actual.take(3).map { it.position })
        assertEquals(Vec3(0.5, 1.0, 1.0), actual.last().position)

        val sparse = batch("""{
            draw grid from 0 0 0 to 100000 0 0 step 1
                where (sample.index == 0 || sample.index == 7 || sample.index == 8 || sample.index == 65536 || sample.index == 100000)
                render points
        }""")
        val sparseSeeds = sparse.resolveSeeds { error("pointset not expected") }
        assertTrue(sparseSeeds is ProceduralSamples.Selection)
        val expected = listOf(0, 7, 8, 65536, 100000)
        assertEquals(expected, sparseSeeds.map { it.localIndex })
        val mask = checkNotNull(sparseSeeds.mask())
        assertEquals(12501, mask.size)
        assertEquals(sparseSeeds, ProceduralSamples.Selection.fromMask(sparseSeeds.source, sparse.count, expected.size, mask))
        val badTail = mask.clone().also { it[it.lastIndex] = (it.last().toInt() or 0x80).toByte() }
        assertFailsWith<IllegalArgumentException> {
            ProceduralSamples.Selection.fromMask(sparseSeeds.source, sparse.count, expected.size + 1, badTail)
        }
    }

    @Test
    fun pointsetFilterReadsBeforePlacementAndEmptyResultsAreValid() {
        val points = listOf(Vec3(1.0, 0.0, 0.0), Vec3(2.0, 0.0, 0.0), Vec3(3.0, 0.0, 0.0))
        val (filtered, empty) = ParticleComposition.parse("""{
            transform rotate_y(time.s);
            draw pointset cloud offset local.x (10) where (sample.pos.x == 2) render points samples 3;
            draw dot where (false) render points samples 1
        }""").batches
        assertEquals(listOf(1), filtered.resolveSeeds { name -> assertEquals("cloud", name); points }.map { it.localIndex })
        assertTrue(empty.resolveSeeds { error("pointset not expected") }.isEmpty())
    }

    @Test
    fun illegalWhereAndGridArgumentsFailClearly() {
        for (draw in listOf(
            "draw line from 0 0 0 to 4 0 0 where (true) render ribbon samples 3",
            "draw grid from 0 0 0 to 1 0 0 step 1 render ribbon",
            "draw grid from 0 0 0 to 1 0 0 step 1 render points samples 2",
            "draw grid from 1 0 0 to 0 0 0 step 1 render points",
            "draw grid from 0 0 0 to 1 0 0 step 0 render points",
            "draw grid from 0 0 0 to 1048576 0 0 step 1 where (false) render points",
        )) assertFailsWith<IllegalArgumentException>(draw) { batch("{ $draw }") }
        for (predicate in listOf("time.ms > 0", "clock > 0", "rand() > 0", "world.blockLight > 0", "i > 0", "seed.pos.x", "1 / 0", "vec3(1)", "vec3(1,0,0)", "sqrt(-1)")) {
            val b = batch("{ let clock = time.s; draw dot where ($predicate) render points samples 1 }")
            assertFailsWith<IllegalArgumentException>(predicate) { b.resolveSeeds { error("pointset not expected") } }
        }
    }

    @Test
    fun invalidOutputIsIsolatedAndTheNextFinitePositionRecovers() {
        val batch = batch("""{
            let bad = pow(-0.01, 2.2);
            draw curve vec3(pow(sample.index - 0.01 + time.s, 2.2), 0, 0) render points samples 2 {
                look { color = rgb(bad, exp(1000), -exp(1000)); alpha = acos(2); scale = exp(1000); }
            }
        }""")
        for (fast in listOf(false, true)) {
            val runtime = runtime(batch, fast)
            runtime.tick()
            val (invalid, valid) = runtime.particles
            assertTrue(invalid.x.isNaN())
            assertTrue(valid.x.isFinite())
            for (particle in runtime.particles) {
                assertEquals(0.0, particle.value("color.r"))
                assertEquals(1.0, particle.value("color.g"))
                assertEquals(0.0, particle.value("color.b"))
                assertEquals(0.0, particle.value("color.a"))
                assertEquals(Float.MAX_VALUE.toDouble(), particle.value("scale"))
            }
            runtime.tick()
            assertEquals(listOf(0L, 1L), runtime.particles.map { it.index })
            assertTrue(invalid.x.isFinite())
        }
    }

    private fun batch(source: String) = ParticleComposition.parse(source).batches.single()

    private fun runtime(batch: ParticleComposition.Batch, fast: Boolean = true): RecipeRuntime {
        val seeds = batch.resolveSeeds { error("pointset not expected") }
        val recipe = ParticleRecipe(seeds, rate = seeds.size, maxAlive = seeds.size, lets = batch.lets, birth = batch.outputs, motion = batch.outputs)
        recipe.validate()
        return RecipeRuntime(recipe, burst = true, preferFast = fast)
    }

    private fun expressions(batch: ParticleComposition.Batch) = RecipeExpressions(
        ParticleRecipe(ParticleSampling.count(batch.count), lets = batch.lets, birth = batch.outputs, motion = batch.outputs),
    )

    private fun evaluate(recipe: RecipeExpressions, index: Int, count: Int, ms: Double, seed: Vec3 = Vec3.ZERO): Map<String, Double> {
        recipe.prepare(emptyMap(), index.toDouble(), count.toDouble(), index.toDouble() / maxOf(1, count - 1),
            ms, 1.0, 0.0, 128.0, 0.0, 0.0, 0.0, 0.0, seed.x, seed.y, seed.z, emptyMap())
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
