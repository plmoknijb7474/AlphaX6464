package com.example.surveyagent.ai

/**
 * Deterministic local guard. It runs before any API call and again before browser actions.
 * It intentionally errs on the side of asking the user.
 */
object SurveySafetyGate {
    enum class Status { SAFE_TO_ANALYZE, CAPTCHA, UNKNOWN_PERSONAL, AMBIGUOUS }

    data class Decision(val status: Status, val reason: String)

    private val captchaTerms = listOf(
        "captcha", "recaptcha", "hcaptcha", "verify you are human", "are you a robot",
        "security check", "human verification", "prove you are human",
        "تحقق أنك إنسان", "اثبت أنك إنسان", "رمز التحقق", "اختبار التحقق"
    )

    private val personalTerms = listOf(
        "how old", "your age", "date of birth", "birth year", "income", "salary",
        "household income", "zip code", "postal code", "where do you live",
        "your address", "state do you live", "country do you live", "occupation",
        "job title", "employer", "marital status", "children do you have",
        "race", "ethnicity", "religion", "disability", "medical condition",
        "favorite", "favourite", "what do you prefer", "your preference",
        "do you own", "have you ever", "have you purchased", "do you use",
        "how often do you", "your experience", "your opinion", "what do you think",
        "كم مرة", "هل تملك", "هل سبق", "هل اشتريت", "ما تفضيلك", "ما رأيك",
        "كم عمرك", "ما عمرك", "تاريخ ميلاد", "دخلك", "راتبك", "الرمز البريدي",
        "اين تسكن", "أين تسكن", "مكان السكن", "وظيفتك", "مهنتك", "حالتك الاجتماعية"
    )

    fun inspect(page: String, question: String, hasConfirmedMemory: Boolean): Decision {
        val text = "$page\n$question".lowercase()
        if (captchaTerms.any { text.contains(it) }) {
            return Decision(Status.CAPTCHA, "ظهر تحقق بشري؛ أوقفت جميع الإجراءات الآلية.")
        }
        if (question.isBlank() || question.length < 8 || question.length > 500 ||
            question.count { it == '?' || it == '؟' } > 2 ||
            question.lines().size > 3
        ) {
            return Decision(Status.AMBIGUOUS, "لم أتمكن من تحديد سؤال واحد واضح.")
        }
        if (personalTerms.any { question.lowercase().contains(it) } && !hasConfirmedMemory) {
            return Decision(Status.UNKNOWN_PERSONAL, "السؤال يطلب معلومة شخصية غير موجودة في الذاكرة المؤكدة.")
        }
        return Decision(Status.SAFE_TO_ANALYZE, "يمكن تحليل السؤال دون تخمين.")
    }
}
