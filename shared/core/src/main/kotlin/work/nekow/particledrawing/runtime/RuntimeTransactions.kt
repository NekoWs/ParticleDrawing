package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.i18n.LocalizedArgumentException
import java.util.UUID

/**
 * 事务与结构化结果（CP-13）。
 *
 * 两阶段：所有步骤先校验（prepare），全部通过后才提交（commit）；任何提交异常按逆序回滚已提交步骤。
 * 命令层据此返回“影响数量/创建 ID/错误码”，不再用最后一条命令的成功值掩盖失败。
 */
data class TransactionResult(
    val ok: Boolean,
    val dryRun: Boolean = false,
    val affected: Int = 0,
    val createdIds: List<UUID> = emptyList(),
    val errors: List<RuntimeError> = emptyList(),
    val applied: List<String> = emptyList(),
    val rolledBack: Boolean = false,
) {
    fun errorOrNull(): RuntimeError? = errors.firstOrNull()

    companion object {
        @JvmStatic fun failure(error: RuntimeError) = TransactionResult(ok = false, errors = listOf(error))

        @JvmStatic fun failure(errors: List<RuntimeError>) = TransactionResult(ok = false, errors = errors)
    }
}

/**
 * 事务构造器。步骤的 prepare 返回一个值对象，commit/revert 都拿它工作。
 *
 * 约定：prepare 只做校验与快照，不能有可见副作用；commit 里不允许再开事务（嵌套提交直接失败）。
 */
class TransactionBuilder(private val dryRun: Boolean = false) {
    private class Step<T>(
        val name: String,
        val prepare: () -> T,
        val commit: (T) -> Unit,
        val revert: (T) -> Unit,
        val affected: (T) -> Int,
    )

    private val steps = ArrayList<Step<*>>()
    private val errors = ArrayList<RuntimeError>()
    private val createdIds = ArrayList<UUID>()
    private var committing = false
    private var committed = false

    val isDryRun: Boolean get() = dryRun

    /** 登记一个带回滚的步骤；[affected] 返回该步骤影响的数量。 */
    fun <T> step(
        name: String,
        prepare: () -> T,
        commit: (T) -> Unit,
        revert: (T) -> Unit = {},
        affected: (T) -> Int = { 1 },
    ): TransactionBuilder {
        steps += Step(name, prepare, commit, revert, affected)
        return this
    }

    /** 登记一个只读校验：只统计，不提交。 */
    fun check(name: String, validate: () -> Boolean): TransactionBuilder {
        steps += Step(name, { validate() }, { }, { }, { if (it) 1 else 0 })
        return this
    }

    fun created(id: UUID): TransactionBuilder {
        createdIds += id
        return this
    }

    /** 立即记录一个错误；执行时不再提交任何步骤。 */
    fun fail(error: RuntimeError): TransactionBuilder {
        errors += error
        return this
    }

    /**
     * 执行事务。
     *
     * dryRun 模式只跑 prepare，返回将受影响的数量与错误，不改变任何状态。
     */
    fun execute(): TransactionResult {
        check(!committing) { "nested transaction commit is not allowed" }
        val prepared = ArrayList<Pair<Step<*>, Any?>>(steps.size)
        var affected = 0
        for (step in steps) {
            if (errors.isNotEmpty()) {
                // 已经失败时仍跑完 prepare 收集全部错误，便于一次报告多个字段。
                runCatching { step.prepare() }.onFailure { error -> errors += translate(step.name, error) }
                continue
            }
            val value = try {
                step.prepare()
            } catch (error: RuntimeException) {
                errors += translate(step.name, error)
                continue
            }
            @Suppress("UNCHECKED_CAST")
            affected += (step as Step<Any?>).affected(value)
            prepared += step to value
        }
        if (dryRun || errors.isNotEmpty()) {
            return TransactionResult(
                ok = errors.isEmpty(),
                dryRun = dryRun,
                affected = affected,
                createdIds = createdIds.toList(),
                errors = errors.toList(),
            )
        }
        committing = true
        val applied = ArrayList<String>(prepared.size)
        val undo = ArrayList<Pair<Step<Any?>, Any?>>(prepared.size)
        try {
            for ((step, value) in prepared) {
                @Suppress("UNCHECKED_CAST")
                (step as Step<Any?>).commit(value)
                applied += step.name
                undo += step to value
            }
            committed = true
            return TransactionResult(
                ok = true,
                affected = affected,
                createdIds = createdIds.toList(),
                applied = applied,
            )
        } catch (error: Throwable) {
            val appliedSnapshot = applied.toList()
            var revertedAll = true
            for ((step, value) in undo.asReversed()) {
                try {
                    step.revert(value)
                } catch (revertError: Throwable) {
                    // 回滚失败已经不可恢复，报告在错误里；不让第二个异常掩盖第一个。
                    revertedAll = false
                    errors += translate("rollback:${step.name}", revertError)
                }
            }
            if (error !is RuntimeException) {
                errors += RuntimeError(
                    RuntimeErrorCode.INTERNAL, "commit",
                    detail = "fatal: ${error.message ?: error.javaClass.simpleName}",
                )
            } else {
                errors += translate("rollback", error)
            }
            return TransactionResult(
                ok = false,
                affected = 0,
                errors = errors.toList(),
                rolledBack = revertedAll && undo.isNotEmpty(),
                applied = appliedSnapshot,
            )
        } finally {
            committing = false
        }
    }

    private fun translate(step: String, error: Throwable): RuntimeError = when (error) {
        is RuntimeValidationException -> error.error.copy(target = error.error.target ?: step)
        is LocalizedArgumentException -> RuntimeError(
            RuntimeErrorCode.INVALID_ARGUMENT, step, detail = error.message ?: "invalid argument",
        )
        else -> RuntimeError(RuntimeErrorCode.INTERNAL, step, detail = error.message ?: error.javaClass.simpleName)
    }
}
