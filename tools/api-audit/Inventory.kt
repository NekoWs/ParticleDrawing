import com.sun.source.tree.ClassTree
import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.Tree
import com.sun.source.tree.VariableTree
import com.sun.source.util.JavacTask
import com.sun.source.util.Trees
import java.io.File
import java.util.zip.ZipFile
import javax.lang.model.element.Modifier
import javax.tools.ToolProvider
import kotlin.metadata.*
import kotlin.metadata.jvm.*
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.*
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.tree.AnnotationNode
import org.jetbrains.org.objectweb.asm.tree.ClassNode

// Don't flatten overloads. PSI includes declarations with implicit Kotlin visibility.
@OptIn(CompilerConfiguration.Internals::class, org.jetbrains.kotlin.K1Deprecation::class)
private fun inventory(paths: List<File>, emit: (List<Any>) -> Unit) {
    val disposable = Disposer.newDisposable()
    try {
        val env = KotlinCoreEnvironment.createForProduction(
            disposable, CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES
        )
        val factory = KtPsiFactory(env.project, false)
        for (path in paths.filter { it.extension == "kt" }) {
            val src = path.readText().replace("\r\n", "\n")
            val file = factory.createFile(path.name, src)
            val doc = file.viewProvider.document!!
            fun collect(x: KtDeclaration, parent: String, outer: String) {
                val vis = when {
                    x.hasModifier(KtTokens.PRIVATE_KEYWORD) -> return
                    outer == "internal" || x.hasModifier(KtTokens.INTERNAL_KEYWORD) -> "internal"
                    outer == "protected" || x.hasModifier(KtTokens.PROTECTED_KEYWORD) -> "protected"
                    else -> "public"
                }
                val name = when (x) {
                    is KtConstructor<*> -> "<init>"
                    is KtNamedDeclaration -> x.name ?: return
                    else -> return
                }
                val callable = x as? KtCallableDeclaration
                val flags = buildList {
                    if (callable?.receiverTypeReference != null) add("extension")
                    if (callable?.valueParameters?.any { it.hasDefaultValue() } == true) add("defaults")
                    if (x is KtClass && x.isData()) add("data")
                    if (x is KtClass && x.isEnum()) add("enum")
                    if (x is KtObjectDeclaration && x.isCompanion()) add("companion")
                    if (x.hasModifier(KtTokens.OVERRIDE_KEYWORD)) add("override")
                    x.annotationEntries.mapNotNullTo(this) { it.shortName?.asString() }
                }
                val symbol = "$parent.$name"
                fun out(kind: String, bits: String) {
                    emit(listOf(path.invariantSeparatorsPath, doc.getLineNumber(x.textOffset) + 1, vis, symbol, kind, bits))
                }
                out(x.javaClass.simpleName.removePrefix("Kt"), flags.joinToString(","))
                if (x is KtClassOrObject) {
                    x.primaryConstructor?.let { collect(it, symbol, vis) }
                    if (x is KtClass && !x.isInterface() && x.primaryConstructor == null &&
                        x.secondaryConstructors.isEmpty() && !x.isEnum() && x !is KtEnumEntry && !x.isSealed()
                    ) out("ImplicitConstructor", "")
                    x.primaryConstructorParameters.filter { it.hasValOrVar() }.forEach { collect(it, symbol, vis) }
                    x.declarations.forEach { collect(it, symbol, vis) }
                }
            }
            file.declarations.forEach { collect(it, file.packageFqName.asString(), "public") }
        }
    } finally {
        Disposer.dispose(disposable)
    }
    val java = ToolProvider.getSystemJavaCompiler()
    val pathsJava = paths.filter { it.extension == "java" }
    java.getStandardFileManager(null, null, Charsets.UTF_8).use { fm ->
        val job = java.getTask(null, fm, null, listOf("-proc:none"), null, fm.getJavaFileObjectsFromFiles(pathsJava)) as JavacTask
        val positions = Trees.instance(job).sourcePositions
        fun collect(unit: CompilationUnitTree, x: Tree, parent: String, iface: Boolean, outer: String) {
            val (name, flags) = when (x) {
                is ClassTree -> x.simpleName to x.modifiers.flags
                is MethodTree -> x.name to x.modifiers.flags
                is VariableTree -> x.name to x.modifiers.flags
                else -> return
            }
            if (Modifier.PRIVATE in flags || (!iface && Modifier.PUBLIC !in flags && Modifier.PROTECTED !in flags)) return
            val vis = if (outer == "protected" || Modifier.PROTECTED in flags) "protected" else "public"
            val symbol = "$parent.$name"
            val path = File(unit.sourceFile.toUri()).relativeTo(File("").absoluteFile).invariantSeparatorsPath
            val line = unit.lineMap.getLineNumber(positions.getStartPosition(unit, x))
            emit(listOf(path, line, vis, symbol, x.kind, flags.joinToString(",")))
            if (x is ClassTree) {
                val implicit = x.kind == Tree.Kind.INTERFACE || x.kind == Tree.Kind.ANNOTATION_TYPE
                if (x.kind == Tree.Kind.CLASS && x.members.none { it is MethodTree && it.returnType == null }) {
                    emit(listOf(path, line, vis, symbol, "ImplicitConstructor", ""))
                }
                x.members.forEach { collect(unit, it, symbol, implicit, vis) }
            }
        }
        for (unit in job.parse()) unit.typeDecls.forEach { collect(unit, it, unit.packageName.toString(), false, "public") }
    }
}

private fun AnnotationNode.metadata(): KotlinClassMetadata {
    val v = values.chunked(2).associate { it[0] to it[1] }
    fun strings(key: String) = (v[key] as? List<*>)?.filterIsInstance<String>()?.toTypedArray() ?: emptyArray()
    return KotlinClassMetadata.readLenient(Metadata(
        kind = v["k"] as? Int ?: 1,
        metadataVersion = (v["mv"] as List<*>).filterIsInstance<Int>().toIntArray(),
        data1 = strings("d1"), data2 = strings("d2"), extraInt = v["xi"] as? Int ?: 0,
        extraString = v["xs"] as? String ?: "", packageName = v["pn"] as? String ?: ""
    ))
}

private fun signatures(bytes: ByteArray): List<String> {
    val node = ClassNode()
    ClassReader(bytes).accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_FRAMES)
    if (node.access and Opcodes.ACC_PUBLIC == 0) return emptyList()
    val meta = node.visibleAnnotations?.find { it.desc == "Lkotlin/Metadata;" }?.metadata()
    val km = when (meta) {
        is KotlinClassMetadata.Class -> meta.kmClass
        is KotlinClassMetadata.FileFacade -> meta.kmPackage
        is KotlinClassMetadata.MultiFileClassPart -> meta.kmPackage
        else -> null
    }
    val vis = mutableMapOf<String, Visibility>()
    km?.functions?.forEach { f -> f.signature?.let { vis[it.name + it.descriptor] = f.visibility } }
    km?.properties?.forEach { p ->
        p.getterSignature?.let { vis[it.name + it.descriptor] = p.getter.visibility }
        p.setterSignature?.let { vis[it.name + it.descriptor] = p.setter?.visibility ?: p.visibility }
        p.fieldSignature?.let { vis[it.name + it.descriptor] = p.visibility }
    }
    if (km is KmClass) km.constructors.forEach { c -> c.signature?.let { vis[it.name + it.descriptor] = c.visibility } }
    val owner = (km as? KmClass)?.visibility?.name ?: when (meta) {
        null -> "JAVA"
        is KotlinClassMetadata.SyntheticClass -> "SYNTHETIC"
        else -> "FACADE"
    }
    val file = node.sourceFile ?: "-"
    return buildList {
        fun record(kind: String, access: Int, name: String, desc: String, visibility: String) {
            if (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED) == 0) return
            add(listOf(file, node.name, kind, name, desc, access, owner, visibility).joinToString("\t"))
        }
        record("class", node.access, "-", "-", owner)
        for (f in node.fields) record("field", f.access, f.name, f.desc, vis[f.name + f.desc]?.name ?: "-")
        for (m in node.methods) record("method", m.access, m.name, m.desc, vis[m.name + m.desc]?.name ?: "-")
    }
}

fun main(args: Array<String>) {
    val out = File(args[0])
    if ("--jvm-only" !in args) {
        out.resolve("source.tsv").bufferedWriter().use { stream ->
            inventory(out.resolve("sources").readLines().map(::File)) { stream.appendLine(it.joinToString("\t")) }
        }
    }
    val cache = HashMap<String, List<String>>()
    out.resolve("jvm.tsv").bufferedWriter().use { stream ->
        for (path in out.resolve("jars").readLines()) ZipFile(path).use { jar ->
            val file = File(path).name
            for (entry in jar.entries()) {
                if (!entry.name.startsWith("work/nekow/particledrawing/") || !entry.name.endsWith(".class")) continue
                val key = entry.name + ":" + entry.crc + ":" + entry.size
                val rows = cache.getOrPut(key) { signatures(jar.getInputStream(entry).use { it.readBytes() }) }
                for (r in rows) stream.appendLine("$file\t$r")
            }
        }
    }
}
