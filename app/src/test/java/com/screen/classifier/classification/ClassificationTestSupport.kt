package com.screen.classifier.classification

import com.screen.classifier.classifier.BoundLocalLlm
import com.screen.classifier.classifier.LabelScore
import com.screen.classifier.classifier.LocalLlmGenerationResult
import com.screen.classifier.classifier.LocalLlmModel
import com.screen.classifier.classifier.LocalLlmUnitClassification
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.classifier.ZeroShotClassifyFn
import com.screen.classifier.classifier.generativeLlm
import com.screen.classifier.domain.LlmParseStatus
import kotlinx.coroutines.flow.MutableStateFlow

class RecordingWorkQueue : ClassificationWorkQueue {
    val enqueuedRunIds = MutableStateFlow<List<Long>>(emptyList())
    val cancelledTargetIds = MutableStateFlow<List<Long>>(emptyList())

    override fun enqueue(targetId: Long, runId: Long) {
        enqueuedRunIds.value += runId
    }

    override fun cancel(targetId: Long) {
        cancelledTargetIds.value += targetId
    }
}

fun fakeEngines(
    zeroShotModelName: String? = null,
    classifyZeroShot: ZeroShotClassifyFn = { text, labels, template ->
        Result.success(ZeroShotClassificationResult(text, template, labels.map { LabelScore(it, 0.77f) }))
    },
    loadLocalLlm: suspend () -> Result<LocalLlmModel> = {
        Result.success(generativeLlm { _, _, _ -> LocalLlmGenerationResult.Success("1") })
    },
) = ClassifierEngines(
    currentZeroShotModelName = { zeroShotModelName },
    classifyZeroShot = classifyZeroShot,
    loadLocalLlm = { loadLocalLlm().map { BoundLocalLlm(it, importedAtMillis = 0L) } },
)

/** Stores a completed run with the given results by unit id, as executing it would. */
suspend fun ClassificationRunStore.insertCompletedRun(
    targetId: Long,
    configuration: ClassifierConfiguration,
    results: Map<Long, UnitResult>,
): Long {
    val runId = createQueuedRun(targetId, configuration, results.size)
    check(startRun(runId, configuration.modelName, processedUnits = 0, totalUnits = results.size))
    val run = getRun(runId)!!
    results.entries.forEachIndexed { index, (unitId, result) ->
        recordResult(run, unitId, result, processedUnits = index + 1)
    }
    check(completeRun(runId))
    return runId
}

fun scores(vararg probabilitiesByLabel: Pair<String, Float>): UnitResult =
    UnitResult.Scores(probabilitiesByLabel.map { (label, probability) -> LabelScore(label, probability) })

fun prediction(code: String?, label: String?, rawOutput: String = code.orEmpty()): UnitResult =
    UnitResult.Prediction(
        LocalLlmUnitClassification(
            predictedCode = code,
            predictedLabel = label,
            rawOutput = rawOutput,
            parseStatus = if (code != null) LlmParseStatus.VALID else LlmParseStatus.INVALID_OUTPUT,
        ),
    )
