package com.example.surveyagent.overlay

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.IBinder
import android.media.AudioManager
import android.media.ToneGenerator
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.surveyagent.accessibility.ScreenObserverService
import com.example.surveyagent.ai.SurveyBrain
import com.example.surveyagent.ai.SurveySafetyGate
import com.example.surveyagent.data.ProviderStore
import com.example.surveyagent.memory.AnswerMemoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AI helper overlay. Model output is auto-entered only when grounded in user-confirmed
 * local memory and confidence >= 0.85. Unknown personal answers are sent back to the user.
 * No final-submit, CAPTCHA interaction, or survey-completion action is implemented.
 */
class FloatingOverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private var overlay: LinearLayout? = null
    private var resultText: TextView? = null
    private var targets: LinearLayout? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var alertTone: ToneGenerator? = null

    override fun onCreate() {
        super.onCreate()
        alertTone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 8, 12, 8)
            setBackgroundColor(0xF2222B36.toInt())
        }
        panel.addView(TextView(this).apply {
            text = "Survey Agent · AI Brain"
            setTextColor(0xFFFFFFFF.toInt()); textSize = 15f
        })
        val analyze = Button(this).apply {
            text = "حلّل السؤال الحالي بالذكاء الاصطناعي"
            setOnClickListener { analyzeCurrentQuestion() }
        }
        val refresh = Button(this).apply {
            text = "تحديث عناصر الشاشة"
            setOnClickListener { refreshTargets() }
        }
        resultText = TextView(this).apply {
            text = "افتح سؤالاً في Chrome ثم اضغط تحليل."
            setTextColor(0xFFFFFFFF.toInt()); textSize = 13f
            setPadding(4, 8, 4, 8)
        }
        targets = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(targets) }
        val close = Button(this).apply { text = "إغلاق"; setOnClickListener { stopSelf() } }

        panel.addView(analyze)
        panel.addView(resultText)
        panel.addView(refresh)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 180))
        panel.addView(close)

        val params = LayoutParams(
            320, LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = 16; y = 130 }
        windowManager.addView(panel, params)
        overlay = panel
    }

    private fun analyzeCurrentQuestion() {
        val service = ScreenObserverService.current()
        val page = service?.readVisiblePageText().orEmpty()
        if (page.isBlank()) {
            alertUser("لم أستطع قراءة الصفحة. تأكد من تفعيل Accessibility.")
            return
        }
        if (service?.isHumanVerificationVisible() == true) {
            resultText?.text = "توقف آمن: ظهر CAPTCHA أو تحقق بشري. أكمل التحقق بنفسك."
            resultText?.tag = null
            playAttentionTone()
            return
        }

        val question = extractQuestion(page).ifBlank { "اقرأ السؤال الظاهر في صورة الشاشة وحدد سؤالاً واحداً فقط." }
        val memoryStore = AnswerMemoryStore(this)
        val memories = memoryStore.findRelevant(question)
        val gate = SurveySafetyGate.inspect(page, question, memories.isNotEmpty())
        if (gate.status != SurveySafetyGate.Status.SAFE_TO_ANALYZE) {
            resultText?.text = "توقف آمن: ${gate.reason}"
            resultText?.tag = null
            playAttentionTone()
            return
        }

        resultText?.text = "جاري تحليل السؤال عبر مزودي API بالترتيب..."
        resultText?.tag = null
        scope.launch {
            try {
                val providerStore = ProviderStore(this@FloatingOverlayService)
                val activeId = providerStore.activeProviderId()
                val providers = providerStore.load().sortedBy { if (it.id == activeId) 0 else 1 }
                resultText?.text = "جارٍ التقاط صورة الشاشة وتحليل السؤال..."
                val screenshotBase64 = withContext(Dispatchers.Main) {
                    overlay?.alpha = 0f
                    try {
                        service?.captureScreenJpegBase64()
                    } finally {
                        overlay?.alpha = 1f
                    }
                }
                val result = withContext(Dispatchers.IO) {
                    SurveyBrain().answer(question, page, memories, providers, screenshotBase64)
                }
                val normalizedAnswer = normalize(result.answer)
                val exactConfirmedMatch = memories.any {
                    normalize(it.answer) == normalizedAnswer && it.source == "user_confirmed"
                }
                if (result.needsUser || result.confidence < 0.85) {
                    resultText?.text = "بحاجة لمعلومتك حتى لا نخمن:\\n${result.reason}\\n\\nاقتراح غير مؤكد: ${result.answer}"
                    resultText?.tag = null
                    playAttentionTone()
                } else if (!exactConfirmedMatch) {
                    if (result.answer.isNotBlank()) {
                        withContext(Dispatchers.IO) {
                            memoryStore.saveGenerated(
                                com.example.surveyagent.memory.MemoryEntry(
                                    question = question,
                                    answer = result.answer,
                                    source = "ai_generated"
                                )
                            )
                        }
                    }
                    resultText?.text = "اقتراح الذكاء الاصطناعي (غير مؤكد من الذاكرة):\\n${result.answer}\\n\\nحُفظ كاقتراح منفصل فقط. لن يتم إدخاله أو النقر عليه حتى تؤكده بنفسك."
                    resultText?.tag = null
                    playAttentionTone()
                } else {
                    // The answer is eligible only because it exactly matches a user-confirmed memory item.
                    resultText?.text = "إجابة مطابقة تماماً للذاكرة المؤكدة (${(result.confidence * 100).toInt()}%). جارٍ إدخالها..."
                    val activeService = ScreenObserverService.current()
                    if (activeService?.isHumanVerificationVisible() == true) {
                        resultText?.text = "توقف آمن: ظهر تحقق بشري قبل الإدخال."
                        resultText?.tag = null
                        playAttentionTone()
                        return@launch
                    }
                    val inserted = activeService?.fillFocusedChromeField(result.answer) == true
                    val clicked = if (!inserted) {
                        activeService?.clickExactOption(result.answer) == true
                    } else false
                    resultText?.text = when {
                        inserted -> "تم إدخال الإجابة المطابقة للذاكرة المؤكدة في الحقل المحدد."
                        clicked -> "تم اختيار الخيار المطابق تماماً للإجابة المؤكدة."
                        else -> "الإجابة مؤكدة، لكن لم يتم العثور على حقل أو خيار مطابق. لم يتم تنفيذ أي إجراء."
                    }
                    resultText?.tag = null
                    if (!inserted && !clicked) playAttentionTone()
                }
            } catch (e: Exception) {
                resultText?.text = "تعذر التحليل بعد تجربة المزودين: ${e.message ?: "خطأ اتصال"}"
                resultText?.tag = null
                playAttentionTone()
            }
        }
    }

    private fun playAttentionTone() {
        try { alertTone?.startTone(ToneGenerator.TONE_PROP_BEEP, 220) } catch (_: Exception) { }
    }

    private fun alertUser(message: String) {
        resultText?.text = message
        playAttentionTone()
        toast(message)
    }

    private fun extractQuestion(page: String): String {
        val lines = page.lines().map { it.trim() }
            .filter { it.length in 8..500 }
        val questionLike = lines.filter {
            it.contains("?") || it.contains("؟") ||
                listOf("how ", "what ", "which ", "when ", "where ", "why ",
                    "كم", "ما ", "ماذا", "هل ", "أي ").any { k ->
                    it.startsWith(k, ignoreCase = true)
                }
        }.distinct()
        // Never guess that the first visible line is the question.
        return if (questionLike.size == 1) questionLike.single() else ""
    }

    private fun normalize(value: String): String =
        value.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    private fun refreshTargets() {
        val service = ScreenObserverService.current()
        val labels = service?.listClickableTargets().orEmpty()
        val container = targets ?: return
        container.removeAllViews()
        if (service == null || labels.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "لا توجد عناصر متاحة أو خدمة Accessibility غير مفعلة."
                setTextColor(0xFFFFFFFF.toInt())
            })
            return
        }
        labels.forEachIndexed { index, label ->
            container.addView(Button(this).apply {
                text = label
                setOnClickListener {
                    val ok = ScreenObserverService.current()?.clickVisibleTarget(index) == true
                    toast(if (ok) "تم النقر على العنصر المحدد" else "تعذر النقر؛ حدّث العناصر")
                }
            })
        }
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        scope.cancel()
        alertTone?.release()
        alertTone = null
        overlay?.let { windowManager.removeView(it) }
        overlay = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
