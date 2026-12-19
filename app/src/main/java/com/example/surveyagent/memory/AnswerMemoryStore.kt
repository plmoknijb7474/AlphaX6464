package com.example.surveyagent.memory

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted local memory containing only user-confirmed answers. */
class AnswerMemoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("answer_memory_secure", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val alias = "survey_agent_memory_key"

    fun all(): List<MemoryEntry> {
        val ivText = prefs.getString("iv", null) ?: return emptyList()
        val dataText = prefs.getString("data", null) ?: return emptyList()
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
            val plain = cipher.doFinal(Base64.decode(dataText, Base64.NO_WRAP))
            val type = object : TypeToken<List<MemoryEntry>>() {}.type
            gson.fromJson<List<MemoryEntry>>(String(plain, StandardCharsets.UTF_8), type) ?: emptyList()
        } catch (_: Exception) { emptyList() }
    }

    /** Save only explicitly user-confirmed facts through this method. */
    fun upsert(entry: MemoryEntry) {
        require(entry.source == "user_confirmed") { "Use saveGenerated for unconfirmed suggestions." }
        val items = all().filterNot {
            normalize(it.question) == normalize(entry.question) && it.source == entry.source
        } + entry
        save(items.takeLast(500))
    }

    /** Generated suggestions are stored separately and are never retrieved for answering. */
    fun saveGenerated(entry: MemoryEntry) {
        val generated = entry.copy(source = "ai_generated")
        val items = all().filterNot {
            normalize(it.question) == normalize(generated.question) && it.source == "ai_generated"
        } + generated
        save(items.takeLast(500))
    }

    /** Promote a suggestion only after the user explicitly confirms it. */
    fun confirmGenerated(question: String): Boolean {
        val items = all()
        val candidate = items.lastOrNull {
            it.source == "ai_generated" && normalize(it.question) == normalize(question)
        } ?: return false
        val confirmed = candidate.copy(source = "user_confirmed", updatedAt = System.currentTimeMillis())
        save(items.filterNot { normalize(it.question) == normalize(question) } + confirmed)
        return true
    }

    fun generated(): List<MemoryEntry> = all().filter { it.source == "ai_generated" }

    fun findRelevant(question: String, limit: Int = 8): List<MemoryEntry> {
        val tokens = normalize(question).split(" ").filter { it.length > 2 }.toSet()
        if (tokens.isEmpty()) return emptyList()
        return all().filter { it.source == "user_confirmed" }.map { entry ->
            val normalizedQuestion = normalize(question)
            val normalizedStored = normalize(entry.question)
            val other = normalizedStored.split(" ").filter { it.length > 2 }.toSet()
            val overlap = tokens.intersect(other).size
            val exactOrContained = normalizedQuestion == normalizedStored ||
                normalizedQuestion.contains(normalizedStored) ||
                normalizedStored.contains(normalizedQuestion)
            entry to (if (exactOrContained) Int.MAX_VALUE else overlap)
        }.filter { it.second == Int.MAX_VALUE || it.second >= 2 }
            .sortedByDescending { it.second }.take(limit).map { it.first }
    }

    private fun save(items: List<MemoryEntry>) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(gson.toJson(items).toByteArray(StandardCharsets.UTF_8))
        prefs.edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("data", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return gen.generateKey()
    }

    private fun normalize(value: String) = value.lowercase()
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ").trim()
}
