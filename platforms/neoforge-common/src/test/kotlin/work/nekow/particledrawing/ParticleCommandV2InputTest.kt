package work.nekow.particledrawing

import work.nekow.particledrawing.selftest.SuggestionPacket
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.context.StringRange
import com.mojang.brigadier.suggestion.Suggestion
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import com.mojang.brigadier.suggestion.Suggestions
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import work.nekow.particledrawing.animation.morph.MorphSpace
import work.nekow.particledrawing.animation.recipe.ParticleBlockReader.TokenSink
import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.script.parseExpression
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.command.CommandParticleRecipes.Draft
import work.nekow.particledrawing.command.CommandPreview
import work.nekow.particledrawing.command.CommandPreview.Kind
import work.nekow.particledrawing.command.CommandSuggestionCatalog
import work.nekow.particledrawing.command.CommandSuggestionRange
import work.nekow.particledrawing.command.v2.CommandInput
import work.nekow.particledrawing.command.v2.CommandLook
import work.nekow.particledrawing.command.v2.EmitterDeclaration
import work.nekow.particledrawing.command.v2.EmitterDeclaration.Companion.prepareRecipe
import work.nekow.particledrawing.command.v2.GroupActions
import work.nekow.particledrawing.command.v2.PointSetCommands
import work.nekow.particledrawing.command.v2.PointTarget
import work.nekow.particledrawing.command.v2.PointTargets
import work.nekow.particledrawing.command.v2.ProgramCommands
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.pointset.PointAxis
import work.nekow.particledrawing.pointset.PointTransform
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import work.nekow.particledrawing.math.Vec3
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParticleCommandV2InputTest {
    @Test fun bareAndQuotedFormulasAreSingleArguments() {
        val input = CommandInput("""spawn vec3(u,0,0) filter "u > 0.2" """)
        input.expect("spawn")
        assertEquals("vec3(u,0,0)", input.formula("position"))
        input.expect("filter")
        assertEquals("u > 0.2", input.formula("condition"))
        input.finish()
    }

    @Test fun quotesAndBackslashesRoundTrip() {
        val value = """模型 "a\b" """
        val quoted = CommandInput.quote(value)
        val input = CommandInput(quoted)
        assertEquals(value, input.value("text"))
        input.finish()
        assertFailsWith<CommandSyntaxException> { CommandInput(quoted + "tail").value("text") }
    }

    @Test fun imageSpacingAndEmissionSpacingAreIndependent() {
        val binding = EmitterDeclaration.Binding(null, "sample")
        val draft = Draft(RecipeAnchor(Vec3.ZERO))
        val input = CommandInput("sample image file sprite.png pixel_spacing 0.125 spacing 2")
        EmitterDeclaration.parse(input, emptyList()).apply(draft, binding)
        input.finish()
        assertEquals(0.125, draft.imageOptions.spacing)
        assertEquals(2.0, draft.recipe.spacing)
    }

    @Test fun draftOnlyEditsDoNotResendTheLiveRecipe() {
        fun changesRecipe(text: String): Boolean {
            val input = CommandInput(text)
            val without = EmitterDeclaration.without(input)
            val declaration = EmitterDeclaration.parse(input, emptyList())
            input.finish()
            return without.changesRecipe || declaration.changesRecipe
        }
        assertFalse(changesRecipe("with change { color.r = 0.5; scale = 2; }"))
        assertFalse(changesRecipe("without change"))
        assertFalse(changesRecipe("with group rings with select \"i > 0\" with change scale 2"))
        assertFalse(changesRecipe("without group.rings without select without change.scale"))
        assertTrue(changesRecipe("without move with change scale 2"))
        assertTrue(changesRecipe("look glow with change scale 2"))
    }

    @Test fun overridesRetainLetOrderAndUnchangedAppearance() {
        val binding = EmitterDeclaration.Binding(null, "sample")
        val draft = Draft(RecipeAnchor(Vec3.ZERO))
        val base = CommandInput("let a1 1 let a2 a1 spawn vec3(a2,0,0) orbit vec3(1,0,0) look color red glow")
        EmitterDeclaration.parse(base, emptyList()).apply(draft, binding)
        draft.prepareRecipe()
        val override = CommandInput("without orbit let a1 2 look color expr vec3(0,0,1)")
        EmitterDeclaration.without(override).apply(draft, binding)
        EmitterDeclaration.parse(override, emptyList()).apply(draft, binding)
        override.finish()
        draft.prepareRecipe()
        assertEquals(listOf("a1", "a2"), draft.recipe.lets.keys.toList())
        assertEquals("2", draft.recipe.lets["a1"])
        assertEquals("", draft.recipe.orbit)
        assertEquals("vec3(0,0,1)", draft.recipe.birth["color"])
        assertTrue(draft.recipe.visual.glowing)
    }

    @Test fun appearanceAliasesAndSizeModesCannotBeRepeated() {
        assertFailsWith<CommandSyntaxException> { CommandLook.parse(CommandInput("glow glowing")) }
        assertFailsWith<CommandSyntaxException> { CommandLook.parse(CommandInput("size 0.2 size_relative 1 2")) }
    }

    @Test fun emitterSectionsCanBeMixedWithoutReorderingLets() {
        val draft = Draft(RecipeAnchor(Vec3.ZERO))
        val input = CommandInput(
            "life 40 let radius 2 sample count 3 sim_range 32 preserve " +
                "move set vx speed let speed radius/2 subemit count 1 life 10 start",
        )
        EmitterDeclaration.parse(input, emptyList()).apply(draft, EmitterDeclaration.Binding(null, "mixed"))
        input.expect("start")
        input.finish()
        assertEquals(listOf("radius", "speed"), draft.recipe.lets.keys.toList())
        assertEquals("speed", draft.recipe.motion["vx"])
        assertEquals(40, draft.recipe.lifetime)
        assertEquals(10, draft.recipe.subEmit?.lifetime)
        assertTrue(draft.recipe.preserveSimulation)
        assertFailsWith<CommandSyntaxException> {
            EmitterDeclaration.parse(CommandInput("life 40 rate 2 life 30"), emptyList())
        }
    }

    @Test fun emitterUpdatesCanBeDeclaredOverriddenAndRemoved() {
        val draft = Draft(RecipeAnchor(Vec3.ZERO))
        val binding = EmitterDeclaration.Binding(null, "oscillator")
        val input = CommandInput("""update set gain "gain + dt" with variable gain 1 start""")
        EmitterDeclaration.parse(input, emptyList()).apply(draft, binding)
        input.expect("start")
        input.finish()
        draft.prepareRecipe()
        assertEquals(mapOf("gain" to "gain + dt"), draft.recipe.emitterUpdate)
        val remove = CommandInput("without update.gain")
        EmitterDeclaration.without(remove).apply(draft, binding)
        remove.finish()
        assertTrue(draft.recipe.emitterUpdate.isEmpty())
        assertFailsWith<CommandSyntaxException> {
            EmitterDeclaration.parse(CommandInput("update set gain 1 update set gain 2"), emptyList())
        }
    }

    @Test fun emitterAssignmentsUseTheSameRecipeAsSeparateFields() {
        fun draft(raw: String): Draft {
            val result = Draft(RecipeAnchor(Vec3.ZERO))
            val input = CommandInput(raw)
            EmitterDeclaration.parse(input, emptyList()).apply(result, EmitterDeclaration.Binding(null, "band"))
            input.finish()
            result.prepareRecipe()
            return result
        }
        val old = draft(
            """with variable drift 1 with state elapsed 0 let step_size "drift / 2" let rise "age * step_size"
               update set drift "drift + dt" both set pos.x u set pos.y rise move set elapsed "elapsed + 1"
               spawn set color vec3(1,0,0) with change scale 1 with change color.a 0.5""",
        )
        val new = draft(
            """with variable drift 1 with state elapsed 0
               let { /* Offset on each tick; see rise. } */ step_size = drift / 2; rise = age * step_size; }
               update { drift = drift + dt } both {pos.x=u; pos.y=rise}
               move { elapsed = elapsed + 1; } spawn { color = vec3(1,0,0) }
               with change { scale = 1; color.a = 0.5 }""",
        )
        assertEquals(old.recipe.lets.toList(), new.recipe.lets.toList())
        assertEquals(old.recipe.emitterUpdate, new.recipe.emitterUpdate)
        assertEquals(old.recipe.birth, new.recipe.birth)
        assertEquals(old.recipe.motion, new.recipe.motion)
        assertEquals(old.changes, new.changes)
        assertEquals(mapOf("pos.y" to "age * 2"), EmitterDeclaration.selectedMotion(CommandInput("{ pos.y = age * 2 }")))
    }

    @Test fun emitterAssignmentsKeepTemplateValuesAndNestedFormulaSyntax() {
        val code = """when (i) { 0 -> {height}; else -> ("};" == "};" ? 2 : 3) }"""
        val input = CommandInput("both { pos.y = $code; } spawn {position}")
        input.templateValues(mapOf("height" to "1 + 2", "position" to "vec3(0,0,0)"))
        val draft = Draft(RecipeAnchor(Vec3.ZERO))
        EmitterDeclaration.parse(input, emptyList()).apply(draft, EmitterDeclaration.Binding(null, "band"))
        input.finish()
        val expanded = draft.recipe.motion.getValue("pos.y")
        assertEquals(code.replace("{height}", "1 + 2"), expanded)
        parseExpression(expanded)
        assertEquals("vec3(0,0,0)", draft.rawBirth?.get("pos"))
    }

    @Test fun emitterAssignmentsRejectIncompleteBlocksAndDuplicates() {
        for (raw in listOf("let { }", "both { pos.x 1 }", "both { pos.x = }", "move { pos.x = 1;",
            "let rise 1 let { rise = 2 }", "spawn { scale = 1 } both set scale 2")) {
            assertFailsWith<CommandSyntaxException>(raw) {
                EmitterDeclaration.parse(CommandInput(raw), emptyList())
            }
        }
        val raw = "let { spread = 2; } both { pos.x = spre"
        val input = CommandInput(raw, suggesting = true)
        input.parsePreview(0) { EmitterDeclaration.parse(input, emptyList()) }
        val suggestion = input.suggestions(SuggestionsBuilder(raw, 0)).build().list.single()
        assertEquals("spread", suggestion.text)
        assertEquals(raw.indexOf("spre", raw.indexOf("both")), suggestion.range.start)
    }

    @Test fun sharedOutputsKeepPhaseSemanticsAndCanBeClearedTogether() {
        val binding = EmitterDeclaration.Binding(null, "band")
        val draft = Draft(RecipeAnchor(Vec3.ZERO))
        val input = CommandInput("both vec3(u,age,0) set color.a age/life set scale 0.5 look color #20D9FF")
        EmitterDeclaration.parse(input, emptyList()).apply(draft, binding)
        input.finish()
        draft.prepareRecipe()
        val shared = mapOf("pos" to "vec3(u,age,0)", "color.a" to "age/life", "scale" to "0.5")
        assertEquals(shared, draft.recipe.motion)
        assertEquals(shared, draft.recipe.birth.filterKeys { it in shared })
        assertEquals("1.0", draft.recipe.birth["color.b"])

        val edit = CommandInput("without both.color.a without move.pos move set pos.x 1")
        EmitterDeclaration.without(edit).apply(draft, binding)
        EmitterDeclaration.parse(edit, emptyList()).apply(draft, binding)
        edit.finish()
        draft.prepareRecipe()
        assertEquals("1.0", draft.recipe.birth["color.a"])
        assertEquals(shared["pos"], draft.recipe.birth["pos"])
        assertEquals(mapOf("scale" to "0.5", "pos.x" to "1"), draft.recipe.motion)

        assertFailsWith<CommandSyntaxException> {
            EmitterDeclaration.parse(CommandInput("spawn set color.a 1 both set color.a 0.5"), emptyList())
        }
        assertFailsWith<CommandSyntaxException> {
            EmitterDeclaration.without(CommandInput("without both.color.a without move.color.a"))
        }
        EmitterDeclaration.parse(CommandInput("both vec3(0,0,0) move set pos.x 1"), emptyList()).apply(draft, binding)
        assertFailsWith<IllegalArgumentException> { draft.prepareRecipe() }
    }

    @Test fun sampleCountsAreResolvedAgainAfterOverrides() {
        val binding = EmitterDeclaration.Binding(null, "band")
        val draft = Draft(RecipeAnchor(Vec3.ZERO))
        EmitterDeclaration.parse(CommandInput("sample count 6 strand all edge_pairs rate all max all window 4 for 1"),
            emptyList()).apply(draft, binding)
        draft.recipe = draft.recipe.copy(seeds = ParticleSampling.countSequence(draft.count))
        draft.prepareRecipe()
        assertEquals(listOf(6, 6, 6), listOf(draft.recipe.strandSamples, draft.recipe.rate, draft.recipe.maxAlive))
        assertEquals(4, draft.recipe.emitFromTick)
        assertEquals(5, draft.recipe.emitUntilTick)

        val copy = draft.copyDraft()
        val edit = CommandInput("without max sample count 8 rate 2")
        EmitterDeclaration.without(edit).apply(copy, binding)
        EmitterDeclaration.parse(edit, emptyList()).apply(copy, binding)
        copy.recipe = copy.recipe.copy(seeds = ParticleSampling.countSequence(copy.count))
        copy.prepareRecipe()
        assertEquals(8, copy.recipe.strandSamples)
        assertEquals(2, copy.recipe.rate)
        assertEquals(ParticleRecipe.MAX_ALIVE, copy.recipe.maxAlive)
        assertFailsWith<CommandSyntaxException> {
            EmitterDeclaration.parse(CommandInput("window 999999 for 2"), emptyList())
        }
    }

    @Test fun declarationCompletionUsesTheCurrentFieldPosition() {
        val raw = "life 40 sa"
        val input = CommandInput(raw, suggesting = true)
        EmitterDeclaration.parse(input, emptyList())
        assertEquals(listOf("life 40 sample"), input.suggestions(SuggestionsBuilder(raw, 0)).build().list.map { it.apply(raw) })
    }

    @Test fun suggestionsReplaceOnlyTheCurrentArgument() {
        val input = CommandInput("name sam", suggesting = true)
        assertEquals("name", input.name())
        assertTrue(!input.take("sample"))
        val prefix = "pdraw particle emitter "
        val builder = input.suggestions(SuggestionsBuilder(prefix + "name sam", prefix.length))
        assertEquals(prefix + "name sample", builder.build().list.single().apply(builder.input))
    }

    @Test fun completedTokensDoNotOfferJoinedKeywords() {
        val raw = "name sample"
        val input = CommandInput(raw, suggesting = true)
        input.name()
        input.expect("sample")
        input.take("count")
        assertTrue(input.suggestions(SuggestionsBuilder(raw, 0)).build().isEmpty)
    }

    @Test fun previewReportsTheInvalidTokenAndSurvivesTheVanillaSuggestionPacket() {
        val head = "/pdraw particle draw circle "
        val raw = "radius oops"
        val input = CommandInput(raw, suggesting = true)
        val preview = input.parsePreview(head.length) {
            input.expect("radius")
            input.number("radius")
        }
        assertEquals(head.length + raw.indexOf("oops"), preview.errorStart)
        assertEquals(CommandPreview.Kind.KEYWORD, preview.spans.first().kind)
        val builder = SuggestionsBuilder(head + raw, head.length + raw.indexOf("oops")).suggest("1")
        val packet = ClientboundCommandSuggestionsPacket(1, preview.attach(builder.build(), builder.input.length))
        val suggestions = SuggestionPacket.suggestions(packet)
        assertEquals(builder.start, suggestions.range.start)
        assertEquals(head + "radius 1", suggestions.list.single { !CommandPreview.isMarker(it) }.apply(builder.input))
        assertEquals(preview, CommandPreview.decode(suggestions.list.single(CommandPreview::isMarker), builder.input.length))
    }

    @Test fun composePreviewColorsDrawsAndNestedFormulas() {
        val body = "{ path circle plane xz radius 2; " +
            "draw curve (vec3(12*sample.u,sin(2*PI*sample.u),0)) render ribbon samples 8; " +
            "draw path from (time.s) to (time.s-0.2) render ribbon samples 4 " +
            "{ look { color = rgb(1,0,0); glow additive } } } dryrun"
        val (text, preview) = particleBlockPreview("compose", body, ParticleComposition::parse)

        assertNull(preview.errorStart, preview.message?.string)
        assertPreviewColors(text, preview,
            "at" to Kind.KEYWORD, "~ ~2 ~" to Kind.NUMBER, "{" to Kind.OPERATOR, ";" to Kind.OPERATOR,
            "draw" to Kind.KEYWORD, "curve" to Kind.KEYWORD, "path" to Kind.KEYWORD, "xz" to Kind.VALUE,
            "from" to Kind.KEYWORD, "to" to Kind.KEYWORD, "ribbon" to Kind.VALUE, "8" to Kind.NUMBER,
            "vec3" to Kind.FUNCTION, "sin" to Kind.FUNCTION, "12" to Kind.NUMBER, "PI" to Kind.NUMBER,
            "sample" to Kind.VARIABLE, "." to Kind.OPERATOR, "u" to Kind.VARIABLE,
            "look" to Kind.KEYWORD, "rgb" to Kind.FUNCTION, "additive" to Kind.VALUE, "dryrun" to Kind.KEYWORD,
        )
    }

    @Test fun emitterBlockPreviewColorsPhasesAndState() {
        val body = "{ emit stream rate 2 max 16; life 60 ticks; init { let phase = rand01(2); }; " +
            "state { energy = 0; }; tick { energy = energy+0.05; }; " +
            "frame { pos = vec3(phase,energy,time.s); }; look { texture minecraft:flame; size 0.2; } }"
        val (text, preview) = particleBlockPreview("emitter", body, ParticleEmitterBlock::parse)

        assertNull(preview.errorStart, preview.message?.string)
        assertPreviewColors(text, preview,
            "stream" to Kind.KEYWORD, "rate" to Kind.KEYWORD, "16" to Kind.NUMBER,
            "init" to Kind.KEYWORD, "state" to Kind.KEYWORD, "tick" to Kind.KEYWORD, "frame" to Kind.KEYWORD,
            "let" to Kind.KEYWORD, "phase" to Kind.VARIABLE, "rand01" to Kind.FUNCTION,
            "energy" to Kind.VARIABLE, "=" to Kind.OPERATOR, "0.05" to Kind.NUMBER,
            "pos" to Kind.VARIABLE, "vec3" to Kind.FUNCTION, "minecraft:flame" to Kind.VALUE, "0.2" to Kind.NUMBER,
        )
    }

    @Test fun unfinishedParticleBlocksKeepTheColorsThroughTheCaret() {
        val (compose, composePreview) = particleBlockPreview(
            "compose", "{ draw curve (vec3(12*sample.u,sin(2*PI*sample.u", ParticleComposition::parse,
        )
        assertEquals(compose.length, composePreview.errorStart)
        assertPreviewColors(compose, composePreview, "draw" to Kind.KEYWORD, "sin" to Kind.FUNCTION, "u" to Kind.VARIABLE)

        val (emitter, emitterPreview) = particleBlockPreview(
            "emitter", "{ emit burst count 8; frame { pos = vec3(time.s, 0", ParticleEmitterBlock::parse,
        )
        assertEquals(emitter.length, emitterPreview.errorStart)
        assertPreviewColors(emitter, emitterPreview, "frame" to Kind.KEYWORD, "vec3" to Kind.FUNCTION, "0" to Kind.NUMBER)
    }

    @Test fun longComposePreviewKeepsAllSpansInTheSuggestion() {
        val formula = "1+".repeat(1500) + "1"
        val body = "{ let a = $formula; let b = $formula; let c = $formula; " +
            "draw curve (vec3(a,b,c)) render points samples 8 } dryrun"
        val (text, preview) = particleBlockPreview("compose", body, ParticleComposition::parse)

        assertNull(preview.errorStart, preview.message?.string)
        assertTrue(preview.spans.size > 9000)
        assertEquals(CommandPreview.Span(text.length - 6, text.length, Kind.KEYWORD), preview.spans.last())
        assertEquals(text.length, preview.usageStart)

        val packet = ClientboundCommandSuggestionsPacket(1, preview.attach(Suggestions.empty().join(), text.length))
        val marker = SuggestionPacket.suggestions(packet).list.single(CommandPreview::isMarker)
        assertEquals(preview, CommandPreview.decode(marker, text.length))
    }

    private fun particleBlockPreview(
        verb: String, body: String, parse: (String, TokenSink?) -> Any,
    ): Pair<String, CommandPreview> {
        val head = "/pdraw particle $verb "
        val raw = "demo at ~ ~2 ~ $body"
        val text = head + raw
        val input = CommandInput(raw, suggesting = true)
        val preview = input.parsePreview(head.length) {
            input.contextualHints()
            input.name()
            input.expect("at")
            input.coordinates(CommandInput.Argument.POSITION)
            input.readParticleBlock(parse)
        }
        return text to preview
    }

    private fun assertPreviewColors(text: String, preview: CommandPreview, vararg expected: Pair<String, Kind>) {
        val tokens = preview.spans.map { text.substring(it.start, it.end) to it.kind }
        assertTrue(preview.spans.zipWithNext().all { (left, right) -> left.end <= right.start })
        assertTrue(tokens.none { it.second == Kind.STRING }, tokens.toString())
        for (token in expected) assertTrue(token in tokens, "Missing $token in $tokens")
    }

    @Test fun variableValueHintWaitsForWhitespaceAfterTheName() {
        val contexts = listOf<Pair<String, (CommandInput) -> Unit>>(
            "with variable angle" to { EmitterDeclaration.parse(it, emptyList()) },
            "with state angle" to { EmitterDeclaration.parse(it, emptyList()) },
            "then variable set angle" to { ProgramCommands.chain(it) },
        )
        for ((declaration, parse) in contexts) {
            for (separator in listOf("", " ", "  ")) {
                val raw = declaration + separator
                val input = CommandInput(raw, suggesting = true)
                val preview = input.parsePreview(0) { parse(input) }
                val packet = ClientboundCommandSuggestionsPacket(1, preview.attach(Suggestions.empty().join(), raw.length))
                val result = CommandPreview.decode(SuggestionPacket.suggestions(packet).list.single(), raw.length)!!

                assertNull(result.errorStart)
                val argument = if (separator.isEmpty()) "variable" else "value"
                val hint = translation("command.preview.argument.$argument").component()
                assertEquals(hint, result.message, raw)
                assertTrue(result.spans.any { raw.substring(it.start, it.end) == "angle" })
                assertFailsWith<CommandSyntaxException> { parse(CommandInput(raw)) }
            }
            val inline = CommandInput("$declaration=1", suggesting = true)
            assertTrue(inline.parsePreview(0) { parse(inline) }.errorStart != null)
            parse(CommandInput("$declaration 1"))
        }
    }

    @Test fun enteredInvalidVariableValueStillProducesAShortDiagnostic() {
        val raw = "with variable angle nope"
        val input = CommandInput(raw, suggesting = true)
        val preview = input.parsePreview(0) { EmitterDeclaration.parse(input, emptyList()) }

        assertEquals(raw.indexOf("nope"), preview.errorStart)
        assertEquals(translation("command.preview.number").component(), preview.message)
    }

    @Test fun emitterUsageFollowsTheCurrentArgument() {
        val head = "/pdraw particle emitter "
        val cases = listOf(
            Triple("", "name", 0),
            Triple("my_emitter", "name", 0),
            Triple("my_emitter with vari", null, null),
            Triple("my_emitter with variable", null, null),
            Triple("my_emitter with variable ", "variable", 25),
            Triple("my_emitter with variable var", "variable", 25),
            Triple("my_emitter with variable var ", "value", 29),
            Triple("my_emitter with variable var -", "value", 29),
            Triple("my_emitter with variable var 1e-", "value", 29),
            Triple("my_emitter with variable var 1", "value", 29),
            Triple("my_emitter with variable var 1 at", null, null),
            Triple("my_emitter with variable var 1 at ", "position", 34),
            Triple("my_emitter with variable var 1 at ~ ~", "position", 34),
            Triple("my_emitter with variable var 1 at 1 2 ", "position", 34),
            Triple("my_emitter with variable var 1 at ~ ~ ~ ", null, null),
        )
        for ((raw, hint, start) in cases) {
            val input = CommandInput(raw, suggesting = true)
            val preview = input.parsePreview(head.length) {
                input.name(listOf("my_emitter"), argument = CommandInput.Argument.NAME)
                EmitterDeclaration.parse(input, emptyList())
                input.end()
            }
            val text = head + raw
            val suggestions = input.buildSuggestions(SuggestionsBuilder(text, head.length)).join()
            val packet = ClientboundCommandSuggestionsPacket(1, preview.attach(suggestions, text.length))
            val result = CommandPreview.decode(SuggestionPacket.suggestions(packet).list.single(CommandPreview::isMarker), text.length)!!
            assertEquals(hint?.let { translation("command.preview.argument.$it").component() }, result.message, raw)
            assertNull(result.errorStart, raw)
            assertEquals(head.length + (start ?: raw.length), result.usageStart, raw)
            when {
                hint == "value" -> assertTrue(suggestions.isEmpty, raw)
                raw.endsWith(" vari") -> assertEquals(listOf(text + "able"), suggestions.list.map { it.apply(text) })
                raw.endsWith("at ~ ~") -> assertEquals(listOf("$text ~"), suggestions.list.map { it.apply(text) })
            }
        }
    }

    @Test fun emitterReportsTheInvalidFieldAfterEditingMovesPastIt() {
        val raw = "my_emitter with variable var - "
        val input = CommandInput(raw, suggesting = true)
        val preview = input.parsePreview(0) {
            input.name(argument = CommandInput.Argument.NAME)
            EmitterDeclaration.parse(input, emptyList())
        }
        assertEquals(raw.indexOf('-'), preview.errorStart)
        assertEquals(translation("command.preview.number").component(), preview.message)
    }

    @Test fun formulaCompletionReplacesOnlyTheIdentifierInsideAnOpenQuote() {
        val raw = """spawn "vec3(0, si"""
        val input = CommandInput(raw, suggesting = true)
        val preview = input.parsePreview(0) {
            input.expect("spawn")
            input.formula("position")
        }
        val candidate = input.suggestions(SuggestionsBuilder(raw, 0)).build().list.single { it.text == "sin(" }
        assertEquals(raw.indexOf("si"), candidate.range.start)
        assertEquals("""spawn "vec3(0, sin(""", candidate.apply(raw))
        assertTrue(candidate.tooltip.string.trimEnd().last() !in ".。")
        assertTrue(preview.spans.any { it.kind == CommandPreview.Kind.FUNCTION && raw.substring(it.start, it.end) == "vec3" })
        assertTrue(preview.spans.any { it.kind == CommandPreview.Kind.NUMBER && raw.substring(it.start, it.end) == "0" })
    }

    @Test fun mathematicalFunctionsCompleteAndHighlightInCommandFormulas() {
        val calls = mapOf(
            "hypot" to "3,4", "length" to "vec2(3,4)", "distance" to "vec2(0,0),vec2(3,4)",
            "hsv" to "0,1,1", "bezier" to "0,1,2,0.5", "rgb" to "1,0,0", "mix" to "0,1,0.5",
        )
        for ((name, arguments) in calls) {
            val key = "command.suggest.formula.function.$name"
            val description = translation(key)
            assertTrue(description.resolve(Locale.ENGLISH).startsWith("$name("))
            assertTrue(description.resolve(Locale.SIMPLIFIED_CHINESE).any { it in '\u4e00'..'\u9fff' })
            for (namespace in listOf("", "math.")) {
                val head = "spawn \"$namespace"
                val draft = head + name.take(2)
                val input = CommandInput(draft, suggesting = true)
                input.parsePreview(0) {
                    input.expect("spawn")
                    input.formula("position")
                }
                val candidate = input.suggestions(SuggestionsBuilder(draft, 0)).build().list.single { it.text == "$name(" }
                assertEquals(head + "$name(", candidate.apply(draft))
                assertEquals(description.component(), candidate.tooltip)

                val command = head + "$name($arguments)\""
                val complete = CommandInput(command, suggesting = true)
                val preview = complete.parsePreview(0) {
                    complete.expect("spawn")
                    complete.formula("position")
                }
                assertTrue(preview.spans.any {
                    it.kind == Kind.FUNCTION && it.start == head.length && command.substring(it.start, it.end) == name
                })
            }
        }
    }

    @Test fun particleBlocksCompleteNamespacedFunctionsInsideAnExpression() {
        val raw = "{ let curve = math.bez"
        val input = CommandInput(raw, suggesting = true)
        input.parsePreview(0) { input.readParticleBlock(ParticleComposition::parse, ParticleComposition::completion) }
        val candidate = input.suggestions(SuggestionsBuilder(raw, 0)).build().list.single { it.text == "bezier(" }
        assertEquals("{ let curve = math.bezier(", candidate.apply(raw))
        assertEquals(translation("command.suggest.formula.function.bezier").component(), candidate.tooltip)
    }

    @Test fun velocityCompletionReplacesTheTypedPrefixAndPreservesTheRestOfTheCommand() {
        val head = "/pdraw particle emitter demo " + "move \"veloc"
        val suffix = ".x\""
        val raw = head + suffix
        val input = CommandInput("move \"veloc", suggesting = true)
        input.parsePreview(head.indexOf("move")) { EmitterDeclaration.parse(input, emptyList()) }
        val candidate = input.suggestions(SuggestionsBuilder(head, head.indexOf("move")))
            .build().list.single { it.text == "velocity" }
        assertEquals(head.replace("veloc", "velocity") + suffix, candidate.apply(raw))

        val insertion = Suggestion(StringRange.at(head.length), candidate.text, candidate.tooltip)
        val replacement = CommandSuggestionRange.forInput(raw, insertion)
        assertEquals(candidate, replacement)

        val blank = head.substringBefore("veloc")
        val afterQuote = Suggestion(StringRange.at(blank.length), candidate.text, candidate.tooltip)
        assertEquals(afterQuote, CommandSuggestionRange.forInput(blank, afterQuote))
    }

    @Test fun acceptingAndCyclingACompletionKeepTheArgumentColorsUntilTheNextPreview() {
        val old = """life 40 move "veloc.x" rate 2"""
        val accepted = old.replace("veloc", "velocity")
        val alternative = accepted.replace("velocity", "speed")
        val preview = CommandPreview(
            listOf(
                CommandPreview.Span(5, 7, CommandPreview.Kind.NUMBER),
                CommandPreview.Span(old.indexOf('"'), old.lastIndexOf('"') + 1, CommandPreview.Kind.STRING),
                CommandPreview.Span(old.indexOf("veloc"), old.indexOf(".x"), CommandPreview.Kind.VARIABLE),
                CommandPreview.Span(old.lastIndex, old.length, CommandPreview.Kind.NUMBER),
            ),
            errorStart = old.indexOf(".x"),
            message = translation("command.preview.trailing").component(),
        )
        val acceptedPreview = preview.afterEdit(old, accepted)
        val cycledPreview = acceptedPreview.afterEdit(accepted, alternative)
        assertEquals(listOf("40", "\"velocity.x\"", "velocity", "2"),
            acceptedPreview.spans.map { accepted.substring(it.start, it.end) })
        assertEquals(listOf("40", "\"speed.x\"", "speed", "2"),
            cycledPreview.spans.map { alternative.substring(it.start, it.end) })
        assertNull(cycledPreview.errorStart)
        assertNull(cycledPreview.message)
    }

    @Test fun updatingAnEmitterOffersDeclaredVariableNamesAndThenAnExpression() {
        val declared = "with variable angle 0 with state ageOffset 0 let scaleFactor 1 update set"
        val cases = mapOf(
            "$declared " to "variable",
            "$declared an" to "variable",
            "$declared angle " to "expression",
            "$declared angle \"angle + " to "expression",
        )
        for ((raw, expected) in cases) {
            val input = CommandInput(raw, suggesting = true)
            val preview = input.parsePreview(0) { EmitterDeclaration.parse(input, emptyList(), setOf("inherited")) }
            assertEquals(translation("command.preview.argument.$expected").component(), preview.message, raw)
            assertNull(preview.errorStart, raw)
            val candidates = input.buildSuggestions(SuggestionsBuilder(raw, 0)).join().list.map { it.text }
            if (raw == "$declared ") assertEquals(setOf("angle", "inherited"), candidates.toSet())
            if (raw.endsWith(" an")) assertEquals(listOf("angle"), candidates)
        }
    }

    @Test fun removingInheritedVariablesKeepsOnlyAvailableUpdateTargets() {
        val variables = setOf("angle", "speed")
        val input = CommandInput("without variable.angle with variable phase 0 update set ", suggesting = true)
        input.parsePreview(0) {
            val without = EmitterDeclaration.without(input, variables)
            EmitterDeclaration.parse(input, emptyList(), without.variablesAfterRemoval(variables))
        }
        val candidates = input.buildSuggestions(SuggestionsBuilder(input.raw, 0)).join().list.map { it.text }
        assertEquals(setOf("speed", "phase"), candidates.toSet())
    }

    @Test fun emitterClausePrefixesRemainEditableAcrossTheDeclarationGrammar() {
        val clauses = listOf(
            "at ~ ~1 ~ offset 0 1 0", "at ^ ^1 ^", "at @s local", "at emitter parent",
            "sample count 4", "sample range 0 1 .25", "sample grid from 0 0 0 to 1 1 1 step .5",
            "sample image file sprite.png pixel_spacing .1 alpha .5 stride 2 plane xy",
            "sample mesh file shape.obj count 32 seed 2", "sample pointset points",
            "sample text \"Hello world\" count 20 height 2",
            "sample curve vec3(u,0,0) adaptive max_gap .2 limit 32 live duration 20",
            "sample curve vec3(u,0,0) count 8", "let angle 0", "spawn vec3(i,0,0)",
            "spawn set pos vec3(i,0,0)", "move set vx .1", "update set angle \"angle + dt\"",
            "filter \"i > 0\"", "kill \"age > 10\"", "orbit vec3(0,0,0)",
            "look texture sprite.png glow size .5", "strand 1", "life 40", "rate 2", "interval 3",
            "max 20", "window 10 until 30", "spacing .25", "sim_range 32 preserve true", "follow true",
            "collide solid bounce .2 friction .5 half_size .1 steps 2",
            "subemit count 2 life 10 speed .1 scale .5", "subemit off",
            "with variable angle 0", "with state phase 0", "with select \"i > 0\"", "with change size 2",
            "with group points", "with environment entity_radius 2", "with environment neighbor_radius 3",
            "with probe add solid direction 0 1 0 3 origin 1 0 0 halfsize .1",
            "with probe set 0 solid velocity 3", "with probe remove 0", "with probe clear",
            "with on birth child", "with on death child", "with on contact child decal .5 wrap repeat",
            "with on contact child surface liquid decal .5 remove_parent stop_propagation",
            "with on clear",
        )
        val errors = mutableListOf<String>()
        for (clause in clauses) {
            val stops = clause.indices.filter { clause[it] == ' ' }.flatMap { listOf(it, it + 1) } + clause.length
            for (end in stops) {
                val raw = "demo " + clause.take(end)
                val input = CommandInput(raw, suggesting = true)
                val preview = input.parsePreview(0) {
                    input.name(argument = CommandInput.Argument.NAME)
                    EmitterDeclaration.parse(input, emptyList())
                    input.finish()
                }
                if (preview.errorStart != null) errors += "$raw → ${preview.message?.string}"
            }
        }
        assertTrue(errors.isEmpty(), errors.joinToString("\n"))
    }

    @Test fun liquidContactAcceptsMaterialAndRuleTermination() {
        val input = CommandInput("with on contact child surface liquid material minecraft:water decal .5 remove_parent stop_propagation")
        EmitterDeclaration.parse(input, emptyList())
        input.finish()
    }

    @Test fun formulaDiagnosticMapsDecodedNewlinesBackToTheCommand() {
        val raw = """spawn "vec3(0,\n*,0)" """
        val input = CommandInput(raw, suggesting = true)
        val preview = input.parsePreview(0) {
            input.expect("spawn")
            input.formula("position")
        }
        assertEquals(raw.indexOf('*'), preview.errorStart)
    }

    @Test fun fieldSuggestionsHaveAKeywordDescriptionWithoutTerminalPunctuation() {
        val raw = "sam"
        val input = CommandInput(raw, suggesting = true)
        input.takeChoice(listOf("sample", "life"))
        val tooltip = input.suggestions(SuggestionsBuilder(raw, 0)).build().list.single().tooltip.string
        assertTrue(tooltip.length > "sample".length)
        assertTrue(tooltip.last() !in ".。")
    }

    @Test fun clientResourceSuggestionsPreserveTheArgumentRangeAndQuotes() {
        val head = "/pdraw particle draw dot at ~ ~ ~ look texture "
        val raw = head + "\"end"
        val marker = CommandSuggestionCatalog.TEXTURE.marker(raw, head.length)
        val result = CommandSuggestionCatalog.expand(raw, Suggestions.create(raw, listOf(marker))) { kind, prefix ->
            assertEquals(CommandSuggestionCatalog.TEXTURE, kind)
            assertEquals("\"end", prefix)
            listOf("particle:minecraft:end_rod", "end glow", "sheet:show:smoke")
        }
        assertEquals(
            setOf(head + "\"particle:minecraft:end_rod\"", head + "\"end glow\""),
            result.list.map { it.apply(raw) }.toSet(),
        )
    }

    @Test fun texturePathPrefixCompletesTheWholeReference() {
        val head = "/pdraw particle draw dot at ~ ~ ~ look texture "
        val raw = head + "end"
        val marker = CommandSuggestionCatalog.TEXTURE.marker(raw, head.length)
        val result = CommandSuggestionCatalog.expand(raw, Suggestions.create(raw, listOf(marker))) { _, prefix ->
            assertEquals("end", prefix)
            listOf("particle:minecraft:end_rod", "particle:minecraft:flame", "sheet:show:smoke")
        }
        assertEquals(listOf(head + "particle:minecraft:end_rod"), result.list.map { it.apply(raw) })
    }

    @Test fun nativeStringSuggestionsQuoteIdsAndNamesWithSpaces() {
        val prefix = "pdraw particle field anchor "
        val raw = prefix + "\"test:"
        val suggestions = CommandSuggestionCatalog.suggestBrigadierStrings(
            SuggestionsBuilder(raw, prefix.length), listOf("test:trail one", "other:field"),
        ).build()
        assertEquals(prefix + "\"test:trail one\"", suggestions.list.single().apply(raw))
    }

    @Test fun quotedTextDecodesEscapedNewlinesAndKeepsPipes() {
        val input = CommandInput("\"first\\nsecond\"")
        assertEquals("first\nsecond", input.value("text"))
        input.finish()
        val pipe = CommandInput("\"a|b\"")
        assertEquals("a|b", pipe.value("text"))
        pipe.finish()
        assertEquals("\"a\\nb\"", CommandInput.quote("a\nb"))
    }

    @Test fun morphAcceptsLocalSpace() {
        val input = CommandInput("slots 12 \"vec3(cos(u*2*PI)*3, sin(u*2*PI)*3, 0)\" ticks 40 space local")
        val config = ProgramCommands.morph(input)
        input.finish()
        assertEquals(12, config.slotCount)
        assertEquals(MorphSpace.LOCAL, config.space)
        assertEquals(MorphSpace.WORLD, ProgramCommands.morph(CommandInput("slots 1 \"vec3(0,0,0)\"")).space)
    }

    @Test fun morphSlotsAllFollowMemberCount() {
        val input = CommandInput("slots all \"vec3(cos(u*2*PI), sin(u*2*PI), 0)\" ticks 20")
        val config = ProgramCommands.morph(input)
        input.finish()
        assertTrue(config.autoSlots)
        val step = ProgramCommands.Step(GroupActions.Action.MorphStart, config)
        val resolved = checkNotNull(ProgramCommands.resolveAutoSlots(listOf(step), 65_536).single().morph)
        assertEquals(65_536, resolved.slotCount)
        assertFalse(resolved.autoSlots)
        // 草稿本身不被改写，之后还能换一个成员数再解析。
        assertTrue(config.autoSlots)
        assertEquals(12, checkNotNull(ProgramCommands.resolveAutoSlots(listOf(step), 12).single().morph).slotCount)
        val explicit = ProgramCommands.morph(CommandInput("slots 12 \"vec3(0,0,0)\""))
        assertFalse(explicit.autoSlots)
    }

    @Test fun morphTargetSourcesParse() {
        val text = ProgramCommands.morph(CommandInput("target text \"WORLD\" size 2 count 64 space local"))
        assertTrue(text.target is PointTarget.Text)
        assertEquals(64, text.target!!.count)
        assertEquals(MorphSpace.LOCAL, text.space)
        // 公式目标与旧 slots 等价：数量 all 走成员数，写数字则固定槽位数。
        val all = ProgramCommands.morph(CommandInput("target formula all \"vec3(u, 0, 0)\""))
        assertTrue(all.target == null && all.autoSlots)
        val fixed = ProgramCommands.morph(CommandInput("target formula 8 \"vec3(i, 0, 0)\""))
        assertTrue(fixed.target == null)
        assertEquals(8, fixed.slotCount)
        assertEquals("vec3(i, 0, 0)", fixed.position)
        val group = ProgramCommands.morph(CommandInput("target group v2_auto"))
        assertTrue(group.target is PointTarget.Group)
        val pointSet = ProgramCommands.morph(CommandInput("target pointset word_b"))
        assertTrue(pointSet.target is PointTarget.NamedSet)
        assertEquals("pointset word_b", pointSet.target!!.label())
    }

    @Test fun pointSetCommandsParse() {
        val define = CommandInput("define word_b text \"WORLD\" size 2 count 64")
        // 只验证语法层能消费；真正的采样由 API 在服务端执行。
        define.expect("define")
        val name = define.name()
        val spec = PointTargets.parse(define, allowAll = false)
        define.finish()
        assertEquals("word_b", name)
        assertTrue(spec is PointTarget.Text)
        assertEquals("text \"WORLD\"", spec.label())
        assertFailsWith<CommandSyntaxException> { PointTargets.parse(CommandInput("formula all \"vec3(0,0,0)\""), allowAll = false) }
    }

    @Test fun pointSetTransformsParseInOrder() {
        val input = CommandInput("translate 1 2 3 scale 2 rotate y 90 mirror x")
        val transforms = PointSetCommands.parseTransforms(input)
        input.finish()
        assertEquals(4, transforms.size)
        assertEquals(CoreVec3(1.0, 2.0, 3.0), (transforms[0] as PointTransform.Translate).delta)
        assertEquals(2.0, (transforms[1] as PointTransform.Scale).factor)
        assertEquals(PointAxis.Y, (transforms[2] as PointTransform.Rotate).axis)
        assertEquals(PointAxis.X, (transforms[3] as PointTransform.Mirror).axis)
        assertEquals(emptyList(), PointSetCommands.parseTransforms(CommandInput("as next")))
    }

    @Test fun flatGlowModesAndLegacyFlagsResolveIndependentlyOfExplicitBlend() {
        val cases = listOf(
            Triple("glow additive", true, true),
            Triple("glow normal", true, false),
            Triple("glowing none", false, false),
            Triple("glow additive additive false", true, false),
            Triple("additive false glow additive", true, false),
            Triple("glow none additive true", false, true),
            Triple("additive true glow normal", true, true),
            Triple("glow", true, false),
            Triple("glowing true", true, false),
            Triple("glow false additive", false, true),
            Triple("glow additive false", true, false),
            Triple("glow additive true", true, true),
        )
        for ((text, glowing, additive) in cases) {
            val input = CommandInput(text)
            val visual = CommandLook.options(CommandLook.parse(input)).visual
            input.finish()
            assertEquals(glowing, visual.glowing, text)
            assertEquals(additive, visual.additive, text)
        }
    }

    @Test fun lookGlowDoesNotEmitLightButLightDoes() {
        val glow = CommandInput("glow additive")
        val glowOptions = CommandLook.options(CommandLook.parse(glow))
        glow.finish()
        assertTrue(glowOptions.visual.glowing)
        assertTrue(glowOptions.visual.additive)
        assertFalse(glowOptions.visual.emitsLight, "glow 只免光照，不再默认投光")

        val light = CommandInput("glow light 12")
        val lightOptions = CommandLook.options(CommandLook.parse(light))
        light.finish()
        assertTrue(lightOptions.visual.emitsLight)
        assertEquals(12, lightOptions.visual.lightLevel)
    }
}
