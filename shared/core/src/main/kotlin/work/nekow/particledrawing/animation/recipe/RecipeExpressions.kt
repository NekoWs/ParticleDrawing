package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.*
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.localizedError
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation

/** 复用脚本数学表达式，限制为无赋值、无循环的纯求值；每个输出分量独立求值。 */
class RecipeExpressions(recipe: ParticleRecipe, preferFast: Boolean = true) {
    private val preferNumericPhases = preferFast && recipe.phases != null
    private val values = ExpressionValues()
    private val ctx = ScriptRuntime.ProcessCtx(0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, values.named)
    private val lets: List<Pair<String, ScriptRuntime.ExpressionRunner>>
    private val particleLets: List<ParticleLet>
    private val sampleLetCount: Int
    private val letCacheOwner = Any()
    private val initLets: List<Pair<String, ScriptRuntime.ExpressionRunner>>
    private val tickLets: List<Pair<String, ScriptRuntime.ExpressionRunner>>
    private val frameLets: List<Pair<String, ScriptRuntime.ExpressionRunner>>
    val frame: List<OutputGroup>
    val birth: List<OutputGroup>
    val motion: List<OutputGroup>
    private val where: ScriptRuntime.ExpressionRunner
    private val kill: ScriptRuntime.ExpressionRunner

    /** 锚点偏移公式每 tick 求一次，不参与逐粒子求值。 */
    private val orbit: ScriptRuntime.ExpressionRunner?
    private var initialVariables = recipe.variables
    private val emitterLets: List<Pair<String, ScriptRuntime.ExpressionRunner>>
    private val emitterUpdate: List<OutputGroup>
    private val orbitState = recipe.state
    private val stateBindings = recipe.state.keys.associateWith(::bindingName)
    private val variableBindings = recipe.variables.keys.associateWith(::bindingName)
    private val variableShadows = variableBindings.filter { (name, binding) -> name != binding }
    private val persistentScope = (variableBindings.values + stateBindings.values).toHashSet()
    internal val externalInputs: Set<RecipeInput>

    /** 第 0 组探测字段不带序号。 */
    internal val probeKeys: List<String> = buildProbeKeys(recipe.probes.size)

    init {
        validateNames(recipe)
        requireLocalized((recipe.variables.values + recipe.state.values).all(Double::isFinite)) {
            translation("error.expression.variable_value")
        }
        val outputs = ATTRIBUTES + VECTOR_OUTPUTS.keys + recipe.state.keys
        for (name in recipe.birth.keys + recipe.motion.keys) {
            requireLocalized(name in outputs) { translation("error.expression.read_only", name) }
        }

        val used = linkedSetOf<RecipeInput>()
        val known = (INPUTS + persistentScope + probeKeys).toMutableSet()
        fun validateFormula(node: Node) = validate(node, known, used)
        val emitterInputs = (ANCHOR_INPUTS + recipe.variables.keys.map(::bindingName)).toMutableSet()
        val emitterDependencies = mutableMapOf<String, Set<String>>()
        val letDependencies = mutableMapOf<String, Int>()
        var sampleSlot = 0
        val plannedLets = ArrayList<ParticleLet>(recipe.lets.size)
        lets = recipe.lets.map { (name, expr) ->
            val binding = bindingName(name)
            val references = mutableSetOf<String>()
            var dependencies = 0
            val runner = formulaAt("let $name") {
                compile(expr, false, scope = known).also {
                    if (!validate(it.node, known, used, references)) dependencies = LIVE_LET
                }
            }
            known += binding
            if (recipe.emitterUpdate.isNotEmpty() && emitterInputs.containsAll(references)) {
                emitterInputs += binding
                emitterDependencies[binding] = references
            }
            for (reference in references) {
                dependencies = dependencies or (letDependencies[reference] ?: when (reference) {
                    "t" -> TIME_LET
                    "i", "u", "life", "seed.pos.x", "seed.pos.y", "seed.pos.z" -> SAMPLE_LET
                    else -> if (RecipeInput.byKey[reference] in RecipeNumericProgram.SAMPLE_METADATA) SAMPLE_LET else LIVE_LET
                })
            }
            letDependencies[binding] = dependencies
            val slot = if (dependencies == SAMPLE_LET && sampleSlot < MAX_CACHED_SAMPLE_LETS) sampleSlot++ else -1
            plannedLets += ParticleLet(binding, values.slot(binding), runner, dependencies, slot)
            binding to runner
        }
        particleLets = plannedLets
        sampleLetCount = sampleSlot
        for (name in recipe.emitterUpdate.keys) {
            requireLocalized(name in recipe.variables) { translation("error.expression.read_only", name) }
        }
        val emitterReferences = mutableSetOf<String>()
        emitterUpdate = compileOutputs(recipe.emitterUpdate, "update", emitterInputs, particleOutput = false) {
            validate(it, emitterInputs, references = emitterReferences)
        }
        emitterLets = lets.asReversed().filter { (name, _) ->
            if (name !in emitterReferences) false
            else {
                emitterReferences.addAll(emitterDependencies.getValue(name))
                true
            }
        }.asReversed()
        val phases = recipe.phases
        fun phaseLets(stage: String, fields: Map<String, String>, scope: MutableSet<String>) = fields.map { (name, value) ->
            val binding = bindingName(name)
            requireLocalized(NAME.matches(name) && name !in CommandFormulaNames.fixedConstants && binding !in scope) { translation("error.expression.reserved_name", stage, name) }
            val runner = formulaAt("$stage let $name") {
                compile(value, false, scope = scope).also { validate(it.node, scope, used) }
            }
            scope += binding
            values.slot(binding)
            binding to runner
        }
        val baseScope = known.toMutableSet()
        initLets = phaseLets("init", phases?.initLets.orEmpty(), baseScope)
        val tickScope = baseScope.toMutableSet()
        val frameScope = baseScope.toMutableSet()
        tickLets = phaseLets("tick", phases?.tickLets.orEmpty(), tickScope)
        frameLets = phaseLets("frame", phases?.frameLets.orEmpty(), frameScope)
        if (phases != null) {
            requireLocalized(phases.frame.keys.all { it in ParticleEmitterBlock.visualOutputs }) {
                translation("error.recipe.frame_outputs")
            }
        }
        birth = compileOutputs(recipe.birth, if (phases == null) "spawn" else "init", baseScope) { validate(it, baseScope, used) }
        motion = compileOutputs(recipe.motion, if (phases == null) "move" else "tick", tickScope) { validate(it, tickScope, used) }
        frame = compileOutputs(phases?.frame.orEmpty(), "frame", frameScope) { validate(it, frameScope, used) }
        where = formulaAt("filter") { compile(recipe.where, true, scope = known).also { validateFormula(it.node) } }
        kill = formulaAt("kill") { compile(recipe.kill, true, scope = known).also { validateFormula(it.node) } }
        externalInputs = used
        orbit = recipe.orbit.takeIf(String::isNotBlank)?.let { expr ->
            formulaAt("orbit") {
                val scope = ANCHOR_INPUTS + persistentScope + recipe.lets.keys.map(::bindingName)
                compile(expr, false, scope = scope).also { validate(it.node, scope) }
            }
        }
    }

    private fun validateNames(recipe: ParticleRecipe) {
        val declarations = mapOf("variable" to recipe.variables.keys, "state" to recipe.state.keys, "let" to recipe.lets.keys)
        val declared = hashMapOf<String, String>()
        for ((kind, names) in declarations) for (name in names) {
            val previous = declared.putIfAbsent(name, kind)
            requireLocalized(previous == null) { translation("error.expression.name_overlap", name, previous, kind) }
            requireLocalized(NAME.matches(name)) { translation("error.expression.variable_name", kind, name) }
            // A state name is also an assignment target. Writable particle fields keep their
            // original spelling, so declarations cannot claim the same target as particle output.
            requireLocalized(name !in CommandFormulaNames.fixedConstants && (kind != "state" || name !in OUTPUTS)) {
                translation("error.expression.reserved_name", kind, name)
            }
        }
    }

    /**
     * 填本颗粒子的求值表：属性 + 本刻输入 + 变量 + 派生 let。
     *
     * 单趟写进复用的 [values]，不再由调用方先建一张 `inputs` 拷贝再整表搬过来——
     * 这条路径逐粒子逐 tick 都走，少一次 map 分配就是几百万次/秒的垃圾少一截。
     */
    @Suppress("LongParameterList")
    fun prepare(
        attributes: Map<String, Double>,
        i: Double, n: Double, u: Double, t: Double, dt: Double,
        age: Double, life: Double, progress: Double,
        dx: Double, dy: Double, dz: Double,
        sx: Double, sy: Double, sz: Double,
        variables: Map<String, Double>,
        external: Map<String, Double> = emptyMap(),
    ) {
        values.clear()
        prepareInputs(attributes, i, n, u, t, dt, age, life, progress, dx, dy, dz, sx, sy, sz, variables, external, completeInputSlots)
        runLets(lets)
    }

    internal fun prepareParticle(
        attributes: Map<String, Double>, p: RecipeRuntime.Particle, n: Int, t: Double, variables: Map<String, Double>,
    ) {
        values.clear()
        for (i in particleInputSlots.indices) {
            values.setNumber(particleInputSlots[i], p.regs[particleInputRegisters[i]])
        }
        val age = p.age.toDouble()
        val life = p.lifetime.toDouble()
        val initial = p.initialPosition
        val seed = p.seed.position
        prepareInputs(
            attributes, p.index.toDouble(), n.toDouble(), p.seed.u, t, 1.0, age, life,
            if (life > 0.0) age / life else 0.0, initial.x, initial.y, initial.z, seed.x, seed.y, seed.z, variables,
        )
        if (sampleLetCount != 0 && p.letCache?.owner !== letCacheOwner) {
            p.letCache = SampleLetCache(letCacheOwner, arrayOfNulls(sampleLetCount))
        }
        val samples = p.letCache?.values
        val time = t.toRawBits()
        for (binding in particleLets) {
            val value = when {
                binding.sampleSlot >= 0 -> {
                    val slot = binding.sampleSlot
                    val cache = checkNotNull(samples)
                    cache[slot] ?: evaluateLet(binding).also { cache[slot] = it }
                }
                binding.dependencies == 0 || binding.dependencies == TIME_LET -> {
                    val previous = binding.cached
                    if (previous != null && (binding.dependencies == 0 || binding.cachedTime == time)) previous
                    else evaluateLet(binding).also {
                        binding.cached = it
                        binding.cachedTime = time
                    }
                }
                else -> evaluateLet(binding)
            }
            values.items[binding.slot] = value
        }
    }

    private fun evaluateLet(binding: ParticleLet): Any = typedLet(binding.name, binding.runner.evalAny(ctx))

    // Cached values are populated in declaration order after the usual validation. Keep the
    // per-particle storage bounded even for recipes with large formula tables.
    internal class SampleLetCache(val owner: Any, val values: Array<Any?>)

    private class ParticleLet(
        val name: String, val slot: Int, val runner: ScriptRuntime.ExpressionRunner, val dependencies: Int, val sampleSlot: Int,
    ) {
        var cached: Any? = null
        var cachedTime: Long = 0
    }

    @Suppress("LongParameterList")
    private fun prepareInputs(
        attributes: Map<String, Double>,
        i: Double, n: Double, u: Double, t: Double, dt: Double,
        age: Double, life: Double, progress: Double,
        dx: Double, dy: Double, dz: Double,
        sx: Double, sy: Double, sz: Double,
        variables: Map<String, Double>,
        external: Map<String, Double> = emptyMap(),
        inputs: IntArray = inputSlots,
    ) {
        for ((k, v) in attributes) values[k] = v
        values.setNumber(inputs[0], i); values.setNumber(inputs[1], n); values.setNumber(inputs[2], u)
        values.setNumber(inputs[3], t); values.setNumber(inputs[4], dt)
        values.setNumber(inputs[5], age); values.setNumber(inputs[6], life); values.setNumber(inputs[7], progress)
        values.setNumber(inputs[8], dx); values.setNumber(inputs[9], dy); values.setNumber(inputs[10], dz)
        values.setNumber(inputs[11], sx); values.setNumber(inputs[12], sy); values.setNumber(inputs[13], sz)
        putVariables(variables)
        values.putAll(external)
    }

    private fun putVariables(variables: Map<String, Double>) {
        if (variableShadows.isNotEmpty()) {
            for ((name, value) in variables) values[variableShadows[name] ?: name] = value
        } else {
            values.putAll(variables)
        }
    }

    private fun runLets(program: List<Pair<String, ScriptRuntime.ExpressionRunner>>) {
        for ((name, runner) in program) values[name] = typedLet(name, runner.evalAny(ctx))
    }

    /** Captures numbers, vectors and other supported immutable math values exactly once at birth. */
    internal fun captureInit(): Map<String, Any?> {
        if (initLets.isEmpty()) return emptyMap()
        runLets(initLets)
        return initLets.associate { (name, _) -> name to values.getValue(name) }
    }

    internal fun prepareTick(captured: Map<String, Any?>) {
        values.putAll(captured)
        runLets(tickLets)
    }

    internal fun prepareFrame(captured: Map<String, Any?>) {
        values.putAll(captured)
        runLets(frameLets)
    }

    /**
     * 逐粒子逐 tick 求值：结果写进调用方复用的一张表，不新建。
     *
     * 向量写法（`position`/`velocity`/`acceleration`）在这里只求值一次再拆分量。
     * 以前是拆成三条 `(expr).x/.y/.z` 各编一个执行器，同一个 `vec3(...)` 要整段算三遍，
     * 而逐粒子每秒要跑上百万次。
     */
    fun evaluateInto(groups: List<OutputGroup>, out: MutableMap<String, Double>): MutableMap<String, Double> {
        out.clear()
        evaluateOutputs(groups) { g, component, value -> out[g.names[component]] = value }
        return out
    }

    internal fun writeParticleOutputs(groups: List<OutputGroup>, registers: DoubleArray) {
        var written = 0
        evaluateOutputs(groups) { g, component, value ->
            val slot = g.registers[component]
            if (slot >= 0) {
                pendingSlots[written] = slot
                pendingValues[written++] = value
            }
        }
        // All formulas must see the same input state, even when an output rewrites one of its fields.
        for (i in 0 until written) registers[pendingSlots[i]] = pendingValues[i]
    }

    internal fun writeFrameOutputs(out: DoubleArray): Int {
        var written = 0
        evaluateOutputs(frame) { group, component, value ->
            val slot = group.registers[component]
            if (slot >= 0) {
                out[slot] = value
                written = written or (1 shl slot)
            }
        }
        return written
    }

    private inline fun evaluateOutputs(groups: List<OutputGroup>, store: (OutputGroup, Int, Double) -> Unit) {
        for (index in groups.indices) {
            val g = groups[index]
            if (g.names.size == 1) {
                store(g, 0, g.runner.eval(ctx))
            } else {
                val v = g.runner.evalAny(ctx)
                val color = g.names[0] == "color.r"
                if (color && g.names.size == 3) {
                    // An explicit color.a takes precedence over the vector's fourth component.
                    requireLocalized(v is Vec3 || v is Vec4 || v is ColorVal) { translation("error.command.v2.color_range") }
                }
                val count = if (color && v is Vec3) 3 else g.names.size
                for (k in 0 until count) {
                    store(g, k, component(v, g.components[k], g.names[k]))
                }
            }
        }
    }

    internal fun drawVector(formula: String, curve: Boolean = false): (Int, Int, Double) -> Vec3 {
        val aliases = mapOf("sample.index" to "i")
        val runner = formulaAt(if (curve) "draw curve" else "draw expr") {
            compile(formula, false, aliases).also { validate(it.node, setOf("i", "n", "u")) }
        }
        val numeric = NumericFormula.compile(runner.node, listOf("i", "n", "u"), RecipeNumericCompiler.Result.VEC3)
        return { i, n, u ->
            values.clear()
            values["i"] = i.toDouble()
            values["n"] = n.toDouble()
            values["u"] = u
            val vector = numeric?.eval(ctx) ?: runner.evalAny(ctx)
            requireNotNullLocalized(vector as? Vec3) { translation("error.expression.orbit_vec3") }
        }
    }

    fun evaluate(groups: List<OutputGroup>): Map<String, Double> =
        evaluateInto(groups, LinkedHashMap())

    /** 有没有锚点偏移公式。 */
    val hasOrbit: Boolean get() = orbit != null

    /**
     * 求锚点偏移：只填发射器级的量（`t`、variable、state、let），样本级输入不参与。
     * 每 tick 调一次，不进逐粒子热路径。
     */
    fun prepareAnchor(t: Double, variables: Map<String, Double> = initialVariables) {
        values.clear()
        values["t"] = t
        values["dt"] = 1.0
        putVariables(variables)
        for ((k, v) in orbitState) values[bindingName(k)] = v
        for ((name, runner) in lets) {
            // let 可能引用样本级输入（u/i 等），锚点求值时没有这些值；跳过即可，逐粒子路径会自己算。
            val value = try { typedLet(name, runner.evalAny(ctx)) } catch (error: RuntimeException) { null }
            if (value != null) values[name] = value
        }
    }

    internal fun updateEmitter(t: Double, variables: MutableMap<String, Double>, out: MutableMap<String, Double>) {
        if (emitterUpdate.isEmpty()) return
        values.clear()
        values["t"] = t
        values["dt"] = 1.0
        putVariables(variables)
        for ((name, runner) in emitterLets) values[name] = typedLet(name, runner.evalAny(ctx))
        evaluateInto(emitterUpdate, out)
        for (value in out.values) requireLocalized(value.isFinite()) { translation("error.expression.nonfinite") }
        variables.putAll(out)
    }

    /** 把 [prepareAnchor] 之后求出的偏移写进 out[0..2]。 */
    fun orbitInto(out: DoubleArray) {
        val runner = requireNotNullLocalized(orbit) { translation("error.expression.anchor_formula") }
        val v = runner.evalAny(ctx)
        for (i in 0..2) out[i] = component(v, i, "orbit")
    }

    fun accepts() = where.eval(ctx) != 0.0
    fun kills() = kill.eval(ctx) != 0.0

    // ── 热路径 ────────────────────────────────────────────────────────────────
    // 逐粒子逐 tick 的瓶颈是「按名字查表 + 每次求值重建变量表」。这里把 let、输出、条件
    // 一起编译成直接读写寄存器槽的标量程序：名字在编译期换成下标，运行期只有数组访问。
    // 含向量/矩阵/分量的配方编不过就返回 null，调用方自动走上面的解释器路径。

    /** 每颗粒子的固定槽位：16 个属性 + state；运行期由调用方按顺序写入本刻输入。 */
    val slots: RecipeSlots = buildSlots(recipe)
    private val outputCapacity = maxOf(birth.sumOf { it.names.size }, motion.sumOf { it.names.size })
    private val pendingSlots = IntArray(outputCapacity)
    private val pendingValues = DoubleArray(outputCapacity)
    internal val writesMotionX = "pos.x" in recipe.motion || "pos" in recipe.motion
    internal val writesMotionY = "pos.y" in recipe.motion || "pos" in recipe.motion
    internal val writesMotionZ = "pos.z" in recipe.motion || "pos" in recipe.motion

    init {
        for (group in birth + motion) {
            group.registers = group.names.map { outputSlot(it) ?: -1 }.toIntArray()
        }
        for (group in frame) {
            group.registers = group.names.map { Reg.ATTR_SLOTS[it] ?: -1 }.toIntArray()
        }
    }
    private val inputSlots = EXPRESSION_INPUTS.map(values::indexOf).toIntArray()
    private val completeInputSlots by lazy(LazyThreadSafetyMode.NONE) { EXPRESSION_INPUTS.map(values::slot).toIntArray() }
    private val particleInputFields = (ATTRIBUTES + stateBindings.values).filter {
        it !in INPUT_SLOTS && values.indexOf(it) >= 0
    }
    private val particleInputSlots = particleInputFields.map(values::indexOf).toIntArray()
    private val particleInputRegisters = particleInputFields.map(slots::slot).toIntArray()
    internal val acceptsBirthWithoutCheck = recipe.where.trim() == "true" && recipe.kill.trim() == "false" &&
        recipe.probes.isEmpty() && externalInputs.isEmpty() && particleLets.none { it.dependencies and LIVE_LET != 0 }

    /** 本刻输入槽（u 起，共 14 项）之后接 state；再往后是各程序的临时槽。 */
    private val base = Reg.VAR_START + BUILTIN_INPUT_SLOTS.size + recipe.state.size + externalInputs.size + probeKeys.size + recipe.emitterUpdate.size

    /** 编译成功的热路径；null 表示该配方只能走解释器。 */
    val fast: RecipeFast? = if (preferFast && recipe.phases == null) buildFast(recipe) else null

    // Declared lazily so server validation and dryrun do not define classes.
    internal val numeric: RecipeNumericProgram? by lazy(LazyThreadSafetyMode.NONE) {
        if (!preferFast || fast != null || recipe.phases != null || recipe.motion.isEmpty() ||
            recipe.birth != recipe.motion || recipe.where.trim() != "true" || recipe.kill.trim() != "false" ||
            recipe.probes.isNotEmpty() || externalInputs.any { it !in RecipeNumericProgram.SAMPLE_METADATA } ||
            recipe.emitterUpdate.isNotEmpty()) {
            null
        } else {
            RecipeNumericProgram.compile(particleLets.map {
                val scope = when (it.dependencies) {
                    0, TIME_LET -> RecipeNumericCompiler.Scope.SHARED
                    SAMPLE_LET -> RecipeNumericCompiler.Scope.SAMPLE
                    else -> RecipeNumericCompiler.Scope.UPDATE
                }
                RecipeNumericCompiler.NumericLet(it.name, it.runner.node, scope)
            }, motion)
        }
    }

    internal fun stateSlot(name: String): Int = slots.slot(stateBindings.getValue(name))
    internal fun variableSlot(name: String): Int = slots.slot(variableBindings.getValue(name))
    internal fun outputSlot(name: String): Int? = slots.map[stateBindings[name] ?: name]

    private fun buildSlots(recipe: ParticleRecipe): RecipeSlots {
        val map = LinkedHashMap<String, Int>(32)
        for ((name, slot) in Reg.ATTR_SLOTS) map[name] = slot
        map["acceleration.x"] = AX; map["acceleration.y"] = AY; map["acceleration.z"] = AZ
        var s = Reg.VAR_START
        for (name in BUILTIN_INPUT_SLOTS) map[name] = s++
        for (name in recipe.state.keys) map[bindingName(name)] = s++
        for (input in externalInputs) map[input.key] = s++
        for (key in probeKeys) map[key] = s++
        for (name in recipe.emitterUpdate.keys) map[bindingName(name)] = s++
        return RecipeSlots(map)
    }

    /** 变量名和程序结构未变时，只改写原先由这些变量生成的常量。字面量保持不动。 */
    internal fun rebindVariables(next: Map<String, Double>) {
        val program = checkNotNull(fast)
        val bindings = next.mapKeys { (name) -> variableBindings.getValue(name) }
        program.birth.rebind(bindings)
        program.check.rebind(bindings)
        program.tick.rebind(bindings)
        initialVariables = next
    }

    /** 完整网格中 i 与槽位相同。只缩小扫描范围，边界处仍用原条件检查，保留小数和越界语义。 */
    internal fun selectionRange(count: Int): IntRange {
        val all = 0 until count
        val eq = conditionNode(where) as? BinaryNode ?: return all
        val value = when {
            (eq.left as? VarNode)?.name == "i" -> eq.right
            eq.op == "==" && (eq.right as? VarNode)?.name == "i" -> eq.left
            else -> return all
        }
        val bound = when (value) {
            is NumNode -> value.value
            is BinaryNode -> {
                if (value.op != "-" || (value.left as? VarNode)?.name != "n") return all
                count - ((value.right as? NumNode)?.value ?: return all)
            }
            else -> return all
        }.toInt().coerceIn(all)
        return when (eq.op) {
            "==" -> bound..bound
            "<", "<=" -> 0..bound
            ">", ">=" -> bound until count
            else -> all
        }
    }

    /** 只筛选已有成员。复用数值条件编译器，不改写粒子自己的寄存器或随机状态。 */
    internal fun selectionFilter(): SelectionFilter? {
        if (lets.isNotEmpty() || externalInputs.isNotEmpty() || probeKeys.isNotEmpty()) return null
        val condition = conditionNode(where)
        val names = mutableSetOf<String>()
        if (!visitFormula(condition, { true }, references = names)) return null
        if (names.any { it !in Reg.ATTR_SLOTS && it !in SELECTION_INPUTS }) return null
        val program = compileRegisterCode(listOf(WHERE_TEMP to condition),
            slots.map + (WHERE_TEMP to SELECTION_RESULT), SELECTION_RESULT + 1, setOf(WHERE_TEMP)) ?: return null
        val spatial = names.isNotEmpty() && names.all { it == "pos.x" || it == "pos.y" || it == "pos.z" }
        return SelectionFilter(program, if (spatial) condition else null)
    }

    internal class SelectionFilter(private val code: RegisterCode, private val spatial: Node?) {
        private val registers = DoubleArray(SELECTION_RESULT + 1 + code.tempCount)
        private val stack = DoubleArray(maxOf(code.stackSize, 1))

        fun gridCandidates(grid: RecipeGridMotion) =
            spatial?.let { grid.selectionCandidates(GridSelection(it, code.stackSize)) }

        fun accepts(p: RecipeRuntime.Particle, count: Int, timeMs: Double): Boolean {
            p.regs.copyInto(registers, Reg.X, Reg.X, Reg.LIGHT + 1)
            registers[Reg.I] = p.index.toDouble()
            registers[Reg.N] = count.toDouble()
            registers[Reg.T] = timeMs
            registers[U] = p.seed.u
            registers[DT] = 1.0
            registers[AGE] = p.age.toDouble()
            registers[LIFE] = p.lifetime.toDouble()
            registers[PROGRESS] = if (p.lifetime > 0) p.age.toDouble() / p.lifetime else 0.0
            code.program.exec(registers, stack, null)
            return registers[SELECTION_RESULT] != 0.0
        }
    }

    private fun buildFast(recipe: ParticleRecipe): RecipeFast? {
        val constants = (recipe.variables - recipe.emitterUpdate.keys).mapKeys { (name) -> bindingName(name) }
        val lets = lets.map { (name, runner) -> name to runner.node }

        val birthAssigns = ArrayList(lets)
        val birthConds = HashSet<String>()
        if (!appendOutputs(birthAssigns, this.birth, birthConds)) return null
        val birth = compileRegisterCode(birthAssigns, slots.map, base, birthConds, constants) ?: return null

        // 每刻：先算 kill（看的是推进前的状态），再算 motion
        val tickAssigns = ArrayList(lets)
        tickAssigns += KILL_TEMP to conditionNode(kill)
        val tickConds = HashSet<String>()
        tickConds += KILL_TEMP
        if (!appendOutputs(tickAssigns, this.motion, tickConds)) return null
        val tick = compileRegisterCode(
            tickAssigns, slots.map + mapOf(KILL_TEMP to base), base + 1, tickConds, constants,
        ) ?: return null

        // 出生后的筛选与销毁（看的是出生后的状态）
        val checkAssigns = ArrayList(lets)
        checkAssigns += WHERE_TEMP to conditionNode(where)
        checkAssigns += KILL_TEMP to conditionNode(kill)
        val checkConds = setOf(WHERE_TEMP, KILL_TEMP)
        val check = compileRegisterCode(
            checkAssigns,
            slots.map + mapOf(WHERE_TEMP to base, KILL_TEMP to base + 1),
            base + 2,
            checkConds, constants,
        ) ?: return null

        return RecipeFast(
            base = base,
            birth = birth,
            check = check,
            tick = tick,
            writesX = writesMotionX,
            writesY = writesMotionY,
            writesZ = writesMotionZ,
        )
    }

    /**
     * 把一阶段的输出摊成逐分量赋值；向量写法必须是 vec2/3/4(...) 或等长数组字面量。
     *
     * 每个输出先落到临时槽，最后统一提交回属性槽：同一阶段里后面的输出必须看到
     * 阶段开始时的快照，不能看到前面刚写进去的新值。
     *
     * [conditions] 收集「整体按真假用」的临时槽（`glow`），这些表达式里才允许写比较和逻辑运算。
     */
    private fun appendOutputs(
        assigns: MutableList<Pair<String, Node>>,
        outputs: List<OutputGroup>,
        conditions: MutableSet<String> = HashSet(),
    ): Boolean {
        val commits = ArrayList<Pair<String, Node>>(outputs.size)
        var k = 0
        fun stage(target: String, node: Node) {
            val temp = "\$pd_out${k++}"
            if (target == "glow") conditions += temp
            assigns += temp to node
            commits += target to VarNode(temp, 0, 0)
        }
        for (output in outputs) {
            if (output.names.first() == "color.r" && output.names.size > 1) return false
            if (output.names.size == 1) {
                val target = output.names.single()
                stage(stateBindings[target] ?: target,
                    if (target == "glow") conditionNode(output.runner) else output.runner.node)
            } else {
                val parts = vectorParts(output.runner.node, output.names.size) ?: return false
                for (i in parts.indices) stage(output.names[i], parts[i])
            }
        }
        assigns += commits
        return true
    }

    /** `vec3(a,b,c)` 或 `[a,b,c]` 拆成分量；其它写法（变量、方法调用等）不参与热路径。 */
    private fun vectorParts(node: Node, size: Int): List<Node>? {
        if (node is ArrayNode) return node.items.takeIf { it.size == size }
        val call = node as? CallNode ?: return null
        val callee = call.callee as? VarNode ?: return null
        if (callee.name != "vec$size" || call.args.size != size) return null
        return call.args
    }

    /** 一组输出：单名或一个向量表达式拆出的三分量。 */
    class OutputGroup(val names: Array<String>, val components: IntArray, val runner: ScriptRuntime.ExpressionRunner) {
        internal var registers = intArrayOf()
    }

    /** 标量直接一组一名；向量写法整段编一个执行器，分量在求值后再取。 */
    private fun compileOutputs(
        entries: Map<String, String>, stage: String, scope: Set<String>, particleOutput: Boolean = true,
        validateInput: (Node) -> Unit,
    ): List<OutputGroup> {
        val out = ArrayList<OutputGroup>(entries.size)
        for ((name, expr) in entries) {
            val components = when {
                !particleOutput -> null
                name == "color" && "color.a" in entries -> VECTOR_OUTPUTS.getValue(name).take(3)
                else -> VECTOR_OUTPUTS[name]
            }
            for ((component, _) in components.orEmpty()) {
                requireLocalized(component !in entries) { translation("error.expression.output_conflict", stage, name, component) }
            }
            val runner = formulaAt("$stage set $name") {
                compile(expr, particleOutput && name == "glow", scope = scope).also {
                    validateInput(it.node)
                    if (particleOutput && name == "color") validateColorSyntax(it.node)
                }
            }
            if (components == null) out += OutputGroup(arrayOf(name), intArrayOf(0), runner)
            else out += OutputGroup(components.map { it.first }.toTypedArray(), components.map { it.second }.toIntArray(), runner)
        }
        return out
    }

    private fun validateColorSyntax(node: Node) {
        val constantValid = when (node) {
            is NumNode, is StrNode, is BoolNode, is UndefinedNode, is ArrayNode -> false
            is CallNode -> {
                val name = (node.callee as? VarNode)?.name
                when (name) {
                    "vec2", "mat3", "mat4" -> false
                    "vec4", "color" -> node.args.size == 4 && node.args.all { it !is NumNode || it.value in 0.0..1.0 }
                    "vec3", "rgb" -> node.args.size == 3 && node.args.all { it !is NumNode || it.value in 0.0..1.0 }
                    else -> true
                }
            }
            else -> true
        }
        requireLocalized(constantValid) { translation("error.command.v2.color_range") }
    }

    /** 从向量/数组里取第 [index] 个分量；写错形状直接报错，不静默取默认值。 */
    private fun component(value: Any?, index: Int, name: String): Double {
        val v = when (value) {
            is Vec2 -> when (index) { 0 -> value.x; 1 -> value.y; else -> null }
            is Vec3 -> when (index) { 0 -> value.x; 1 -> value.y; 2 -> value.z; else -> null }
            is Vec4 -> when (index) { 0 -> value.x; 1 -> value.y; 2 -> value.z; 3 -> value.w; else -> null }
            is ColorVal -> when (index) { 0 -> value.r; 1 -> value.g; 2 -> value.b; 3 -> value.a; else -> null }
            is List<*> -> value.getOrNull(index) as? Double
            else -> null
        }
        return requireNotNullLocalized(v) { translation("error.expression.component", name, index) }
    }

    private fun conditionNode(runner: ScriptRuntime.ExpressionRunner): Node = (runner.node as TernaryNode).cond

    private fun compile(
        expr: String, condition: Boolean, aliases: Map<String, String> = emptyMap(), scope: Set<String> = emptySet(),
    ): ScriptRuntime.ExpressionRunner {
        val node = parseFormula(expr, probeKeys, aliases, scope)
        if (!condition) return ScriptRuntime.ExpressionRunner(node, ctx, values.items, preferNumericPhases)
        val yes = NumNode(1.0, node.line, node.col)
        val no = NumNode(0.0, node.line, node.col)
        return ScriptRuntime.ExpressionRunner(TernaryNode(node, yes, no, node.line, node.col), ctx, values.items, preferNumericPhases)
    }


    private fun validate(
        root: Node,
        known: Set<String>,
        used: MutableSet<RecipeInput>? = null,
        references: MutableSet<String>? = null,
    ): Boolean = visitFormula(root, known::contains, used, references, values::slot)

    private class ExpressionValues {
        val items = ArrayList<Any?>()
        private val slots = HashMap<String, Int>()
        private val other = HashMap<String, Any?>()
        // evaluateInto also accepts runners compiled against another recipe's context.
        val named: Map<String, Any?> = object : AbstractMap<String, Any?>() {
            override fun get(key: String): Any? = slots[key]?.let(items::get) ?: other[key]
            override fun containsKey(key: String): Boolean = get(key) != null || other.containsKey(key)
            override val entries: Set<Map.Entry<String, Any?>>
                get() = buildMap {
                    putAll(other)
                    for ((name, slot) in slots) items[slot]?.let { put(name, it) }
                }.entries
        }

        fun slot(name: String): Int = slots.getOrPut(name) { items.size.also { items.add(null) } }
        fun indexOf(name: String): Int = slots[name] ?: -1
        fun clear() {
            java.util.Collections.fill(items, null)
            other.clear()
        }
        fun getValue(name: String): Any? = items[slots.getValue(name)]

        operator fun set(name: String, value: Any?) {
            val slot = indexOf(name)
            if (slot >= 0) items[slot] = value else other[name] = value
        }

        fun setNumber(slot: Int, value: Double) {
            if (slot >= 0) items[slot] = value
        }

        fun putAll(values: Map<String, Any?>) {
            for ((name, value) in values) this[name] = value
        }
    }

    /** A parsed selection can be checked against several already validated recipe scopes. */
    internal class SelectorCheck(private val predicate: String) {
        private val formulas = hashMapOf<Pair<Int, Set<String>>, Pair<Node, List<String>>>()

        fun validateFor(recipe: ParticleRecipe) {
            formulaAt("filter") {
                val declared = recipe.variables.keys + recipe.state.keys + recipe.lets.keys
                val scope = declared.mapTo(hashSetOf(), ::bindingName)
                val shadows = scope.filterTo(hashSetOf()) { it.startsWith(LOCAL_PREFIX) }
                val (node, probes) = formulas.getOrPut(recipe.probes.size to shadows) {
                    val keys = buildProbeKeys(recipe.probes.size)
                    parseFormula(predicate, keys, scope = shadows) to keys
                }
                visitFormula(node, { name -> name in INPUTS || name in scope || name in probes })
            }
        }
    }

    /** Pure birth-time predicate evaluated over candidates, not installed in the particle runtime. */
    internal class ComposePredicate(
        definitions: Map<String, String>, predicate: String, position: String, copyParameters: Boolean = false,
    ) {
        private val evaluation = ComposeEvaluation(
            definitions, predicate, "compose where",
            COMPOSE_SEED.toSet() + COMPOSE_ORDINAL + COMPOSE_PARAMETER +
                if (copyParameters) COMPOSE_COPY_METADATA.values else emptyList(), timeVia = position,
        )
        private val ordinal = evaluation.slot(COMPOSE_ORDINAL)
        private val parameter = evaluation.slot(COMPOSE_PARAMETER)
        private val xyz = COMPOSE_SEED.map(evaluation::slot).toIntArray()
        private val localIndex = evaluation.slot(COMPOSE_COPY_METADATA.getValue("sample.index"))
        private val localCount = evaluation.slot(COMPOSE_COPY_METADATA.getValue("sample.area"))
        private val copyOrdinal = evaluation.slot(COMPOSE_COPY_METADATA.getValue("sample.member"))
        private val readsSeed = xyz.any { it >= 0 } || localIndex >= 0 || localCount >= 0 || copyOrdinal >= 0

        fun test(index: Int, source: List<ParticleSeed>): Boolean {
            evaluation.set(ordinal, index.toDouble())
            if (parameter >= 0 || readsSeed) {
                val seed = source[index % source.size]
                evaluation.set(parameter, seed.u)
                evaluation.set(localIndex, seed.localIndex.toDouble())
                evaluation.set(localCount, seed.area)
                evaluation.set(copyOrdinal, seed.member.toDouble())
                evaluation.set(xyz[0], seed.position.x)
                evaluation.set(xyz[1], seed.position.y)
                evaluation.set(xyz[2], seed.position.z)
            }
            return when (val result = evaluation.evaluate()) {
                is Boolean -> result
                is Double -> {
                    require(result.isFinite()) { "compose where: candidate $index produced a non-finite condition" }
                    result != 0.0
                }
                else -> throw IllegalArgumentException("compose where: candidate $index must produce a number or boolean")
            }
        }
    }

    /** Evaluates the authored local curve before offsets and transforms at its initial clock. */
    internal class ComposeCurveProbe(
        definitions: Map<String, String>, expression: String, counts: Map<String, Int> = emptyMap(),
    ) {
        private val evaluation = ComposeEvaluation(
            definitions, expression, "compose max_gap", setOf(COMPOSE_PARAMETER, COMPOSE_COPY) + counts.keys, vector = true, curve = true,
        )
        internal val usesNumericProbe: Boolean get() = evaluation.usesNumeric
        private val parameter = evaluation.slot(COMPOSE_PARAMETER)

        private val copy = evaluation.slot(COMPOSE_COPY)
        val readsCopy: Boolean get() = copy >= 0
        val copyDependent = readsCopy || counts.keys.any { evaluation.slot(it) >= 0 }

        init {
            for ((name, value) in counts) evaluation.set(evaluation.slot(name), value.toDouble())
        }

        fun selectCopy(ordinal: Int) = evaluation.set(copy, ordinal.toDouble())

        fun point(u: Double): work.nekow.particledrawing.math.Vec3 = formulaAt("compose max_gap") {
            evaluation.set(parameter, u)
            val value = evaluation.evaluate()
            requireLocalized(value is Vec3 && value.x.toFloat().isFinite() && value.y.toFloat().isFinite() && value.z.toFloat().isFinite()) {
                translation("error.compose.max_gap_vector")
            }
            work.nekow.particledrawing.math.Vec3(value.x, value.y, value.z)
        }
    }

    private class ComposeEvaluation(
        definitions: Map<String, String>, source: String, field: String,
        inputs: Set<String>, timeVia: String? = null, private val vector: Boolean = false, curve: Boolean = false,
    ) {
        private val values = ExpressionValues()
        private val ctx = ScriptRuntime.ProcessCtx(0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, values.named)
        private val expression: ScriptRuntime.ExpressionRunner
        private val lets: List<StaticLet>
        private val numeric: RecipeNumericExpression?
        private val numericInputs: DoubleArray
        private val numericOutput = DoubleArray(if (vector) 3 else 1)
        val usesNumeric: Boolean get() = numeric != null

        init {
            // Compile only the transitive dependencies of the expression being probed.
            val parsed = hashMapOf<String, Pair<Node, Set<String>>>()
            fun parse(expression: String): Pair<Node, Set<String>> {
                val node = parseFormula(expression, emptyList())
                val references = linkedSetOf<String>()
                val deterministic = visitFormula(node, { name ->
                    requireLocalized(!curve || name !in setOf("sample.index", "i", "n")) {
                        translation("error.compose.max_gap_sample")
                    }
                    name in definitions || name in inputs || name == "t"
                }, references = references, bind = values::slot, forbidRandom = curve)
                require(deterministic) { "$field: unseeded randomness cannot be sampled" }
                return node to references
            }
            val root = formulaAt(field) {
                val (node, references) = parse(source)
                val pending = ArrayDeque(references.map { it to (timeVia == null) })
                val checked = hashSetOf<Pair<String, Boolean>>()
                while (pending.isNotEmpty()) {
                    val (name, allowTime) = pending.removeLast()
                    if (name == "t") {
                        require(allowTime) {
                            "compose where: predicate must be static; time is only available via first-frame sample.pos"
                        }
                    } else if (name in definitions) {
                        val nextAllowTime = allowTime || name == timeVia
                        if (checked.add(name to nextAllowTime)) {
                            val (_, needed) = parsed.getOrPut(name) { parse(definitions.getValue(name)) }
                            for (reference in needed) pending.addLast(reference to nextAllowTime)
                        }
                    }
                }
                node
            }
            expression = ScriptRuntime.ExpressionRunner(root, ctx, values.items)
            // Lowering emits definitions in dependency order.
            lets = definitions.keys.mapNotNull { name ->
                parsed[name]?.let { (node, _) -> StaticLet(name, values.slot(name), ScriptRuntime.ExpressionRunner(node, ctx, values.items)) }
            }
            val inputSlots = (inputs + "t").mapNotNull { name ->
                values.indexOf(name).takeIf { it >= 0 }?.let { name to it }
            }.toMap()
            numericInputs = DoubleArray(values.items.size)
            numeric = RecipeNumericProgram.compileExpression(
                root, inputSlots,
                if (vector) RecipeNumericCompiler.Result.VEC3 else RecipeNumericCompiler.Result.SCALAR,
                lets.map { it.name to it.runner.node },
            )
            set(slot("t"), 0.0)
        }

        fun slot(name: String): Int = values.indexOf(name)
        fun set(slot: Int, value: Double) {
            values.setNumber(slot, value)
            if (slot >= 0) numericInputs[slot] = value
        }

        fun evaluate(): Any? {
            if (numeric != null) {
                try {
                    numeric.run(numericInputs, numericOutput)
                    return numeric.decode(numericOutput)
                } catch (_: ArithmeticException) {
                    // Replay the originating formula to preserve the interpreter's error and location.
                }
            }
            for ((name, slot, runner) in lets) values.items[slot] = typedLet(name, runner.evalAny(ctx))
            return expression.evalAny(ctx)
        }

        private data class StaticLet(val name: String, val slot: Int, val runner: ScriptRuntime.ExpressionRunner)
    }

    companion object {
        internal const val COMPOSE_ORDINAL = "__pdCandidate"
        internal const val COMPOSE_COPY = "__pdProbeCopy"
        internal val COMPOSE_COPY_METADATA = mapOf(
            "sample.index" to "__pdLocalIndex", "sample.area" to "__pdLocalCount", "sample.member" to "__pdCopyOrdinal",
        )
        internal const val COMPOSE_PARAMETER = "__pdParameter"
        internal val COMPOSE_SEED = listOf("__pdSeedX", "__pdSeedY", "__pdSeedZ")
        /** let 可以留向量/矩阵，给后面的公式按分量用；其它类型不能继续参与算术。 */
        private fun typedLet(name: String, value: Any?): Any {
            val ok = when (value) {
                is Double, is Boolean, is ColorVal, is Vec2, is Vec3, is Vec4 -> true
                is Mat3 -> value.m.all { it.size == 3 }
                is Mat4 -> value.m.all { it.size == 4 }
                else -> false
            }
            requireLocalized(ok) { translation("error.expression.let_type", name) }
            return value as Any
        }

        private const val LOCAL_PREFIX = "\$pd_local_"
        private val qualifiedProbe = Regex("""probe(?:[1-9][0-9]*)?\.(?:hit|matches|distance|(?:normal|pos)(?:\.[xyz])?)""")

        // The synthetic prefix is not a legal source identifier. Bare locals never reuse
        // a builtin input slot, so a dotted reference still sees the real particle data.
        private fun bindingName(name: String): String =
            if (name in INPUTS || name in VECTOR_OUTPUTS) LOCAL_PREFIX + name else name

        private fun parseFormula(
            expr: String, probeKeys: List<String>, aliases: Map<String, String> = emptyMap(),
            scope: Set<String> = emptySet(),
        ): Node {
            requireLocalized(expr.isNotBlank() && expr.length <= ParticleRecipe.MAX_EXPRESSION) {
                translation("error.expression.formula_length", ParticleRecipe.MAX_EXPRESSION)
            }
            val qualified = if (aliases.isEmpty()) CommandFormulaNames.recipe else CommandFormulaNames.recipe + aliases
            return parseExpression(expr).bindFormulaMembers(
                methodFunction = { CommandFormulaNames.mathFunction(it, FUNCTIONS) },
            ) { path, origin ->
                val binding = bindingName(path)
                CommandFormulaNames.bind(path, origin, qualified, clock = "t") ?: when {
                    '.' !in path && binding != path && binding in scope -> VarNode(binding, origin.line, origin.col)
                    path in INPUTS || path in probeKeys -> VarNode(path, origin.line, origin.col)
                    path == "color" -> formulaValue(particleVectors.getValue(path), origin, "color")
                    path in inputVectors -> formulaValue(inputVectors.getValue(path), origin)
                    path.startsWith("probe") && listOf("$path.x", "$path.y", "$path.z").all { it in probeKeys } ->
                        formulaValue(listOf("$path.x", "$path.y", "$path.z"), origin)
                    qualifiedProbe.matches(path) -> VarNode(path, origin.line, origin.col)
                    else -> null
                }
            }
        }

        private inline fun <T> formulaAt(field: String, action: () -> T): T = try {
            action()
        } catch (error: ScriptException) {
            throw LocalizedArgumentException(translation("error.expression.formula_field", field, error.message), error)
        } catch (error: LocalizedArgumentException) {
            throw LocalizedArgumentException(translation("error.expression.formula_field", field, error.text), error)
        }

        /** 每组的输入名；第 0 组保留 `probe.hit` 这类旧名，后续组带序号。 */
        private fun buildProbeKeys(count: Int): List<String> {
            if (count <= 0) return emptyList()
            val keys = ArrayList<String>(count * 9)
            for (i in 0 until count) {
                val prefix = if (i == 0) "probe" else "probe$i"
                keys += "$prefix.hit"
                keys += "$prefix.matches"
                keys += "$prefix.distance"
                keys += "$prefix.normal.x"; keys += "$prefix.normal.y"; keys += "$prefix.normal.z"
                keys += "$prefix.pos.x"; keys += "$prefix.pos.y"; keys += "$prefix.pos.z"
            }
            return keys
        }

        private fun visitFormula(
            root: Node,
            known: (String) -> Boolean,
            used: MutableSet<RecipeInput>? = null,
            references: MutableSet<String>? = null,
            bind: ((String) -> Int)? = null,
            forbidRandom: Boolean = false,
        ): Boolean {
            var deterministic = true
            fun visit(node: Node) {
                when (node) {
                    is NumNode, is BoolNode -> Unit
                    is VarNode -> {
                        requireLocalized(known(node.name)) { translation("error.expression.unknown_variable", node.name) }
                        if (bind != null) node.expressionSlot = bind(node.name)
                        references?.add(node.name)
                        RecipeInput.byKey[node.name]?.let { input -> used?.add(input) }
                    }
                    is UnaryNode -> visit(node.operand)
                    is BinaryNode -> { visit(node.left); visit(node.right) }
                    is TernaryNode -> { visit(node.cond); visit(node.thenExpr); visit(node.elseExpr) }
                    is CompNode -> visit(node.target)
                    is MemberNode -> visit(node.obj)
                    is IndexNode -> { visit(node.target); visit(node.index) }
                    is ArrayNode -> node.items.forEach(::visit)
                    is CallNode -> {
                        val callee = node.callee as? VarNode
                        requireLocalized(callee != null) { translation("error.expression.math_call") }
                        requireLocalized(!forbidRandom || callee.name !in setOf("random", "rand", "rand01")) {
                            translation("error.compose.max_gap_random")
                        }
                        requireLocalized(callee.name in FUNCTIONS) { translation("error.expression.unknown_function", callee.name) }
                        coordinateConstructorArityError(callee.name, node.args.size)?.let {
                            throw ScriptException(it, node.line, node.col)
                        }
                        if (callee.name == "random" || callee.name == "rand" && node.args.isEmpty()) deterministic = false
                        node.args.forEach(::visit)
                    }
                    is MethodNode -> {
                        requireLocalized(!forbidRandom || node.obj.memberPath() != "math" ||
                            node.method !in setOf("random", "rand", "rand01")) {
                            translation("error.compose.max_gap_random")
                        }
                        requireLocalized(node.method in METHODS) { translation("error.expression.unsupported_method", node.method) }
                        visit(node.obj)
                        node.args.forEach(::visit)
                    }
                    else -> throw LocalizedArgumentException(translation("error.expression.math_only"))
                }
            }
            visit(root)
            return deterministic
        }

        private const val TIME_LET = 1
        private const val SAMPLE_LET = 2
        private const val LIVE_LET = 4
        private const val MAX_CACHED_SAMPLE_LETS = 64
        private val EXPRESSION_INPUTS = listOf(
            "i", "n", "u", "t", "dt", "age", "life", "progress",
            "initial.pos.x", "initial.pos.y", "initial.pos.z", "seed.pos.x", "seed.pos.y", "seed.pos.z",
        )

        /** 每刻注入运行期输入的槽位顺序，紧跟寄存器里的属性之后。 */
        private val BUILTIN_INPUT_SLOTS = listOf(
            "u", "dt", "age", "life", "progress", "initial.pos.x", "initial.pos.y", "initial.pos.z", "seed.pos.x", "seed.pos.y", "seed.pos.z", "acceleration.x", "acceleration.y", "acceleration.z",
        )
        val INPUT_SLOTS = BUILTIN_INPUT_SLOTS + RecipeInput.byKey.keys
        const val U = Reg.VAR_START + 0
        const val DT = Reg.VAR_START + 1
        const val AGE = Reg.VAR_START + 2
        const val LIFE = Reg.VAR_START + 3
        const val PROGRESS = Reg.VAR_START + 4
        private const val SELECTION_RESULT = PROGRESS + 1
        private val SELECTION_INPUTS = setOf("i", "n", "t", "u", "dt", "age", "life", "progress")
        const val DX = Reg.VAR_START + 5
        const val DY = Reg.VAR_START + 6
        const val DZ = Reg.VAR_START + 7
        const val SX = Reg.VAR_START + 8
        const val SY = Reg.VAR_START + 9
        const val SZ = Reg.VAR_START + 10
        const val AX = Reg.VAR_START + 11
        const val AY = Reg.VAR_START + 12
        const val AZ = Reg.VAR_START + 13

        /** 热路径里给条件留的两个固定临时名。 */
        const val KILL_TEMP = "__kill"
        const val WHERE_TEMP = "__where"

        val ATTRIBUTES = Reg.ATTR_SLOTS.keys + particleVectors.getValue("acceleration")
        val VECTOR_OUTPUTS: Map<String, List<Pair<String, Int>>> =
            particleVectors.mapValues { (_, components) -> components.mapIndexed { i, field -> field to i } }

        /** 可写字段全集，命令补全用。 */
        val OUTPUTS: Set<String> = ATTRIBUTES + VECTOR_OUTPUTS.keys

        val INPUTS = ATTRIBUTES + setOf("i", "n", "u", "t", "age", "life", "progress", "dt", "initial.pos.x", "initial.pos.y", "initial.pos.z", "seed.pos.x", "seed.pos.y", "seed.pos.z") + RecipeInput.byKey.keys

        private val inputVectors = INPUTS
            .filter { it.substringAfterLast('.') in setOf("x", "y", "z") && '.' in it }
            .groupBy { it.substringBeforeLast('.') }
            .filterValues { it.size == 3 }
            .mapValues { (_, fields) -> fields.sorted() }

        /** 锚点偏移公式能用的输入：只有发射器级的量，没有样本。 */
        val ANCHOR_INPUTS = setOf("t", "dt")
        private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,47}")

        /** 命令公式允许调用的函数；必须都是运行时内建里真有的（测试钉着，别只改一边）。 */
        val FUNCTIONS: Set<String> = setOf("sin", "cos", "tan", "asin", "acos", "atan", "atan2", "sqrt", "abs", "sign", "exp", "log", "ln", "floor", "ceil", "round", "fract", "pow", "min", "max", "clamp", "map_range", "remap", "int", "float", "bool", "step", "smoothstep", "mod", "noise", "fbm", "rand", "random", "hash", "color", "vec2", "vec3", "vec4", "vec", "mat3", "mat4", "polar", "spherical", "norm", "ease_linear", "ease_in_out", "ease_out_back", "ease_in_elastic") + FormulaMath.names

        /** 命令公式允许的向量/矩阵方法。 */
        val METHODS: Set<String> = setOf("len", "len2", "normalize", "dot", "cross", "dist", "angleTo", "project", "reflect", "lerp", "rotateX", "rotateY", "rotateZ", "translate", "scale")
    }
}

/** 一颗粒子的数值槽表：名字在编译期定好下标，运行期只做数组下标访问。 */
class RecipeSlots(val map: Map<String, Int>) {
    fun slot(name: String): Int = map[name] ?: localizedError(translation("error.expression.unknown_field", name))
    fun has(name: String): Boolean = name in map
}

/**
 * 一条配方热路径：出生、出生后判定、每刻推进各一个标量程序，共用同一份寄存器。
 *
 * 三个程序的临时槽从 [base] 起错开分配，所以寄存器总数取各自上界的最大值。
 */
class RecipeFast(
    val base: Int,
    val birth: RegisterCode,
    val check: RegisterCode,
    val tick: RegisterCode,
    val writesX: Boolean,
    val writesY: Boolean,
    val writesZ: Boolean,
) {
    val regCount: Int = base + maxOf(birth.tempCount, 1 + tick.tempCount, 2 + check.tempCount)
    val birthStack = DoubleArray(maxOf(birth.stackSize, 1))
    val checkStack = DoubleArray(maxOf(check.stackSize, 1))
    val tickStack = DoubleArray(maxOf(tick.stackSize, 1))

    /** 每颗粒子一份寄存器，初值由运行期按种子与配方填。 */
    fun newRegs() = DoubleArray(regCount)
}
