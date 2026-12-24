package com.example.surveyagent.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.util.Base64
import android.view.Display
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import com.example.surveyagent.MainActivity
import com.example.surveyagent.R

/**
 * User-enabled Chrome observer.
 * It only detects likely human-verification prompts and alerts the user.
 * It deliberately does not solve, click, or bypass verification challenges.
 */
class ScreenObserverService : AccessibilityService() {
    private val channelId = "survey_agent_human_help"
    private val visibleTargets = mutableListOf<AccessibilityNodeInfo>()

    companion object {
        @Volatile private var instance: ScreenObserverService? = null
        fun current(): ScreenObserverService? = instance
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        createNotificationChannel()
    }


    /**
     * Captures one screenshot only after the user presses Analyze.
     * Available on Android 11+; returns a compressed JPEG Base64 string.
     */
    suspend fun captureScreenJpegBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { continuation ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hardwareBuffer = screenshot.hardwareBuffer
                                val hardwareBitmap = Bitmap.wrapHardwareBuffer(
                                    hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                val bitmap = hardwareBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                hardwareBuffer.close()
                                if (bitmap == null) {
                                    if (continuation.isActive) continuation.resume(null)
                                    return
                                }
                                val maxDimension = 1440
                                val scale = minOf(
                                    1.0,
                                    maxDimension.toDouble() / maxOf(bitmap.width, bitmap.height)
                                )
                                val scaled = if (scale < 1.0) {
                                    Bitmap.createScaledBitmap(
                                        bitmap,
                                        (bitmap.width * scale).toInt().coerceAtLeast(1),
                                        (bitmap.height * scale).toInt().coerceAtLeast(1),
                                        true
                                    )
                                } else bitmap
                                val bytes = java.io.ByteArrayOutputStream().use { output ->
                                    scaled.compress(Bitmap.CompressFormat.JPEG, 76, output)
                                    output.toByteArray()
                                }
                                if (scaled !== bitmap) scaled.recycle()
                                bitmap.recycle()
                                val encoded = if (bytes.size <= 2_000_000) {
                                    Base64.encodeToString(bytes, Base64.NO_WRAP)
                                } else null
                                if (continuation.isActive) continuation.resume(encoded)
                            } catch (_: Exception) {
                                if (continuation.isActive) continuation.resume(null)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                )
            } catch (_: Exception) {
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }

    fun readVisiblePageText(): String {
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || out.length > 12000) return
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.append(it).append('\n') }
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.append(it).append('\n') }
            for (i in 0 until node.childCount.coerceAtMost(80)) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        return out.toString().take(12000)
    }

    fun isHumanVerificationVisible(): Boolean =
        looksLikeHumanVerification(readVisiblePageText().lowercase())

    /** Click only an exact, currently visible option label; never submit or advance a survey. */
    fun clickExactOption(label: String): Boolean {
        if (label.isBlank() || label.length > 120 || isHumanVerificationVisible()) return false
        val blocked = listOf("submit", "finish", "complete survey", "next", "continue",
            "إرسال", "إنهاء", "التالي", "متابعة")
        if (blocked.any { label.contains(it, ignoreCase = true) }) return false
        val labels = listClickableTargets()
        val index = labels.indexOfFirst { it.trim().equals(label.trim(), ignoreCase = true) }
        return index >= 0 && clickVisibleTarget(index)
    }

    fun fillFocusedChromeField(value: String): Boolean {
        if (value.isBlank() || value.length > 2000 || isHumanVerificationVisible()) return false
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!focused.isEditable || !focused.isVisibleToUser) return false
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun listClickableTargets(): List<String> {
        visibleTargets.forEach { it.recycle() }
        visibleTargets.clear()
        val root = rootInActiveWindow ?: return emptyList()
        collectTargets(root, depth = 0)
        return visibleTargets.mapIndexed { index, node ->
            val label = node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                ?: node.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "عنصر ${index + 1}"
            label.take(70)
        }
    }

    private fun collectTargets(node: AccessibilityNodeInfo?, depth: Int) {
        if (node == null || depth > 12 || visibleTargets.size >= 35) return
        val label = (node.text?.toString() ?: "") + " " +
            (node.contentDescription?.toString() ?: "")
        val lower = label.lowercase()
        val sensitive = listOf("captcha", "verify", "verification", "security check",
            "submit", "finish survey", "complete survey", "إرسال الاستبيان", "إنهاء الاستبيان",
            "تحقق", "رمز التحقق", "next", "continue", "التالي", "متابعة").any { lower.contains(it) }
        if (!sensitive && node.isVisibleToUser && node.isClickable) {
            visibleTargets.add(AccessibilityNodeInfo.obtain(node))
        }
        for (i in 0 until node.childCount.coerceAtMost(80)) {
            collectTargets(node.getChild(i), depth + 1)
        }
    }

    fun clickVisibleTarget(index: Int): Boolean {
        if (isHumanVerificationVisible()) return false
        val node = visibleTargets.getOrNull(index) ?: return false
        return try {
            node.refresh() && node.isVisibleToUser && node.isClickable &&
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Exception) { false }
    }

    fun setFocusedText(value: String): Boolean {
        if (value.length > 2000 || isHumanVerificationVisible()) return false
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return try {
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Exception) { false }
    }


    /** Advance only through a visible, enabled control whose complete label is explicitly Next. */
    fun clickExplicitNext(): Boolean {
        if (isHumanVerificationVisible()) return false
        val root = rootInActiveWindow ?: return false
        val allowed = setOf("next", "next page", "continue", "التالي", "الصفحة التالية", "متابعة")
        fun locate(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 12) return null
            val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim().lowercase()
            if (node.isVisibleToUser && node.isEnabled && node.isClickable && label in allowed) return node
            for (i in 0 until node.childCount.coerceAtMost(80)) {
                val found = locate(node.getChild(i), depth + 1)
                if (found != null) return found
            }
            return null
        }
        val target = locate(root, 0) ?: return false
        return try { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Exception) { false }
    }

    fun scrollForward(): Boolean {
        if (isHumanVerificationVisible()) return false
        val root = rootInActiveWindow ?: return false
        return root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.packageName?.toString() != "com.android.chrome") return
        val root = rootInActiveWindow ?: return
        val visibleText = buildString {
            appendEventText(event, this)
            appendNodeText(root, this, depth = 0)
        }.lowercase()

        if (looksLikeHumanVerification(visibleText)) {
            notifyHumanRequired()
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        visibleTargets.forEach { it.recycle() }
        visibleTargets.clear()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun appendEventText(event: AccessibilityEvent, out: StringBuilder) {
        event.text?.forEach { out.append(it).append(' ') }
        event.contentDescription?.let { out.append(it).append(' ') }
    }

    private fun appendNodeText(node: AccessibilityNodeInfo?, out: StringBuilder, depth: Int) {
        if (node == null || depth > 12) return
        node.text?.let { out.append(it).append(' ') }
        node.contentDescription?.let { out.append(it).append(' ') }
        for (i in 0 until node.childCount.coerceAtMost(80)) {
            appendNodeText(node.getChild(i), out, depth + 1)
        }
    }

    private fun looksLikeHumanVerification(text: String): Boolean {
        val indicators = listOf(
            "captcha", "recaptcha", "hcaptcha", "verify you are human", "are you a robot",
            "i'm not a robot", "security check", "human verification", "prove you are human",
            "تحقق أنك إنسان", "اثبت أنك إنسان", "رمز التحقق"
        )
        return indicators.any { text.contains(it) }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "تنبيهات التدخل البشري",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "تنبيه عندما تتطلب الصفحة تحققاً بشرياً"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notifyHumanRequired() {
        val openApp = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 401, openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Survey Agent يحتاج تدخلك")
            .setContentText("ظهر طلب تحقق بشري في Chrome. افتح الصفحة وأكمل التحقق بنفسك.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "أوقف المساعد أي إجراء آلي. انتقل إلى Chrome وأكمل التحقق بنفسك، ثم ارجع للتطبيق."
            ))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val manager = getSystemService(NotificationManager::class.java)
        // Stable ID prevents a notification storm while the prompt remains visible.
        manager.notify(401, notification)
    }
}
