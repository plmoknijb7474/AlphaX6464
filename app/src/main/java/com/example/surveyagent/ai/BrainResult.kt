package com.example.surveyagent.ai

data class BrainResult(
    val answer: String = "",
    val confidence: Double = 0.0,
    val needsUser: Boolean = true,
    val reason: String = "لا توجد إجابة مؤكدة.",
    val choiceLabel: String? = null
)
