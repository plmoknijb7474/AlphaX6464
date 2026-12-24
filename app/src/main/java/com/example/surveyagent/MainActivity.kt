package com.example.surveyagent

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Launch
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.surveyagent.data.Provider
import com.example.surveyagent.data.ProviderStore
import com.example.surveyagent.ai.SurveyBrain
import com.example.surveyagent.memory.AnswerMemoryStore
import com.example.surveyagent.memory.MemoryEntry
import com.example.surveyagent.overlay.FloatingOverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = ProviderStore(this)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    SurveyAgentHome(store)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SurveyAgentHome(store: ProviderStore) {
    val context = LocalContext.current
    var providers by remember { mutableStateOf(store.load()) }
    var activeProviderId by remember { mutableStateOf(store.activeProviderId() ?: providers.firstOrNull()?.id) }
    var name by remember { mutableStateOf("Google Gemini") }
    var baseUrl by remember { mutableStateOf("https://generativelanguage.googleapis.com/v1beta/openai") }
    var model by remember { mutableStateOf("gemini-3.5-flash-lite") }
    var apiKey by remember { mutableStateOf("") }
    var showForm by remember { mutableStateOf(false) }
    var memoryQuestion by remember { mutableStateOf("") }
    var memoryAnswer by remember { mutableStateOf("") }
    var memoryCount by remember { mutableIntStateOf(AnswerMemoryStore(context).all().count { it.source == "user_confirmed" }) }
    var generatedEntries by remember { mutableStateOf(AnswerMemoryStore(context).generated()) }
    var notice by remember { mutableStateOf("جاهز للإعداد") }
    var apiTestBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Survey Agent") },
                actions = {
                    IconButton(onClick = {
                        if (Settings.canDrawOverlays(context)) {
                            context.startService(Intent(context, FloatingOverlayService::class.java))
                            notice = "تم تشغيل الزر العائم"
                        } else {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}"))
                            )
                        }
                    }) { Icon(Icons.Default.Launch, contentDescription = "تشغيل الزر العائم") }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Gemini 3.5 Flash-Lite · النسخة المحسّنة", style = MaterialTheme.typography.titleLarge)
                        Text("إدارة عدة مزوّدي API والتبديل بينها. المزود النشط يُجرّب أولاً، ثم ينتقل التطبيق لغيره عند فشل الاتصال.")
                        Text("يستخدم الإجابات المطابقة للذاكرة المؤكدة فقط للإدخال أو اختيار الخيار المطابق. لا يرسل الاستبيان ولا يتجاوز CAPTCHA.")
                        Text(notice, color = MaterialTheme.colorScheme.primary)
                        Button(onClick = {
                            if (Settings.canDrawOverlays(context)) {
                                context.startService(Intent(context, FloatingOverlayService::class.java))
                                notice = "الزر العائم يعمل"
                            } else {
                                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")))
                            }
                        }) { Text("تفعيل الزر العائم") }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("مزودو الذكاء الاصطناعي", style = MaterialTheme.typography.titleMedium)
                    FilledTonalButton(onClick = { showForm = !showForm }) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp)); Text("إضافة API")
                    }
                }
            }
            if (showForm) {
                item {
                    Card {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(name, { name = it }, label = { Text("اسم المزود") }, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text("Base URL") }, placeholder = { Text("https://api.example.com/v1") }, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(model, { model = it }, label = { Text("Model ID") }, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API Key") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    enabled = !apiTestBusy && baseUrl.startsWith("https://") &&
                                        model.isNotBlank() && apiKey.isNotBlank(),
                                    onClick = {
                                        val candidate = Provider(
                                            id = "connection-test",
                                            name = name.trim(),
                                            baseUrl = baseUrl.trim().trimEnd('/'),
                                            model = model.trim(),
                                            apiKey = apiKey
                                        )
                                        apiTestBusy = true
                                        notice = "جارٍ اختبار اتصال API..."
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                runCatching { SurveyBrain().testProvider(candidate) }
                                            }
                                            apiTestBusy = false
                                            notice = result.fold(
                                                { "نجح اختبار الاتصال: $it" },
                                                { "فشل اختبار الاتصال: ${it.message ?: "خطأ غير معروف"}" }
                                            )
                                        }
                                    }
                                ) { Text(if (apiTestBusy) "جارٍ الاختبار..." else "اختبار الاتصال") }
                                Button(onClick = {
                                    val p = Provider(
                                        id = System.currentTimeMillis().toString(),
                                        name = name.trim(),
                                        baseUrl = baseUrl.trim().trimEnd('/'),
                                        model = model.trim(),
                                        apiKey = apiKey
                                    )
                                    if (p.name.isNotBlank() && p.baseUrl.startsWith("https://") &&
                                        p.model.isNotBlank() && p.apiKey.isNotBlank()) {
                                        providers = providers + p
                                        store.save(providers)
                                        if (activeProviderId == null) {
                                            activeProviderId = p.id
                                            store.setActiveProviderId(p.id)
                                        }
                                        name = "Google Gemini"
                                        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai"
                                        model = "gemini-3.5-flash-lite"
                                        apiKey = ""
                                        showForm = false
                                        notice = "تم حفظ المزود. يمكنك تفعيله من قائمته"
                                    } else notice = "أكمل الحقول واستخدم رابط HTTPS صحيح"
                                }) { Text("حفظ") }
                                TextButton(onClick = { showForm = false }) { Text("إلغاء") }
                            }
                        }
                    }
                }
            }
            if (providers.isEmpty()) {
                item { Text("لا يوجد مزودون بعد. أضف API للبدء.") }
            }
            items(providers, key = { it.id }) { provider ->
                val isActive = provider.id == activeProviderId
                Card {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(provider.name, style = MaterialTheme.typography.titleMedium)
                                if (isActive) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Default.CheckCircle, contentDescription = "المزود النشط", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Text(provider.model, style = MaterialTheme.typography.bodySmall)
                            Text(provider.baseUrl, style = MaterialTheme.typography.bodySmall)
                            Text("مفتاح API محفوظ مشفراً", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                        }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            if (!isActive) {
                                TextButton(onClick = {
                                    activeProviderId = provider.id
                                    store.setActiveProviderId(provider.id)
                                    notice = "تم تفعيل ${provider.name}؛ سيُجرّب أولاً"
                                }) { Text("تفعيل") }
                            } else {
                                Text("نشط", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(onClick = {
                                providers = providers.filterNot { it.id == provider.id }
                                store.save(providers)
                                if (activeProviderId == provider.id) {
                                    activeProviderId = providers.firstOrNull()?.id
                                    activeProviderId?.let { store.setActiveProviderId(it) } ?: store.clearActiveProviderId()
                                }
                                notice = "تم حذف المزود"
                            }) { Text("حذف") }
                        }
                    }
                }
            }
            item {
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("الذاكرة المؤكدة", style = MaterialTheme.typography.titleMedium)
                        Text("عدد السجلات: $memoryCount")
                        OutlinedTextField(
                            value = memoryQuestion, onValueChange = { memoryQuestion = it },
                            label = { Text("السؤال أو المعلومة") }, modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = memoryAnswer, onValueChange = { memoryAnswer = it },
                            label = { Text("الإجابة الصحيحة التي تؤكدها") }, modifier = Modifier.fillMaxWidth()
                        )
                        Button(onClick = {
                            if (memoryQuestion.isNotBlank() && memoryAnswer.isNotBlank()) {
                                AnswerMemoryStore(context).upsert(
                                    MemoryEntry(memoryQuestion.trim(), memoryAnswer.trim(), "user_confirmed")
                                )
                                memoryQuestion = ""; memoryAnswer = ""
                                memoryCount = AnswerMemoryStore(context).all().size
                                notice = "تم حفظ المعلومة مشفرة على الجهاز"
                            } else notice = "اكتب السؤال والإجابة أولاً"
                        }) { Text("حفظ في الذاكرة") }
                    }
                }
            }
            item {
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("اقتراحات غير مؤكدة", style = MaterialTheme.typography.titleMedium)
                        Text("هذه الاقتراحات مولّدة بالذكاء الاصطناعي ولا تستخدم للإدخال أو النقر. انقلها إلى الذاكرة المؤكدة فقط بعد مراجعتك.")
                        if (generatedEntries.isEmpty()) {
                            Text("لا توجد اقتراحات معلّقة.")
                        } else {
                            generatedEntries.forEach { entry ->
                                HorizontalDivider()
                                Text(entry.question, style = MaterialTheme.typography.bodyMedium)
                                Text(entry.answer, style = MaterialTheme.typography.bodyLarge)
                                Button(onClick = {
                                    val ok = AnswerMemoryStore(context).confirmGenerated(entry.question)
                                    generatedEntries = AnswerMemoryStore(context).generated()
                                    memoryCount = AnswerMemoryStore(context).all().count { it.source == "user_confirmed" }
                                    notice = if (ok) "تم نقل الاقتراح إلى الذاكرة المؤكدة بموافقتك" else "تعذر العثور على الاقتراح"
                                }) { Text("أؤكد صحة هذه المعلومة") }
                            }
                        }
                    }
                }
            }
            item {
                Text("ملاحظات: مفاتيح API والذاكرة تحفظ محلياً بشكل مشفر. نص الصفحة والذاكرة ذات الصلة يُرسلان إلى مزود API الذي تختاره. لا تشارك معلومات حساسة. التحقق البشري يبقى بيد المستخدم.")
            }
        }
    }
}
