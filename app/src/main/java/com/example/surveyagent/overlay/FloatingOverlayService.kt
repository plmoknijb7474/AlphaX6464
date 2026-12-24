package com.example.surveyagent.overlay

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.media.AudioManager
import android.media.ToneGenerator
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.example.surveyagent.accessibility.ScreenObserverService
import com.example.surveyagent.ai.SurveyBrain
import com.example.surveyagent.ai.SurveySafetyGate
import com.example.surveyagent.data.ProviderStore
import com.example.surveyagent.memory.AnswerMemoryStore
import com.example.surveyagent.memory.MemoryEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Multi-page assistant restricted to user-confirmed answers; never submits or solves CAPTCHA. */
class FloatingOverlayService : Service() {
    private lateinit var wm: WindowManager
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var status: TextView? = null
    private var progress: TextView? = null
    private var bubbleParams: LayoutParams? = null
    private var paused = false
    private var cancelled = false
    private var running = false
    private var pageNo = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tone: ToneGenerator? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
        showBubble()
    }

    private fun glass() = GradientDrawable().apply {
        cornerRadius = 26f
        setColor(0xE51A3540.toInt())
        setStroke(2, 0x997DE7D8.toInt())
    }

    private fun showBubble() {
        val view = TextView(this).apply {
            text = "SA"; textSize = 17f; gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xD936B5A5.toInt())
                setStroke(2, 0xAAE7FFFF.toInt())
            }
            setOnClickListener { if (panel == null) expand() else collapse() }
            setOnTouchListener(object : android.view.View.OnTouchListener {
                var downX=0f; var downY=0f; var startX=0; var startY=0
                override fun onTouch(v: android.view.View, e: MotionEvent): Boolean {
                    val p = bubbleParams ?: return false
                    when(e.action) {
                        MotionEvent.ACTION_DOWN -> { downX=e.rawX; downY=e.rawY; startX=p.x; startY=p.y; return true }
                        MotionEvent.ACTION_MOVE -> { p.x=(startX+downX-e.rawX).toInt().coerceAtLeast(0); p.y=(startY+e.rawY-downY).toInt().coerceAtLeast(0); wm.updateViewLayout(v,p); return true }
                        MotionEvent.ACTION_UP -> { if(kotlin.math.abs(e.rawX-downX)<8 && kotlin.math.abs(e.rawY-downY)<8) v.performClick(); return true }
                    }
                    return true
                }
            })
        }
        val p=LayoutParams(58,58,LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.END; x=18; y=180 }
        bubble=view; bubbleParams=p; wm.addView(view,p)
    }

    private fun expand() {
        bubble?.let { try { wm.removeView(it) } catch (_:Exception) {} }; bubble=null
        val box=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL; setPadding(15,13,15,13); background=glass()
            addView(TextView(this@FloatingOverlayService).apply { text="SURVEY AGENT"; textSize=15f; setTextColor(-1) })
            progress=TextView(this@FloatingOverlayService).apply { text="القسم 0 · جاهز"; setTextColor(0xFF9FE9DF.toInt()) }
            status=TextView(this@FloatingOverlayService).apply { text="اضغط بدء لقراءة الصفحة."; setTextColor(-1); setPadding(0,8,0,8) }
            addView(progress); addView(status)
            addView(LinearLayout(this@FloatingOverlayService).apply {
                orientation=LinearLayout.HORIZONTAL
                addView(Button(this@FloatingOverlayService).apply { text="بدء"; setOnClickListener { startRun() } }, LinearLayout.LayoutParams(0,-2,1f))
                addView(Button(this@FloatingOverlayService).apply { text="إيقاف مؤقت"; setOnClickListener { paused=!paused; text=if(paused) "استئناف" else "إيقاف مؤقت"; status?.text=if(paused) "متوقف مؤقتاً" else "تم الاستئناف" } }, LinearLayout.LayoutParams(0,-2,1f))
                addView(Button(this@FloatingOverlayService).apply { text="إلغاء"; setOnClickListener { cancelled=true; paused=false; running=false; status?.text="تم الإلغاء"; alert() } }, LinearLayout.LayoutParams(0,-2,1f))
            })
            addView(Button(this@FloatingOverlayService).apply { text="تصغير"; setOnClickListener { collapse() } })
        }
        panel=box
        wm.addView(box,LayoutParams(315,LayoutParams.WRAP_CONTENT,LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.END; x=12; y=180 })
    }

    private fun collapse() {
        panel?.let { try { wm.removeView(it) } catch (_:Exception) {} }; panel=null
        status=null; progress=null; showBubble()
    }

    private fun startRun() {
        if(running) return
        cancelled=false; paused=false; pageNo=0; running=true
        scope.launch { runPages() }
    }

    private suspend fun runPages() {
        val memory=AnswerMemoryStore(this)
        val store=ProviderStore(this)
        val active=store.activeProviderId()
        val providers=store.load().sortedBy { if(it.id==active) 0 else 1 }
        if(providers.isEmpty()) { halt("أضف مزود API أولاً."); return }
        var previous=""
        repeat(20) {
            if(cancelled) { running=false; return }
            while(paused && !cancelled) delay(200)
            if(cancelled) { running=false; return }
            val service=ScreenObserverService.current()
            if(service==null) { halt("فعّل خدمة إمكانية الوصول."); return }
            if(service.isHumanVerificationVisible()) { halt("ظهر تحقق بشري. أكمله بنفسك."); return }
            val page=service.readVisiblePageText()
            if(page.isBlank() || (page==previous && pageNo>0)) { halt("تعذرت قراءة صفحة جديدة بعد الانتقال."); return }
            previous=page
            val question=extractQuestion(page)
            if(question.isBlank()) { halt("لم أستطع تحديد سؤال واحد بوضوح؛ أوقفت التخمين."); return }
            val memories=withContext(Dispatchers.IO) { memory.findRelevant(question) }
            val gate=SurveySafetyGate.inspect(page,question,memories.isNotEmpty())
            if(gate.status!=SurveySafetyGate.Status.SAFE_TO_ANALYZE) { halt(gate.reason); return }
            progress?.text="القسم ${pageNo+1} · تحليل"
            status?.text="جارٍ تحليل السؤال..."
            val result=withContext(Dispatchers.IO) {
                val image=service.captureScreenJpegBase64()
                SurveyBrain().answer(question,page,memories,providers,image)
            }
            val norm=normalize(result.answer)
            val confirmed=memories.any { it.source=="user_confirmed" && normalize(it.answer)==norm }
            if(result.needsUser || result.confidence<0.85 || !confirmed) {
                if(result.answer.isNotBlank() && !confirmed) withContext(Dispatchers.IO) {
                    memory.saveGenerated(MemoryEntry(question,result.answer,"ai_generated"))
                }
                halt("بحاجة لمراجعتك: ${result.reason.ifBlank { "لا توجد إجابة مؤكدة مطابقة تماماً." }}")
                return
            }
            if(service.isHumanVerificationVisible()) { halt("ظهر تحقق بشري قبل الإدخال."); return }
            val filled=service.fillFocusedChromeField(result.answer)
            val selected=if(!filled) service.clickExactOption(result.answer) else false
            if(!filled && !selected) { halt("لم أجد حقلاً مناسباً أو خياراً مطابقاً؛ لم أتابع."); return }
            status?.text="تمت تعبئة إجابة مؤكدة."
            delay(600)
            if(service.isHumanVerificationVisible()) { halt("ظهر تحقق بشري؛ أوقفت التنقل."); return }
            if(!service.clickExplicitNext()) {
                status?.text="لا يوجد زر «التالي» واضح. راجع الصفحة وأكمل بنفسك."
                progress?.text="القسم ${pageNo+1} · بانتظارك"
                running=false; alert(); return
            }
            pageNo++
            progress?.text="القسم ${pageNo+1} · انتقال"
            delay(1300)
        }
        if(running) halt("وصلت إلى حد 20 صفحة؛ راجع النتائج قبل المتابعة.")
    }

    private fun extractQuestion(page:String):String {
        val candidates=page.lines().map{it.trim()}.filter{it.length in 8..500}.filter {
            it.contains("?") || it.contains("؟") || listOf("how ","what ","which ","when ","where ","why ","كم","ما ","ماذا","هل ","أي ").any{k->it.startsWith(k,true)}
        }.distinct()
        return if(candidates.size==1) candidates.single() else ""
    }
    private fun normalize(s:String)=s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]")," ").replace(Regex("\\s+")," ").trim()
    private fun halt(message:String) { running=false; status?.text=message; alert() }
    private fun alert() { try { tone?.startTone(ToneGenerator.TONE_PROP_BEEP,220) } catch (_:Exception) {} }
    override fun onDestroy() {
        scope.cancel(); tone?.release(); tone=null
        bubble?.let { try { wm.removeView(it) } catch (_:Exception) {} }
        panel?.let { try { wm.removeView(it) } catch (_:Exception) {} }
        super.onDestroy()
    }
    override fun onBind(intent:Intent?):IBinder?=null
}