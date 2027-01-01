package work.nekow.particledrawing.selftest

import com.mojang.brigadier.StringReader
import com.mojang.brigadier.suggestion.Suggestions
import io.netty.buffer.Unpooled
import net.minecraft.commands.CommandSource
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.command.CommandPlatform
import work.nekow.particledrawing.animation.morph.MorphOptions
import work.nekow.particledrawing.animation.morph.MorphParticle
import work.nekow.particledrawing.animation.morph.MorphRuntime
import work.nekow.particledrawing.animation.morph.MorphSlot
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import work.nekow.particledrawing.api.CurveChannel
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.api.ParticleForceFields
import work.nekow.particledrawing.api.ParticleManager
import work.nekow.particledrawing.api.ParticleRuntime
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.api.ParticleStyle
import work.nekow.particledrawing.command.CommandParticleGroups
import work.nekow.particledrawing.api.PointSets
import work.nekow.particledrawing.command.v2.ProgramTemplates
import work.nekow.particledrawing.command.CommandParticleRecipes
import work.nekow.particledrawing.command.CommandPreview
import work.nekow.particledrawing.command.help.HelpCommands
import work.nekow.particledrawing.core.runtime.RuntimeDefinitions
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.server.AnimationScheduler
import work.nekow.particledrawing.api.SourceLaunch
import work.nekow.particledrawing.api.ParticleRecipeMode
import work.nekow.particledrawing.core.server.ServerParticleSources
import work.nekow.particledrawing.core.server.ServerEntityParticleEffects
import work.nekow.particledrawing.core.server.ServerRecipeWorld
import work.nekow.particledrawing.api.EntityParticleEffects
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.PlatformCompat
import work.nekow.particledrawing.light.LightFalloff
import work.nekow.particledrawing.light.LightMath
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.runtime.EventFilter
import java.util.Locale
import net.minecraft.network.FriendlyByteBuf
import work.nekow.particledrawing.core.network.ParticleRecipePayload
import work.nekow.particledrawing.core.network.RecipeOperation
import java.util.UUID

/**
 * 服务端运行时自检：在真实 Minecraft 服务端上跑一遍对外 API 契约。
 *
 * 为什么需要它：26.x 的 GameTest 改成了数据驱动、不再有注解 API，三端只有 1.21.1 能写
 * 注解式 GameTest。于是 CI 里 `runGameTestServer` 的「All N required tests passed」
 * 在 26.2/26.3 上只统计到框架自带的那一个测试，看起来通过、实际没验证任何东西。
 *
 * 这个自检用同一份 Kotlin 代码在三端跑，断言射灯的创建、形状、转向/聚焦缓动、形状热更与移除，
 * 以及光照数学和语言表。命令用例直接交给游戏的命令分发器，覆盖绘制、编排、发射器与模板。
 * 只有传 `-Dpd.selftest=1` 时才执行，通过时打印 `[PD-SELFTEST] PASS`，失败时打印带原因的
 * FAIL，CI 依据该标记判定。
 */
object RuntimeSelfTest {

    private data class ComposeParityCase(
        val raw: String,
        val interpreterFallback: Long,
        val strands: List<Int>,
        val frames: List<ComposeParityFrame>,
    )

    private data class ComposeParityFrame(val tick: Int, val vertices: List<DoubleArray>)

    private const val MARK = "[PD-SELFTEST]"
    @JvmStatic
    fun onServerStarted(server: net.minecraft.server.MinecraftServer) {
        if (System.getProperty("pd.selftest") == null) return
        val failures = ArrayList<String>()
        var checks = 0

        fun check(name: String, body: () -> Boolean) {
            checks++
            val ok = try {
                body()
            } catch (error: Exception) {
                failures += "$name 抛异常: ${error.javaClass.simpleName}: ${error.message}"
                false
            }
            if (!ok && failures.none { it.startsWith(name) }) failures += name
        }

        try {
            // 与 RuntimeEventHooks 同监听 ServerStartedEvent；事件总线不保证跨类顺序，
            // 自检必须先幂等初始化运行时，否则快照/守卫/指标会因 server 尚未绑定而失败。
            work.nekow.particledrawing.core.runtime.RuntimeServer.onServerStarted(server)
            val level = server.overworld()
            val manager = ParticleManager.of(level)
            check("命名空间预算独立计入组、预订、延迟出生和发射器") {
                ParticleBudgetSelfTest.verify(level)
                true
            }

            val lamp = manager.create()
                .position(0.0, level.seaLevel + 4.0, 0.0)
                .spotlight(12.0, 35.0, 20.0, 1.5)
                .lightDirection(25.0, -35.0)
                .lightOnly(true)
                .spawn()
            check("射灯可创建") { lamp != null }

            if (lamp != null) {
                val expected = LightShape.spot(12.0, 35.0, 20.0, 1.5)
                    .withDirection(25.0, -35.0)
                check("形状与朝向落库") { lamp.lightShape() == expected }

                lamp.lightDirection(70.0, -45.0, 20, EasingType.EASE_IN_OUT)
                    .lightFocus(24.0, 20, EasingType.EASE_OUT)
                val turned = LightShape.spot(12.0, 24.0, 0.0, 1.5).withDirection(70.0, -45.0)
                check("转向与聚焦的目标值") { lamp.lightShape() == turned }

                val falloff = LightShape.spot(12.0, 24.0).withFalloff(LightFalloff.SMOOTH)
                lamp.lightShape(falloff)
                check("形状热更") { lamp.lightShape() == falloff }

                lamp.remove()
                check("移除后离开服务端引擎") { lamp.data() == null }
            }

            // 光照数学：轴线满亮、背面不收光、外锥外为零
            val spot = LightShape.spot(10.0, 30.0, 15.0)
            val (dx, dy, dz) = spot.direction()
            val axisHit = LightMath.contribution(
                work.nekow.particledrawing.light.LightEmission(
                    0.0, 0.0, 0.0, luminance = 15.0, range = 10.0,
                    dirX = dx, dirY = dy, dirZ = dz,
                    innerCos = spot.innerCos(), outerCos = spot.outerCos(),
                ),
                0.0, -3.0, 0.0,
            )
            check("轴线方向有光") { axisHit > 0.0 }
            check("背面无光") {
                LightMath.contribution(
                    work.nekow.particledrawing.light.LightEmission(
                        0.0, 0.0, 0.0, luminance = 15.0, range = 10.0,
                        dirX = dx, dirY = dy, dirZ = dz,
                        innerCos = spot.innerCos(), outerCos = spot.outerCos(),
                    ),
                    0.0, 3.0, 0.0,
                ) == 0.0
            }

            // 语言表：中英都能解析出非空文案
            val text = work.nekow.particledrawing.i18n.translation("command.animation.empty")
            check("中文文案可解析") { text.resolve(Locale.SIMPLIFIED_CHINESE).isNotBlank() }
            check("英文文案可解析") { text.resolve(Locale.ENGLISH).isNotBlank() }

            val source = requireNotNull(server.createCommandSourceStack())
            val dimension = work.nekow.particledrawing.util.ParticleUtils.dimensionUUID(level)

            fun run(command: String, commandSource: net.minecraft.commands.CommandSourceStack = source): Int = try {
                CommandPlatform.execute(command, commandSource)
            } catch (_: com.mojang.brigadier.exceptions.CommandSyntaxException) {
                0
            }

            fun capture(feedback: MutableList<Component>) = source.withSource(object : CommandSource {
                override fun sendSystemMessage(message: Component) { feedback += message }
                override fun acceptsSuccess() = true
                override fun acceptsFailure() = true
                override fun shouldInformAdmins() = false
            })

            fun suggest(command: String): List<String> = CommandPlatform.suggestions(command, source).join().list.map { it.text }

            check("Long command preview survives the Minecraft suggestion packet codec") {
                val length = 9_000
                val preview = CommandPreview(
                    List(length) { CommandPreview.Span(it, it + 1, CommandPreview.Kind.NUMBER) },
                    message = Component.literal("preview"), usageStart = length,
                )
                val packet = ClientboundCommandSuggestionsPacket(1, preview.attach(Suggestions.empty().join(), length))
                val marker = SuggestionPacket.roundTrip(server, packet).list.single(CommandPreview::isMarker)
                CommandPreview.decode(marker, length) == preview
            }

            check("Composed draw command with ribbon batches and path attachments") {
                val root = "pdraw particle compose compose_check at ~ ~7 ~"
                val rings = "repeat 6 as ring { let r = 2 + ring.index; transform rotate_x(0.25), then rotate_y(time.s); " +
                    "repeat 3 as rail { draw circle radius (r + 0.095*(rail.index-1)) offset local.y (0.083*(rail.index-1)) " +
                    "render ribbon samples 81 seam duplicate look { texture particledrawing:builtin/keyframe_glow size 0.27 } } }"
                val marks = "path circle radius 4 along path count 4 as mark { " +
                    "draw line radial from 0 to (mark.index==0?0.5:0.25) offset local.tangent (0.1*sample.u) render ribbon samples 5 }"
                val name = "compose_check"
                val extra = "$name.2"
                try {
                    if (run("$root { $rings $marks life 128 } dryrun") != 2 ||
                        CommandParticleRecipes.find(dimension, name) != null ||
                        run("$root { $rings $marks life 128 }") != 2
                    ) return@check false
                    val shell = CommandParticleRecipes.get(dimension, name)
                    val ticks = CommandParticleRecipes.get(dimension, extra)
                    if (shell.recipe.seeds.size != 1458 || shell.recipe.strandSamples != 81 || shell.recipe.lifetime != 128 ||
                        ticks.recipe.seeds.size != 20 || ticks.recipe.strandSamples != 5 ||
                        shell.activeHandles().size != 1 || ticks.activeHandles().size != 1
                    ) return@check false
                    val engine = work.nekow.particledrawing.animation.recipe.RecipeRuntime(ticks.recipe, burst = true)
                    engine.tick()
                    if (engine.particles.size != 20 ||
                        kotlin.math.abs(engine.particles.first().x - 4.0) > 1e-8 ||
                        kotlin.math.abs(engine.particles[5].z - 4.0) > 1e-8
                    ) return@check false
                    if (run("$root { $rings draw curve (missing_formula) render points samples 1 }") != 0 ||
                        CommandParticleRecipes.get(dimension, extra) !== ticks
                    ) return@check false
                    run("$root { $rings }") == 1 && CommandParticleRecipes.find(dimension, extra) == null
                } finally {
                    val present = listOf(name, extra).filter { CommandParticleRecipes.find(dimension, it) != null }
                    CommandParticleRecipes.remove(dimension, present)
                }
            }

            check("组合图元采样数量与外观模式诊断") {
                val name = "shapes"
                val root = "pdraw particle compose $name at ~ ~ ~"
                val origin = source.withPosition(Vec3.ZERO)
                val feedback = mutableListOf<Component>()
                val capturing = capture(feedback).withPosition(Vec3.ZERO)
                fun rejects(body: String, vararg expected: String): Boolean {
                    feedback.clear()
                    return run("$root { $body }", capturing) == 0 &&
                        feedback.singleOrNull()?.string?.let { message -> expected.all(message::contains) } == true
                }
                fun draws(body: String, points: List<CoreVec3>, glowing: Boolean = false): Boolean {
                    if (run("$root { $body }", origin) != 1) return false
                    val recipe = CommandParticleRecipes.get(dimension, name).recipe
                    if (recipe.visual.glowing != glowing || recipe.visual.additive) return false
                    val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(recipe, burst = true)
                    for (age in 0..80) {
                        runtime.tick()
                        if (age == 80) return runtime.particles.isEmpty()
                        if (runtime.particles.size != points.size || runtime.particles.zip(points).any { (p, point) ->
                                p.position.subtract(point).length() >= 1e-8 || p.age != age || p.lifetime != 80 ||
                                    listOf("color.r", "color.g", "color.b", "color.a").any { p.value(it) != 1.0 }
                            }) return false
                    }
                    return false
                }
                val samples = "render points samples 3"
                val dot = "draw dot render points samples 1"
                val phi = Math.PI * (3 - kotlin.math.sqrt(5.0))
                try {
                    rejects("draw cuboid size 2 count 8 $samples", "render points samples", "particle draw") &&
                        rejects("draw sphere radius 2 count 8 $samples", "render points samples", "particle draw") &&
                        rejects("draw sphere radius 2 offset local.x (0) count 8 $samples", "render points samples", "particle draw") &&
                        rejects("look { glow } $dot", "additive/normal/none") &&
                        rejects("look { glow bright } $dot", "additive/normal/none") &&
                        draws("draw cuboid size 2 $samples", listOf(CoreVec3(-1.0, -1.0, -1.0),
                            CoreVec3(0.5, -1.0, -1.0), CoreVec3(1.5, 1.5, 1.5))) &&
                        draws("draw sphere radius 2 $samples", listOf(CoreVec3(0.0, 2.0, 0.0),
                            CoreVec3(2 * kotlin.math.cos(phi), 0.0, 2 * kotlin.math.sin(phi)), CoreVec3(0.0, -2.0, 0.0))) &&
                        draws("look { glow normal } $dot", listOf(CoreVec3.ZERO), glowing = true)
                } finally {
                    if (CommandParticleRecipes.find(dimension, name) != null) CommandParticleRecipes.remove(dimension, listOf(name))
                }
            }

            check("组合图元复用采样顺序并绘制裸写曲线") {
                val name = "compose_parity"
                val curveName = "$name.2"
                val textName = "$name.3"
                val root = "pdraw particle compose $name at ~ ~ ~"
                val lines = "repeat 2 as row { draw line from 1 0 0 to 5 0 0 " +
                    "offset local.y (2*sample.u + row.index*4) render points samples 3 }"
                val curve = "draw curve vec3(sample.u, 0, 0) render points samples 3"
                val text = "draw text text A,B render points samples 3"
                fun points(batch: String): List<Vec3> {
                    val definition = CommandParticleRecipes.get(dimension, batch)
                    val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(definition.recipe, burst = true)
                    runtime.tick()
                    return runtime.particles.map { Vec3(it.x, it.y, it.z) }
                }
                fun candidates(command: String): Set<String> = CommandPlatform.suggestions(command, source).join().list.filterNot(CommandPreview::isMarker).map { it.text }.toSet()
                try {
                    run("$root { $lines; $curve; $text; }") == 3 &&
                        points(name) == listOf(Vec3(1.0, 0.0, 0.0), Vec3(3.0, 1.0, 0.0), Vec3(5.0, 2.0, 0.0),
                            Vec3(1.0, 4.0, 0.0), Vec3(3.0, 5.0, 0.0), Vec3(5.0, 6.0, 0.0)) &&
                        points(curveName) == listOf(Vec3.ZERO, Vec3(0.5, 0.0, 0.0), Vec3(1.0, 0.0, 0.0)) &&
                        points(textName).let { actual ->
                            val expected = listOf(Vec3(13.0 / 12, 11.0 / 12, 0.0), Vec3(-11.0 / 12, -1.0 / 12, 0.0),
                                Vec3(1.0 / 12, -7.0 / 12, 0.0))
                            actual.size == expected.size && actual.zip(expected).all { (a, b) -> a.distanceTo(b) < 1e-10 }
                        } &&
                        candidates("$root { draw ") == candidates("pdraw particle draw ") + "grid"
                } finally {
                    CommandParticleRecipes.remove(dimension, listOf(name, curveName, textName).filter {
                        CommandParticleRecipes.find(dimension, it) != null
                    })
                }
            }

            check("组合曲线按空间间距采样，保留顺序、颜色和动画寿命") {
                val name = "adaptive_parity"
                val root = "pdraw particle compose $name at 10 20 30"
                // Same raw command and expected samples as ParticleViewer's compose-adaptive test.
                val command = "$root { let u0 = sample.u; draw curve polar(1, 2 * PI * u0 * u0, time.s) " +
                    "where (sample.index >= 1) render points max_gap 0.2 { look { color = rgb(sample.u, 0, 1); " +
                    "alpha = 0.5; } }; life 20; }"
                try {
                    if (run("$command dryrun") != 1 || run(command) != 1) return@check false
                    val draft = CommandParticleRecipes.get(dimension, name)
                    val recipe = draft.recipe
                    if (draft.anchor.position != CoreVec3(10.5, 20.0, 30.5) || recipe.lifetime != 20) return@check false
                    val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(recipe, burst = true)
                    for (tick in 0..19) {
                        runtime.tick()
                        if (tick !in listOf(0, 4, 19)) continue
                        if (runtime.particles.size != 48) return@check false
                        for ((index, point) in runtime.particles.withIndex()) {
                            val u = if (index < 16) (index + 1) / 32.0 else (index + 17) / 64.0
                            val angle = 2 * kotlin.math.PI * u * u
                            if (Vec3(point.x, point.y, point.z).distanceTo(
                                    Vec3(kotlin.math.cos(angle), tick / 20.0, kotlin.math.sin(angle)),
                                ) > 1e-8 ||
                                point.value("color.r") != u || point.value("color.g") != 0.0 ||
                                point.value("color.b") != 1.0 || point.value("color.a") != 0.5
                            ) return@check false
                        }
                    }
                    runtime.tick()
                    runtime.particles.isEmpty() &&
                        "max_gap" in suggest("$root { draw curve polar(1, sample.u) render points ma") &&
                        run("$root { draw curve vec3(sample.u, 0, 0) render points max_gap 0 }") == 0 &&
                        run("$root { let bad = sample.count; draw curve vec3(bad, 0, 0) render points max_gap 1 }") == 0
                } finally {
                    if (CommandParticleRecipes.find(dimension, name) != null) {
                        CommandParticleRecipes.remove(dimension, listOf(name))
                    }
                }
            }

            check("组合曲线上下文在命令入口中保留采样顺序、颜色和寿命") {
                val fixture = requireNotNull(RuntimeSelfTest::class.java.getResource("/selftest/compose-context-parity.txt")).readText()
                val (valid, invalid) = fixture.split("# reject")
                fun commands(text: String) = text.trim().lineSequence().filter { it.isNotBlank() && !it.startsWith('#') }
                for (raw in commands(invalid)) kotlin.check(run(raw) == 0) { "Accepted invalid command: $raw" }

                val reportPath = System.getenv("PD_COMPOSE_PARITY_REPORT")
                val report = arrayListOf<ComposeParityCase>()
                for (raw in commands(valid)) {
                    val name = raw.split(' ')[3]
                    try {
                        val feedback = arrayListOf<Component>()
                        val batchCount = run(raw, capture(feedback))
                        kotlin.check(batchCount > 0 && feedback.size == 1) { "$name: ${feedback.map { it.string }}" }
                        val drafts = CommandParticleRecipes.snapshot(dimension).values.filter { it.composition == name }
                        kotlin.check(drafts.size == batchCount)
                        val life = if (name == "ctx_where") 3 else 20
                        val counts = List(batchCount) { RecipeRuntime.FormulaExecutionCounts() }
                        val runtimes = drafts.mapIndexed { i, draft ->
                            kotlin.check(draft.recipe.lifetime == life && draft.anchor.position == CoreVec3(10.5, 20.0, 30.5))
                            val recipe = if (name == "ctx_where") {
                                val buffer = FriendlyByteBuf(Unpooled.buffer())
                                try {
                                    val payload = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, draft.recipe, draft.anchor, burst = true)
                                    ParticleRecipePayload.STREAM_CODEC.encode(buffer, payload)
                                    val decoded = requireNotNull(ParticleRecipePayload.STREAM_CODEC.decode(buffer).recipe)
                                    kotlin.check(buffer.readableBytes() == 0 && decoded.seeds == draft.recipe.seeds)
                                    decoded
                                } finally {
                                    buffer.release()
                                }
                            } else draft.recipe
                            RecipeRuntime(recipe, burst = true).also { it.formulaExecutionCounts = counts[i] }
                        }
                        val strands = drafts.flatMap { draft ->
                            val size = draft.recipe.strandSamples
                            if (size == 0) emptyList() else List(draft.recipe.seeds.size / size) { size }
                        }
                        if (name == "ctx_ribbon") {
                            kotlin.check(strands.size == 4 && strands.toSet().size == 1)
                        } else kotlin.check(strands.isEmpty())
                        val frames = arrayListOf<ComposeParityFrame>()
                        for (tick in 0..life) {
                            runtimes.forEach { it.tick() }
                            kotlin.check(runtimes.all { it.particles.isEmpty() == (tick == life) })
                            if (reportPath != null) {
                                val vertices = drafts.zip(runtimes).flatMap { (draft, runtime) ->
                                    runtime.particles.map { p ->
                                        val world = draft.anchor.position.add(p.position)
                                        doubleArrayOf(
                                            world.x, world.y, world.z,
                                            p.value("color.r"), p.value("color.g"), p.value("color.b"), p.value("color.a"),
                                            p.lifetime.toDouble(), p.age.toDouble(),
                                        )
                                    }
                                }
                                frames += ComposeParityFrame(tick, vertices)
                            }
                        }
                        val interpreterFallback = counts.sumOf { it.interpretedBirths + it.interpretedUpdates }
                        report += ComposeParityCase(raw, interpreterFallback, strands, frames)
                    } finally {
                        val snapshot = CommandParticleRecipes.snapshot(dimension)
                        CommandParticleRecipes.remove(dimension, snapshot.filterValues { it.composition == name }.keys.toList())
                    }
                }
                if (reportPath != null) java.io.File(reportPath).bufferedWriter().use { writer ->
                    com.google.gson.Gson().toJson(report, writer)
                }
                kotlin.check(report.all { it.interpreterFallback == 0L }) {
                    report.joinToString { "${it.raw.split(' ')[3]} interpreterFallback=${it.interpreterFallback}" }
                }
                true
            }

            check("公式标准库在平铺发射器和自适应贝塞尔光带中使用 JVM 编译路径") {
                val flatName = "formula_library_flat"
                val ribbonName = "formula_library_ribbon"
                // Same commands, sample order, and expected particles as ParticleViewer's formula-library test.
                val flat = "pdraw particle emitter $flatName at 0.0 0.0 0.0 sample count 3 " +
                    "both { pos = vec3(length(vec2(3,u*4)), math.hypot(3,4) + distance(vec2(0,0),vec2(3,4)), " +
                    "hypot(2,3,6) + math.distance(vec3(0,0,0),vec3(2,3,6))); color = mix(hsv(u - 1/3,1,1), " +
                    "math.rgb(0,0,0), 0); } life 20 burst"
                val ribbon = "pdraw particle compose $ribbonName at 10.0 20.0 30.0 { " +
                    "draw curve math.bezier(vec3(0,0,0), vec3(0,2,time.s), vec3(2,2,time.s), vec3(2,0,0), sample.u) " +
                    "render ribbon max_gap 0.05 { look { color = math.hsv(-sample.u,1,1); alpha = 0.5; } }; life 20; }"
                val bad = "pdraw particle emitter formula_library_invalid at 0.0 0.0 0.0 sample count 1 " +
                    "both { pos.x = distance(vec2(0,0), vec3(0,0,0)); } life 20 burst"
                try {
                    kotlin.check(run(flat) == 1) { "Flat emitter command rejected" }
                    kotlin.check(run(ribbon) == 1) { "Adaptive ribbon command rejected" }
                    kotlin.check(run(bad) == 0) { "Mismatched `distance` dimensions were accepted" }
                    val flatDraft = CommandParticleRecipes.get(dimension, flatName)
                    val ribbonDraft = CommandParticleRecipes.get(dimension, ribbonName)
                    if (flatDraft.anchor.position != CoreVec3.ZERO || ribbonDraft.anchor.position != CoreVec3(10.0, 20.0, 30.0) ||
                        flatDraft.recipe.lifetime != 20 || ribbonDraft.recipe.lifetime != 20 || ribbonDraft.recipe.strandSamples != 113
                    ) return@check false
                    val flatRuntime = RecipeRuntime(flatDraft.recipe, burst = true)
                    val ribbonRuntime = RecipeRuntime(ribbonDraft.recipe, burst = true)
                    val counts = listOf(flatRuntime, ribbonRuntime).map { runtime ->
                        RecipeRuntime.FormulaExecutionCounts().also { runtime.formulaExecutionCounts = it }
                    }
                    val parameters = (0..128).filter { it % 2 == 0 || it <= 47 || it >= 81 }.map { it / 128.0 }
                    val flatX = listOf(3.0, kotlin.math.sqrt(13.0), 5.0)
                    fun color(point: RecipeRuntime.Particle) = "rgba".map { point.value("color.$it") }
                    for (tick in 0..19) {
                        flatRuntime.tick()
                        ribbonRuntime.tick()
                        if (tick !in listOf(0, 4, 19)) continue
                        if (flatRuntime.particles.size != 3 || ribbonRuntime.particles.size != 113) return@check false
                        for ((index, point) in flatRuntime.particles.withIndex()) {
                            if (point.position != CoreVec3(flatX[index], 10.0, 14.0) || color(point) !=
                                if (index == 1) listOf(1.0, 1.0, 0.0, 1.0) else listOf(0.0, 0.0, 1.0, 1.0)
                            ) return@check false
                        }
                        for ((index, point) in ribbonRuntime.particles.withIndex()) {
                            val u = parameters[index]
                            val v = 1 - u
                            val expected = CoreVec3(6 * v * u * u + 2 * u * u * u, 6 * v * u, 3 * v * u * tick / 20)
                            val sector = ((1 - u) * 6) % 6
                            val f = sector % 1
                            val rgb = when (sector.toInt()) {
                                0 -> listOf(1.0, f, 0.0)
                                1 -> listOf(1 - f, 1.0, 0.0)
                                2 -> listOf(0.0, 1.0, f)
                                3 -> listOf(0.0, 1 - f, 1.0)
                                4 -> listOf(f, 0.0, 1.0)
                                else -> listOf(1.0, 0.0, 1 - f)
                            }
                            if (point.position.distanceTo(expected) > 1e-12 || color(point) != rgb + 0.5) return@check false
                        }
                    }
                    flatRuntime.tick()
                    ribbonRuntime.tick()
                    val interpreterFallback = counts.sumOf { it.interpretedBirths + it.interpretedUpdates }
                    kotlin.check(interpreterFallback == 0L) {
                        "Interpreter fallbacks: $interpreterFallback; ${counts.joinToString { "${it.interpretedBirths}/${it.interpretedUpdates}" }} births/updates"
                    }
                    flatRuntime.particles.isEmpty() && ribbonRuntime.particles.isEmpty()
                } finally {
                    CommandParticleRecipes.remove(dimension, listOf(flatName, ribbonName, "formula_library_invalid").filter {
                        CommandParticleRecipes.find(dimension, it) != null
                    })
                }
            }

            check("坐标公式用于点集与自适应发射器") {
                val name = "coordinates_parity"
                val flat = "pdraw particle emitter $name at 0 0 0 " +
                    "sample curve \"polar(u*u*u,0)\" adaptive max_gap 0.02 limit 34 rate all burst"
                val pointset = "pdraw particle pointset define $name formula 3 math.spherical(2,math.pi*u,math.pi/6)"
                try {
                    if (run(flat) != 1 || run(pointset) != 1) return@check false
                    val seeds = CommandParticleRecipes.get(dimension, name).recipe.seeds
                    val points = PointSets.get(level, name).points.points
                    seeds.size == 34 && seeds.map { it.u } == (0..32).map { it / 32.0 } + 63.0 / 64.0 &&
                        points.size == 3 && points.withIndex().all { (i, point) ->
                            val theta = i * kotlin.math.PI / 2
                            val radial = kotlin.math.sqrt(3.0)
                            point.distanceTo(CoreVec3(radial * kotlin.math.cos(theta), 1.0, radial * kotlin.math.sin(theta))) < 1e-8
                        }
                } finally {
                    run("pdraw particle pointset delete $name")
                    if (CommandParticleRecipes.find(dimension, name) != null) {
                        CommandParticleRecipes.remove(dimension, listOf(name))
                    }
                }
            }

            check("组合网格条件采样保留原始序号且不再筛选动画") {
                val name = "where_grid"
                val second = "$name.2"
                val root = "pdraw particle compose $name at 0 0 0"
                val draw = "draw grid from 0 0 0 to 4 0 0 step 1 " +
                    "offset local.y (time.s) where (sample.pos.x > 0 && sample.index % 2 == 0) " +
                    "render points { look { alpha = sample.u; } }"
                val empty = "draw dot where (false) render points samples 1"
                try {
                    if (run("$root { $empty; $draw } dryrun") != 1 ||
                        CommandParticleRecipes.find(dimension, second) != null ||
                        run("$root { $empty; $draw }") != 1 ||
                        CommandParticleRecipes.find(dimension, name) != null) return@check false
                    val definition = CommandParticleRecipes.get(dimension, second)
                    val recipe = definition.recipe
                    if (recipe.seeds.map { it.localIndex } != listOf(2, 4) ||
                        recipe.rate != 2 || recipe.maxAlive != 2 || recipe.where != "true") return@check false
                    val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(recipe, burst = true)
                    runtime.tick()
                    if (runtime.particles.map { it.x } != listOf(2.0, 4.0) ||
                        runtime.particles.map { it.value("color.a") } != listOf(0.5, 1.0)) return@check false
                    repeat(4) { runtime.tick() }
                    if (runtime.particles.size != 2 || runtime.particles.any { it.y <= 0.0 }) return@check false
                    if (run("pdraw particle burst $second") != 1 || definition.recipe.seeds !== recipe.seeds) return@check false
                    run("$root { $empty; $empty }") == 0 && CommandParticleRecipes.find(dimension, second) == null
                } finally {
                    CommandParticleRecipes.remove(dimension, listOf(name, second).filter {
                        CommandParticleRecipes.find(dimension, it) != null
                    })
                }
            }

            check("组合光带逐条继承混合模式并选择爆发模式") {
                val name = "ribbon_modes"
                val default = "ribbon_default"
                val direct = "ribbon_emitter"
                val draw = "draw line from 0 0 0 to 1 0 0 render ribbon samples 3"
                val mixed = "pdraw particle compose $name at 0 0 0 { look { glow normal; } " +
                    "$draw; $draw { look { glow additive; } } $draw { look { glow none; } } burst instanced; }"
                val defaulted = "pdraw particle compose $default at 0 0 0 { $draw; }"
                val emitter = "pdraw particle emitter $direct at 0 0 0 sample count 3 strand 3 look glow normal burst"
                val keys = listOf(name, "$name.2", "$name.3", default, direct)
                try {
                    if (run("$mixed dryrun") != 3 || run(mixed) != 3 || run(defaulted) != 1) return@check false
                    if (run("$emitter instanced") != 0 || run(emitter) != 1) return@check false
                    val drafts = keys.map { CommandParticleRecipes.get(dimension, it) }
                    drafts.all { it.recipe.strandSamples == 3 && it.activeHandles().size == 1 } &&
                        drafts.map { it.recipe.visual.glowing to it.recipe.visual.additive } ==
                        listOf(true to false, true to true, false to false, true to true, true to false)
                } finally {
                    CommandParticleRecipes.remove(dimension, keys.filter { CommandParticleRecipes.find(dimension, it) != null })
                }
            }

            check("组合绘制与区块发射器使用同一套场景材质") {
                val name = "material_check"
                val emitter = "material_block"
                val point = "$name.2"
                val root = "pdraw particle compose $name at 0 0 0"
                val paint = "look { bloom custom; emission 2; depth_fade 0.5; distortion 4; dispersion 0.5; refraction_tint 0.25; }"
                val draws = "draw line from 0 0 0 to 1 0 0 render ribbon samples 3; " +
                    "draw dot render points samples 1 { look { bloom auto; emission 0; depth_fade 0; distortion 0; } }"
                val compose = "$root { $paint $draws }"
                val emitterRoot = "pdraw particle emitter $emitter at 0 0 0 { emit burst count 1;"
                val spawner = "$emitterRoot look { emission 2; bloom native; } }"
                val expected = ParticleSceneMaterial(0.5f, 4f, 0.5f, 0.25f, 2f, ParticleBloomMode.CUSTOM)
                try {
                    if (run("$compose dryrun") != 2 || CommandParticleRecipes.find(dimension, name) != null ||
                        run(compose) != 2 || run(spawner) != 1) return@check false
                    val ribbon = CommandParticleRecipes.get(dimension, name)
                    val dot = CommandParticleRecipes.get(dimension, point)
                    val block = CommandParticleRecipes.get(dimension, emitter)
                    val lookInput = "$root { look { refraction_"
                    val candidates = CommandPlatform.suggestions(lookInput, source).join().list.map { it.text }
                    ribbon.recipe.visual.sceneMaterial == expected && ribbon.recipe.strandSamples == 3 &&
                        ribbon.recipe.visual.glowing && ribbon.recipe.visual.additive && ribbon.activeHandles().size == 1 &&
                        dot.recipe.visual.sceneMaterial == ParticleSceneMaterial(dispersion = 0.5f, refractionTint = 0.25f) &&
                        !dot.recipe.visual.sceneMaterial.active && dot.activeHandles().size == 1 &&
                        block.recipe.visual.sceneMaterial == ParticleSceneMaterial(emission = 2f, bloom = ParticleBloomMode.NATIVE) &&
                        !block.recipe.visual.glowing && !block.recipe.visual.emitsLight && block.activeHandles().size == 1 &&
                        run("$root { look { emission 9; } $draws }") == 0 &&
                        run("$emitterRoot look { emission 9; } }") == 0 &&
                        run("$root { look { bloom bad; } $draws }") == 0 &&
                        run("$emitterRoot look { bloom bad; } }") == 0 &&
                        CommandParticleRecipes.get(dimension, name) === ribbon &&
                        CommandParticleRecipes.get(dimension, emitter) === block &&
                        "refraction_tint" in candidates
                } finally {
                    CommandParticleRecipes.remove(dimension, listOf(name, point, emitter).filter {
                        CommandParticleRecipes.find(dimension, it) != null
                    })
                }
            }

            check("泛光方式支持补全、顺序互换和重复检查") {
                val draw = "pdraw particle draw dot at 0 0 0 look color aqua"
                val prefix = "$draw emission 1.6 bloom "
                val inputs = listOf(prefix, "pdraw particle compose halo at 0 0 0 { look { bloom ",
                    "pdraw particle emitter halo at 0 0 0 { look { bloom ")
                inputs.all { input ->
                    CommandPlatform.suggestions(input, source).join().list.map { it.text }.containsAll(ParticleBloomMode.keys)
                } &&
                    ParticleBloomMode.keys.all { key ->
                        val halo = "emission 1.6 bloom $key"
                        val emitter = "pdraw particle emitter halo at 0 0 0"
                        val paint = "look { emission 1.6; bloom $key; }"
                        listOf(
                            "$draw bloom $key emission 1.6", "$draw $halo",
                            "pdraw particle draw beam from -1 0 0 to 1 0 0 look $halo",
                            "$emitter sample count 1 look bloom $key emission 1.6 rate all burst",
                            "$emitter { emit burst count 1; $paint }",
                            "pdraw particle compose halo at 0 0 0 { $paint draw dot render points samples 1; }",
                        ).all { run("$it dryrun") == 1 }
                    } && listOf("bloom", "bloom bad", "bloom auto bloom native", "bloom native emission 9")
                        .all { run("$draw $it") == 0 }
            }

            check("不同泛光方式只改变绘制路径") {
                val name = "aqua_check"
                val prefix = "pdraw particle draw dot as $name at 2.5 82.5 7.5 look color aqua"
                ParticleBloomMode.entries.all { mode ->
                    try {
                        if (run("$prefix emission 1.6 bloom ${mode.key} life 100") != 1) return@all false
                        val group = CommandParticleGroups.get(dimension, name)?.group ?: return@all false
                        val engine = group.manager.getEngine()
                        val id = engine.getGroup(group.id)?.memberIds()?.singleOrNull() ?: return@all false
                        val particle = engine.getParticle(id) ?: return@all false
                        particle.position() == Vec3(2.5, 82.5, 7.5) && particle.lifetime() == 100 &&
                            particle.color() == work.nekow.particledrawing.api.Color.CYAN &&
                            !particle.glowing() && particle.lightLevel() == 0 && particle.scale() == 1f &&
                            particle.visual()?.sceneMaterial == ParticleSceneMaterial(emission = 1.6f, bloom = mode)
                    } finally {
                        CommandParticleGroups.delete(dimension, name)
                    }
                }
            }

            check("直束保留场景材质") {
                val name = "beam_material"
                val beam = "pdraw particle draw beam from -1 0 0 to 1 0 0 look emission 2"
                val look = "emission 2 bloom native depth_fade 0.5 distortion 4 dispersion 0.5 refraction_tint 0.25"
                try {
                    if (run("$beam dryrun") != 1 ||
                        run("pdraw draw beam as $name from -1 0 0 to 1 0 0 look $look") != 1) return@check false
                    val group = CommandParticleGroups.get(dimension, name)?.group ?: return@check false
                    val engine = group.manager.getEngine()
                    val member = engine.getGroup(group.id)?.memberIds()?.singleOrNull() ?: return@check false
                    engine.getParticle(member)?.visual()?.sceneMaterial ==
                        ParticleSceneMaterial(0.5f, 4f, 0.5f, 0.25f, 2f, ParticleBloomMode.NATIVE)
                } finally {
                    CommandParticleGroups.delete(dimension, name)
                }
            }

            check("区块外观保留内置样式与带空格的贴图名") {
                val name = "block_style"
                val emitter = "block_texture"
                val composed = "pdraw particle compose $name at 0 0 0 { draw dot render points samples 1; " +
                    "look { style soft_dot; size 0.7; glow normal; emission 6; } }"
                val spawner = """pdraw particle emitter $emitter at 0 0 0 { emit burst count 1; look { texture "spark atlas"; } }"""
                try {
                    run(composed) == 1 &&
                        CommandParticleRecipes.get(dimension, name).recipe.visual.let {
                            it.texture == ParticleStyle.SOFT_DOT.textureName && it.glowing && !it.additive
                        } &&
                        run(spawner) == 1 &&
                        CommandParticleRecipes.get(dimension, emitter).recipe.visual.texture == "spark atlas"
                } finally {
                    CommandParticleRecipes.remove(dimension, listOf(name, emitter).filter {
                        CommandParticleRecipes.find(dimension, it) != null
                    })
                }
            }

            check("Guide-relative star, directed tail, and read-only phased emitter commands") {
                val name = "phase_checker"
                val extra = "$name.2"
                val spawner = "pdraw particle emitter $name at ~ ~7 ~ { emit burst count 3; life 50 ticks; " +
                    "init { let birthY=vec3(0, sample.index, rand01(0)); } state { elapsed=0; } " +
                    "tick { elapsed=elapsed+1; } frame { pos=vec3(time.ms, birthY.y, elapsed); color.a=0.5; } }"
                val draws = "pdraw particle compose $name at ~ ~7 ~ { path circle radius 2; " +
                    "draw path at (.25) render points samples 1 { look { alpha=0.5; } }; " +
                    "draw path from (1.25) to (-.25) render ribbon samples 5 { look { size 0.4; } }; }"
                try {
                    if (run("$spawner dryrun") != 1 || CommandParticleRecipes.find(dimension, name) != null ||
                        run(spawner) != 1
                    ) return@check false
                    val draft = CommandParticleRecipes.get(dimension, name)
                    if (run("pdraw particle emitter block_legacy at emitter $name let { slope=0; } dryrun") != 1 ||
                        CommandParticleRecipes.find(dimension, "block_legacy") != null
                    ) return@check false
                    val engine = work.nekow.particledrawing.animation.recipe.RecipeRuntime(draft.recipe, burst = true)
                    engine.tick()
                    val p = engine.particles[2]
                    val halfTick = engine.frameValues(p, 0.5f)
                    if (halfTick["pos.x"] != 25.0 || halfTick["pos.y"] != 2.0 ||
                        halfTick["pos.z"] != 0.0 || p.x != 0.0 || p.value("elapsed") != 0.0
                    ) return@check false
                    engine.tick()
                    if (engine.frameValues(p, 0.5f)["pos.z"] != 1.0 || p.value("elapsed") != 1.0 ||
                        run("$draws dryrun") != 2 || CommandParticleRecipes.get(dimension, name) !== draft ||
                        run(draws) != 2
                    ) return@check false
                    val trail = CommandParticleRecipes.get(dimension, extra)
                    val tail = work.nekow.particledrawing.animation.recipe.RecipeRuntime(trail.recipe, burst = true)
                    tail.tick()
                    trail.recipe.strandSamples == 5 && tail.particles.size == 5 &&
                        kotlin.math.abs(tail.particles.first().z - 2.0) < 1e-9 &&
                        kotlin.math.abs(tail.particles.last().z + 2.0) < 1e-9
                } finally {
                    CommandParticleRecipes.remove(dimension, listOf(name, extra).filter {
                        CommandParticleRecipes.find(dimension, it) != null
                    })
                }
            }

            check("Live curve command and completions") {
                val prefix = "pdraw particle emitter"
                val formula = """sample curve "vec3(u,t,0)""""
                val command = """pdraw particle emitter wave at ~ ~3 ~ sample curve "vec3((u-0.5)*16,2*sin(u*2*PI*(2+0.0005*t)),0)" adaptive max_gap 0.08 limit 2048 live duration 200 start"""
                if ("curve" !in suggest("$prefix wave sample ") ||
                    !suggest("$prefix wave $formula ").containsAll(listOf("count", "adaptive", "live", "duration")) ||
                    "max_gap" !in suggest("$prefix wave $formula adaptive ") ||
                    "limit" !in suggest("$prefix wave $formula adaptive max_gap 0.08 ") ||
                    "duration" !in suggest("$prefix wave $formula count 3 live ") ||
                    run("$prefix bad_curve sample curve 1 count 2 start") != 0 ||
                    run("$prefix bad_curve $formula adaptive max_gap 0 limit 8 start") != 0 ||
                    run(command) != 1
                ) return@check false
                val dimension = work.nekow.particledrawing.util.ParticleUtils.dimensionUUID(level)
                val draft = CommandParticleRecipes.get(dimension, "wave")
                try {
                    val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(draft.recipe, burst = false)
                    val active = draft.activeHandles().single()
                    repeat(200) { runtime.tick() }
                    if (!active.isActive() || runtime.curveLimited || runtime.particles.isEmpty()) return@check false
                    runtime.tick()
                    runtime.finished && runtime.particles.isEmpty() &&
                        run("$prefix curve_static $formula count 3 duration 4 spawn set pos.z 2 move set velocity.x 1 look color red start") == 1
                } finally {
                    CommandParticleRecipes.remove(dimension, "wave")
                    if (CommandParticleRecipes.find(dimension, "curve_static") != null) {
                        CommandParticleRecipes.remove(dimension, "curve_static")
                    }
                }
            }

            check("变量重名回显包含具体字段并复用错误 ID") {
                val feedback = ArrayList<Component>()
                val capturing = capture(feedback)
                val command = "pdraw particle emitter diag_overlap with variable gain 1 with state gain 0 dryrun"
                if (run(command, capturing) != 0 || run(command, capturing) != 0) return@check false
                val messages = feedback.map { it.string }
                messages.size == 2 && messages[0] == messages[1] &&
                    listOf("gain", "variable", "state").all(messages[0]::contains) &&
                    Regex("[0-9a-f]{8}").containsMatchIn(messages[0])
            }
            check("配方语法错误保留 Brigadier 位置") {
                val command = "pdraw particle emitter diag_missing life"
                val error = runCatching { CommandPlatform.execute(command, source) }.exceptionOrNull()
                    as? com.mojang.brigadier.exceptions.CommandSyntaxException ?: return@check false
                error.input == command && error.cursor == command.length && error.message.orEmpty().contains("life") &&
                    Regex("[0-9a-f]{8}").containsMatchIn(error.message.orEmpty())
            }
            check("失败的创建命令不覆盖定义也不创建新定义") {
                val id = ResourceId("selftest", "command_diagnostic")
                val missing = ResourceId("selftest", "command_diagnostic_missing")
                val prefix = "pdraw runtime definition save"
                val good = "pdraw particle emitter diag_replay sample count 2 dryrun"
                val bad = "pdraw particle emitter diag_replay with variable gain 1 let gain 2 dryrun"
                try {
                    if (run("$prefix $id command $good") != 1) return@check false
                    val saved = RuntimeDefinitions.get(id) ?: return@check false
                    run("$prefix $id command $bad") == 0 && RuntimeDefinitions.get(id) == saved &&
                        run("$prefix $missing command $bad") == 0 && RuntimeDefinitions.get(missing) == null
                } finally {
                    RuntimeDefinitions.remove(id)
                    if (RuntimeDefinitions.get(missing) != null) RuntimeDefinitions.remove(missing)
                }
            }

            val anchorName = "v2_anchor"
            val linkedName = "v2_linked"
            check("发射器锚点链接与发射窗口") {
                if (run("pdraw particle emitter $anchorName at 0 65 0") != 1 ||
                    run("pdraw particle emitter $linkedName at emitter $anchorName sample count 2 life 8 rate 2 window 10 start") != 1
                ) return@check false
                val anchor = CommandParticleRecipes.get(dimension, anchorName)
                val linked = CommandParticleRecipes.get(dimension, linkedName)
                linked.anchor == anchor.anchor && linked.recipe.emitFromTick == 10 &&
                    linked.handle?.isActive() == true
            }
            check("发射窗口可原位更新和恢复") {
                val handle = CommandParticleRecipes.get(dimension, linkedName).handle ?: return@check false
                if (run("pdraw particle emitter edit $linkedName window 20") != 1) return@check false
                val updated = CommandParticleRecipes.get(dimension, linkedName)
                updated.handle === handle && updated.recipe.emitFromTick == 20 &&
                    run("pdraw particle emitter edit $linkedName window 0") == 1 &&
                    CommandParticleRecipes.get(dimension, linkedName).recipe.emitFromTick == 0 &&
                    run("pdraw particle delete emitter $linkedName") == 1 &&
                    run("pdraw particle delete emitter $anchorName") == 1
            }

            val name = "v2_check"
            check("普通玩家可读入门页，绘图仍需游戏管理员权限") {
                val visitor = PlatformCompat.withoutPermissions(source)
                run("pdraw", visitor) > 0 && run("pdraw help quickstart", visitor) > 0 &&
                    run("pdraw draw circle as forbidden", visitor) == 0 &&
                    CommandParticleGroups.get(dimension, "forbidden") == null
            }
            check("快捷绘图默认在执行位置生成，支持覆盖和逐图元寿命") {
                val groupName = "quick_circle"
                val draw = "pdraw draw circle as $groupName"
                val engine = manager.getEngine()
                val tilted = source.withPosition(Vec3(10.25, 70.5, -20.75)).withRotation(Vec2(65f, 90f))
                fun group() = requireNotNull(CommandParticleGroups.get(dimension, groupName)).group
                fun particles() = requireNotNull(engine.getGroup(group().id)).memberIds().map { requireNotNull(engine.getParticle(it)) }
                try {
                    if (run(draw, tilted) != 48) return@check false
                    val center = tilted.position
                    val ring = particles().map { it.position() }
                    if (!particles().all { p ->
                            p.lifetime() == 100 && p.glowing() && kotlin.math.abs(p.position().y - center.y) < 1e-5 &&
                                kotlin.math.abs(p.position().distanceTo(center) - 1.5) < 1e-5
                        }) return@check false
                    if (group().pivot != center || run("$draw at ~ ~ ~", tilted) != 48 ||
                        particles().map { it.position() } != ring ||
                        run("$draw axis yz", tilted) != 48 || group().pivot != center
                    ) return@check false
                    if (run("$draw at ^ ^ ^4", tilted) != 48 ||
                        group().pivot != CommandPlatform.localCoordinates(0.0, 0.0, 4.0).getPosition(tilted)
                    ) return@check false
                    if (run("$draw at ~ ~1 ~ count 7 look color red glow false life 12 also dot", tilted) != 8 ||
                        group().pivot != center.add(0.0, 1.0, 0.0)
                    ) return@check false
                    val result = particles()
                    result.count { it.lifetime() == 12 && !it.glowing() } == 7 &&
                        result.count { it.lifetime() == 100 && it.glowing() && it.position() == center } == 1 &&
                        run("$draw count 0") == 0 && particles().size == 8 &&
                        run("pdraw particle draw circle as $groupName at ~ ~ ~ radius 1") == 0 &&
                        run("pdraw particle draw dot as $groupName at ~ ~ ~") == 1 &&
                        particles().single().lifetime() == -1
                } finally {
                    run("pdraw particle delete group $groupName")
                }
            }
            check("完整绘图的缺省 at 与命令源一致，独立于组轴心") {
                val groupName = "origin_default"
                val here = Vec3(10.25, 70.5, -20.75)
                val context = source.withPosition(here).withRotation(Vec2(65f, 90f))
                val pivot = here.add(9.0, 8.0, 7.0)
                val draw = "pdraw particle draw dot as $groupName group_pivot ~9 ~8 ~7"
                val last = " life 30 also dot at ~1 ~2 ~3 life 30"
                val engine = manager.getEngine()
                fun matches(command: String, expected: List<Vec3>): Boolean {
                    if (run(command, context) != expected.size) return false
                    val group = requireNotNull(CommandParticleGroups.get(dimension, groupName)).group
                    val ids = requireNotNull(engine.getGroup(group.id)).memberIds()
                    return group.pivot == pivot && ids.map { requireNotNull(engine.getParticle(it)).position() } == expected
                }
                try {
                    val expected = listOf(here, here, here.add(1.0, 2.0, 3.0))
                    matches("$draw life 30 also field count 1$last", expected) &&
                        matches("$draw at ~ ~ ~ life 30 also field at ~ ~ ~ count 1$last", expected) &&
                        matches("pdraw particle draw field as $groupName group_pivot ~9 ~8 ~7 at anchor count 1", listOf(pivot)) &&
                        run("pdraw particle group $groupName append dot", context) == 0 &&
                        run("pdraw particle draw line count 2", context) == 0 &&
                        run("pdraw particle draw beam from ~ ~ ~", context) == 0 &&
                        run("pdraw particle draw circle count 2", context) == 0 &&
                        run("pdraw particle draw circle at ~ ~", context) == 0 &&
                        suggest("pdraw particle draw circle ").containsAll(listOf("at", "radius"))
                } finally {
                    run("pdraw particle delete group $groupName")
                }
            }
            check("文字简写、朝向与阅读方向") {
                val groupName = "quick_text"
                val center = Vec3(10.0, 70.0, 20.0)
                val observer = source.withPosition(center.add(3.0, 0.0, 4.0)).withRotation(Vec2(45f, 90f))
                val quick = "pdraw draw text as $groupName at 10.0 70 20.0"
                val full = "pdraw particle draw text as $groupName at 10.0 70 20.0"
                val baseline = work.nekow.particledrawing.api.Draw.textPoints("FR", Vec3.ZERO, 16, 2.0)
                fun matches(command: String, rightX: Double, rightZ: Double, coincident: Boolean = false): Boolean {
                    val viewer = if (coincident) observer.withPosition(center) else observer
                    if (run(command, viewer) != baseline.size) return false
                    val entry = CommandParticleGroups.get(dimension, groupName) ?: return false
                    val engine = manager.getEngine()
                    val members = engine.getGroup(entry.group.id)?.memberIds() ?: return false
                    return members.size == baseline.size && members.zip(baseline).all { (id, point) ->
                        val actual = engine.getParticle(id)?.position() ?: return@all false
                        actual.distanceTo(center.add(point.x * rightX, point.y, point.x * rightZ)) < 1e-6
                    }
                }
                try {
                    matches("$full text \"FR\" count 16", 1.0, 0.0) &&
                        matches("$quick \"FR\" count 16", 0.8, -0.6) &&
                        matches("$quick text \"FR\" count 16 facing south", 1.0, 0.0) &&
                        matches("$full text \"FR\" count 16 facing north", -1.0, 0.0) &&
                        matches("$quick \"FR\" count 16 facing east", 0.0, -1.0) &&
                        matches("$quick \"FR\" count 16 facing west", 0.0, 1.0) &&
                        matches("$full text \"FR\" count 16 facing source", 0.0, -1.0, coincident = true) &&
                        run("$quick dryrun", observer) == 0 &&
                        run("$quick \"dryrun\" count 1", observer) == 1 &&
                        suggest("pdraw draw text ").contains("\"HI\"") &&
                        suggest("pdraw draw text \"FR\" facing ").containsAll(listOf("source", "north", "south", "east", "west")) &&
                        run("$full \"FR\" count 16", observer) == 0
                } finally {
                    CommandParticleGroups.delete(dimension, groupName)
                }
            }
            check("快捷图元默认值、必填内容和可选字段补全") {
                val shapes = listOf("dot", "field", "line", "beam", "helix", "circle", "disc", "triangle",
                    "hexagram", "rect", "sphere", "cuboid", "sin")
                shapes.all { run("pdraw draw $it dryrun") == 1 } &&
                    run("pdraw draw expr vec3(u,0,0) dryrun") == 1 &&
                    listOf("expr", "text", "pointset").all { run("pdraw draw $it") == 0 } &&
                    suggest("pdraw draw ").containsAll(shapes) &&
                    suggest("pdraw draw circle ").containsAll(listOf("as", "at", "radius", "count", "look", "life")) &&
                    suggest("pdraw draw circle radius 2 ").contains("count")
            }
            check("普通绘制和发射器可超过旧容量") {
                run("pdraw draw circle count 8193 dryrun") == 1 &&
                    run("pdraw draw circle count 8193 then delay 1 dryrun") == 1 &&
                    run("pdraw draw circle count 65537 then delay 1 dryrun") == 0 &&
                    run("pdraw particle emitter wide at 0 60 0 sample count 100000 rate all max 2000000 burst dryrun") == 1
            }
            check("大型组合、区块爆发与曲线采样走实际命令入口") {
                val compose = "pdraw particle compose bound at 0.0 60 0.0"
                val line = "draw line from 0 0 0 to 2 0 0 render ribbon samples 1024"
                val phases = "pdraw particle emitter dense at 0.0 60 0.0"
                val curve = "pdraw particle emitter dense_curve sample curve \"vec3(u,t,0)\""
                run("$compose { repeat 1024 as row { $line } } dryrun") == 1 &&
                    run("$compose { repeat 1025 as row { $line } } dryrun") == 0 &&
                    run("$compose { ${"draw dot render points samples 1; ".repeat(40)} } dryrun") == 40 &&
                    run("$phases { emit burst count 65537; life 2 ticks; init { pos.x = i; } } dryrun") == 1 &&
                    run("$curve count 65536 life 2 burst dryrun") == 1 &&
                    run("$curve count 65537 life 2 burst dryrun") == 0
            }
            check("曲线绘图 API 与命令的采样坐标一致") {
                val center = Vec3(10.0, 70.0, 20.0)
                val engine = manager.getEngine()
                fun matches(group: ParticleGroup, offsets: List<Vec3>): Boolean {
                    val members = engine.getGroup(group.id)?.memberIds() ?: return false
                    return group.pivot == center && members.size == offsets.size &&
                        members.zip(offsets).all { (id, offset) ->
                            engine.getParticle(id)?.position()?.distanceTo(center.add(offset))?.let { it < 1e-6 } == true
                        }
                }
                val helix = Draw.helix(manager, center, radius = 2.0, height = 4.0, turns = -1.0, count = 4)
                val wave = Draw.sineWave(manager, center, width = 4.0, amplitude = 1.0, cycles = 1.0, count = 5,
                    axis = Draw.Axis.YZ)
                val helixOffsets = listOf(Vec3(2.0, -2.0, 0.0), Vec3(0.0, -1.0, -2.0),
                    Vec3(-2.0, 0.0, 0.0), Vec3(0.0, 1.0, 2.0))
                val waveOffsets = listOf(Vec3(0.0, -2.0, 0.0), Vec3(0.0, -1.0, 1.0), Vec3.ZERO,
                    Vec3(0.0, 1.0, -1.0), Vec3(0.0, 2.0, 0.0))
                try {
                    matches(helix, helixOffsets) && matches(wave, waveOffsets) &&
                        run("pdraw particle draw helix as api_helix at 10.0 70.0 20.0 radius 2 height 4 turns -1 count 4") == 4 &&
                        run("pdraw particle draw sin as api_wave at 10.0 70.0 20.0 width 4 height 1 cycles 1 count 5 axis yz") == 5 &&
                        matches(requireNotNull(CommandParticleGroups.get(dimension, "api_helix")).group, helixOffsets) &&
                        matches(requireNotNull(CommandParticleGroups.get(dimension, "api_wave")).group, waveOffsets)
                } finally {
                    helix.remove()
                    wave.remove()
                    CommandParticleGroups.delete(dimension, "api_helix")
                    CommandParticleGroups.delete(dimension, "api_wave")
                }
            }
            check("独立 curve 与 path 按采样序号绘制") {
                val center = Vec3(10.0, 70.0, 20.0)
                val engine = manager.getEngine()
                fun matches(name: String, offsets: List<Vec3>): Boolean {
                    val group = CommandParticleGroups.get(dimension, name)?.group ?: return false
                    val members = engine.getGroup(group.id)?.memberIds() ?: return false
                    return members.size == offsets.size && members.zip(offsets).all { (id, offset) ->
                        engine.getParticle(id)?.position()?.distanceTo(center.add(offset))?.let { it < 1e-6 } == true
                    }
                }
                val curve = "pdraw particle draw curve as parity_curve at 10.0 70.0 20.0 count 3"
                val path = "pdraw particle draw path as parity_path at 10.0 70.0 20.0 radius 2 from .25 to -.25 count 3 axis xy"
                val code = "vec3(sample.index + i, sample.u + u, sample.count + n)"
                try {
                    run("$curve ($code) life 30 dryrun") == 1 &&
                        run("$curve \"$code\" life 30 dryrun") == 1 &&
                        run("$curve $code life 30") == 3 &&
                        matches("parity_curve", listOf(Vec3(0.0, 0.0, 6.0), Vec3(2.0, 1.0, 6.0), Vec3(4.0, 2.0, 6.0))) &&
                        run("$path life 30") == 3 &&
                        matches("parity_path", listOf(Vec3(0.0, 2.0, 0.0), Vec3(2.0, 0.0, 0.0), Vec3(0.0, -2.0, 0.0))) &&
                        suggest("pdraw particle draw ").containsAll(listOf("curve", "path")) &&
                        "life" in suggest("$curve $code li") && "index" in suggest("$curve vec3(sample.")
                } finally {
                    CommandParticleGroups.delete(dimension, "parity_curve")
                    CommandParticleGroups.delete(dimension, "parity_path")
                }
            }
            check("立方体按棱逐颗入场、角点去重") {
                val draw = "pdraw particle draw cuboid as cube at 0 60 0 size 2 density 7 edges"
                if (run("$draw edge_gap 2 stagger 1 enter fade_grow 8") != 68) return@check false
                val group = requireNotNull(CommandParticleGroups.get(dimension, "cube")).group
                val engine = manager.getEngine()
                val data = requireNotNull(engine.getGroup(group.id))
                val first = engine.getParticle(data.memberIds().single()) ?: return@check false
                val curve = first.lifeCurve() ?: return@check false
                val validStart = first.offsetFromPivot() == Vec3(-1.0, -1.0, -1.0) &&
                    engine.pendingDrawCount(group.id) == 67 &&
                    listOf(CurveChannel.ALPHA, CurveChannel.SCALE).all {
                        curve.valueAt(it, 0f) == 0f && curve.valueAt(it, 4f) in 0.6f..0.8f &&
                            curve.valueAt(it, 8f) == 1f && curve.valueAt(it, 40f) == 1f
                    }
                AnimationScheduler.tick()
                val validStagger = group.size() == 2
                repeat(7) { AnimationScheduler.tick() }
                val validGap = group.size() == 7
                AnimationScheduler.tick()
                val secondEdge = engine.getParticle(data.memberIds()[7])?.offsetFromPivot()
                val validEdge = group.size() == 8 && secondEdge != null &&
                    secondEdge.x == 1.0 && secondEdge.y == -1.0 && secondEdge.z in -0.7..-0.6
                repeat(80) { AnimationScheduler.tick() }
                val offsets = data.memberIds().mapNotNull { engine.getParticle(it)?.offsetFromPivot() }
                val validGeometry = offsets.size == 68 && offsets.toSet().size == 68 &&
                    offsets.all { point -> listOf(point.x, point.y, point.z).count { kotlin.math.abs(it) == 1.0 } >= 2 }
                validStart && validStagger && validGap && validEdge && validGeometry && engine.pendingDrawCount(group.id) == 0
            }
            check("方体边长简写与三轴尺寸等价") {
                val short = "pdraw particle draw cuboid as short_cube at 0 60 0 size 2 density 3 edges"
                val long = "pdraw particle draw cuboid as long_cube at 0 60 0 width 2 height 2 depth 2 density 3 edges"
                if (run(short) != 20 || run(long) != 20) return@check false
                val engine = manager.getEngine()
                fun offsets(name: String): Set<Vec3> {
                    val id = requireNotNull(CommandParticleGroups.get(dimension, name)).group.id
                    val members = requireNotNull(engine.getGroup(id)).memberIds()
                    return members.map { requireNotNull(engine.getParticle(it)).offsetFromPivot() }.toSet()
                }
                val actual = offsets("short_cube")
                val expected = offsets("long_cube")
                run("pdraw particle delete group short_cube")
                run("pdraw particle delete group long_cube")
                actual.size == 20 && actual == expected &&
                    run(short.replace("size 2", "size 0") + " dryrun") == 0 &&
                    run(short.replace("size 2", "size -1") + " dryrun") == 0
            }
            check("入场曲线叠加，错峰溢出拒绝覆盖，清理取消剩余入场") {
                val existing = CommandParticleGroups.get(dimension, "cube") ?: return@check false
                val start = "pdraw particle draw cuboid as cube at 0 60 0 width 2 height 2 depth 2 density 3 edges"
                if (run("$start edge_gap 2147483647") != 0 ||
                    CommandParticleGroups.get(dimension, "cube") !== existing ||
                    run("$start look alpha_curve 0:0.5 stagger 1 enter fade 8 ease linear") != 20) return@check false
                val group = requireNotNull(CommandParticleGroups.get(dimension, "cube")).group
                val engine = manager.getEngine()
                val id = engine.getGroup(group.id)?.memberIds()?.singleOrNull() ?: return@check false
                val curve = engine.getParticle(id)?.lifeCurve() ?: return@check false
                curve.valueAt(CurveChannel.ALPHA, 4f) == 0.25f &&
                    curve.valueAt(CurveChannel.SCALE, 4f) == 1f &&
                    run("pdraw particle clear group cube") == 1 &&
                    engine.getParticle(id) == null && engine.pendingDrawCount(group.id) == 0
            }
            check("发射器 dryrun 不建配置") {
                run("pdraw particle emitter $name at 0 60 0 sample count 3 life 20 rate 4 start dryrun") == 1 &&
                    CommandParticleRecipes.find(dimension, name) == null
            }
            check("发射器声明与外观落地") {
                run("pdraw particle emitter $name life 20 rate 4 at 0 60 0 look style soft_dot color red sample count 3 start") == 1 &&
                    CommandParticleRecipes.get(dimension, name).let {
                        it.recipe.seeds.size == 3 && it.recipe.rate == 4 &&
                            it.recipe.visual.texture == work.nekow.particledrawing.api.ParticleStyle.SOFT_DOT.textureName &&
                            it.recipe.birth["color.r"] == "1.0" && it.handle?.isActive() == true
                    }
            }
            check("发射器操作与同名配方可区分") {
                run("""pdraw particle emitter "list" rate 1 life 20""") == 1 &&
                    run("pdraw particle emitter list") == 1 &&
                    run("pdraw particle emitter inspect list") == 1 &&
                    run("pdraw particle emitter edit list max 8 life 30") == 1 &&
                    CommandParticleRecipes.get(dimension, "list").recipe.lifetime == 30 &&
                    run("pdraw particle emitter apply list where true") == 1 &&
                    run("pdraw particle emitter remove_selected list where true") == 1 &&
                    run("pdraw particle delete emitter list") == 1
            }
            check("发射器拖尾的自定义截面、扭转与限长") {
                val prefix = "pdraw particle emitter v2_trail sample count 1 life 20 look trail 16"
                run("$prefix trail_profile open -1,0:0,1:2,0 trail_twist 180 trail_length 6 trail_head false") == 1 &&
                    CommandParticleRecipes.get(dimension, "v2_trail").recipe.visual.trailStyle.geometry.let { geometry ->
                        geometry.profile?.let { !it.closed && it.points.size == 3 } == true &&
                            geometry.twistDegrees == 180f && geometry.maxLength == 6f && geometry.hideHead
                    } &&
                    run("pdraw particle emitter edit v2_trail look trail_profile closed -1,0:1,0") == 0 &&
                    run("pdraw particle delete emitter v2_trail") == 1
            }
            check("平面网格发射器关闭全亮后按年龄更新波形") {
                val name = "sombrero_wave"
                val command = "pdraw particle emitter $name at ~ ~ ~ sample grid from -8 0 -8 to 8 0 8 step 0.1 " +
                    "let { r = sqrt(pos.x * pos.x + pos.z * pos.z); u = r - 0.06 * particle.ageTicks; } " +
                    "filter \"(pos.x * pos.x + pos.z * pos.z) < 64\" both { pos.y = 0.5 * exp(-(u * u) / 3.24) * cos(5.236 * u); } " +
                    "look texture particle:minecraft:end_rod color #FFF2E3 glow none life 200 rate all max all burst instanced"
                try {
                    if (run(command, source.withPosition(Vec3.ZERO)) != 1) return@check false
                    val definition = CommandParticleRecipes.get(dimension, name)
                    val recipe = definition.recipe
                    if (recipe.visual.glowing || recipe.visual.additive || recipe.visual.texture != "particle:minecraft:end_rod" ||
                        recipe.lifetime != 200 || recipe.seeds.size != 25_921 || definition.handle?.isActive() != true
                    ) return@check false
                    val expected = recipe.seeds.filter { it.position.x * it.position.x + it.position.z * it.position.z < 64.0 }
                    if (expected.size != 20_069) return@check false
                    val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(recipe, burst = true)
                    fun checkSample(age: Int): Boolean = runtime.particles.size == expected.size &&
                        runtime.particles.zip(expected).all { (particle, seed) ->
                            val (x, _, z) = seed.position
                            val u = kotlin.math.sqrt(x * x + z * z) - 0.06 * age
                            val y = 0.5 * kotlin.math.exp(-(u * u) / 3.24) * kotlin.math.cos(5.236 * u)
                            particle.seed.localIndex == seed.localIndex && particle.age == age && particle.lifetime == 200 &&
                                particle.x == x && kotlin.math.abs(particle.y - y) < 1e-10 && particle.z == z &&
                                kotlin.math.abs(particle.value("color.g") - 242.0 / 255.0) < 1e-7 &&
                                kotlin.math.abs(particle.value("color.b") - 227.0 / 255.0) < 1e-7 &&
                                particle.value("color.r") == 1.0 && particle.value("color.a") == 1.0
                        }
                    runtime.tick()
                    if (!checkSample(0)) return@check false
                    repeat(80) { runtime.tick() }
                    if (!checkSample(80)) return@check false
                    repeat(119) { runtime.tick() }
                    if (!checkSample(199)) return@check false
                    runtime.tick()
                    runtime.particles.isEmpty()
                } finally {
                    run("pdraw particle delete emitter $name")
                }
            }
            check("发射器和分组的局部线段冲量兼容旧参数与边界") {
                val wave = "v2_impulse_wall"
                val group = "v2_impulse_pieces"
                try {
                    val shot = "pdraw particle emitter impulse $wave segment 0 0 -2 0 0 2 radius 6 inner 1 speed 1.2 0.35 radial 0"
                    run("pdraw particle emitter $wave sample count 4 look color aqua glow normal life -1 " +
                        "rate all max all window 0 until 1 with group $group start instanced") == 1 &&
                        run(shot) == 1 &&
                        run("pdraw particle emitter impulse group $group segment -2 0.5 4 -2 0.5 -4 " +
                            "radius 1.05 inner 0.08 speed 0.28 0.19 radial 0.086") == 1 &&
                        run(shot.replace("inner 1", "inner 6")) == 0 &&
                        run(shot.replace("0 0 -2", "0 0 2")) == 1 &&
                        CommandParticleRecipes.get(dimension, wave).handle?.isActive() == true
                } finally {
                    run("pdraw particle delete emitter $wave")
                }
            }
            check("大网格和多组发射器支持运行时运动覆盖") {
                val first = "v2_grid_groups"
                val second = "v2_small_groups"
                try {
                    run("pdraw particle emitter $first sample grid from 0 0 0 to 99 0 99 step 1 filter pos.x==0 rate 64 " +
                        "with group scene with group outline burst") == 1 &&
                        run("pdraw particle emitter $second with group scene start") == 1 &&
                        CommandParticleRecipes.get(dimension, first).let { it.recipe.seeds.size == 10_000 && it.handle?.isActive() == true } &&
                        CommandParticleRecipes.group(dimension, "scene").size == 2 &&
                        run("pdraw particle emitter motion group scene set velocity.x 0.2 set velocity.y age/100 where age>0") == 1 &&
                        run("pdraw particle emitter motion $first reset") == 1 &&
                        run("pdraw particle emitter remove_selected group outline where pos.x>0") == 1 &&
                        run("pdraw particle emitter edit $first without group.outline") == 1 &&
                        CommandParticleRecipes.get(dimension, first).groups == setOf("scene")
                } finally {
                    run("pdraw particle delete emitter $first")
                    run("pdraw particle delete emitter $second")
                }
            }
            check("不兼容模式和错误外观保留原配置与句柄") {
                val before = CommandParticleRecipes.get(dimension, name)
                run("pdraw particle emitter $name look color zz") == 0 &&
                    run("pdraw particle emitter $name start gpu") == 0 &&
                    run("pdraw particle emitter $name look color expr vec3(2,0,0) dryrun") == 0 &&
                    run("pdraw particle emitter $name at 0 60 0 life -1 burst gpu") == 0 &&
                    CommandParticleRecipes.get(dimension, name) === before && before.handle?.isActive() == true
            }
            check("实例化替换要求首刻完整发射并保留配置编辑") {
                val solid = "v2_replace_solid"
                val fragments = "v2_replace_fragments"
                val declaration = "pdraw particle emitter $fragments sample count 2 rate all max all window 0 until 1"
                val replace = "replace group v2_replace_body where \"i==0\""
                try {
                    run("pdraw particle emitter $solid sample count 2 rate all max all window 0 until 1 " +
                        "with group v2_replace_body spawn {pos.x=i;} start") == 1 &&
                        run("$declaration start standard $replace") == 0 &&
                        run("pdraw particle emitter $fragments sample count 2 rate 1 window 0 until 1 start instanced $replace") == 0 &&
                        run("$declaration start instanced $replace dryrun") == 1 &&
                        CommandParticleRecipes.find(dimension, fragments) == null &&
                        run("$declaration with variable ending 0 start instanced $replace") == 1 &&
                        run("pdraw particle emitter edit $fragments with variable ending 1") == 1 &&
                        run("pdraw particle emitter edit $fragments window 0 until 2") == 0 &&
                        CommandParticleRecipes.get(dimension, fragments).recipe.variables["ending"] == 1.0
                } finally {
                    run("pdraw particle delete emitter $fragments")
                    run("pdraw particle delete emitter $solid")
                }
            }
            check("替换条件须匹配组内每份配方的作用域") {
                val solid = "v2_selector_solid"
                val idle = "v2_selector_idle"
                val fragments = "v2_selector_fragments"
                val group = "v2_selector_scope"
                val layout = "sample count 2 rate all max all window 0 until 1"
                val replace = "replace group $group where \"selection>0&&i==0\""
                val launch = "pdraw particle emitter $fragments $layout start instanced $replace"
                try {
                    run("pdraw particle emitter $solid $layout with group $group with variable selection 1 start") == 1 &&
                        run("pdraw particle emitter $idle $layout with group $group") == 1 &&
                        run(launch) == 0 &&
                        CommandParticleRecipes.find(dimension, fragments) == null &&
                        CommandParticleRecipes.get(dimension, solid).handle?.isActive() == true &&
                        run("pdraw particle delete emitter $idle") == 1 &&
                        run(launch) == 1
                } finally {
                    run("pdraw particle delete emitter $fragments")
                    if (CommandParticleRecipes.find(dimension, idle) != null) run("pdraw particle delete emitter $idle")
                    run("pdraw particle delete emitter $solid")
                }
            }
            check("模板按使用位置解析，覆盖和清除独立") {
                val moved = source.withPosition(Vec3(50.0, 70.0, -4.0))
                run("pdraw particle template $name at ~ ~2 ~ sample count 2 orbit vec3(1,0,0) look color red glow") == 1 &&
                    run("pdraw particle use $name as v2_red") == 1 &&
                    run("pdraw particle use $name as v2_blue without orbit look color blue", moved) == 1 &&
                    CommandParticleRecipes.get(dimension, "v2_red").recipe.orbit.isNotEmpty() &&
                    CommandParticleRecipes.get(dimension, "v2_blue").let {
                        it.recipe.orbit.isEmpty() && it.recipe.visual.glowing && it.recipe.birth["color.b"] == "1.0" &&
                            it.anchor.position.x == 50.0 && it.anchor.position.y == 72.0 && it.anchor.position.z == -4.0
                    }
            }
            check("带参数的发射器模板可复用公式和采样布局") {
                val template = "v2_parameterized"
                val definition = """pdraw particle template $template param samples 4 param lift "age * 0.1" param tint red sample count {samples} strand all edge_pairs rate all max all both "vec3(u,{lift},0)" set color.a 0.5 look color {tint} window 4 for 1"""
                run(definition) == 1 &&
                    run("pdraw particle use $template as v2_defaults") == 1 &&
                    run("""pdraw particle use $template as v2_args arg samples 8 arg lift "age + 1" arg tint blue""") == 1 &&
                    run("pdraw particle use $template as v2_args arg unknown 1") == 0 &&
                    run("pdraw particle use $template as v2_args arg samples 7") == 0 &&
                    run("pdraw particle use $template as v2_args arg lift \"0\" arg lift 1") == 0 &&
                    run("pdraw particle template $template param lift 1 both {typo}") == 0 &&
                    run("pdraw particle use $template as v2_defaults dryrun") == 1 &&
                    CommandParticleRecipes.get(dimension, "v2_defaults").recipe.let {
                        it.birth["pos"] == "vec3(u,age * 0.1,0)" && it.seeds.size == 4
                    } &&
                    CommandParticleRecipes.get(dimension, "v2_args").recipe.let {
                        it.seeds.size == 8 && it.strandSamples == 8 && it.rate == 8 && it.maxAlive == 8 &&
                            it.emitFromTick == 4 && it.emitUntilTick == 5 &&
                            it.birth["pos"] == "vec3(u,age + 1,0)" && it.motion["pos"] == it.birth["pos"] &&
                            it.birth["color.b"] == "1.0" && it.birth["color.a"] == "0.5" && it.motion["color.a"] == "0.5"
                    }
            }
            check("模板快照保留锚点与布局") {
                run("pdraw particle template v2_snapshot from emitter v2_blue") == 1 &&
                    run("pdraw particle use v2_snapshot as v2_copy") == 1 &&
                    CommandParticleRecipes.get(dimension, "v2_copy").let {
                        it.recipe.seeds.size == 2 && it.anchor == CommandParticleRecipes.get(dimension, "v2_blue").anchor
                    }
            }
            check("发射器赋值块支持模板参数和阶段覆盖") {
                val template = "v2_assignment_blocks"
                val emitter = "v2_assignment_instance"
                run("pdraw particle template $template param lift 1 with state elapsed 0 " +
                    "let { rise = {lift}; } both { pos.y = rise; scale = 1; } move { elapsed = elapsed + 1; }") == 1 &&
                    run("pdraw particle use $template as $emitter arg lift 2 move { scale = 0.5; }") == 1 &&
                    CommandParticleRecipes.get(dimension, emitter).recipe.let {
                        it.lets["rise"] == "2" && it.birth["pos.y"] == "rise" && it.motion["pos.y"] == "rise" &&
                            it.birth["scale"] == "1" && it.motion["scale"] == "0.5" && it.motion["elapsed"] == "elapsed + 1"
                    }
            }
            check("名字链拒绝循环与被引用的删除") {
                run("pdraw particle emitter v2_child at emitter v2_blue") == 1 &&
                    run("pdraw particle emitter edit v2_blue at emitter v2_child") == 0 &&
                    run("pdraw particle delete emitter v2_blue") == 0 &&
                    run("pdraw particle delete emitter v2_child") == 1
            }
            check("持续发射与爆发独立，停止后可重启") {
                val current = CommandParticleRecipes.get(dimension, name)
                run("pdraw particle start $name") == 0 &&
                    run("pdraw particle burst $name") == 1 && current.activeHandles().size == 2 &&
                    run("pdraw particle stop $name") == 1 && current.activeHandles().size == 2 &&
                    run("pdraw particle start $name") == 1 && current.activeHandles().size == 3 &&
                    run("pdraw particle clear emitter $name") == 1 && current.activeHandles().isEmpty()
            }
            check("实例、GPU 和同步动作") {
                run("pdraw particle emitter v2_inst at 0 60 0 sample count 8 look style soft_dot life 10 start instanced") == 1 &&
                    run("pdraw particle emitter v2_gpu at 0 60 0 sample count 64 look style soft_dot additive glow life 10 burst gpu") == 1 &&
                    run("pdraw particle emitter v2_sync at 0 60 0 sample count 4 life 10 max 64 burst synced") == 1
            }
            check("发射参数接受高容量并校验取值边界") {
                run("pdraw particle template v2_limits sample count 1 look style soft_dot color aqua life 100000 " +
                    "rate 4096 interval 100 max 10000 spacing 0.001 subemit count 512 life 900 speed 48 scale 32") == 1 &&
                    run("pdraw particle template v2_limits sample count 1 max 2147483647") == 1 &&
                    run("pdraw particle template v2_limits sample count 1 rate 1048577") == 0 &&
                    run("pdraw particle template v2_limits sample count 1 max 0") == 0 &&
                    run("pdraw particle delete template v2_limits") == 1
            }
            check("多支投射物独立绑定，首次碰撞结束拖尾") {
                val block = BlockPos(0, 200, 0)
                val saved = level.getBlockState(block)
                val attach = "pdraw particle bind arrow_fx emit v2_trail on impact burst v2_hit stop"
                val selector = "@e[type=minecraft:arrow,tag=pd_selftest_arrow,distance=..8]"
                val unbound = "@e[type=minecraft:arrow,tag=pd_selftest_arrow,tag=!pd_selftest_bound,distance=..8,nbt={inGround:0b}]"
                val bind = "execute positioned 0 201 0 as $unbound at @s store success score @s pd_test_arrow_fx run $attach"
                val mark = "tag @e[type=minecraft:arrow,tag=pd_selftest_arrow,scores={pd_test_arrow_fx=1}] add pd_selftest_bound"
                try {
                    level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState())
                    if (run("scoreboard objectives add pd_test_arrow_fx dummy") <= 0 ||
                        run("pdraw particle template v2_trail sample count 1 look style soft_dot color aqua size 0.10 glow life 9 max 160 spacing 0.20") != 1 ||
                        run("pdraw particle template v2_hit sample count 16 spawn set velocity vec3(0.14*cos(2*PI*u),0.09,0.14*sin(2*PI*u)) move set acceleration.y -0.016 look style soft_dot color gold size 0.15 glow life 12 rate 16") != 1 ||
                        run(attach) != 0 ||
                        run("""summon minecraft:arrow 0.5 201.5 0.5 {Tags:["pd_selftest_arrow"],Motion:[0.0d,-1.0d,0.0d]}""") != 1 ||
                        run("""summon minecraft:arrow 2.5 201.5 0.5 {Tags:["pd_selftest_arrow"]}""") != 1 ||
                        run(bind) != 2 || run(bind) != 2 || run(mark) != 2 || run(bind) != 0
                    ) return@check false
                    val arrows = CommandPlatform.parseEntity(StringReader(selector), single = false)
                        .findEntities(source.withPosition(Vec3(0.0, 201.0, 0.0))).filterIsInstance<Projectile>()
                        .sortedBy { it.x }
                    if (arrows.size != 2 || !arrows.all { EntityParticleEffects.isBound(it, "arrow_fx") }) return@check false
                    val (falling, other) = arrows
                    ServerEntityParticleEffects.onImpact(other, EntityHitResult(falling), canceled = true)
                    falling.tick()
                    if (EntityParticleEffects.trigger(falling, EntityParticleEffects.IMPACT, falling.position()) != 0 ||
                        EntityParticleEffects.trigger(other, EntityParticleEffects.IMPACT, other.position()) != 1 ||
                        EntityParticleEffects.trigger(other, EntityParticleEffects.IMPACT, other.position()) != 0
                    ) return@check false
                    val event = ResourceId("selftest", "signal")
                    val executing = source.withEntity(other)
                    if (run("pdraw particle bind extra on $event burst v2_hit each", executing) != 1 ||
                        EntityParticleEffects.trigger(other, event, other.position()) != 1 ||
                        EntityParticleEffects.trigger(other, event, other.position()) != 1 ||
                        run("pdraw particle unbind ext?a", executing) != 1 ||
                        EntityParticleEffects.trigger(other, event, other.position()) != 0
                    ) return@check false
                    other.discard()
                    !EntityParticleEffects.isBound(other, "arrow_fx")
                } finally {
                    run("execute positioned 0 201 0 run kill $selector")
                    run("scoreboard objectives remove pd_test_arrow_fx")
                    level.setBlockAndUpdate(block, saved)
                }
            }
            check("生物可单独绑定死亡事件") {
                val target = "@e[type=minecraft:pig,tag=pd_selftest_living,limit=1]"
                if (run("""summon minecraft:pig 0.5 201.5 0.5 {Tags:["pd_selftest_living"],NoAI:1b}""") != 1) return@check false
                val pig = CommandPlatform.parseEntity(StringReader(target)).findSingleEntity(source)
                try {
                    run("pdraw particle bind death_fx on death burst v2_hit", source.withEntity(pig)) == 1 &&
                        run("damage $target 100 minecraft:generic") == 1 &&
                        EntityParticleEffects.isBound(pig, "death_fx") &&
                        EntityParticleEffects.trigger(pig, EntityParticleEffects.DEATH, pig.position()) == 0
                } finally {
                    pig.discard()
                }
            }
            check("文字采样与图元") {
                run("pdraw particle emitter v2_text sample text \"SELFTEST\\nV2\" count 512 height 2") == 1 &&
                    CommandParticleRecipes.get(dimension, "v2_text").recipe.seeds.size == 512 &&
                    run("pdraw particle draw text as v2_letters at 0 70 0 text A size 2 count 6000") == 6000 &&
                    run("pdraw particle draw text as v2_letters at 0 70 0 text A count 65537") == 0 &&
                    CommandParticleGroups.get(dimension, "v2_letters")?.group?.size() == 6000
            }
            check("图元合并、颜色公式与出错回滚") {
                val drawn = run("pdraw particle draw sin as $name at 0 70 0 width 4 height 1 cycles 1 count 8 " +
                    "look color expr vec3(u,0,1-u) also expr at 0 70 0 count 4 \"vec3(u, 1, 0)\"")
                val before = CommandParticleGroups.get(dimension, name)
                drawn == 12 && before?.group?.size() == 12 &&
                    run("pdraw particle draw circle as $name at 0 70 0 radius 2 count 4 then rotate 0 0 0 90 4") == 0 &&
                    run("pdraw particle draw dot as $name at 0 70 0 dryrun") == 1 &&
                    CommandParticleGroups.get(dimension, name) === before
            }
            check("编排追加、形变草稿与替换边界") {
                run("pdraw particle group $name program then delay 5 then spin 0 1 0 3") == 2 &&
                    run("pdraw particle group $name program replace then delay 1") == 0 &&
                    run("pdraw particle group $name morph configure slots all \"vec3(i, 70, 0)\" ticks 10") == 1 &&
                    run("pdraw particle group $name morph start") == 1 &&
                    run("pdraw particle group $name morph inspect") == 1 &&
                    run("pdraw particle group $name morph configure slots all " +
                        "\"vec3(cos(u*2*PI)*2, sin(u*2*PI)*2, 0)\" space local ticks 10") == 1 &&
                    run("pdraw particle group $name morph start") == 1 &&
                    run("pdraw particle draw line as v2_auto from 0 70 0 to 4 70 0 count 5 " +
                        "then morph slots all \"vec3(i, 70, 0)\" ticks 5") == 5 &&
                    CommandParticleGroups.get(dimension, "v2_auto")?.group?.size() == 5 &&
                    run("pdraw particle delete group v2_auto") == 1
            }
            check("点集与形变目标源") {
                run("pdraw particle pointset define v2_word text \"AB\" size 1 count 32") == 1 &&
                    PointSets.find(dimension, "v2_word")?.points?.size == 32 &&
                    run("pdraw particle pointset copy v2_word into v2_word_copy") == 1 &&
                    run("pdraw particle pointset transform v2_word_copy translate 1 0 0 scale 2 rotate y 90 mirror x into v2_word_t") == 1 &&
                    PointSets.find(dimension, "v2_word_t")?.points?.size == 32 &&
                    run("pdraw particle pointset combine v2_word_t merge v2_word into v2_word_all") == 1 &&
                    PointSets.find(dimension, "v2_word_all")?.points?.size == 64 &&
                    run("pdraw particle pointset filter v2_word_all \"pos.x > 0\" into v2_word_pos") == 1 &&
                    run("pdraw particle pointset sort v2_word_pos x into v2_word_sorted") == 1 &&
                    run("pdraw particle pointset shuffle v2_word_sorted seed 7 into v2_word_shuffled") == 1 &&
                    run("pdraw particle pointset copy v2_word as v2_word_copy dryrun") == 1 &&
                    run("pdraw particle pointset inspect v2_word_shuffled") == 1 &&
                    run("pdraw particle draw pointset v2_word at 0 70 0 look color aqua") == 32 &&
                    run("pdraw particle emitter v2_ps sample pointset v2_word life 20 rate 1") == 1 &&
                    run("pdraw particle delete emitter v2_ps") == 1 &&
                    run("pdraw particle group $name morph configure target pointset v2_word ticks 5") == 1 &&
                    run("pdraw particle group $name morph start") == 1 &&
                    run("pdraw particle group $name morph inspect") == 1 &&
                    run("pdraw particle group $name morph configure target text \"CD\" size 1 ticks 5") == 1 &&
                    run("pdraw particle group $name morph start") == 1 &&
                    run("pdraw particle group $name morph configure target group v2_letters ticks 5") == 1 &&
                    run("pdraw particle group $name morph start") == 1 &&
                    run("pdraw particle draw line as v2_target from 0 70 0 to 4 70 0 count 5 " +
                        "then morph target text \"EF\" size 1 ticks 5") == 5 &&
                    run("pdraw particle delete group v2_target") == 1 &&
                    run("pdraw particle pointset delete v2_word*") == 7 &&
                    PointSets.names(dimension).none { it.startsWith("v2_word") }
            }
            check("点集线段查询写入命令存储") {
                val id = "particledrawing:selftest_segment"
                val query = "pdraw particle pointset query_segment v2_segment"
                val output = "into storage $id hits.indices"
                run("data remove storage $id sentinel")
                run("pdraw particle pointset define v2_segment points 8 0 0 0 2 1 0 2 1 0 -1 0 0 5 0 0 2 1.01 0 5.1 0 0 4 0 0") == 1 &&
                    run("data modify storage $id sentinel set value 42") == 1 &&
                    run("$query 0 0 0 4 0 0 radius 1 $output") == 6 &&
                    listOf(0, 1, 2, 3, 4, 7).withIndex().all { (position, index) ->
                        run("data get storage $id hits.indices[$position].index") == index
                    } &&
                    run("$query 4 0 0 0 0 0 radius 1 $output") == 6 &&
                    run("$query 0 0 0 4 0 0 radius -1 $output") == 0 &&
                    run("data get storage $id hits.indices") == 6 &&
                    run("$query 0 0 0 4 0 0 radius 1 into storage $id sentinel.indices") == 0 &&
                    run("data get storage $id sentinel") == 42 &&
                    run("$query 99 0 0 99 0 0 radius 0 $output") == 0 &&
                    run("execute if data storage $id hits.indices") == 1 &&
                    run("execute unless data storage $id hits.indices[0]") == 1 &&
                    run("$query 2 1 0 2 1 0 radius 0 $output") == 2 &&
                    run("data get storage $id hits.indices[1].index") == 2 &&
                    PointSets.find(dimension, "v2_segment")?.points?.size == 8
            }
            check("点集按点连续展开出生样本") {
                val points = "v2_seed_axes"
                val template = "v2_repeat_axes"
                val emitter = "v2_seed_streams"
                if (run("pdraw particle pointset define $points points 2 1 0 0 -1 0 0") != 1 ||
                    run("pdraw particle template $template param nodes 2 sample pointset $points " +
                        "repeat_each {nodes} rate all max all") != 1 ||
                    run("pdraw particle use $template as $emitter arg nodes 3 strand 3") != 1
                ) return@check false
                val before = CommandParticleRecipes.get(dimension, emitter)
                before.recipe.let {
                    it.seeds.map { seed -> seed.position.x } == listOf(1.0, 1.0, 1.0, -1.0, -1.0, -1.0) &&
                        it.strandSamples == 3 && it.rate == 6 && it.maxAlive == 6
                } && PointSets.find(dimension, points)?.points?.size == 2 &&
                    run("pdraw particle emitter edit $emitter sample pointset $points repeat_each 32769") == 0 &&
                    CommandParticleRecipes.get(dimension, emitter) === before &&
                    run("pdraw particle emitter edit $emitter sample pointset $points strand 0") == 1 &&
                    CommandParticleRecipes.get(dimension, emitter).recipe.seeds.size == 2
            }
            check("程序模板定义与调用参数") {
                run("pdraw particle program define v2_wave with rx 5 then delay {rx} then morph target text \"W\" size 1 ticks 5") == 1 &&
                    run("pdraw particle program inspect v2_wave") == 1 &&
                    run("pdraw particle draw line as v2_wave_a from 0 70 0 to 1 70 0 count 4 then call v2_wave rx 2") == 4 &&
                    run("pdraw particle draw line as v2_wave_b from 0 70 0 to 1 70 0 count 4 then call v2_wave rx 3") == 4 &&
                    CommandParticleGroups.get(dimension, "v2_wave_a")?.programState?.cursor == 100L &&
                    CommandParticleGroups.get(dimension, "v2_wave_b")?.programState?.cursor == 150L
            }
            check("自定义点集连续形变与草稿重新取点") {
                val set = "pdraw particle pointset define v2_manual points"
                val group = "pdraw particle group v2_manual"
                run("$set 3 -1 0 0 0 1 0 1 0 0") == 1 &&
                    run("$group create at 1000 70 20") == 1 &&
                    run("$group append pointset v2_manual at 1000 70 20") == 3 &&
                    run("$group program then morph target points 3 0 0 0 0 1 0 0 2 0 space local ticks 8 " +
                        "then delay 8 then morph target pointset v2_manual space local ticks 12") == 3 &&
                    CommandParticleGroups.get(dimension, "v2_manual")?.programState?.cursor == 400L &&
                    run("$group morph configure target pointset v2_manual space local ticks 4") == 1 &&
                    run("$group morph start") == 1 &&
                    CommandParticleGroups.get(dimension, "v2_manual")?.morphDraftPointCount == 3 &&
                    run("$set 2 -1 2 0 1 2 0") == 1 &&
                    run("$group morph start") == 1 &&
                    CommandParticleGroups.get(dimension, "v2_manual")?.morphDraftPointCount == 2 &&
                    run("pdraw particle delete group v2_manual") == 1 &&
                    run("pdraw particle pointset delete v2_manual") == 1
            }
            check("程序 if 分支") {
                run("pdraw particle draw line as v2_branch_a from 0 70 0 to 1 70 0 count 4 then if n >= 4 then delay 1 else then delay 3 end") == 4 &&
                    run("pdraw particle draw line as v2_branch_b from 0 70 0 to 1 70 0 count 4 then if n < 4 then delay 1 else then delay 3 end") == 4 &&
                    CommandParticleGroups.get(dimension, "v2_branch_a")?.programState?.cursor == 50L &&
                    CommandParticleGroups.get(dimension, "v2_branch_b")?.programState?.cursor == 150L
            }
            check("程序 repeat") {
                run("pdraw particle draw line as v2_repeat from 0 70 0 to 1 70 0 count 4 then repeat 3 then delay 2 end") == 4 &&
                    CommandParticleGroups.get(dimension, "v2_repeat")?.programState?.cursor == 300L
            }
            check("程序上界错误") {
                run("pdraw particle draw line as v2_bad from 0 70 0 to 1 70 0 count 4 then if n >= 4 then delay 1 else then delay -1 end") == 0 &&
                    run("pdraw particle draw line as v2_bad from 0 70 0 to 1 70 0 count 4 then repeat 65537 then delay 1 end") == 0 &&
                    run("pdraw particle draw line as v2_dry from 0 70 0 to 1 70 0 count 4 then repeat 65536 then delay 1 end dryrun") == 1 &&
                    CommandParticleGroups.get(dimension, "v2_dry") == null
            }
            check("程序嵌套深度") {
                run("pdraw particle program define v2_self then call v2_self") == 1 &&
                    run("pdraw particle draw line as v2_selfg from 0 70 0 to 1 70 0 count 4 then call v2_self") == 0
            }
            check("万粒子形变性能预算") {
                val slots = List(10_000) { index ->
                    MorphSlot(CoreVec3((index % 100) * 0.2, 0.0, (index / 100) * 0.2))
                }
                val particles = List(10_000) { index ->
                    val base = slots[index].position
                    MorphParticle(
                        java.util.UUID(0x5E1F_7E57L, index.toLong() + 1),
                        CoreVec3(base.x + 0.4, 0.2, base.z), CoreVec3.ZERO, index,
                    )
                }
                val started = System.nanoTime()
                val runtime = MorphRuntime(particles, slots, MorphOptions(ticks = 10))
                val setupMs = (System.nanoTime() - started) / 1_000_000.0
                val activeStarted = System.nanoTime()
                repeat(10) { runtime.tick(1.0) }
                val activeMs = (System.nanoTime() - activeStarted) / 1_000_000.0
                val idleStarted = System.nanoTime()
                repeat(1_000) { runtime.tick(1.0) }
                val idleMs = (System.nanoTime() - idleStarted) / 1_000_000.0
                System.out.println(
                    "[PD-SELFTEST][PERF] morph 10k setup=${setupMs}ms active10=${activeMs}ms idle1000=${idleMs}ms",
                )
                runtime.isDone() && setupMs < 3_000.0 && activeMs < 2_000.0 && idleMs < 200.0
            }
            check("程序模板清理") {
                run("pdraw particle program delete v2_*") == 2 &&
                    ProgramTemplates.names(dimension).none { it.startsWith("v2_") } &&
                    run("pdraw particle delete group v2_wave_a") == 1 &&
                    run("pdraw particle delete group v2_wave_b") == 1 &&
                    run("pdraw particle delete group v2_branch_a") == 1 &&
                    run("pdraw particle delete group v2_branch_b") == 1 &&
                    run("pdraw particle delete group v2_repeat") == 1
            }
            check("错峰覆盖取消旧生成，清理按类型查找") {
                run("pdraw particle draw line as $name from 0 70 0 to 1 70 0 count 4 stagger 2 then spin 0 1 0 1") == 4 &&
                    run("pdraw particle draw dot as $name at 0 70 0") == 1 &&
                    run("pdraw particle clear group $name") == 1 &&
                    CommandParticleGroups.get(dimension, name)?.group?.size() == 0 &&
                    CommandParticleRecipes.find(dimension, name) != null
            }
            check("补全使用声明段与维度内对象") {
                run("pdraw particle program define ex_done then delay 1") == 1 &&
                    run("pdraw particle pointset define ex_pts text \"C\" size 1 count 4") == 1 &&
                    suggest("pdraw particle program inspect ").contains("ex_done") &&
                    suggest("pdraw particle draw line as ex_c from 0 60 0 to 1 60 0 count 2 then call ").contains("ex_done") &&
                    suggest("pdraw particle draw pointset ").contains("ex_pts") &&
                    suggest("pdraw particle emitter $name sample pointset ").contains("ex_pts") &&
                    suggest("pdraw particle draw line as ex_p from 0 60 0 to 1 60 0 count 2 then morph target pointset ").contains("ex_pts") &&
                    suggest("pdraw particle draw ").contains("sin") &&
                    suggest("pdraw particle draw cuboid at 0 60 0 width 2 height 2 depth 2 density 7 ").contains("edges") &&
                    suggest("pdraw particle draw dot at 0 60 0 enter ").containsAll(listOf("fade", "grow", "fade_grow")) &&
                    suggest("pdraw particle draw dot at 0 60 0 enter grow 8 ease ").contains("ease_out_quad") &&
                    suggest("pdraw particle emitter $name ").containsAll(listOf("at", "sample", "look", "start")) &&
                    suggest("pdraw particle emitter $name look glow ").let {
                        it.containsAll(listOf("additive", "normal", "none", "start")) && "true" !in it && "false" !in it
                    } &&
                    suggest("pdraw particle emitter $name look glowing n").contains("none") &&
                    "none" !in suggest("pdraw particle emitter $name look billboard ") &&
                    suggest("pdraw particle start ").contains(name) &&
                    suggest("pdraw particle delete template ").contains(name)
            }
            check("控制流示例与点集输出补全") {
                val draw = "pdraw draw dot then "
                val template = "pdraw particle program define ex_branch then "
                val branch = "if n > 4 then delay 2 else then delay 4 end"
                val repeat = "repeat 2 then delay 2 end"
                val copy = "pdraw particle pointset copy ex_pts "
                suggest(draw).containsAll(listOf(branch, repeat, "delay", "call")) &&
                    suggest("${draw}if n > 4 then rep") == listOf(repeat) &&
                    suggest(template).containsAll(listOf(branch, repeat)) &&
                    run("$draw$branch dryrun") == 1 &&
                    run("$draw$repeat dryrun") == 1 &&
                    suggest(copy) == listOf("into") &&
                    suggest("${copy}into ").contains("ex_pts")
            }
            check("外观、资源、模板覆盖与实体选择器补全") {
                val draw = "pdraw particle draw dot at ~ ~ ~"
                val emitter = "pdraw particle emitter $name"
                suggest("$draw look texture particledrawing:builtin/key").contains("particledrawing:builtin/keyframe_glow") &&
                    suggest("$emitter look texture ").contains("particledrawing:builtin/keyframe_glow") &&
                    suggest("$draw look color red ").none { it == "color" || it == "gradient" } &&
                    "model" !in suggest("pdraw particle draw beam from ~ ~ ~ to ~ ~1 ~ look ") &&
                    "gradient" !in suggest("$emitter look ") &&
                    suggest("$emitter look light_falloff ").contains("inverse_square") &&
                    suggest("pdraw particle use $name as preview without look.tex").contains("look.texture") &&
                    suggest("$draw then follow @e[ty").any { it.endsWith("type=") } &&
                    suggest("$emitter with environment entity_type minecraft:arr").contains("minecraft:arrow") &&
                    suggest("$draw then fade_in 10 ease ease_out_qu").contains("ease_out_quad") &&
                    suggest("pdraw help cmd bi").contains("bind")
            }
            check("v2 帮助和可运行示例") {
                run("pdraw") > 0 && run("pdraw draw") > 0 && run("pdraw help quickstart") > 0 &&
                    suggest("pdraw help qu").contains("quickstart") &&
                    HelpCommands.firstDrawing.all { run(it.command.removePrefix("/")) > 0 } &&
                    run("pdraw help") > 0 && run("pdraw help particle") > 0 && run("pdraw help cmd draw") > 0 &&
                    run("pdraw help page 2") > 0 && HelpCommands.exampleGroups.all { group ->
                        group.entries.all { example -> run(example.command.removePrefix("/")) > 0 }
                    }
            }
            check("旧粒子入口已移除") {
                run("pdraw particle batch old kind=emitter") == 0 &&
                    run("pdraw particle group create old at 0 60 0") == 0 &&
                    run("pdraw particle advanced group list") == 0 &&
                    run("pdraw particle group list") == 1
            }
            check("自由镜头需要玩家") { run("pdraw camera pos 0 60 0 0 0 70 0") == 0 }
            check("绘制 API 从同一粒子组句柄等待延迟成员") {
                val group = manager.createGroup(Vec3.ZERO)
                try {
                    Draw.place(group, listOf(Draw.Placement(Vec3.ZERO, delay = 3)))
                    val retrieved = manager.getGroup(group.id) ?: return@check false
                    var applied = false
                    retrieved.program { applied = true }
                    retrieved === group && retrieved.ticksUntilDrawReady() == 4L && !applied
                } finally {
                    group.remove()
                }
            }
            check("力场命令与 API 共用衰减和种子") {
                val wind = ResourceId.parse("studio:breeze")
                val turbulence = ResourceId.parse("studio:eddy")
                val origin = source.withPosition(Vec3.ZERO)
                try {
                    if (run("pdraw particle field wind \"studio:breeze\" 10 0.02 1,0,0 falloff 2", origin) != 1 ||
                        run("pdraw particle emitter field_check at 5.0 0.0 0.0 move set acceleration field.acceleration life 4 burst", origin) != 1
                    ) return@check false
                    val draft = CommandParticleRecipes.get(dimension, "field_check")
                    val world = ServerRecipeWorld(level)
                    val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(draft.recipe, burst = true, world = world)
                    val anchor = world.anchorFrame(draft.anchor)
                    runtime.tickInFrame(anchor)
                    world.beginTick()
                    runtime.tickInFrame(anchor)
                    val particle = runtime.particles.single()
                    kotlin.math.abs(particle.x - 0.005) < 1e-10 &&
                        run("pdraw particle field wind \"studio:breeze\" 10 0.02 1,0,0 falloff 9", origin) == 0 &&
                        run("pdraw particle field turbulence \"studio:eddy\" 10 1 seed -29", origin) == 1 &&
                        ParticleForceFields.spec(level, wind)?.falloff == 2.0 &&
                        ParticleForceFields.spec(level, turbulence)?.seed == -29
                } finally {
                    CommandParticleRecipes.find(dimension, "field_check")?.let {
                        CommandParticleRecipes.remove(dimension, "field_check")
                    }
                    ParticleForceFields.removeAll(level, listOf(wind, turbulence))
                }
            }
            check("匿名组可按名称删除、取消错峰并在过期后回收") {
                val old = CommandParticleGroups.names(dimension).toSet()
                val engine = manager.getEngine()
                fun drawAnonymous(command: String): CommandParticleGroups.Entry? {
                    val prior = CommandParticleGroups.names(dimension).toSet()
                    if (run(command) <= 0) return null
                    val key = CommandParticleGroups.names(dimension).singleOrNull { it !in prior } ?: return null
                    return CommandParticleGroups.get(dimension, key)
                }
                val short = drawAnonymous("pdraw particle draw dot at 0 70 0 life 1") ?: return@check false
                val staged = drawAnonymous("pdraw particle draw line from 0 70 0 to 3 70 0 count 4 stagger 2 then spin 0 1 0 1")
                    ?: return@check false
                val last = drawAnonymous("pdraw particle draw dot at 0 70 0") ?: return@check false
                if (!short.anonymous || !short.name.startsWith("anon:") || engine.pendingDrawCount(staged.group.id) != 3 ||
                    run("pdraw particle delete group ${last.name}") != 1 || engine.getGroup(last.group.id) != null
                ) return@check false
                repeat(2) { engine.tick(level.players()) }
                CommandParticleGroups.pruneAnonymous(dimension)
                if (CommandParticleGroups.get(dimension, short.name) != null) return@check false
                val anonymousCount = CommandParticleGroups.names(dimension).count { it.startsWith("anon:") }
                run("pdraw particle clear group anon:*") == anonymousCount &&
                    engine.pendingDrawCount(staged.group.id) == 0 && engine.getGroup(staged.group.id) == null &&
                    CommandParticleGroups.names(dimension).containsAll(old.filterNot { it.startsWith("anon:") })
            }
            check("通配符按完整名字工作，批量删除保护外部锚点引用") {
                if (run("pdraw particle draw dot as glob.a at 0 70 0") != 1 ||
                    run("pdraw particle draw dot as globXa at 0 70 0") != 1 ||
                    run("pdraw particle delete group glob.?") != 1 ||
                    CommandParticleGroups.get(dimension, "globXa") == null ||
                    run("pdraw particle delete group missing_*") != 0 ||
                    run("pdraw particle emitter glob_root at 0 65 0 start") != 1 ||
                    run("pdraw particle emitter glob_child at emitter glob_root start") != 1 ||
                    run("pdraw particle emitter outside at emitter glob_child") != 1 ||
                    run("pdraw particle delete emitter glob_*") != 0 ||
                    CommandParticleRecipes.find(dimension, "glob_root") == null ||
                    CommandParticleRecipes.find(dimension, "glob_child") == null ||
                    run("pdraw particle delete emitter outside") != 1 ||
                    run("pdraw particle stop glob_*") != 2
                ) return@check false
                val root = CommandParticleRecipes.get(dimension, "glob_root")
                val child = CommandParticleRecipes.get(dimension, "glob_child")
                listOf(root, child).all { draft -> draft.activeHandles().none { ServerParticleSources.isContinuouslyEmitting(it.id) } } &&
                    run("pdraw particle clear emitter glob_*") == 2 &&
                    run("pdraw particle delete emitter glob_*") == 2 &&
                    CommandParticleRecipes.names(dimension).none { it.startsWith("glob_") } &&
                    run("pdraw particle template glob_a sample count 1") == 1 &&
                    run("pdraw particle template glob_b sample count 1") == 1 &&
                    run("pdraw particle delete template glob_?") == 2 &&
                    run("pdraw particle field attract \"pdself:glob_a\" 4 0.5") == 1 &&
                    run("pdraw particle field attract \"pdself:glob_b\" 4 0.5") == 1 &&
                    run("pdraw particle field remove pdself:glob_*") == 2
            }
            check("原子运行时：世界点查询") { run("pdraw runtime world point 0 64 0") == 1 }
            check("原子运行时：世界区域查询") { run("pdraw runtime world region 0 63 0 to 2 64 2 limit 8") >= 1 }
            check("原子运行时：覆盖采样") { run("pdraw runtime sample coverage line 0 64 0 to 4 64 0 footprint 0.5 boundary include") == 9 }
            check("原子运行时：定义与实例") {
                if (run("pdraw particle emitter rt_source at 0 64 0 sample count 2 look style soft_dot life 20 rate 2") != 1 ||
                    run("pdraw runtime definition save rt_recipe param brightness number default 1.0 min 0 max 2 param style enum default soft values soft,hard from emitter rt_source") != 1
                ) return@check false
                run("pdraw runtime instantiate rt_recipe as rt_inst at 0 64 0 from block 0 64 0 bind per_member sample point param brightness 1.5") == 1 &&
                    run("pdraw runtime instance inspect rt_inst") == 1 &&
                    run("pdraw runtime instance members rt_inst") == 1 &&
                    run("pdraw runtime instance rename rt_inst rt_instance") == 1
            }
            check("原子运行时：定义参数 schema 校验") {
                if (run("pdraw runtime definition save rt_bad param hue number max 1 from emitter rt_source") != 1) return@check false
                val rejected = run("pdraw runtime instantiate rt_bad as rt_bad_inst at 0 64 0 dryrun param hue 5") == 0
                val accepted = run("pdraw runtime instantiate rt_bad as rt_bad_ok at 0 64 0 dryrun param hue 0.5") == 1
                run("pdraw runtime definition delete rt_bad") == 1 && rejected && accepted
            }
            // The sampled blocks and their neighbors may start solid on a normal world seed.
            fun clearBlockSurfaceFixture(vararg instanceNames: String) {
                for (name in instanceNames) {
                    if (work.nekow.particledrawing.core.runtime.RuntimeInstances.find(level, name) != null) {
                        run("pdraw runtime instance delete $name")
                    }
                }
                run("fill -1 59 -1 2 61 1 minecraft:air")
            }
            check("原子运行时：方块表面采样") {
                clearBlockSurfaceFixture("rt_surface")
                if (run("setblock 0 60 0 minecraft:stone") != 1 ||
                    run("pdraw runtime instantiate rt_recipe as rt_surface at 0 60 0 from block 0 60 0 bind per_member sample surface footprint 0.5") != 1
                ) return@check false
                val surface = work.nekow.particledrawing.core.runtime.RuntimeInstances.find(level, "rt_surface")
                val samples = surface?.let { work.nekow.particledrawing.core.runtime.RuntimeInstances.memberRecords(it.id).sumOf { member -> member.sampleCount } } ?: 0
                val bound = surface?.let { work.nekow.particledrawing.core.runtime.RuntimeInstances.find(it.id)?.memberSources?.size } ?: 0
                run("pdraw runtime instance stop rt_surface") == 1 &&
                    run("setblock 0 60 0 minecraft:air") == 1 &&
                    samples >= 6 && bound == 1
            }
            check("原子运行时：全表面采样") {
                clearBlockSurfaceFixture("rt_faces_exposed", "rt_faces_all")
                if (run("setblock 0 60 0 minecraft:stone") != 1 ||
                    run("setblock 1 60 0 minecraft:stone") != 1 ||
                    run("pdraw runtime instantiate rt_recipe as rt_faces_exposed at 0 60 0 from block 0 60 0 bind per_member sample surface footprint 0.5") != 1 ||
                    run("pdraw runtime instantiate rt_recipe as rt_faces_all at 0 60 0 from block 0 60 0 bind per_member sample surface footprint 0.5 faces all") != 1
                ) return@check false
                fun sampleCount(name: String): Int =
                    work.nekow.particledrawing.core.runtime.RuntimeInstances.find(level, name)
                        ?.let { instance ->
                            work.nekow.particledrawing.core.runtime.RuntimeInstances.memberRecords(instance.id)
                                .sumOf { member -> member.sampleCount }
                        } ?: 0
                val exposed = sampleCount("rt_faces_exposed")
                val all = sampleCount("rt_faces_all")
                run("pdraw runtime instance stop rt_faces_exposed") == 1 &&
                    run("pdraw runtime instance stop rt_faces_all") == 1 &&
                    run("setblock 0 60 0 minecraft:air") == 1 &&
                    run("setblock 1 60 0 minecraft:air") == 1 &&
                    exposed > 0 && all > exposed
            }
            check("原子运行时：成员存在性与消退过渡") {
                clearBlockSurfaceFixture("rt_present")
                val stone = run("setblock 0 60 0 minecraft:stone")
                val instantiate = run("pdraw runtime instantiate rt_recipe as rt_present at 0 60 0 from block 0 60 0 bind per_member sample point")
                val guard = run("pdraw runtime guard add rt_present member \"*\" retire when \"member.present == 0\" fade 2 on block_break")
                val instance = work.nekow.particledrawing.core.runtime.RuntimeInstances.find(level, "rt_present")
                if (stone != 1 || instantiate != 1 || guard != 1 || instance == null) {
                    throw IllegalStateException("stone=$stone instantiate=$instantiate guard=$guard instance=${instance != null}")
                }
                val before = work.nekow.particledrawing.core.runtime.RuntimeInstances.memberRecords(instance.id).size
                val clock = level.gameTime.toLong() + 1000
                work.nekow.particledrawing.core.runtime.RuntimeInstances.tickDimension(level, clock)
                val air = run("setblock 0 60 0 minecraft:air")
                work.nekow.particledrawing.core.runtime.RuntimeEvents.handleBlockBreak(
                    level, work.nekow.particledrawing.runtime.Pos3i(0, 60, 0), null,
                )
                val records = work.nekow.particledrawing.core.runtime.RuntimeInstances.memberRecords(instance.id)
                val fadingState = records.firstOrNull()?.state
                val stillPresent = records.size == before
                val stopped = run("pdraw runtime instance stop rt_present")
                if (air != 1 || stopped != 1 || fadingState != work.nekow.particledrawing.runtime.MemberState.STOPPING || !stillPresent) {
                    throw IllegalStateException(
                        "air=$air stopped=$stopped before=$before after=${records.size} " +
                            "state=$fadingState states=${records.map { it.state }}",
                    )
                }
                true
            }
            check("原子运行时：可见性与 LOD") {
                if (run("pdraw runtime visibility rt_instance dimension") != 1 ||
                    run("pdraw runtime lod rt_instance full 8 reduced 16 frozen 32") != 1
                ) return@check false
                val instances = work.nekow.particledrawing.core.runtime.RuntimeInstances
                val instance = instances.find(level, "rt_instance") ?: return@check false
                instances.tickDimension(level, server.tickCount.toLong())
                val frozen = instance.frozen
                val disabled = run("pdraw runtime lod rt_instance off") == 1
                frozen && disabled && !instance.frozen
            }
            check("原子运行时：事件退休使用服务端调度刻") {
                if (run("pdraw runtime instantiate rt_recipe as rt_grace at 0 64 0 bind none") != 1 ||
                    run("pdraw runtime guard add rt_grace retire when \"members > 0\" on block_break grace 10") != 1
                ) return@check false
                val instances = work.nekow.particledrawing.core.runtime.RuntimeInstances
                val events = work.nekow.particledrawing.core.runtime.RuntimeEvents
                val dimension = work.nekow.particledrawing.core.runtime.RuntimeWorlds.dimension(level)
                val instance = instances.find(level, "rt_grace") ?: return@check false
                val now = server.tickCount.toLong()
                val oldWorldTime = now + 100_000L
                try {
                    instances.tickDimension(level, now)
                    events.emit(work.nekow.particledrawing.runtime.WorldEvent(
                        work.nekow.particledrawing.runtime.WorldEventType.BLOCK_BREAK, dimension, oldWorldTime,
                    ))
                    instances.tickDimension(level, now + 9L)
                    events.emit(work.nekow.particledrawing.runtime.WorldEvent(
                        work.nekow.particledrawing.runtime.WorldEventType.BLOCK_PLACE, dimension, oldWorldTime + 9L,
                    ))
                    val beforeDeadline = instances.find(instance.id) != null
                    instances.tickDimension(level, now + 10L)
                    events.emit(work.nekow.particledrawing.runtime.WorldEvent(
                        work.nekow.particledrawing.runtime.WorldEventType.BLOCK_PLACE, dimension, oldWorldTime + 9L,
                    ))
                    beforeDeadline && instances.find(instance.id) == null
                } finally {
                    instances.find(instance.id)?.let { instances.stop(it.id, remove = true) }
                    instances.tickDimension(level, now)
                }
            }
            check("原子运行时：恢复时预算耗尽后重新绑定") {
                val instances = work.nekow.particledrawing.core.runtime.RuntimeInstances
                val runtime = work.nekow.particledrawing.core.runtime.RuntimeServer
                val existing = instances.find(level, "rt_instance") ?: return@check false
                val snapshot = instances.snapshotOf(existing).copy(id = UUID.randomUUID(), name = "rt_rebind")
                val key = work.nekow.particledrawing.runtime.BudgetKey(
                    work.nekow.particledrawing.runtime.BudgetScope.GLOBAL,
                    work.nekow.particledrawing.runtime.BudgetLedger.GLOBAL_OWNER,
                    work.nekow.particledrawing.runtime.RuntimeResource.BIRTHS_PER_TICK,
                )
                val previousBudget = runtime.budget.status().firstOrNull { it.key == key } ?: return@check false
                try {
                    runtime.budget.configure(key, 0L)
                    runtime.budget.beginTick()
                    if (instances.restoreFromSnapshots(listOf(snapshot)) != 1) return@check false
                    val restored = instances.find(snapshot.id) ?: return@check false
                    val paused = !restored.active && restored.memberSources.isEmpty()
                    instances.tickDimension(level, server.tickCount.toLong())
                    val stillPaused = !restored.active && restored.memberSources.isEmpty()
                    runtime.budget.configure(key, previousBudget.limit, previousBudget.priority, previousBudget.weight)
                    runtime.budget.beginTick()
                    instances.tickDimension(level, server.tickCount.toLong() + 1L)
                    paused && stillPaused && restored.active && restored.memberSources.size == existing.memberSources.size
                } finally {
                    runtime.budget.configure(key, previousBudget.limit, previousBudget.priority, previousBudget.weight)
                    runtime.budget.beginTick()
                    instances.find(snapshot.id)?.let { instances.stop(it.id, remove = true) }
                    instances.tickDimension(level, server.tickCount.toLong())
                }
            }
            check("原子运行时：实例守卫") {
                run("pdraw runtime guard add rt_instance keep while \"members > 0\" cadence 20 stop") == 1 &&
                    run("pdraw runtime guard list rt_instance") == 1 &&
                    run("pdraw runtime guard remove rt_instance *") == 1
            }
            check("命令组：状态查询") {
                if (run("pdraw particle draw cuboid as st_status at 0 60 0 size 2 density 3 edges") <= 0) return@check false
                run("pdraw particle group st_status status") == 1 &&
                    run("pdraw particle delete group st_status") == 1
            }
            check("命令组：延迟失败可查询") {
                val dim = work.nekow.particledrawing.util.ParticleUtils.dimensionUUID(level)
                val group = ParticleManager.of(level).createGroup(0.5, 64.0, 0.5)
                val entry = CommandParticleGroups.install(dim, "st_error", group)
                CommandParticleGroups.reportError(entry, IllegalStateException("delayed boom"))
                val visible = entry.lastError?.contains("delayed boom") == true
                visible && run("pdraw particle group st_error status") == 1 &&
                    run("pdraw particle delete group st_error") == 1
            }
            check("命令：member 输入作用域") {
                // 实例级守卫与事件过滤器不提供成员上下文，必须显式拒绝而不是编译后永不生效。
                run("pdraw runtime event subscribe block_break where \"member.present == 0\"") == 0 &&
                    run("pdraw runtime guard add rt_instance retire when \"member.present == 0\" cadence 1") == 0
            }
            check("原子运行时：事件订阅与派发") {
                run("pdraw runtime event subscribe block_break where \"event.pos.x >= 0\" priority 1 label st_break") == 1 &&
                    run("pdraw runtime event list") >= 1 &&
                    run("pdraw runtime event emit selftest:signal at 0 64 0 payload power 2") == 1 &&
                    run("pdraw runtime event unsubscribe st_break") == 1
            }
            check("原子运行时：预算、指标与快照") {
                val budget = run("pdraw runtime budget set global * births_per_tick 1000 priority 1")
                val list = run("pdraw runtime budget list")
                val metrics = run("pdraw runtime metrics instance rt_instance")
                val save = run("pdraw runtime snapshot save selftest")
                val stop = run("pdraw runtime instance stop rt_instance")
                val removed = run("pdraw runtime budget remove global *")
                if (budget != 1 || list < 1 || metrics < 1 || save != 1 || stop != 1 || removed < 0) {
                    throw IllegalStateException("budget=$budget list=$list metrics=$metrics save=$save stop=$stop removed=$removed")
                }
                true
            }
            check("原子运行时：预算实际扣减") {
                if (run("pdraw runtime budget set global * births_per_tick 1000 priority 1") != 1) return@check false
                work.nekow.particledrawing.core.runtime.RuntimeServer.budget.beginTick()
                val ok = work.nekow.particledrawing.core.runtime.RuntimeServer.budget.request(
                    work.nekow.particledrawing.runtime.BudgetScope.GLOBAL,
                    work.nekow.particledrawing.runtime.BudgetLedger.GLOBAL_OWNER,
                    work.nekow.particledrawing.runtime.RuntimeResource.BIRTHS_PER_TICK,
                    1000,
                ) == 1000L &&
                    work.nekow.particledrawing.core.runtime.RuntimeServer.budget.request(
                        work.nekow.particledrawing.runtime.BudgetScope.GLOBAL,
                        work.nekow.particledrawing.runtime.BudgetLedger.GLOBAL_OWNER,
                        work.nekow.particledrawing.runtime.RuntimeResource.BIRTHS_PER_TICK,
                        10,
                    ) == 0L
                run("pdraw runtime budget remove global *")
                ok
            }
            check("原子运行时：快照恢复往返") {
                val list = run("pdraw runtime snapshot list")
                val added = run("pdraw runtime snapshot restore selftest")
                val restored = work.nekow.particledrawing.core.runtime.RuntimeInstances.records().any { it.name == "rt_instance" }
                val stop = run("pdraw runtime instance stop rt_instance")
                val delete = run("pdraw runtime definition delete rt_recipe")
                val removed = run("pdraw runtime budget remove global *")
                if (list < 1 || added < 1 || !restored || stop != 1 || delete != 1 || removed < 0) {
                    throw IllegalStateException(
                        "list=$list added=$added restored=$restored stop=$stop delete=$delete removed=$removed " +
                            "names=${work.nekow.particledrawing.core.runtime.RuntimeInstances.records().map { it.name }}",
                    )
                }
                true
            }
            check("原子运行时：自定义事件") {
                run("pdraw runtime event subscribe custom selftest:signal label st_custom") == 1 &&
                    run("pdraw runtime event emit selftest:signal at 0 64 0") == 1 &&
                    run("pdraw runtime event unsubscribe st_custom") == 1
            }
            check("原子运行时：命令绑定已注册配方") {
                val id = ResourceId("selftest", "registered_runtime")
                val missing = ResourceId("selftest", "missing_runtime")
                val recipeId = ResourceId("selftest", java.util.UUID.randomUUID().toString())
                if (runCatching { ParticleRuntime.defineRecipe(id, missing) }.exceptionOrNull() !is IllegalArgumentException ||
                    ParticleRuntime.definition(id) != null
                ) return@check false
                val motion = linkedMapOf("pos.x" to "0")
                ParticleRuntime.registerRecipe(
                    recipeId, ParticleRecipe(seeds = ParticleSampling.count(1), rate = 1, lifetime = 20, motion = motion),
                )
                motion["pos.x"] = "("
                val definition = ParticleRuntime.defineRecipe(id, recipeId)
                val encoded = work.nekow.particledrawing.runtime.RuntimeJson.encodeDefinitions(listOf(definition))
                try {
                    if (work.nekow.particledrawing.runtime.RuntimeJson.decodeDefinitions(encoded).single().source != definition.source ||
                        run("pdraw runtime instantiate selftest:registered_runtime as rt_registered at 0 64 0 bind per_member sample point") != 1
                    ) return@check false
                    ParticleRuntime.instance(level, "rt_registered")?.details()?.boundSources == 1
                } finally {
                    ParticleRuntime.instance(level, "rt_registered")?.stop(remove = true)
                    ParticleRuntime.removeDefinition(id)
                }
            }
            check("原子运行时：API 与命令共享事件通道") {
                val key = ResourceId("selftest", "api_bridge")
                var power: Double? = null
                val subscription = ParticleRuntime.subscribe(EventFilter(customKeys = setOf(key)), once = true) { event ->
                    power = event.payload["power"]
                }
                try {
                    if (run("pdraw runtime event emit selftest:api_bridge payload power 2") != 1 || power != 2.0 ||
                        ParticleRuntime.subscriptions().any { it.id == subscription.id }
                    ) return@check false
                    if (run("pdraw runtime event subscribe custom selftest:api_bridge label st_api_bridge") != 1) return@check false
                    val report = ParticleRuntime.emitWithReport(level, key)
                    report.delivered == 1 && report.errors.isEmpty()
                } finally {
                    subscription.unsubscribe()
                    ParticleRuntime.unsubscribe("st_api_bridge")
                }
            }
            CommandParticleGroups.clearPrepared(dimension)
            CommandParticleRecipes.discard(dimension)
            ServerParticleSources.discard(dimension)
            check("配方来源：停止、更新和自然回收保持来源计数") {
                val baseline = ServerParticleSources.activeCount()
                val recipe = ParticleRecipe(seeds = ParticleSampling.count(1), rate = 1, lifetime = 2, maxAlive = 2)
                val anchor = work.nekow.particledrawing.api.RecipeAnchor(CoreVec3(0.5, 64.0, 0.5))
                val sources = work.nekow.particledrawing.api.ParticleSources
                val plan = SourceLaunch.synced()
                if (sources.checkLaunch(level, recipe, anchor, plan) != ParticleRecipeMode.STANDARD ||
                    ServerParticleSources.activeCount() != baseline) return@check false
                val finite = sources.start(level, recipe, anchor)
                val infinite = sources.start(level, recipe.copy(lifetime = -1), anchor)
                val synced = sources.launch(level, recipe, anchor, plan)
                try {
                    if (ServerParticleSources.activeCount() != baseline + 3) return@check false
                    infinite.stop()
                    infinite.stop()
                    finite.stop()
                    if (ServerParticleSources.activeCount() != baseline + 2) return@check false
                    synced.remove()
                    synced.remove()
                    if (ServerParticleSources.activeCount() != baseline + 1) return@check false
                    // 持续配方停发后，即使仍有高频 update/stop，也必须在原退场期限内释放。
                    repeat(8) {
                        if (finite.isActive()) {
                            finite.update(recipe)
                            finite.stop()
                        }
                        ServerParticleSources.tick(server)
                    }
                    !finite.isActive() && !infinite.isActive() && ServerParticleSources.activeCount() == baseline
                } finally {
                    finite.remove()
                    infinite.remove()
                    synced.remove()
                }
            }
            PointSets.discard(dimension)
            work.nekow.particledrawing.command.v2.ProgramTemplates.discard(dimension)
            work.nekow.particledrawing.command.v2.EmitterCommands.discard(dimension)
        } catch (error: Exception) {
            failures += "自检启动失败: ${error.javaClass.simpleName}: ${error.message}"
        }

        val logger = org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing")
        if (failures.isEmpty()) {
            System.getProperty("pd.selftest.result")?.let { java.io.File(it).writeText("PASS") }
            logger.info("$MARK PASS ($checks 项)")
        } else {
            for (failure in failures) logger.error("$MARK FAIL: {}", failure)
            logger.error("$MARK 失败 ${failures.size} 项 / 共 $checks 项")
        }
    }
}
