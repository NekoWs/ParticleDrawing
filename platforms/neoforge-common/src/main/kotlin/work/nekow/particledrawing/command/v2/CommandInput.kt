package work.nekow.particledrawing.command.v2

import com.mojang.brigadier.StringReader
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.arguments.coordinates.Coordinates
import net.minecraft.commands.arguments.coordinates.Vec3Argument
import net.minecraft.commands.arguments.selector.EntitySelector
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentUtils
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.command.CommandPlatform
import work.nekow.particledrawing.animation.recipe.ParticleBlockReader
import work.nekow.particledrawing.animation.recipe.ParticleBlockReader.Token
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.script.BuiltinRegistry
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.script.parseExpression
import work.nekow.particledrawing.animation.script.parseStatements
import work.nekow.particledrawing.command.CommandPreview
import work.nekow.particledrawing.command.CommandPreview.Kind
import work.nekow.particledrawing.command.CommandPreview.Span
import work.nekow.particledrawing.command.CommandNamePattern
import work.nekow.particledrawing.command.CommandSuggestionCatalog
import work.nekow.particledrawing.command.CommandTooltips
import work.nekow.particledrawing.command.ParticleCommandOptionParser
import work.nekow.particledrawing.command.ParticleCommandOptions
import work.nekow.particledrawing.i18n.LocalizedFailure
import work.nekow.particledrawing.i18n.LocalizedText
import work.nekow.particledrawing.light.LightFalloff
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.translation
import java.util.concurrent.CompletableFuture

internal class CommandInput(
    raw: String,
    val suggesting: Boolean = false,
    val suggestionSource: CommandSourceStack? = null,
) {
    enum class Argument(val key: String) {
        NAME("name"), VARIABLE("variable"), VALUE("value"), POSITION("position"),
        EXPRESSION("expression"), OUTPUT("output"), PATH("path"),
    }

    private val reader = StringReader(raw)
    val raw: String get() = reader.string
    private var suggestionStart = 0
    private val candidates = linkedMapOf<String, Component?>()
    private val spans = mutableListOf<Span>()
    private var tokenStart = 0
    private var contextualUsage = false
    private var argumentHint: Argument? = null
    private var hintStart = 0
    private val formulaNames = mutableSetOf<String>()
    private val entityHandles = mutableSetOf<String>()
    private var substituteTemplateValue: (String) -> String = { it }
    private var catalog: CommandSuggestionCatalog? = null
    private var catalogStart = -1
    private var selectorStart = -1

    private fun start(): Int {
        reader.skipWhitespace()
        return reader.cursor
    }

    fun suggest(choices: Iterable<String>, keyword: Boolean = false) {
        val from = completionStart() ?: return
        val prefix = reader.remaining
        offer(from, choices.filter {
            it.startsWith(prefix, ignoreCase = true) || it.removePrefix("\"").startsWith(prefix, ignoreCase = true)
        }) {
            when {
                !keyword -> null
                choices === ParticleBloomMode.keys -> CommandTooltips.lookKeyword(it)
                else -> CommandTooltips.keyword(it)
            }
        }
    }

    private fun completionStart(): Int? {
        if (!suggesting) return null
        val from = start()
        if (from == reader.totalLength && from > 0 && !reader.string[from - 1].isWhitespace()) return null
        if (!reader.remaining.startsWith('"') && reader.remaining.any(Char::isWhitespace)) return null
        return from
    }

    fun clientValues(kind: CommandSuggestionCatalog) {
        catalogStart = completionStart() ?: return
        catalog = kind
    }

    fun valueSuggestions(choices: Iterable<String>) {
        val from = completionStart() ?: return
        offer(from, choices.mapNotNull { CommandSuggestionCatalog.valueCandidate(it, reader.remaining) })
    }

    fun valueSuggestions(choices: () -> Iterable<String>) {
        val from = completionStart() ?: return
        offer(from, choices().mapNotNull { CommandSuggestionCatalog.valueCandidate(it, reader.remaining) })
    }

    private fun offer(from: Int, choices: Iterable<String>, tooltip: (String) -> Component? = { null }) {
        if (from > suggestionStart) {
            suggestionStart = from
            candidates.clear()
        }
        if (from == suggestionStart) choices.forEach { candidate ->
            if (candidates[candidate] == null) candidates[candidate] = tooltip(candidate)
        }
    }

    fun suggestions(builder: SuggestionsBuilder): SuggestionsBuilder =
        builder.createOffset(builder.start + suggestionStart).also { result ->
            candidates.forEach { (text, tip) -> result.suggest(text, tip) }
        }

    /** 只给静态候选的补全入口；实体选择器补全仍走带上下文的重载。 */
    fun buildSuggestions(builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
        val base = suggestions(builder).build()
        val kind = catalog
        val regular = if (kind != null && catalogStart >= suggestionStart) {
            Suggestions.create(builder.input, base.list + kind.marker(builder.input, builder.start + catalogStart))
        } else base
        return CompletableFuture.completedFuture(regular)
    }
    fun buildSuggestions(
        builder: SuggestionsBuilder, context: CommandContext<CommandSourceStack>,
    ): CompletableFuture<Suggestions> {
        val base = suggestions(builder).build()
        val kind = catalog
        val regular = if (kind != null && catalogStart >= suggestionStart) {
            Suggestions.create(builder.input, base.list + kind.marker(builder.input, builder.start + catalogStart))
        } else base
        if (selectorStart < suggestionStart) return CompletableFuture.completedFuture(regular)
        return CommandPlatform.suggestEntity(context, builder.createOffset(builder.start + selectorStart))
            .thenApply { Suggestions.merge(builder.input, listOf(regular, it)) }
    }

    fun editSuggestions(
        builder: SuggestionsBuilder,
        context: CommandContext<CommandSourceStack>,
        parse: () -> Unit,
    ): CompletableFuture<Suggestions> {
        val preview = parsePreview(builder.start, parse)
        val result = buildSuggestions(builder, context)
        if (context.source.player == null) return result
        return result.thenApply { preview.attach(it, builder.input.length) }
    }

    fun parsePreview(offset: Int, parse: () -> Unit): CommandPreview {
        var errorStart: Int? = null
        var message: Component? = null
        try {
            parse()
        } catch (_: PendingArgument) {
            // The editor reached an argument the player has yet to finish.
        } catch (failure: CommandSyntaxException) {
            errorStart = failure.cursor.takeIf { failure.input == raw && it in 0..raw.length } ?: tokenStart
            message = ComponentUtils.fromMessage(failure.rawMessage)
        } catch (failure: RuntimeException) {
            // Keep candidates gathered before command-specific validation aborted the preview.
            errorStart = tokenStart
            message = (failure as? LocalizedFailure)?.text?.component() ?: ComponentUtils.fromMessage(
                CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create().rawMessage,
            )
        }
        return CommandPreview(
            spans.map { Span(offset + it.start, offset + it.end, it.kind) },
            errorStart?.plus(offset),
            message ?: argumentHint?.let { translation("command.preview.argument.${it.key}").component() },
            if (contextualUsage) offset + (errorStart ?: if (argumentHint != null) hintStart else raw.length) else null,
        )
    }

    private fun record(from: Int, kind: Kind) {
        tokenStart = from
        argumentHint = null
        if (suggesting && reader.cursor > from) spans += Span(from, reader.cursor, kind)
    }

    private fun pendingArgument(argument: Argument, from: Int): Nothing {
        contextualUsage = true
        if (from == 0 || raw.lastOrNull()?.isWhitespace() == true) {
            argumentHint = argument
            hintStart = from
        }
        throw PendingArgument()
    }

    fun contextualHints() {
        if (suggesting) contextualUsage = true
    }

    private fun recordArgument(from: Int, kind: Kind, argument: Argument?) {
        record(from, kind)
        if (suggesting && argument != null) {
            contextualUsage = true
            if (!reader.canRead()) {
                argumentHint = argument
                hintStart = from
            }
        }
    }

    /** 是否还有未消费的 token（引号名称也算）。 */
    fun hasNext(): Boolean = start() < reader.totalLength

    fun peek(): String {
        val from = start()
        if (!reader.canRead() || reader.peek() == '"') return ""
        while (reader.canRead() && !reader.peek().isWhitespace()) reader.skip()
        return reader.string.substring(from, reader.cursor).also { reader.cursor = from }
    }

    fun take(word: String): Boolean {
        if (suggesting) suggest(listOf(word), keyword = true)
        val from = start()
        val end = from + word.length
        if (!reader.string.startsWith(word, from) ||
            end < reader.totalLength && !reader.string[end].isWhitespace()) return false
        reader.cursor = end
        record(from, Kind.KEYWORD)
        return true
    }

    fun expect(word: String) {
        if (!take(word)) missingKeyword(word)
    }

    fun takeChoice(choices: Collection<String>, candidates: Collection<String> = choices): String? {
        suggest(candidates, keyword = true)
        return peek().takeIf { it in choices }?.also {
            val from = reader.cursor
            reader.cursor += it.length
            record(from, Kind.KEYWORD)
        }
    }

    fun choice(choices: Collection<String>, label: String? = null, candidates: Collection<String> = choices): String {
        return takeChoice(choices, candidates) ?: missingKeyword(label ?: choices.joinToString("/"))
    }

    private fun missingKeyword(label: String): Nothing {
        if (contextualUsage && (!reader.canRead() || hasKeywordCompletion())) throw PendingArgument()
        invalid(label)
    }

    fun value(label: String, choices: Collection<String> = emptyList(), argument: Argument? = null): String =
        readValue(label, choices, Kind.VALUE, argument)

    private fun readValue(label: String, choices: Collection<String>, kind: Kind, argument: Argument? = null): String {
        if (choices.isNotEmpty()) valueSuggestions(choices)
        val hint = argument ?: Argument.VALUE.takeIf { contextualUsage }
        val from = start()
        tokenStart = from
        if (!reader.canRead()) {
            if (suggesting && hint != null) pendingArgument(hint, from)
            invalid(label)
        }
        if (suggesting && hint != null) contextualUsage = true
        if (reader.peek() == '"') {
            val value = readQuoted(label, hint, from)
            if (reader.canRead() && !reader.peek().isWhitespace()) invalid(label)
            recordArgument(from, if (kind == Kind.VALUE) Kind.STRING else kind, hint)
            return substituteTemplateValue(value)
        }
        while (reader.canRead() && !reader.peek().isWhitespace()) {
            if (reader.peek() == '"') invalid(label)
            reader.skip()
        }
        recordArgument(from, kind, hint)
        return substituteTemplateValue(reader.string.substring(from, reader.cursor))
    }

    /** 引号字符串：除 `\"` 与 `\\` 外也接受 `\n`、`\t`，与脚本文本使用同一套写法。 */
    private fun readQuoted(label: String, hint: Argument?, from: Int): String {
        reader.skip()
        val out = StringBuilder()
        while (reader.canRead()) {
            when (val c = reader.read()) {
                '"' -> return out.toString()
                '\\' -> {
                    if (!reader.canRead()) unfinishedQuote(label, hint, from)
                    when (val escaped = reader.read()) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        else -> invalid("escape sequence \\$escaped")
                    }
                }
                else -> out.append(c)
            }
        }
        unfinishedQuote(label, hint, from)
    }

    private fun unfinishedQuote(label: String, hint: Argument?, from: Int): Nothing {
        if (suggesting && hint != null) {
            spans += Span(from, reader.cursor, Kind.STRING)
            argumentHint = hint
            hintStart = from
            throw PendingArgument()
        }
        invalid(label)
    }

    fun name(choices: Collection<String> = emptyList(), reserved: Set<String> = emptySet(), argument: Argument? = null): String {
        suggestNames(choices, reserved)
        val hint = argument ?: Argument.NAME.takeIf { contextualUsage }
        return value("name", argument = hint).also {
            if (!NAME.matches(it)) invalid("name", it, hint?.let { translation("command.preview.invalid_name") })
        }
    }

    fun namePattern(choices: Collection<String>): CommandNamePattern {
        suggestNames(choices + "*")
        return value("name pattern", argument = Argument.NAME.takeIf { contextualUsage }).let {
            CommandNamePattern.parse(it) ?: invalid("name pattern", it)
        }
    }

    private fun suggestNames(choices: Collection<String>, reserved: Set<String> = emptySet()) {
        if (!suggesting) return
        val quoted = reader.string.getOrNull(start()) == '"'
        suggest(choices.map { if (quoted || it in RESERVED || it in reserved) quote(it) else it })
    }

    fun integer(label: String, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): Int =
        readValue(label, emptyList(), Kind.NUMBER).let { token ->
            val value = token.toIntOrNull()
            if (value != null && value in min..max) return@let value
            if (contextualUsage && !reader.canRead() && (token == "-" || token == "+")) throw PendingArgument()
            val message = if (value == null) translation("command.preview.integer")
                else translation("command.preview.range", min, max)
            invalid("$label ($min..$max)", token, message)
        }

    fun number(label: String, argument: Argument? = null): Double =
        readValue(label, emptyList(), Kind.NUMBER, argument).let { token ->
            token.toDoubleOrNull()?.takeIf { it.isFinite() && DECIMAL.matches(token) }
                ?: run {
                    if (contextualUsage && !reader.canRead() &&
                        (token in NUMBER_PREFIXES || EXPONENT_PREFIX.matches(token))
                    ) throw PendingArgument()
                    invalid(label, token, translation("command.preview.number"))
                }
        }

    fun variableValue(label: String): Double = number(label, Argument.VALUE)

    fun vector(label: String): Vec3 = Vec3(number(label), number(label), number(label))

    fun coordinates(argument: Argument? = null): Coordinates {
        val from = start()
        suggest(listOf("~ ~ ~", "^ ^ ^"))
        if (suggesting && reader.canRead() && reader.peek() in "~^") {
            val prefix = reader.remaining
            val parts = prefix.trimEnd().split(Regex("\\s+"))
            val marker = reader.peek()
            if (parts.size in 1..2 && parts.all { it.startsWith(marker) }) {
                val filled = parts + List(3 - parts.size) { marker.toString() }
                offer(from, listOf(filled.joinToString(" ")))
            }
        }
        tokenStart = from
        return try {
            Vec3Argument.vec3().parse(reader).also { recordArgument(from, Kind.NUMBER, argument) }
        } catch (failure: CommandSyntaxException) {
            if (suggesting && argument != null) {
                contextualUsage = true
                val parts = raw.substring(from).trimEnd().split(' ')
                if (parts.size in 1..2 && parts.all(COORDINATE::matches) &&
                    (parts.all { it.startsWith('^') } || parts.none { it.startsWith('^') })
                ) {
                    spans += Span(from, from + parts.joinToString(" ").length, Kind.NUMBER)
                    argumentHint = argument
                    hintStart = from
                    throw PendingArgument()
                }
            }
            throw failure
        }
    }

    fun entity(argument: Argument? = null): EntitySelector {
        val completion = completionStart()
        if (completion != null) {
            offer(completion, listOf("@a[limit=1]", "@e[limit=1]").filter { it.startsWith(reader.remaining) }) {
                CommandTooltips.selector(it)
            }
        }
        val from = start()
        tokenStart = from
        if (suggesting && argument != null) {
            contextualUsage = true
            if (!reader.canRead()) {
                if (completion != null) selectorStart = from
                pendingArgument(argument, from)
            }
        }
        val selector = try {
            CommandPlatform.parseEntity(reader)
        } catch (error: CommandSyntaxException) {
            if (suggesting && (from < reader.totalLength || completionStart() != null)) selectorStart = from
            if (contextualUsage && argument != null && raw.substring(from) == "@") {
                argumentHint = argument
                hintStart = from
                throw PendingArgument()
            }
            throw error
        }
        if (suggesting && !reader.canRead()) selectorStart = from
        recordArgument(from, Kind.VALUE, argument)
        return selector
    }

    fun formula(label: String, assignmentBlock: Boolean = false, variables: Set<String>? = null): String {
        val from = start()
        if (suggesting) {
            val remaining = reader.remaining
            val quoted = remaining.startsWith('"')
            val fragment = if (quoted) remaining else remaining.takeWhile { !it.isWhitespace() }
            val formula = CommandFormulaEditing.Text(fragment, from, quoted)
            val atArgument = remaining.isNotEmpty() || from == 0 || raw.lastOrNull()?.isWhitespace() == true
            if (atArgument && (quoted || fragment.length == remaining.length)) completeFormula(formula, variables)
            if (quoted && !formula.closed) {
                spans += Span(from, raw.length, Kind.STRING)
                spans += formula.spans()
                if (contextualUsage) {
                    argumentHint = Argument.EXPRESSION
                    hintStart = from
                    throw PendingArgument()
                }
            }
        }
        val value = value(label, argument = Argument.EXPRESSION.takeIf { contextualUsage })
        if (value.isBlank() || value.length > 2048) invalid("$label (1..2048)", value)
        if (suggesting) inspectFormula(from, reader.cursor, value, label, assignmentBlock)
        return value
    }

    fun drawFormula(label: String, variables: Set<String>, terminators: Set<String>): String {
        val from = start()
        if (reader.peekOrNull() == '"') return formula(label, variables = variables)
        val end = ParticleBlockReader.drawFormulaEnd(raw, from, terminators, includePartialTerminator = suggesting)
        reader.cursor = end
        tokenStart = from
        val rawFormula = raw.substring(from, end)
        val code = substituteTemplateValue(rawFormula.trimEnd())
        if (suggesting && end == raw.length) {
            completeFormula(CommandFormulaEditing.Text(rawFormula, from, false), variables)
            if (code.isBlank()) pendingArgument(Argument.EXPRESSION, from)
        }
        if (code.isBlank() || code.length > 2048) invalid("$label (1..2048)", code)
        if (suggesting) inspectFormula(from, end, code, label, quoted = false)
        return code
    }

    fun condition(terminators: Set<String>): String {
        val from = start()
        if (reader.peekOrNull() == '"') return formula("condition")
        val code = buildList {
            while (peek().isNotEmpty() && peek() !in terminators) add(value("condition"))
        }.joinToString(" ")
        if (suggesting) {
            val end = start()
            if (!reader.canRead()) completeFormula(CommandFormulaEditing.Text(raw.substring(from, end), from, false))
            if (code.isNotEmpty()) inspectFormula(from, end, raw.substring(from, end), "condition")
        }
        return code.ifEmpty { invalid("condition") }
    }

    fun takeAssignmentBlock(
        argument: Argument,
        choices: Collection<String> = emptyList(),
        read: (String, String) -> Unit,
    ): Boolean {
        suggest(listOf("{"))
        val from = start()
        if (!ASSIGNMENT_START.matchesAt(raw, from) &&
            !(suggesting && PARTIAL_ASSIGNMENT_START.matches(reader.remaining))) return false
        assignmentSymbol('{')
        while (true) {
            val target = assignmentTarget(argument, choices)
            assignmentTrivia()
            if (!assignmentSymbol('=')) invalid("=")
            read(target, assignmentFormula(target))
            assignmentTrivia()
            if (assignmentSymbol('}')) return true
            if (!assignmentSymbol(';')) invalid("; or }")
            assignmentTrivia()
            if (assignmentSymbol('}')) return true
        }
    }

    private fun assignmentTarget(argument: Argument, choices: Collection<String>): String {
        assignmentTrivia()
        val from = reader.cursor
        val name = ASSIGNMENT_TARGET.matchAt(raw, from)?.value.orEmpty()
        reader.cursor += name.length
        if (suggesting && !reader.canRead()) {
            offer(from, choices.filter { it.startsWith(name, ignoreCase = true) })
            if (name.isNotEmpty()) recordArgument(from, Kind.VARIABLE, argument)
            pendingArgument(argument, from)
        }
        tokenStart = from
        if (name.isEmpty()) invalid(argument.key)
        recordArgument(from, Kind.VARIABLE, argument)
        return name
    }

    private fun assignmentFormula(label: String): String {
        val from = start()
        var depth = 0
        // Strings and comments are consumed whole. Braces inside expressions include template parameters and lambdas.
        val boundary = ASSIGNMENT_DELIMITERS.findAll(raw, from).firstOrNull {
            when (it.value) {
                "{" -> { depth++; false }
                "}" -> depth-- == 0
                ";" -> depth == 0
                else -> false
            }
        }
        val end = boundary?.range?.first ?: raw.length
        reader.cursor = end
        tokenStart = from
        val code = substituteTemplateValue(raw.substring(from, end).trimEnd())
        if (suggesting && boundary == null) {
            completeFormula(CommandFormulaEditing.Text(raw.substring(from, end), from, false))
            if (code.isBlank()) pendingArgument(Argument.EXPRESSION, from)
        }
        if (code.isBlank() || code.length > 2048) invalid("$label (1..2048)", code)
        if (suggesting) inspectFormula(from, end, code, label, quoted = false)
        return code
    }

    private fun assignmentTrivia() {
        while (true) {
            val from = start()
            reader.cursor = ASSIGNMENT_COMMENT.matchAt(raw, from)?.range?.last?.plus(1) ?: return
            record(from, Kind.STRING)
        }
    }

    private fun assignmentSymbol(symbol: Char): Boolean {
        if (reader.peekOrNull() != symbol) return false
        val from = reader.cursor
        reader.skip()
        record(from, Kind.OPERATOR)
        return true
    }

    fun formulaName(name: String) {
        if (suggesting) formulaNames += name
    }

    fun formulaEntity(name: String) {
        if (suggesting) entityHandles += name
    }

    fun templateValues(parameters: Map<String, String>, missing: ((String) -> String)? = null) {
        substituteTemplateValue = { value -> ProgramCommands.substitute(value, parameters, missing) }
    }

    private fun StringReader.peekOrNull(): Char? = if (canRead()) peek() else null

    private fun completeFormula(
        text: CommandFormulaEditing.Text, variables: Set<String>? = null, functions: Set<String> = BuiltinRegistry.names,
    ) {
        val (from, choices) = text.complete(formulaNames, entityHandles, variables, functions) ?: return
        if (choices.isNotEmpty()) offer(from, choices.keys) { CommandTooltips.formula(it, choices.getValue(it)) }
    }

    private fun inspectFormula(
        from: Int, end: Int, code: String, label: String,
        assignmentBlock: Boolean = false, quoted: Boolean = raw[from] == '"',
    ) {
        val text = CommandFormulaEditing.Text(raw.substring(from, end), from, quoted)
        spans.removeAll { it.start >= from && it.end <= end }
        spans += Span(from, end, Kind.STRING)
        spans += text.spans()
        tokenStart = from
        if (TEMPLATE_PARAMETER.containsMatchIn(text.value)) return
        try {
            if (assignmentBlock) parseStatements(code) else parseExpression(code)
        } catch (failure: ScriptException) {
            reader.cursor = text.errorOffset(failure.line, failure.col)
            if (contextualUsage && !text.closed && end == raw.length && reader.cursor == end) throw PendingArgument()
            throw SimpleCommandExceptionType(translation("error.expression.formula_field", label, failure.message).component())
                .createWithContext(reader)
        }
    }

    fun takeFlag(suggestValues: Boolean = true): String? =
        takeChoice(BOOLEANS, if (suggestValues) BOOLEANS else emptyList())

    fun flag(): Boolean = takeFlag() != "false"

    fun boolean(): Boolean = choice(BOOLEANS) == "true"

    fun end(): Boolean {
        val dryrun = take("dryrun")
        finish()
        return dryrun
    }

    /** 当前游标（跳过空白），配合 [rawSince] 截取刚解析完的原文，用于保存程序模板。 */
    fun mark(): Int = start()

    /** 从 [mark] 到当前位置的原始文本；模板展开时先替换参数再重新解析。 */
    fun rawSince(mark: Int): String = reader.string.substring(mark, reader.cursor).trim()

    /** 当前位置之后的原始文本。 */
    fun remainingRaw(): String = reader.string.substring(start())

    fun <T> readParticleBlock(
        parse: (String, ParticleBlockReader.TokenSink?) -> T,
        complete: ((String) -> Pair<Int, List<String>>?)? = null,
    ): T {
        val remaining = remainingRaw()
        val body = remaining.trimEnd()
        val from = reader.cursor
        reader.cursor = reader.totalLength
        if (suggesting) complete?.invoke(remaining)?.let { (offset, choices) ->
            offer(from + offset, choices, CommandTooltips::lookKeyword)
        }
        val tokens = if (suggesting) ParticleBlockReader.TokenSink { start, end, token ->
            when (token) {
                Token.EXPRESSION -> {
                    val formula = CommandFormulaEditing.Text(body.substring(start, end), from + start, quoted = false)
                    spans += formula.spans(PARTICLE_BLOCK_FUNCTIONS)
                    if (end == body.length) {
                        val draft = CommandFormulaEditing.Text(remaining.substring(start), from + start, quoted = false)
                        completeFormula(draft, functions = RecipeExpressions.FUNCTIONS)
                    }
                }
                Token.KEYWORD -> spans += Span(from + start, from + end, Kind.KEYWORD)
                Token.VALUE -> spans += Span(from + start, from + end, Kind.VALUE)
                Token.NUMBER -> spans += Span(from + start, from + end, Kind.NUMBER)
                Token.FUNCTION -> spans += Span(from + start, from + end, Kind.FUNCTION)
                Token.VARIABLE -> spans += Span(from + start, from + end, Kind.VARIABLE)
                Token.OPERATOR -> spans += Span(from + start, from + end, Kind.OPERATOR)
            }
        } else null
        argumentHint = null
        return try {
            parse(body, tokens)
        } catch (failure: IllegalArgumentException) {
            tokenStart = (failure as? ParticleBlockReader.ParseFailure)?.let { from + it.offset } ?: raw.length
            throw failure
        }
    }

    /** 取走剩余原文并走到命令末尾，供程序模板保存动作段。 */
    fun consumeRemaining(): String {
        val text = remainingRaw().trim()
        val from = reader.cursor
        reader.cursor = reader.totalLength
        record(from, Kind.STRING)
        return text
    }

    fun finish() {
        start()
        if (reader.canRead()) {
            if (hasKeywordCompletion()) throw PendingArgument()
            // 顺序/缺值/含空格文本都会落成这里的尾随 token；只回 “end of command” 无法让用户知道怎么改。
            val message = if (suggesting) translation("command.preview.trailing")
                else translation("error.command.v2.trailing", reader.remaining)
            throw SimpleCommandExceptionType(message.component()).createWithContext(reader)
        }
    }

    private fun hasKeywordCompletion(): Boolean =
        contextualUsage && reader.canRead() && suggestionStart == reader.cursor &&
            candidates.keys.any { it.startsWith(reader.remaining) }

    fun invalid(expected: String, actual: String = peek(), previewMessage: LocalizedText? = null): Nothing {
        if (suggesting && actual.isNotEmpty() && spans.isNotEmpty() && reader.cursor >= spans.last().end &&
            spans.last().start == tokenStart && reader.string.substring(tokenStart, spans.last().end).trim('"') == actual
        ) {
            if (contextualUsage && !reader.canRead() && suggestionStart == tokenStart &&
                candidates.keys.any { it.length > actual.length && it.startsWith(actual) }
            ) throw PendingArgument()
            reader.cursor = tokenStart
        }
        val message = if (suggesting) previewMessage ?: translation("command.preview.expected", expected)
            else translation("error.command.v2.expected", expected, actual)
        throw SimpleCommandExceptionType(message.component()).createWithContext(reader)
    }

    private class PendingArgument : RuntimeException(null, null, false, false)

    companion object {
        private val PARTICLE_BLOCK_FUNCTIONS = setOf("rand01")
        private val NAME = Regex("[A-Za-z0-9_.:-]{1,64}")
        private val DECIMAL = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
        private val NUMBER_PREFIXES = setOf("-", "+", ".", "-.", "+.")
        private val EXPONENT_PREFIX = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)[eE][+-]?")
        private val COORDINATE = Regex("""[~^](?:-?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+))?|-?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)""")
        private val BOOLEANS = listOf("true", "false")
        private val RESERVED = setOf("list", "clear_all")
        private val TEMPLATE_PARAMETER = Regex("\\{[A-Za-z0-9_.:-]+}")
        // A compact block must start with an assignment so bare {parameter} keeps its original meaning.
        private val ASSIGNMENT_START = Regex("""\{(?=\s|$|[A-Za-z_][A-Za-z0-9_.]*\s*=(?!=))""")
        private val PARTIAL_ASSIGNMENT_START = Regex("""\{[A-Za-z_][A-Za-z0-9_.]*""")
        private val ASSIGNMENT_TARGET = Regex("[A-Za-z_][A-Za-z0-9_.]*")
        private val ASSIGNMENT_COMMENT = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        private val ASSIGNMENT_DELIMITERS = Regex("""/\*[\s\S]*?(?:\*/|$)|//[^\n]*|"(?:\\[\s\S]|[^"\\])*+(?:"|$)|[{};]""")

        fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\t", "\\t") + "\""
    }
}

internal fun EntitySelector.resolve(source: CommandSourceStack) = findSingleEntity(source)

internal object CommandLook {
    private val toggles = setOf("additive", "through_blocks", "billboard", "light_only", "align_velocity", "trail_head")
    private val glowModes = listOf("additive", "normal", "none")
    private val widths = mapOf("uv" to 4, "spin" to 3, "light_dir" to 2, "trail_width" to 2)
    private val aliases = mapOf("glowing" to "glow", "intensity" to "light_intensity")
    val fields = ParticleCommandOptionParser.appearanceKeys
    val emitterFields = (fields - "gradient") + "uv_grid"
    private val keywords = fields + aliases.keys + "uv_grid"
    private val sizePairs = setOf("size_world", "size_relative")
    internal const val COLOR_EXPRESSION = "color.expr"

    fun key(field: String): String = aliases[field] ?: field

    fun slot(field: String): String = when (key(field)) {
        "color", "gradient", COLOR_EXPRESSION -> "color"
        "size", "size_world", "size_relative" -> "size"
        else -> key(field)
    }

    fun parse(input: CommandInput, allowed: Set<String> = fields): Map<String, String> {
        val values = linkedMapOf<String, String>()
        val seen = hashSetOf<String>()
        while (true) {
            val candidates = if (input.suggesting) keywords.filter { key(it) in allowed && slot(it) !in seen } else emptyList()
            val next = if (values.isEmpty()) input.choice(keywords, "look field", candidates)
                else input.takeChoice(keywords, candidates) ?: break
            val field = key(next)
            if (field !in allowed) input.invalid("look field", next)
            if (!seen.add(slot(field))) input.invalid("distinct look field", field)
            when {
                field == "glow" -> {
                    val mode = input.takeChoice(glowModes) ?: input.takeFlag(suggestValues = false) ?: "true"
                    // `glow additive <bool>` used to be a bare glow followed by an explicit additive flag.
                    val legacyAdditive = if (mode == "additive") input.takeFlag(suggestValues = false) else null
                    if (legacyAdditive == null) {
                        values[field] = mode
                    } else {
                        if (!seen.add("additive")) input.invalid("distinct look field", "additive")
                        values[field] = "true"
                        values["additive"] = legacyAdditive
                    }
                }
                field in toggles -> values[field] = input.flag().toString()
                field == "color" && input.take("expr") -> values[COLOR_EXPRESSION] = input.formula("color")
                field == "gradient" -> values[field] = List(2) { color(input) }.joinToString(":")
                field == "color" -> values[field] = color(input)
                field == "style" -> values[field] = input.choice(listOf("square", "soft_dot", "line"))
                field == "bloom" -> values[field] = input.choice(ParticleBloomMode.keys)
                field == "spin_space" -> values[field] = input.choice(listOf("world", "local"))
                field == "texture" -> {
                    input.clientValues(CommandSuggestionCatalog.TEXTURE)
                    input.valueSuggestions(CommandSuggestionCatalog::textureNames)
                    values[field] = input.value(field)
                }
                field == "model" -> {
                    input.clientValues(CommandSuggestionCatalog.MODEL)
                    values[field] = input.value(field, listOf("none", "particledrawing:builtin/octahedron", "particledrawing:builtin/cube"))
                }
                field == "light_falloff" -> values[field] = input.value(field, LightFalloff.entries.map { it.name.lowercase() })
                field == "light" -> values[field] = input.value(field, listOf("0", "7", "15"))
                field == "size" -> values["size_world"] = input.number(field).let { "$it,$it" }
                field in sizePairs -> values[field] = List(2) { input.number(field) }.joinToString(",")
                field == "trail_color" -> values[field] = List(2) {
                    input.value(field, ParticleCommandOptionParser.colorNames + "inherit")
                }.joinToString(":")
                field == "trail_profile" -> {
                    val kind = input.choice(listOf("open", "closed"))
                    values[field] = "$kind ${input.value(field)}"
                }
                field == "trail_length" || field == "trail_twist" -> values[field] = input.number(field).toString()
                field == "uv_grid" -> values[field] = List(3) { input.integer(field) }.joinToString(",")
                field in widths -> values[field] = List(widths.getValue(field)) { input.number(field) }.joinToString(",")
                else -> values[field] = input.value(field)
            }
        }
        return values
    }

    fun options(values: Map<String, String>, extras: Map<String, String> = emptyMap()): ParticleCommandOptions {
        val options = (values - COLOR_EXPRESSION) + extras
        val mode = options["glow"]
        if (mode !in glowModes) return ParticleCommandOptionParser.parse(options)
        val defaults = mapOf("additive" to (mode == "additive").toString())
        return ParticleCommandOptionParser.parse(defaults + options + ("glow" to (mode != "none").toString()))
    }

    private fun color(input: CommandInput): String =
        input.value("color", ParticleCommandOptionParser.colorNames).also {
            if (input.suggesting) ParticleCommandOptionParser.parseColor(it)
        }
}
