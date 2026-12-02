// SPDX-License-Identifier: GPL-3.0-or-later
package com.example.update

import android.content.Context
import android.os.Build
import com.example.llm.HttpClients
import com.example.util.CrashReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Version of the privacy notice the user agreed to. Raise it when what is collected or why changes. */
const val PRIVACY_NOTICE_VERSION = "2026-11-30"

class FeedbackResult(val error: String?, val deleteCode: String?)

/**
 * Opt-in anonymous usage ping + feedback sender. Nothing is sent unless the user turned stats on (ping)
 * or pressed Send (feedback). No chats, code, keys or device model are ever included.
 */
class Telemetry(private val context: Context) {
    private val prefs = context.getSharedPreferences("yscode_meta", Context.MODE_PRIVATE)
    private val json = "application/json; charset=utf-8".toMediaType()

    var enabled: Boolean
        get() = prefs.getBoolean("telemetry", false)
        set(v) { prefs.edit().putBoolean("telemetry", v).apply() }

    var consentAsked: Boolean
        get() = prefs.getBoolean("consent_asked", false)
        set(v) { prefs.edit().putBoolean("consent_asked", v).apply() }

    /** The notice version the user agreed to for usage stats ("" when never agreed). */
    var consentVersion: String
        get() = prefs.getString("consent_version", "").orEmpty()
        set(v) { prefs.edit().putString("consent_version", v).apply() }

    /** True when the consent question must be shown (never asked, or the notice changed since the user agreed). */
    fun needsConsentPrompt(): Boolean = !consentAsked || (enabled && consentVersion != PRIVACY_NOTICE_VERSION)

    /** The install ID if one exists. It is only created when usage stats are used, never just by looking. */
    fun peekInstallId(): String? = prefs.getString("install_id", null)

    private fun feedbackCodes(): MutableList<String> {
        val arr = runCatching { JSONArray(prefs.getString("feedback_codes", "[]")) }.getOrDefault(JSONArray())
        return MutableList(arr.length()) { arr.getString(it) }
    }

    private fun saveFeedbackCodes(list: List<String>) {
        prefs.edit().putString("feedback_codes", JSONArray(list.takeLast(30)).toString()).apply()
    }

    private fun installId(): String =
        prefs.getString("install_id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("install_id", it).apply() }

    /** Backend URL, published by the deploy workflow in config.json; cached for a day. */
    suspend fun apiBase(): String? = withContext(Dispatchers.IO) {
        val cachedAt = prefs.getLong("api_cached_at", 0L)
        val cached = prefs.getString("api_base", "").orEmpty()
        if (cached.isNotBlank() && System.currentTimeMillis() - cachedAt < 86_400_000L) return@withContext cached
        runCatching {
            HttpClients.streamingClient.newCall(Request.Builder().url(CONFIG_URL).header("Cache-Control", "no-cache").build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val api = JSONObject(resp.body?.string().orEmpty()).optString("api", "").trimEnd('/')
                if (api.startsWith("https://")) {
                    prefs.edit().putString("api_base", api).putLong("api_cached_at", System.currentTimeMillis()).apply()
                    api
                } else null
            }
        }.getOrNull() ?: cached.ifBlank { null }
    }

    suspend fun websiteUrl(): String = apiBase() ?: REPO_URL

    suspend fun pingIfDue() {
        if (!enabled || consentVersion != PRIVACY_NOTICE_VERSION) return
        val today = utcDayString()
        if (prefs.getString("last_ping_day", "") == today) return
        val base = apiBase() ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                val code = runCatching {
                    androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))
                }.getOrDefault(0L)
                val body = JSONObject()
                    .put("install_id", installId())
                    .put("version", CrashReporter.versionName(context))
                    .put("version_code", code)
                    .put("sdk", Build.VERSION.SDK_INT)
                    .put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "")
                    .put("policy", consentVersion)
                    .toString()
                HttpClients.streamingClient.newCall(Request.Builder().url("$base/api/ping").post(body.toRequestBody(json)).build()).execute().use { resp ->
                    if (resp.isSuccessful) prefs.edit().putString("last_ping_day", today).apply()
                }
            }
        }
    }

    /** Sends feedback. On success the result carries a delete code the user can keep to erase the message later. */
    suspend fun sendFeedback(kind: String, message: String, contact: String, diagnostics: String?): FeedbackResult = withContext(Dispatchers.IO) {
        val base = apiBase() ?: return@withContext FeedbackResult("The feedback service is not available yet. Please open an issue at $REPO_URL/issues instead.", null)
        try {
            val body = JSONObject()
                .put("kind", kind)
                .put("message", message)
                .put("contact", contact)
                .put("version", CrashReporter.versionName(context))
                .put("diagnostics", diagnostics ?: JSONObject.NULL)
                .toString()
            HttpClients.streamingClient.newCall(Request.Builder().url("$base/api/feedback").post(body.toRequestBody(json)).build()).execute().use { resp ->
                when {
                    resp.isSuccessful -> {
                        val code = runCatching { JSONObject(resp.body?.string().orEmpty()).optString("delete_code", "") }.getOrDefault("")
                        if (code.isNotBlank()) saveFeedbackCodes(feedbackCodes() + code)
                        FeedbackResult(null, code.ifBlank { null })
                    }
                    resp.code == 429 -> FeedbackResult("Too many messages. Please try again later.", null)
                    resp.code == 400 -> FeedbackResult("Please write a bit more (at least 5 characters).", null)
                    else -> FeedbackResult("Could not send (HTTP ${resp.code}). Please try again.", null)
                }
            }
        } catch (t: Throwable) {
            FeedbackResult("Network error: ${t.message ?: "could not reach the server"}", null)
        }
    }

    private suspend fun postPrivacy(path: String, body: JSONObject): Pair<Int, String>? = withContext(Dispatchers.IO) {
        val base = apiBase() ?: return@withContext null
        runCatching {
            HttpClients.streamingClient.newCall(Request.Builder().url("$base$path").post(body.toString().toRequestBody(json)).build()).execute().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
        }.getOrNull()
    }

    /** Right of access: what the server holds for this install. */
    suspend fun showStoredData(): String {
        val id = peekInstallId() ?: return "Nothing is stored: usage stats were never turned on, so this app has no install ID."
        val (code, text) = postPrivacy("/api/privacy/access", JSONObject().put("install_id", id)) ?: return "Could not reach the server. Please try again."
        if (code != 200) return "Could not check (HTTP $code). Please try again."
        val o = JSONObject(text)
        if (!o.optBoolean("found")) return "Nothing is stored for your install ID."
        val i = o.optJSONObject("install")
        val days = o.optJSONArray("active_days")
        val consent = o.optJSONObject("consent")
        return buildString {
            append("Install ID: $id\n")
            if (i != null) append("App version: ${i.optString("version")}, Android SDK ${i.optInt("sdk")}, CPU ${i.optString("abi")}\n")
            if (i != null) append("First seen ${i.optString("first_day")}, last seen ${i.optString("last_day")}\n")
            append("Days with a report: ${days?.length() ?: 0}\n")
            if (consent != null) append("You agreed to notice ${consent.optString("notice_version")} on ${consent.optString("first_given").take(10)}")
        }
    }

    /** Withdraws consent and erases the server copy of the usage stats. Returns a message for the user. */
    suspend fun withdrawAndErase(): String {
        enabled = false
        consentVersion = ""
        consentAsked = true
        prefs.edit().remove("last_ping_day").apply()
        val id = peekInstallId() ?: return "Usage stats are off. Nothing was stored on the server."
        val (code, text) = postPrivacy("/api/privacy/erase", JSONObject().put("install_id", id)) ?: return "Stats are off, but the server could not be reached to delete your data. Please try again later."
        if (code != 200) return "Stats are off, but deleting failed (HTTP $code). Please try again later."
        val deleted = runCatching { JSONObject(text).optInt("deleted") }.getOrDefault(0)
        prefs.edit().remove("install_id").apply()
        return if (deleted > 0) "Usage stats are off and your data was deleted from the server." else "Usage stats are off. Nothing was stored on the server."
    }

    /** Deletes every feedback message this device sent (using the delete codes saved here). */
    suspend fun deleteSentFeedback(): String {
        val codes = feedbackCodes()
        if (codes.isEmpty()) return "No sent feedback is saved on this device."
        var deleted = 0
        val failed = ArrayList<String>()
        for (c in codes) {
            val status = postPrivacy("/api/privacy/erase-feedback", JSONObject().put("code", c))?.first
            if (status == 200) deleted++
            else if (status != 404) failed.add(c) // 404 means it is already gone (for example after 12 months)
        }
        saveFeedbackCodes(failed)
        return if (failed.isEmpty()) "Deleted $deleted feedback message(s)." else "Deleted $deleted; ${failed.size} could not be deleted now. Please try again later."
    }
}
