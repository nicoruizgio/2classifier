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
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExperimentalApi
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtOperationExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a `try` or `runCatching` that contains a suspending call and swallows the
 * `CancellationException` that call throws when its coroutine is cancelled.
 *
 * A catch is allowed when it always rethrows what it caught, or at least rethrows cancellation with
 * `if (e is CancellationException) throw e`. Cleaning up first is fine. That is the difference from
 * detekt's own `SuspendFunSwallowedCancellation`, which rejects any work before the rethrow.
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
        if (isRunCatching && block?.bodyExpression?.containsSuspendingCall() == true) {
            report(
                Finding(
                    Entity.from(callee),
                    "runCatching around a suspending call swallows CancellationException. " +
                        "Use runCatchingCancellable instead.",
                ),
            )
        }
    }

    private fun KtCatchClause.catchesCancellation(): Boolean {
        val typeReference = catchParameter?.typeReference ?: return false
        return analyze(typeReference) {
            buildClassType(CANCELLATION_EXCEPTION).isSubtypeOf(typeReference.type)
        }
    }

    private fun KtCatchClause.rethrowsCancellation(): Boolean {
        val statements = (catchBody as? KtBlockExpression)?.statements.orEmpty()
        val rethrow = statements.indexOfFirst { it.throwsCaught(this) || it.throwsCaughtCancellation(this) }
        return rethrow >= 0 && statements.take(rethrow).none { it.mayLeave(this) }
    }

    private fun KtExpression.throwsCaught(clause: KtCatchClause): Boolean =
        this is KtThrowExpression && thrownExpression.refersToCaught(clause)

    private fun KtExpression.throwsCaughtCancellation(clause: KtCatchClause): Boolean {
        val check = (this as? KtIfExpression)?.condition as? KtIsExpression ?: return false
        if (check.isNegated || !check.leftHandSide.refersToCaught(clause)) return false
        val checkedType = check.typeReference ?: return false
        val coversCancellation = analyze(checkedType) {
            buildClassType(CANCELLATION_EXCEPTION).isSubtypeOf(checkedType.type)
        }
        val body = then
        val statements = (body as? KtBlockExpression)?.statements ?: listOfNotNull(body)
        return coversCancellation &&
            statements.lastOrNull()?.throwsCaught(clause) == true &&
            statements.none { it.mayLeave(clause) }
    }

    @OptIn(KaExperimentalApi::class)
    private fun KtExpression?.refersToCaught(clause: KtCatchClause): Boolean {
        val reference = this as? KtNameReferenceExpression ?: return false
        return analyze(reference) { reference.resolveSymbol()?.psi } == clause.catchParameter
    }

    private fun KtExpression.mayLeave(clause: KtCatchClause): Boolean =
        anyDescendantOfType<KtReturnExpression> { it.leaves(clause) }

    /** False for a return from a lambda inside the clause, such as `return@forEach`. */
    private fun KtReturnExpression.leaves(clause: KtCatchClause): Boolean {
        val label = getLabelName() ?: return true
        return parents.takeWhile { it != clause }.none { it is KtLambdaExpression && it.isLabelled(label) }
    }

    private fun KtLambdaExpression.isLabelled(label: String): Boolean =
        (parent as? KtLabeledExpression)?.getLabelName() == label ||
            getStrictParentOfType<KtCallExpression>()?.calleeExpression?.text == label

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

    private companion object {
        val CANCELLATION_EXCEPTION = ClassId.topLevel(FqName("java.util.concurrent.CancellationException"))
        val RUN_CATCHING = CallableId(FqName("kotlin"), Name.identifier("runCatching"))
        val COROUTINE_CONTEXT = CallableId(FqName("kotlin.coroutines"), Name.identifier("coroutineContext"))
    }
}
