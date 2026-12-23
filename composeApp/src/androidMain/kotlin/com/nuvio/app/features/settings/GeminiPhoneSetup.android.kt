package com.nuvio.app.features.settings

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.profiles.ProfileRepository
import java.io.File
import com.nuvio.app.features.ai.AiAssistantSettingsRepository
import com.nuvio.app.features.ai.AiAssistantSettingsStorage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

// The app color scheme sets outline to a near-background dark tone and the
// default outlined field is transparent with no label, so an empty key field
// was almost invisible against the dialog. Pin every field color to theme
// tokens that stay distinct from the dialog surface in every palette.
@Composable
private fun geminiFieldColors(): androidx.compose.material3.TextFieldColors {
    val tokens = MaterialTheme.nuvio.colors
    return OutlinedTextFieldDefaults.colors(
        focusedTextColor = tokens.textPrimary,
        unfocusedTextColor = tokens.textPrimary,
        disabledTextColor = tokens.textMuted,
        focusedContainerColor = tokens.surfaceCard,
        unfocusedContainerColor = tokens.surfaceCard,
        disabledContainerColor = tokens.surfaceCard,
        cursorColor = tokens.accent,
        focusedBorderColor = tokens.accent,
        unfocusedBorderColor = tokens.textMuted.copy(alpha = 0.65f),
        disabledBorderColor = tokens.textMuted.copy(alpha = 0.65f),
        focusedLabelColor = tokens.accent,
        unfocusedLabelColor = tokens.textMuted,
        disabledLabelColor = tokens.textMuted,
        focusedPlaceholderColor = tokens.textMuted,
        unfocusedPlaceholderColor = tokens.textMuted,
        disabledPlaceholderColor = tokens.textMuted,
        focusedSupportingTextColor = tokens.textMuted,
        unfocusedSupportingTextColor = tokens.textMuted,
        disabledSupportingTextColor = tokens.textMuted,
    )
}

@Composable
private fun GeminiSaveButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio.colors
    Button(
        enabled = enabled,
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = tokens.accent,
            contentColor = tokens.onAccent,
            disabledContainerColor = tokens.surfaceCard,
            disabledContentColor = tokens.textMuted,
        ),
    ) { Text(text) }
}

@Composable
internal fun PhoneGeminiKeyDialog(onKey: (String) -> Unit, onDismiss: () -> Unit) =
    PhoneProviderKeyDialog("Gemini", "https://aistudio.google.com/apikey", onKey, onDismiss)

@Composable
internal fun PhoneProviderKeyDialog(provider: String, keyUrl: String, onKey: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val tokens = MaterialTheme.nuvio.colors
    val receive by rememberUpdatedState(onKey)
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("جاري إعداد الباركود…") }
    LaunchedEffect(context) {
        val received = AtomicReference<String>()
        val ip = withContext(Dispatchers.IO) {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }?.hostAddress
        }
        if (ip == null) {
            status = "وصّل جهازين على نفس الشبكة."
            return@LaunchedEffect
        }
        val server = GeminiKeyWebServer(ip, provider, keyUrl) { received.set(it) }
        try {
            bitmap = withContext(Dispatchers.IO) {
                server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
                geminiSetupQr("http://$ip:${server.listeningPort}${server.path}")
            }
            status = "امسح الباركود من جهاز على نفس شبكة Wi-Fi الموثوقة. الصفحة محلية وتستخدم HTTP."
            withTimeoutOrNull(180_000L) {
                while (true) {
                    delay(250)
                    val key = received.getAndSet(null) ?: continue
                    receive(key)
                    return@withTimeoutOrNull
                }
            }
            bitmap = null
            status = "انتهت صلاحية الصفحة. افتح الباركود مرة ثانية."
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            status = "تعذّر فتح صفحة إعداد Gemini."
        } finally {
            server.stop()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.surfaceDialog,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textPrimary,
        title = { Text("باركود إعداد Gemini") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                bitmap?.let { Image(it.asImageBitmap(), "باركود إعداد مفتاح Gemini", Modifier.size(224.dp)) }
                Text(status)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

private class GeminiKeyWebServer(ip: String, private val provider: String, private val keyUrl: String, private val receive: (String) -> Unit) : NanoHTTPD(ip, 0) {
    val path = "/${UUID.randomUUID()}/"
    private val used = AtomicBoolean()

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != path) return page(Response.Status.NOT_FOUND, "Not found")
        if (used.get()) return page(Response.Status.FORBIDDEN, "QR code already used.")
        if (session.method == Method.GET) return page(Response.Status.OK, form)
        val length = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (session.method != Method.POST || length !in 1..2048 ||
            session.headers["content-type"]?.startsWith("application/x-www-form-urlencoded") != true
        ) return page(Response.Status.BAD_REQUEST, "Use the setup form.")
        try {
            session.parseBody(mutableMapOf())
        } catch (_: Exception) {
            return page(Response.Status.BAD_REQUEST, "Invalid request.")
        }
        val key = tidyGeminiTranslationKey(session.parameters["key"]?.singleOrNull().orEmpty())
        if (!validGeminiTranslationKey(key)) {
            return page(Response.Status.BAD_REQUEST,
                "<p>Copy the $provider API key value and paste it below.</p>" + form)
        }
        if (!used.compareAndSet(false, true)) return page(Response.Status.FORBIDDEN, "QR code already used.")
        receive(key)
        return page(Response.Status.OK, "Key sent. Confirm saving it in Nuvio.")
    }

    private val form = """
            <p><a href="$keyUrl" target="_blank" rel="noopener noreferrer">Get $provider API key</a></p>
            <form method="post" autocomplete="off">
              <label for="key">$provider API key</label>
              <input id="key" name="key" type="password" required maxlength="512">
              <button type="submit">Send to Nuvio</button>
            </form>
    """.trimIndent()

    private fun page(status: Response.Status, content: String): Response =
        newFixedLengthResponse(status, "text/html; charset=utf-8", """
            <!doctype html><html lang="en"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>$provider setup</title>
            <style>body{font:17px system-ui;background:#15171c;color:white;max-width:480px;margin:36px auto;padding:20px}
            form{display:grid;gap:12px}input,button,a{padding:12px;border-radius:8px;font:inherit}
            input{background:#23262e;color:white;border:1px solid #9aa3ad}
            button,a{display:inline-block;border:0;background:#3674bf;color:white;text-decoration:none}</style>
            <main><h1>$provider setup</h1>$content</main></html>
        """.trimIndent()).apply {
            addHeader("Cache-Control", "no-store")
            addHeader("Referrer-Policy", "no-referrer")
            addHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'")
        }
}

private fun geminiSetupQr(value: String): Bitmap {
    val size = 512
    val code = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { index ->
        if (code[index % size, index / size]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
internal actual fun GeminiPhoneSetupPreference(isTablet: Boolean) {
    val tokens = MaterialTheme.nuvio.colors
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { GeminiTranslationPreferences(context) }
    val scope = rememberCoroutineScope()
    var selectedLanguage by remember { mutableStateOf(preferences.language) }
    var chooseLanguage by remember { mutableStateOf(false) }
    var quotaDraft by remember { mutableStateOf(preferences.limit.toString()) }
    var dailyUsed by remember { mutableStateOf(preferences.used()) }
    var clearPrompt by remember { mutableStateOf(false) }
    var savedTranslations by remember { mutableStateOf<List<GeminiSavedTranslation>>(emptyList()) }
    var deleteTranslationTarget by remember { mutableStateOf<GeminiSavedTranslation?>(null) }
    var translationsRefresh by remember { mutableStateOf(0) }
    LaunchedEffect(translationsRefresh) {
        savedTranslations = withContext(Dispatchers.IO) {
            loadGeminiSavedTranslations(context, ProfileRepository.activeProfileId)
        }
    }
    var manualPrompt by remember { mutableStateOf(false) }
    var manualDraft by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveMessage by remember { mutableStateOf<String?>(null) }
    val aiSettings by AiAssistantSettingsRepository.uiState.collectAsState()
    LaunchedEffect(Unit) {
        // Heal a store that startup never initialized before reading/saving.
        AiAssistantSettingsStorage.ensureInitialized(context)
        AiAssistantSettingsRepository.ensureLoaded()
    }

    fun saveKey(raw: String, onSaved: () -> Unit) {
        val key = tidyGeminiTranslationKey(raw)
        if (!validGeminiTranslationKey(key) || saving) return
        saving = true
        saveMessage = null
        scope.launch {
            try {
                when (AiAssistantSettingsStorage.persistGeminiTranslationKey(context, key)) {
                    AiAssistantSettingsStorage.GeminiKeySaveResult.SAVED -> {
                        AiAssistantSettingsRepository.onProfileChanged()
                        saveMessage = "تم حفظ مفتاح Gemini."
                        onSaved()
                    }
                    AiAssistantSettingsStorage.GeminiKeySaveResult.NOT_INITIALIZED ->
                        saveMessage =
                            "تعذّر حفظ المفتاح: مخزن الإعدادات غير مهيأ بعد. أعد فتح التطبيق وجرّب مرة ثانية."
                    AiAssistantSettingsStorage.GeminiKeySaveResult.COMMIT_FAILED ->
                        saveMessage =
                            "تعذّر حفظ المفتاح: فشلت الكتابة في مخزن الإعدادات. جرّب مرة ثانية."
                    AiAssistantSettingsStorage.GeminiKeySaveResult.VERIFY_FAILED ->
                        saveMessage =
                            "تعذّر حفظ المفتاح: لم يثبت الحفظ عند إعادة القراءة. جرّب مرة ثانية."
                }
            } finally {
                saving = false
            }
        }
    }

    SettingsSection(title = "ترجمة AI", isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            SettingsNavigationRow(
                title = "لغة الترجمة", description = selectedLanguage.label,
                isTablet = isTablet, onClick = { chooseLanguage = true },
            )
            SettingsNavigationRow(
                title = "مفتاح Gemini",
                description = if (aiSettings.geminiApiKey.isBlank()) "اضغط لإدخال المفتاح" else "المفتاح محفوظ لهذا البروفايل",
                isTablet = isTablet, onClick = { manualPrompt = true },
            )
            SettingsNavigationRow(
                title = "حذف الترجمات المحفوظة", description = "يحذف ملفات SRT المولّدة لهذا البروفايل.",
                isTablet = isTablet, onClick = { clearPrompt = true },
            )
            if (savedTranslations.isEmpty()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("ما أكو ترجمات Gemini محفوظة بعد.")
                }
            } else {
                savedTranslations.forEach { saved ->
                    SettingsNavigationRow(
                        title = saved.title,
                        description = if (saved.complete) {
                            "مكتملة 100%"
                        } else {
                            "قيد الترجمة ${saved.percent}%"
                        },
                        isTablet = isTablet,
                        onClick = { deleteTranslationTarget = saved },
                    )
                }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text("اضغط أي ترجمة لحذفها.")
                }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                saveMessage?.let { Text(it) }
                Text("طلبات الترجمة اليوم: $dailyUsed / ${preferences.limit}")
                OutlinedTextField(
                    value = quotaDraft,
                    onValueChange = { draft -> quotaDraft = draft.filter(Char::isDigit).take(8) },
                    singleLine = true,
                    label = { Text("الحد اليومي") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = geminiFieldColors(),
                )
                GeminiSaveButton(
                    text = "حفظ الحد",
                    enabled = (quotaDraft.toIntOrNull() ?: 0) > 0,
                    onClick = {
                        quotaDraft.toIntOrNull()?.takeIf { it > 0 }?.let { preferences.limit = it }
                        dailyUsed = preferences.used()
                        quotaDraft = preferences.limit.toString()
                    },
                )
            }
        }
    }
    if (chooseLanguage) AlertDialog(
        onDismissRequest = { chooseLanguage = false },
        containerColor = tokens.surfaceDialog,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textPrimary,
        title = { Text("لغة الترجمة") },
        text = {
            Column {
                geminiTranslationLanguages.forEach { target ->
                    TextButton(onClick = {
                        preferences.language = target
                        selectedLanguage = target
                        chooseLanguage = false
                    }) { Text(target.label) }
                }
            }
        },
        confirmButton = {},
    )
    if (manualPrompt) AlertDialog(
        onDismissRequest = { manualDraft = ""; manualPrompt = false },
        containerColor = tokens.surfaceDialog,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textPrimary,
        title = { Text("مفتاح Gemini") },
        text = {
            OutlinedTextField(
                value = manualDraft,
                onValueChange = { manualDraft = it.take(512) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("مفتاح Gemini") },
                placeholder = { Text("الصق المفتاح هنا") },
                supportingText = { Text(saveMessage ?: "الصق قيمة المفتاح من Google AI Studio.") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                colors = geminiFieldColors(),
            )
        },
        confirmButton = {
            GeminiSaveButton(
                text = "حفظ",
                enabled = !saving && validGeminiTranslationKey(tidyGeminiTranslationKey(manualDraft)),
                onClick = {
                    saveKey(manualDraft) {
                        manualDraft = ""
                        manualPrompt = false
                    }
                },
            )
        },
        dismissButton = {
            TextButton(onClick = { manualDraft = ""; manualPrompt = false }) {
                Text("إلغاء", color = tokens.textPrimary)
            }
        },
    )
    if (clearPrompt) AlertDialog(
        onDismissRequest = { clearPrompt = false },
        containerColor = tokens.surfaceDialog,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textPrimary,
        title = { Text("حذف الترجمات المحفوظة؟") },
        confirmButton = {
            TextButton(onClick = {
                val profileId = ProfileRepository.activeProfileId
                clearPrompt = false
                scope.launch(Dispatchers.IO) {
                    File(context.filesDir, "gemini-subtitles/$profileId").listFiles()
                        .orEmpty().filter { it.isFile && (it.extension == "srt" || it.name.endsWith(".srt.progress.json")) }.forEach { it.delete() }
                    translationsRefresh++
                }
            }) { Text("حذف") }
        },
        dismissButton = { TextButton(onClick = { clearPrompt = false }) { Text("إلغاء") } },
    )
    deleteTranslationTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTranslationTarget = null },
            containerColor = tokens.surfaceDialog,
            titleContentColor = tokens.textPrimary,
            textContentColor = tokens.textPrimary,
            title = { Text("حذف هذه الترجمة؟") },
            text = {
                Text(
                    target.title + " — " +
                        if (target.complete) "مكتملة 100%" else "قيد الترجمة ${target.percent}%",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTranslationTarget = null
                    scope.launch(Dispatchers.IO) {
                        target.files.forEach { it.delete() }
                        translationsRefresh++
                    }
                }) { Text("حذف") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTranslationTarget = null }) { Text("إلغاء") }
            },
        )
    }
    var open by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    SettingsNavigationRow(
        title = "ربط مفتاح Gemini بالباركود",
        description = "أرسل المفتاح من جهاز ثاني على نفس الشبكة ووافق على حفظه هنا.",
        isTablet = isTablet,
        onClick = { open = true },
    )
    if (open) {
        PhoneGeminiKeyDialog(onKey = { key -> pending = key; open = false }, onDismiss = { open = false })
    }
    pending?.let { key ->
        AlertDialog(
            onDismissRequest = { pending = null },
            containerColor = tokens.surfaceDialog,
            titleContentColor = tokens.textPrimary,
            textContentColor = tokens.textPrimary,
            title = { Text("حفظ مفتاح Gemini") },
            text = { Text(saveMessage ?: "وصل المفتاح من صفحة الباركود. احفظه حتى يصير متاح للترجمة.") },
            confirmButton = {
                GeminiSaveButton(text = "حفظ", enabled = !saving, onClick = {
                    saveKey(key) { pending = null }
                })
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text("إلغاء", color = tokens.textPrimary) }
            },
        )
    }
}

private fun tidyGeminiTranslationKey(value: String): String =
    value.filterNot { it in "\u200B\u200E\u200F\uFEFF" }.trim()

private fun validGeminiTranslationKey(value: String): Boolean =
    value.length in 1..512 && value.all { it.code in 33..126 }

private data class GeminiSavedTranslation(
    val title: String,
    val complete: Boolean,
    val percent: Int,
    val files: List<File>,
    val modifiedAt: Long,
)

/** Saved Gemini translations for the profile, with completion state. */
private fun loadGeminiSavedTranslations(
    context: android.content.Context,
    profileId: Int,
): List<GeminiSavedTranslation> {
    val dir = File(context.filesDir, "gemini-subtitles/$profileId")
    val progressFiles = dir.listFiles().orEmpty()
        .filter { it.isFile && it.name.endsWith(".srt.progress.json") }
    val fromProgress = progressFiles.mapNotNull { progress ->
        runCatching {
            val data = org.json.JSONObject(progress.readText())
            val complete = data.optBoolean("complete")
            val lines = data.optJSONArray("lines")?.length() ?: 0
            val total = data.optJSONArray("cues")?.length()?.takeIf { it > 0 } ?: lines
            val percent = when {
                complete -> 100
                total > 0 -> (lines * 100 / total).coerceIn(0, 99)
                else -> 0
            }
            val srt = File(progress.path.removeSuffix(".progress.json"))
            val display = data.optString("display").ifBlank { "ترجمة Gemini" }
            val language = data.optString("language")
            GeminiSavedTranslation(
                title = listOf(display, language).filter(String::isNotBlank).joinToString(" · "),
                complete = complete,
                percent = percent,
                files = listOf(progress, srt),
                modifiedAt = progress.lastModified(),
            )
        }.getOrNull()
    }
    val covered = fromProgress.flatMap { it.files }.map { it.name }.toSet()
    val orphans = dir.listFiles().orEmpty()
        .filter { it.isFile && it.extension == "srt" && it.name !in covered }
        .map { srt ->
            GeminiSavedTranslation(
                title = "ترجمة Gemini محفوظة",
                complete = true,
                percent = 100,
                files = listOf(srt),
                modifiedAt = srt.lastModified(),
            )
        }
    return (fromProgress + orphans).sortedByDescending { it.modifiedAt }
}
