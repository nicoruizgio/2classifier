package com.screen.classifier.detekt

import com.intellij.psi.PsiElement
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExperimentalApi
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtExpressionWithLabel
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtOperationExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a `try` or `runCatching` that contains a suspending call and swallows the
 * `CancellationException` that call throws when its coroutine is cancelled.
 *
 * A catch is allowed when it always rethrows what it caught, or at least rethrows cancellation with
 * `if (e is CancellationException) throw e` or the same check in a `when`. Cleaning up first is fine.
 * That is the difference from detekt's own `SuspendFunSwallowedCancellation`, which rejects any work
 * before the rethrow.
 *
 * `ensureActive()` does not count as a rethrow. It throws only if this coroutine is cancelled, so
 * cancellation from elsewhere, such as an awaited coroutine, would still be handled as a failure.
 */
class SwallowedCancellation(config: Config) :
    Rule(config, "Coroutine cancellation is caught and not rethrown."),
    RequiresAnalysisApi {

    override fun visitTryExpression(expression: KtTryExpression) {
        super.visitTryExpression(expression)
        // Only the first clause that matches CancellationException ever receives it.
        val receiver = expression.catchClauses.firstOrNull { it.catchesCancellation() } ?: return
        if (!receiver.rethrowsCancellation() && expression.tryBlock.containsSuspendingCall()) {
            report(
                Finding(
                    Entity.from(receiver),
                    "This catch swallows CancellationException. Catch it first and rethrow it.",
                ),
            )
        }
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = expression.calleeExpression ?: return
        val isRunCatching = analyze(expression) {
            expression.resolveToCall()?.successfulFunctionCallOrNull()?.symbol?.callableId == RUN_CATCHING
        }
        val block = expression.valueArguments.lastOrNull()?.getArgumentExpression() as? KtLambdaExpression
        if (isRunCatching && !expression.rethrowsFailure() && block?.bodyExpression?.containsSuspendingCall() == true) {
            report(
                Finding(
                    Entity.from(callee),
                    "runCatching around a suspending call swallows CancellationException. " +
                        "Use runCatchingCancellable instead.",
                ),
            )
        }
    }

    /** True for `runCatching { }.getOrThrow()`. */
    private fun KtCallExpression.rethrowsFailure(): Boolean {
        val result = getQualifiedExpressionForSelectorOrThis()
        val next = (result.parent as? KtQualifiedExpression)?.takeIf { it.receiverExpression == result }
        return (next?.selectorExpression as? KtCallExpression)?.calleeExpression?.text == "getOrThrow"
    }

    private fun KtCatchClause.catchesCancellation(): Boolean {
        val typeReference = catchParameter?.typeReference ?: return false
        return analyze(typeReference) {
            buildClassType(CANCELLATION_EXCEPTION).isSubtypeOf(typeReference.type)
        }
    }

    private fun KtCatchClause.rethrowsCancellation(): Boolean = catchBody.outcome(this) == Outcome.RETHROWS

    /** What happens to a caught CancellationException when this code runs. */
    private fun KtExpression?.outcome(clause: KtCatchClause): Outcome = when (this) {
        is KtBlockExpression ->
            statements.map { it.outcome(clause) }.firstOrNull { it != Outcome.CONTINUES } ?: Outcome.CONTINUES
        is KtThrowExpression -> if (thrownExpression.refersToCaught(clause)) Outcome.RETHROWS else Outcome.LEAVES
        is KtReturnExpression ->
            if (returnedExpression.outcome(clause) == Outcome.RETHROWS) Outcome.RETHROWS else leavingOutcome(clause)
        is KtIfExpression -> when (condition.holdsForCancellation(clause)) {
            true -> then.outcome(clause)
            false -> `else`.outcome(clause)
            null -> condition.outcome(clause).takeIf { it == Outcome.LEAVES }
                ?: either(listOf(then.outcome(clause), `else`.outcome(clause)))
        }
        is KtWhenExpression -> whenOutcome(clause)
        is KtTryExpression -> {
            val last = finallyBlock?.finalExpression.outcome(clause)
            when {
                last != Outcome.CONTINUES -> last
                catchClauses.isEmpty() -> tryBlock.outcome(clause)
                else -> leavingOutcome(clause)
            }
        }
        else -> leavingOutcome(clause)
    }

    private fun KtWhenExpression.whenOutcome(clause: KtCatchClause): Outcome {
        val outcomes = mutableListOf<Outcome>()
        for (entry in entries) {
            val matches = if (entry.isElse) true else entry.matchesCancellation(clause)
            if (matches != false) outcomes += entry.expression.outcome(clause)
            if (matches == true) return either(outcomes)
        }
        return either(outcomes + Outcome.CONTINUES)
    }

    private fun either(outcomes: List<Outcome>): Outcome =
        if (Outcome.LEAVES in outcomes) Outcome.LEAVES else outcomes.distinct().singleOrNull() ?: Outcome.CONTINUES

    /** Null when it depends on more than the exception being a CancellationException. */
    private fun KtWhenEntry.matchesCancellation(clause: KtCatchClause): Boolean? {
        val subject = (parent as KtWhenExpression).subjectExpression
        val matches = conditions.map { condition ->
            when (condition) {
                is KtWhenConditionIsPattern -> condition.typeReference
                    ?.takeIf { subject.refersToCaught(clause) }
                    ?.matchesCancellation(condition.isNegated)
                is KtWhenConditionWithExpression ->
                    if (subject == null) condition.expression.holdsForCancellation(clause) else null
                else -> null
            }
        }
        return when {
            matches.all { it == false } -> false
            true in matches && guard == null -> true
            else -> null
        }
    }

    private fun KtExpression?.holdsForCancellation(clause: KtCatchClause): Boolean? =
        (this as? KtIsExpression)
            ?.takeIf { it.leftHandSide.refersToCaught(clause) }
            ?.let { it.typeReference?.matchesCancellation(it.isNegated) }

    /** Null for a subtype such as TimeoutCancellationException, which only some cancellations have. */
    private fun KtTypeReference.matchesCancellation(negated: Boolean): Boolean? = analyze(this) {
        val cancellation = buildClassType(CANCELLATION_EXCEPTION)
        when {
            cancellation.isSubtypeOf(type) -> !negated
            type.isSubtypeOf(cancellation) -> null
            else -> negated
        }
    }

    @OptIn(KaExperimentalApi::class)
    private fun KtExpression?.refersToCaught(clause: KtCatchClause): Boolean {
        val reference = this as? KtNameReferenceExpression ?: return false
        return analyze(reference) { reference.resolveSymbol()?.psi } == clause.catchParameter
    }

    /** For code not followed step by step: whether anything in it can skip a later rethrow. */
    private fun KtExpression?.leavingOutcome(clause: KtCatchClause): Outcome {
        val leaves = this?.anyDescendantOfType<KtExpression>({ it == this || it.runsInPlace() }) {
            when (it) {
                is KtThrowExpression -> !it.thrownExpression.refersToCaught(clause)
                is KtReturnExpression -> it.leaves(clause) { label -> this is KtLambdaExpression && isLabelled(label) }
                is KtBreakExpression, is KtContinueExpression ->
                    (it as KtExpressionWithLabel).leaves(clause) { label ->
                        this is KtLoopExpression &&
                            (label == null || (parent as? KtLabeledExpression)?.getLabelName() == label)
                    }
                else -> false
            }
        }
        return if (leaves == true) Outcome.LEAVES else Outcome.CONTINUES
    }

    /** False for a jump whose target is inside the clause, such as `return@forEach`. */
    private fun KtExpressionWithLabel.leaves(
        clause: KtCatchClause,
        isTarget: PsiElement.(label: String?) -> Boolean,
    ): Boolean = parents.takeWhile { it != clause }.none { it.isTarget(getLabelName()) }

    private fun KtLambdaExpression.isLabelled(label: String?): Boolean = label != null &&
        ((parent as? KtLabeledExpression)?.getLabelName() == label ||
            getStrictParentOfType<KtCallExpression>()?.calleeExpression?.text == label)

    /** Ignores code that only runs later or elsewhere, such as the body of `launch { }`. */
    private fun KtElement.containsSuspendingCall(): Boolean =
        anyDescendantOfType<KtExpression>({ it == this || it.runsInPlace() }) { it.isSuspendingCall() }

    private fun PsiElement.runsInPlace(): Boolean = when (this) {
        is KtNamedFunction, is KtClassOrObject -> false
        is KtFunctionLiteral -> isInlined()
        else -> true
    }

    private fun KtFunctionLiteral.isInlined(): Boolean {
        val lambda = parent as? KtLambdaExpression ?: return false
        val call = lambda.getStrictParentOfType<KtValueArgument>()
            ?.takeIf { it.getArgumentExpression() == lambda }
            ?.getStrictParentOfType<KtCallExpression>()
            ?: return false
        return analyze(call) {
            val resolved = call.resolveToCall()?.successfulFunctionCallOrNull()
            val parameter = resolved?.valueArgumentMapping?.get(lambda)?.symbol
            (resolved?.symbol as? KaNamedFunctionSymbol)?.isInline == true &&
                parameter != null && !parameter.isNoinline && !parameter.isCrossinline
        }
    }

    private fun KtExpression.isSuspendingCall(): Boolean = when (this) {
        is KtCallExpression, is KtOperationExpression -> analyze(this) { resolvesToSuspendFunction(this@isSuspendingCall) }
        is KtForExpression -> analyze(this) { iteratesSuspending(this@isSuspendingCall) }
        is KtNameReferenceExpression -> getReferencedName() == COROUTINE_CONTEXT.callableName.asString() &&
            analyze(this) {
                resolveToCall()?.successfulCallOrNull<KaCallableMemberCall<*, *>>()?.symbol?.callableId ==
                    COROUTINE_CONTEXT
            }
        else -> false
    }

    private fun KaSession.resolvesToSuspendFunction(expression: KtExpression): Boolean =
        (expression.resolveToCall()?.successfulFunctionCallOrNull()?.symbol as? KaNamedFunctionSymbol)?.isSuspend == true

    @OptIn(KaExperimentalApi::class, KtExperimentalApi::class)
    private fun KaSession.iteratesSuspending(loop: KtForExpression): Boolean =
        loop.resolveSymbols().any { (it as? KaNamedFunctionSymbol)?.isSuspend == true }

    private enum class Outcome { RETHROWS, LEAVES, CONTINUES }

    private companion object {
        val CANCELLATION_EXCEPTION = ClassId.topLevel(FqName("java.util.concurrent.CancellationException"))
        val RUN_CATCHING = CallableId(FqName("kotlin"), Name.identifier("runCatching"))
        val COROUTINE_CONTEXT = CallableId(FqName("kotlin.coroutines"), Name.identifier("coroutineContext"))
    }
}
