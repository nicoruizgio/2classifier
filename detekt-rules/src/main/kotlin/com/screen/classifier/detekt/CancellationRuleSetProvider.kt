package com.screen.classifier.detekt

import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider

class CancellationRuleSetProvider : RuleSetProvider {
    override val ruleSetId = RuleSetId("cancellation")

    override fun instance() = RuleSet(ruleSetId, listOf(::SwallowedCancellation))
}
