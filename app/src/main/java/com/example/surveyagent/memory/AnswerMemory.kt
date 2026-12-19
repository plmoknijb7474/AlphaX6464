package com.example.surveyagent.memory

/**
 * user_confirmed: explicitly supplied/approved by the user.
 * ai_generated: an unverified suggestion; never eligible for automatic insertion.
 */
data class MemoryEntry(
    val question: String,
    val answer: String,
    val source: String = "user_confirmed",
    val updatedAt: Long = System.currentTimeMillis()
) {
    val isConfirmed: Boolean get() = source == "user_confirmed"
}
