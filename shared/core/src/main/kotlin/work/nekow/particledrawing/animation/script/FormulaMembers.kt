package work.nekow.particledrawing.animation.script

/** Formula hosts bind known member paths to scalar slots before choosing an evaluator. */
internal fun Node.memberPath(): String? = when (this) {
    is VarNode -> name
    is MemberNode -> obj.memberPath()?.let { "$it.$field" }
    is CompNode -> target.memberPath()?.let { "$it.$comp" }
    else -> null
}

internal fun AssignTarget.formulaName(): String? = when (this) {
    is VarTarget -> name
    is MemberTarget -> obj.memberPath()?.let { "$it.$field" }
    is CompTarget -> target.memberPath()?.let { "$it.$comp" }
    else -> null
}

internal fun Node.bindFormulaMembers(
    checkCall: (VarNode) -> Unit = {},
    methodFunction: (MethodNode) -> String? = { null },
    resolve: (String, Node) -> Node?,
): Node {
    if (this is VarNode || this is MemberNode || this is CompNode) {
        memberPath()?.let { resolve(it, this) }?.let { return it }
    }
    fun bind(node: Node) = node.bindFormulaMembers(checkCall, methodFunction, resolve)
    return when (this) {
        is UnaryNode -> UnaryNode(op, bind(operand), line, col)
        is BinaryNode -> BinaryNode(op, bind(left), bind(right), line, col)
        is TernaryNode -> TernaryNode(bind(cond), bind(thenExpr), bind(elseExpr), line, col)
        is CompNode -> CompNode(bind(target), comp, line, col)
        is MemberNode -> MemberNode(bind(obj), field, line, col)
        is IndexNode -> IndexNode(bind(target), bind(index), line, col)
        is ArrayNode -> ArrayNode(items.map(::bind), line, col)
        is ObjNode -> ObjNode(fields.mapValues { (_, value) -> bind(value) }, line, col)
        is WhenExprNode -> WhenExprNode(
            bind(subject), cases.map { WhenExprCase(bind(it.label), bind(it.expr)) }, bind(els), line, col,
        )
        is CallNode -> {
            val function = if (callee is VarNode) callee.also(checkCall) else bind(callee)
            val boundArgs = args.map(::bind)
            if (function is VarNode) FormulaMath.validateCall(function.name, boundArgs, this)
            CallNode(function, boundArgs, line, col)
        }
        is MethodNode -> {
            val function = methodFunction(this)
            if (function == null) MethodNode(bind(obj), method, args.map(::bind), line, col)
            else {
                val boundArgs = args.map(::bind)
                FormulaMath.validateCall(function, boundArgs, this)
                CallNode(VarNode(function, line, col), boundArgs, line, col)
            }
        }
        else -> this
    }
}

internal fun formulaValue(components: List<String>, node: Node, function: String = "vec" + components.size): Node =
    CallNode(VarNode(function, node.line, node.col), components.map { VarNode(it, node.line, node.col) }, node.line, node.col)

internal val particleVectors = mapOf(
    "pos" to listOf("pos.x", "pos.y", "pos.z"),
    "velocity" to listOf("velocity.x", "velocity.y", "velocity.z"),
    "acceleration" to listOf("acceleration.x", "acceleration.y", "acceleration.z"),
    "color" to listOf("color.r", "color.g", "color.b", "color.a"),
)
