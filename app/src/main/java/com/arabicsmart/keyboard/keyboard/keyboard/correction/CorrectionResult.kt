package com.arabicsmart.keyboard.correction

enum class Confidence { HIGH, MEDIUM, LOW }

enum class CorrectionStatus { NO_CHANGE, SUGGESTION, CONFIRMED }

data class Change(
    val start: Int,
    val end: Int,
    val original: String,
    val replacement: String,
    val confidence: Confidence,
    val reason: String
)

data class CorrectionResult(
    val original: String,
    val suggested: String,
    val changes: List<Change>,
    val status: CorrectionStatus
) {
    fun textWith(minimum: Confidence): String = applyChanges(original, changes, minimum)

    companion object {
        fun of(original: String, changes: List<Change>): CorrectionResult {
            val status = when {
                changes.isEmpty() -> CorrectionStatus.NO_CHANGE
                changes.all { it.confidence == Confidence.HIGH } -> CorrectionStatus.CONFIRMED
                else -> CorrectionStatus.SUGGESTION
            }
            return CorrectionResult(
                original,
                applyChanges(original, changes, Confidence.MEDIUM),
                changes,
                status
            )
        }

        fun applyChanges(
            original: String,
            changes: List<Change>,
            minimum: Confidence
        ): String {
            val builder = StringBuilder(original)
            val ordered = changes.sortedWith(
                compareByDescending<Change> { it.start }.thenByDescending { it.end }
            )
            for (change in ordered) {
                if (change.confidence.ordinal <= minimum.ordinal) {
                    builder.replace(change.start, change.end, change.replacement)
                }
            }
            return builder.toString()
        }
    }
}
