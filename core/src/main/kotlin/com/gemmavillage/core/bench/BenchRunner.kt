package com.gemmavillage.core.bench

import kotlinx.serialization.Serializable
import kotlin.math.ceil

enum class BenchOutcome {
    VALID,
    WRONG_TOOL,
    WRONG_ARGUMENT,
    PARSE_FAILURE,
    NO_ACTION,
    INVALID_CALL,
    MODEL_ERROR,
}

data class BenchModelDescriptor(
    val modelId: String,
    val family: String,
    val variant: String,
    val backend: String,
)

/** A model that can answer one bench case. The real adapter wraps LiteRT-LM; tests use fakes. */
interface BenchModel {
    val descriptor: BenchModelDescriptor
    val loadTimeMs: Long? get() = null
    fun runCase(case: BenchCase, format: ActionFormat, systemPrompt: String, userPrompt: String): RawModelTurn
    fun close() {}
}

@Serializable
data class BenchCaseResult(
    val caseId: String,
    val category: String,
    val outcome: BenchOutcome,
    val tool: String? = null,
    val detail: String? = null,
    val durationMs: Long = 0,
    val decodeTokensPerSecond: Double? = null,
)

@Serializable
data class BenchRunResult(
    val modelId: String,
    val family: String,
    val variant: String,
    val backend: String,
    val format: String,
    val total: Int,
    val firstTryValid: Int,
    val wrongTool: Int,
    val wrongArgument: Int,
    val parseFailures: Int,
    val noAction: Int,
    val invalidCalls: Int,
    val modelErrors: Int,
    val extraCalls: Int,
    val averageTurnMs: Long,
    val p95TurnMs: Long,
    val decodeTokensPerSecondAvg: Double? = null,
    val loadTimeMs: Long? = null,
    val peakMemoryKb: Int? = null,
    val batteryTempC: Double? = null,
    val thermalStatus: String? = null,
    val startedAtEpochMs: Long,
    val notes: String = "",
    val caseResults: List<BenchCaseResult> = emptyList(),
) {
    val validRate: Double get() = if (total == 0) 0.0 else firstTryValid.toDouble() / total

    /** Wrong tool plus wrong arguments, including wrong targets. */
    val wrongTargetRate: Double get() = if (total == 0) 0.0 else (wrongTool + wrongArgument).toDouble() / total
}

/**
 * Runs the fixed cases against one model in one action format and scores the first action.
 * Each case is independent: the model adapter must build a fresh conversation per case.
 */
class BenchRunner(
    private val model: BenchModel,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun run(
        format: ActionFormat,
        cases: List<BenchCase> = BenchCases.ALL,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): BenchRunResult {
        val startedAt = clock()
        val systemPrompt = BenchPrompts.system(format)
        val caseResults = ArrayList<BenchCaseResult>(cases.size)

        var valid = 0
        var wrongTool = 0
        var wrongArgument = 0
        var parseFailures = 0
        var noAction = 0
        var invalidCalls = 0
        var modelErrors = 0
        var extraCalls = 0
        val durations = ArrayList<Long>(cases.size)
        var tokenSum = 0.0
        var tokenCount = 0

        for ((index, case) in cases.withIndex()) {
            val userPrompt = BenchPrompts.user(case, format)
            val started = System.nanoTime()
            val turn = try {
                model.runCase(case, format, systemPrompt, userPrompt)
            } catch (t: Throwable) {
                RawModelTurn(error = t.message ?: t.javaClass.simpleName)
            }
            val elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0L)
            durations += elapsedMs

            val scored = score(format, case, turn)
            when (scored.outcome) {
                BenchOutcome.VALID -> valid += 1
                BenchOutcome.WRONG_TOOL -> wrongTool += 1
                BenchOutcome.WRONG_ARGUMENT -> wrongArgument += 1
                BenchOutcome.PARSE_FAILURE -> parseFailures += 1
                BenchOutcome.NO_ACTION -> noAction += 1
                BenchOutcome.INVALID_CALL -> invalidCalls += 1
                BenchOutcome.MODEL_ERROR -> modelErrors += 1
            }
            extraCalls += scored.extraCalls
            turn.decodeTokensPerSecond?.let {
                tokenSum += it
                tokenCount += 1
            }

            caseResults += BenchCaseResult(
                caseId = case.id,
                category = case.category.name,
                outcome = scored.outcome,
                tool = scored.tool,
                detail = scored.detail,
                durationMs = elapsedMs,
                decodeTokensPerSecond = turn.decodeTokensPerSecond,
            )
            onProgress(index + 1, cases.size)
        }

        val sortedDurations = durations.sorted()
        val p95Index = if (sortedDurations.isEmpty()) 0 else (ceil(sortedDurations.size * 0.95).toInt() - 1).coerceIn(0, sortedDurations.size - 1)
        val p95 = sortedDurations.getOrElse(p95Index) { 0L }
        val average = if (durations.isEmpty()) 0L else durations.sum() / durations.size

        return BenchRunResult(
            modelId = model.descriptor.modelId,
            family = model.descriptor.family,
            variant = model.descriptor.variant,
            backend = model.descriptor.backend,
            format = format.name,
            total = cases.size,
            firstTryValid = valid,
            wrongTool = wrongTool,
            wrongArgument = wrongArgument,
            parseFailures = parseFailures,
            noAction = noAction,
            invalidCalls = invalidCalls,
            modelErrors = modelErrors,
            extraCalls = extraCalls,
            averageTurnMs = average,
            p95TurnMs = p95,
            decodeTokensPerSecondAvg = if (tokenCount == 0) null else tokenSum / tokenCount,
            loadTimeMs = model.loadTimeMs,
            startedAtEpochMs = startedAt,
            notes = if (model is FakeBenchModel) "Fake model demo" else "",
            caseResults = caseResults,
        )
    }

    private data class Scored(
        val outcome: BenchOutcome,
        val detail: String? = null,
        val tool: String? = null,
        val extraCalls: Int = 0,
    )

    private fun score(format: ActionFormat, case: BenchCase, turn: RawModelTurn): Scored {
        if (turn.error != null) {
            return Scored(BenchOutcome.MODEL_ERROR, turn.error.take(200))
        }

        var parseFailure: TextParseOutcome.Failure? = null
        val actions: List<RawAction> = when (format) {
            ActionFormat.NATIVE_TOOL_CALLS -> turn.actions.filter { it.origin == ActionOrigin.NATIVE }
            ActionFormat.TEXT_LINES -> when (val parsed = TextActionParser.parse(turn.text)) {
                is TextParseOutcome.Action -> listOf(parsed.action)
                is TextParseOutcome.Failure -> {
                    parseFailure = parsed
                    emptyList()
                }
                TextParseOutcome.NoAction -> emptyList()
            }
        }

        val extraCalls = (actions.size - 1).coerceAtLeast(0)
        val first = actions.firstOrNull()

        if (case.expectedTool == null) {
            return if (first == null) {
                Scored(BenchOutcome.VALID, "No tool called (correct for this request)")
            } else {
                Scored(BenchOutcome.INVALID_CALL, "Called ${first.tool} when no tool fits", first.tool, extraCalls)
            }
        }

        if (parseFailure != null) {
            return Scored(BenchOutcome.PARSE_FAILURE, parseFailure.reason)
        }
        if (first == null) {
            return Scored(BenchOutcome.NO_ACTION, turn.text.take(160).ifBlank { "No tool call" })
        }
        if (first.tool != case.expectedTool) {
            return Scored(BenchOutcome.WRONG_TOOL, "Got ${first.tool}, expected ${case.expectedTool}", first.tool, extraCalls)
        }
        for ((key, expected) in case.expectedArgs) {
            val actual = first.arguments[key]
                ?: return Scored(BenchOutcome.WRONG_ARGUMENT, "Missing argument '$key'", first.tool, extraCalls)
            if (expected == BenchCases.ANY_TEXT) {
                if (actual.isBlank()) {
                    return Scored(BenchOutcome.WRONG_ARGUMENT, "Blank argument '$key'", first.tool, extraCalls)
                }
                continue
            }
            if (!argEquals(expected, actual)) {
                return Scored(BenchOutcome.WRONG_ARGUMENT, "$key: expected '$expected', got '$actual'", first.tool, extraCalls)
            }
        }
        val spec = BenchTools.BY_NAME[first.tool]
        val optionalKeys = spec?.params?.filter { !it.required }?.map { it.name }?.toSet().orEmpty()
        val unexpected = first.arguments.keys - case.expectedArgs.keys - optionalKeys
        if (unexpected.isNotEmpty()) {
            return Scored(
                BenchOutcome.WRONG_ARGUMENT,
                "Unexpected argument(s): ${unexpected.joinToString()}",
                first.tool,
                extraCalls,
            )
        }
        return Scored(BenchOutcome.VALID, null, first.tool, extraCalls)
    }

    private fun argEquals(expected: String, actual: String): Boolean {
        val e = expected.trim()
        val a = actual.trim()
        if (e == a) return true
        val en = e.toDoubleOrNull()
        val an = a.toDoubleOrNull()
        return en != null && an != null && en == an
    }
}
