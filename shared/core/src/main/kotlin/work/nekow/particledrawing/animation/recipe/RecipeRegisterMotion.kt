package work.nekow.particledrawing.animation.recipe

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.Type
import work.nekow.particledrawing.animation.script.ScalarOp
import work.nekow.particledrawing.animation.script.ScalarProgram
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.perf.ParticlePerf
import java.lang.invoke.MethodHandles

internal fun interface RecipeMotionKernel {
    fun run(registers: DoubleArray, constants: DoubleArray)
}

/**
 * 高频独立运动的直线寄存器程序。保持原操作顺序与 double 精度，整段不支持时使用原栈机。
 * 缓存只持有操作码和槽位布局。每个来源独立绑定自己的常量表，变量更新立即生效。
 */
internal class RecipeRegisterMotion private constructor(
    private val kernel: RecipeMotionKernel,
    private val constants: DoubleArray,
) {
    fun run(registers: DoubleArray) = kernel.run(registers, constants)

    companion object {
        private val cache = RecipeNumericCache.KernelCache<RecipeMotionKernel>()
        private val stage = Type.getInternalName(RecipeMotionKernel::class.java)
        private val helper = Type.getInternalName(RecipeRegisterMotion::class.java)

        fun bind(program: ScalarProgram) = bind(program, false)

        fun bindShortGrid(program: ScalarProgram) = bind(program, true)

        private fun bind(program: ScalarProgram, short: Boolean): RecipeRegisterMotion? =
            program.compileRegisters { ops, args, constants ->
                if (ops.size !in (if (short) 1..23 else 24..512) || args.any { it !in 0..65535 } ||
                    short && ScalarOp.F_RANDOM in ops) return@compileRegisters null
                val key = buildString(ops.size * 2) {
                    for (i in ops.indices) {
                        append(ops[i].ordinal.toChar())
                        append(args[i].toChar())
                    }
                }
                val kernel = cache.get(key) { compile(ops, args) }
                kernel?.let { RecipeRegisterMotion(it, constants) }
            }

        private fun compile(ops: Array<ScalarOp>, args: IntArray): RecipeMotionKernel? = try {
            val bytes = ParticlePerf.measure(ParticlePerf.BYTECODE_EMIT) { emit(ops, args) }
            if (bytes == null) null else ParticlePerf.measure(ParticlePerf.CLASS_LOAD) {
                val lookup = MethodHandles.lookup().defineHiddenClass(bytes, true)
                lookup.lookupClass().getDeclaredConstructor().newInstance() as RecipeMotionKernel
            }
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        } catch (_: SecurityException) {
            null
        }

        private fun emit(ops: Array<ScalarOp>, args: IntArray): ByteArray? {
            val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
            writer.visit(V17, ACC_FINAL or ACC_SUPER, stage + "Impl", null, "java/lang/Object", arrayOf(stage))
            writer.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
                visitCode()
                visitVarInsn(ALOAD, 0)
                visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
                visitInsn(RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
            val code = writer.visitMethod(ACC_PUBLIC, "run", "([D[D)V", null, null)
            code.visitCode()
            fun math(name: String, signature: String = "(D)D") {
                code.visitMethodInsn(INVOKESTATIC, "java/lang/Math", name, signature, false)
            }
            for (i in ops.indices) {
                when (val op = ops[i]) {
                    ScalarOp.PUSH_CONST, ScalarOp.PUSH_REG -> {
                        code.visitVarInsn(ALOAD, if (op == ScalarOp.PUSH_CONST) 2 else 1)
                        code.visitLdcInsn(args[i])
                        code.visitInsn(DALOAD)
                    }
                    ScalarOp.POP_REG -> {
                        code.visitVarInsn(DSTORE, 3)
                        code.visitVarInsn(ALOAD, 1)
                        code.visitLdcInsn(args[i])
                        code.visitVarInsn(DLOAD, 3)
                        code.visitInsn(DASTORE)
                    }
                    ScalarOp.ADD -> code.visitInsn(DADD)
                    ScalarOp.SUB -> code.visitInsn(DSUB)
                    ScalarOp.MUL -> code.visitInsn(DMUL)
                    ScalarOp.DIV -> code.visitMethodInsn(INVOKESTATIC, helper, "divide", "(DD)D", false)
                    ScalarOp.REM -> code.visitInsn(DREM)
                    ScalarOp.NEG -> code.visitInsn(DNEG)
                    ScalarOp.POW, ScalarOp.F_POW -> math("pow", "(DD)D")
                    ScalarOp.F_SIN -> math("sin")
                    ScalarOp.F_COS -> math("cos")
                    ScalarOp.F_TAN -> math("tan")
                    ScalarOp.F_ASIN -> math("asin")
                    ScalarOp.F_ACOS -> math("acos")
                    ScalarOp.F_ATAN -> math("atan")
                    ScalarOp.F_ATAN2 -> math("atan2", "(DD)D")
                    ScalarOp.F_SQRT -> math("sqrt")
                    ScalarOp.F_ABS -> math("abs")
                    ScalarOp.F_SIGN -> math("signum")
                    ScalarOp.F_EXP -> math("exp")
                    ScalarOp.F_LOG -> math("log")
                    ScalarOp.F_FLOOR -> math("floor")
                    ScalarOp.F_CEIL -> math("ceil")
                    ScalarOp.F_MIN -> math("min", "(DD)D")
                    ScalarOp.F_MAX -> math("max", "(DD)D")
                    ScalarOp.F_CLAMP -> code.visitMethodInsn(INVOKESTATIC, helper, "clamp", "(DDD)D", false)
                    else -> return null
                }
            }
            code.visitInsn(RETURN)
            code.visitMaxs(0, 0)
            code.visitEnd()
            writer.visitEnd()
            return writer.toByteArray()
        }

        @JvmStatic fun clamp(v: Double, lo: Double, hi: Double): Double =
            if (v < lo) lo else if (v > hi) hi else v

        @JvmStatic fun divide(value: Double, divisor: Double): Double {
            if (divisor == 0.0) throw ScriptException("division by zero")
            return value / divisor
        }
    }
}
