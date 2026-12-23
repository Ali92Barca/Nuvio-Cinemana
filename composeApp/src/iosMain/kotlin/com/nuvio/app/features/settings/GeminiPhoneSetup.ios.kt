package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.ai.AiAssistantSettingsRepository
import com.nuvio.app.features.ai.AiAssistantSettingsStorage
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// iOS counterpart of GeminiPhoneSetup.android: language, key entry, daily
// limit and the saved-translations list (مكتملة 100% / قيد الترجمة % + حذف).
// The Android QR-pairing web server (NanoHTTPD + ZXing) has no iOS equivalent
// here; instead the key row opens Google AI Studio and the key is pasted in.
// The key itself is stored by AiAssistantSettingsStorage (NSUserDefaults,
// profile-scoped) exactly like the other provider keys on iOS.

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
internal actual fun GeminiPhoneSetupPreference(isTablet: Boolean) {
    val tokens = MaterialTheme.nuvio.colors
    val uriHandler = LocalUriHandler.current
    val preferences = remember { GeminiTranslationPreferences() }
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
            loadGeminiSavedTranslations(ProfileRepository.activeProfileId)
        }
    }
    var manualPrompt by remember { mutableStateOf(false) }
    var manualDraft by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveMessage by remember { mutableStateOf<String?>(null) }
    val aiSettings by AiAssistantSettingsRepository.uiState.collectAsState()
    LaunchedEffect(Unit) {
        AiAssistantSettingsRepository.ensureLoaded()
    }

    fun saveKey(raw: String, onSaved: () -> Unit) {
        val key = tidyGeminiTranslationKey(raw)
        if (!validGeminiTranslationKey(key) || saving) return
        saving = true
        saveMessage = null
        scope.launch {
            try {
                // Save through the repository (persists via
                // AiAssistantSettingsStorage) and verify by reading back, so a
                // lost write is reported instead of silently dropped.
                AiAssistantSettingsRepository.setGeminiApiKey(key)
                val stored = withContext(Dispatchers.IO) {
                    AiAssistantSettingsStorage.loadGeminiApiKey()?.trim().orEmpty()
                }
                if (stored == key) {
                    saveMessage = "تم حفظ مفتاح Gemini."
                    onSaved()
                } else {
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
                title = "الحصول على مفتاح Gemini",
                description = "افتح Google AI Studio وانسخ المفتاح ثم الصقه هنا.",
                isTablet = isTablet,
                onClick = { uriHandler.openUri("https://aistudio.google.com/apikey") },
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
                    val dir = GeminiTranslationFiles.directory(profileId)
                    GeminiTranslationFiles.listNames(profileId)
                        .filter { it.endsWith(".srt") || it.endsWith(".srt.progress.json") }
                        .forEach { GeminiTranslationFiles.delete("$dir/$it") }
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
                        target.files.forEach { GeminiTranslationFiles.delete(it) }
                        translationsRefresh++
                    }
                }) { Text("حذف") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTranslationTarget = null }) { Text("إلغاء") }
            },
        )
    }
}

private fun tidyGeminiTranslationKey(value: String): String =
    value.filterNot { it.code in listOf(0x200B, 0x200E, 0x200F, 0xFEFF) }.trim()

private fun validGeminiTranslationKey(value: String): Boolean =
    value.length in 1..512 && value.all { it.code in 33..126 }
