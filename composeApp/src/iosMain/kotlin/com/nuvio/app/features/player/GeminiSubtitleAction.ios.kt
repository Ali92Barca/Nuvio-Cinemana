package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.addons.httpGetBytesWithHeaders
import com.nuvio.app.features.addons.httpPostJsonWithHeaders
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.ai.AiAssistantSettingsRepository
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256_DIGEST_LENGTH
import com.nuvio.app.features.settings.GeminiTranslationFiles
import com.nuvio.app.features.settings.GeminiTranslationPreferences
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.refTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.gemini_subtitle_daily_limit_reached
import nuvio.composeapp.generated.resources.gemini_subtitle_failed
import nuvio.composeapp.generated.resources.gemini_subtitle_key
import org.jetbrains.compose.resources.getString
import org.json.JSONArray
import org.json.JSONObject
import platform.Foundation.NSURL

// iOS counterpart of GeminiSubtitleAction.android: progressive background
// translation via the common translateSubtitleToArabic, auto-select as soon
// as the first batch lands, checkpoint resume, Arabic success/failure
// reasons. Differences forced by the platform: files live under Application
// Support (GeminiTranslationFiles), SHA-256 via CommonCrypto, and local
// subtitle sources are read from file:// paths only (no content:// on iOS).
// The embedded-track live translation loop is ported as-is; it needs the
// iOS player controller to override geminiCurrentSubtitleText() (currently
// the common default returns null), otherwise it simply never sees a line.

@Composable
internal actual fun GeminiSubtitleAction(runtime: PlayerScreenRuntime, modifier: Modifier) {
    val videoId = runtime.activeVideoId ?: return
    val translationPreferences = remember { GeminiTranslationPreferences() }
    val language = translationPreferences.language
    val translationPath = remember(runtime.profileId, runtime.parentMetaId, videoId, language.code) {
        val name = geminiSha256Hex("${runtime.parentMetaId}\n$videoId")
        GeminiTranslationFiles.ensureDirectory(runtime.profileId) +
            "/$name.${language.code}.srt"
    }
    val checkpointPath = remember(translationPath) { "$translationPath.progress.json" }
    val uri = remember(translationPath) {
        NSURL.fileURLWithPath(translationPath).absoluteString ?: "file://$translationPath"
    }
    val translatedOption = remember(uri, language.code) {
        AddonSubtitle(uri, uri, language.code, "${language.label} · Gemini", "Gemini")
    }
    LaunchedEffect(translationPath) {
        val existing = withContext(Dispatchers.IO) {
            GeminiTranslationFiles.exists(translationPath) &&
                GeminiTranslationFiles.fileSize(translationPath) > 0
        }
        if (existing && runtime.activeVideoId == videoId) runtime.geminiSubtitle = videoId to translatedOption
    }

    val selected = runtime.selectedAddonSubtitle
    val source = selected?.takeIf(AddonSubtitle::isGeminiTextSource)
    val loading = runtime.geminiTranslationRunning
    var translationJob by remember(videoId) { mutableStateOf<Job?>(null) }
    // Leaving the video stops translation; the checkpoint stays saved and
    // selecting the Gemini subtitle again resumes from where it stopped.
    DisposableEffect(videoId) {
        onDispose {
            translationJob?.cancel()
            runtime.geminiTranslationRunning = false
        }
    }
    fun showTranslation(attach: Boolean) {
        if (runtime.activeVideoId != videoId) return
        runtime.geminiSubtitle = videoId to translatedOption
        // Auto-select the Gemini translation as soon as the first batch
        // lands (and keep it selected while it grows in the background).
        runtime.isUserExplicitSubtitleSelection = true
        runtime.preferredSubtitleSelectionApplied = true
        runtime.selectedAddonSubtitleId = translatedOption.selectionKey
        runtime.selectedSubtitleIndex = -1
        runtime.useCustomSubtitles = true
        if (attach) {
            runtime.playerController?.setSubtitleUri(uri)
        }
    }

    fun startTranslation(requestedSource: AddonSubtitle?, resumeSelectedTrack: Boolean) {
        if (runtime.geminiTranslationRunning) {
            NuvioToastController.show("ترجمة Gemini جارية أصلاً بالخلفية…")
            return
        }
        runtime.geminiTranslationRunning = true
        NuvioToastController.show("بدأت ترجمة Gemini بالخلفية…")
        translationJob = runtime.scope.launch {
            try {
                val previous = withContext(Dispatchers.IO) {
                    if (GeminiTranslationFiles.exists(translationPath)) {
                        readGeminiProgress(checkpointPath)
                    } else {
                        null
                    }
                }
                if (resumeSelectedTrack && (previous == null || previous.complete)) {
                    if (previous?.complete == true) {
                        showTranslation(attach = true)
                        NuvioToastController.show("ترجمة Gemini مكتملة 100% ✓")
                    } else {
                        NuvioToastController.show(
                            "تعذّرت ترجمة Gemini: ما لكيت ترجمة مصدر صالحة — اضغط مطولاً على ترجمة خارجية واختر ترجمة",
                        )
                    }
                    return@launch
                }

                val possibleSources = if (resumeSelectedTrack && previous?.cues?.isNotEmpty() == true) emptyList() else if (requestedSource != null) listOf(requestedSource) else {
                    runtime.addonSubtitles.filter {
                        it.language == previous?.sourceLanguage &&
                            it.isGeminiTextSource()
                    }.sortedByDescending { it.display == previous?.sourceDisplay }.take(5)
                }
                var cues = if (resumeSelectedTrack) previous?.cues.orEmpty() else emptyList()
                var origin: AddonSubtitle? = translatedOption.takeIf { cues.isNotEmpty() }
                var digest = previous?.fingerprint.orEmpty()
                for (candidate in possibleSources) {
                    val bytes = try {
                        if (candidate.url.startsWith("file://") || candidate.url.startsWith("content://")) {
                            withContext(Dispatchers.IO) {
                                val path = NSURL(string = candidate.url).path
                                    ?: error("Subtitle file unavailable")
                                val text = GeminiTranslationFiles.readText(path)
                                    ?: error("Subtitle file unavailable")
                                val data = text.encodeToByteArray()
                                require(data.size <= 2_000_000)
                                data
                            }
                        } else {
                            httpGetBytesWithHeaders(candidate.url, headers = candidate.headers.orEmpty(), maxResponseBodyBytes = 2_000_000)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (requestedSource != null) throw error
                        continue
                    }
                    val parsed = withContext(Dispatchers.Default) {
                        PlayerSubtitleCueParser.parse(bytes.decodeToString(), candidate.url)
                    }
                    val fingerprint = withContext(Dispatchers.Default) { geminiCueFingerprint(parsed) }
                    if (parsed.isEmpty() || (resumeSelectedTrack && fingerprint != previous?.fingerprint)) continue
                    origin = candidate
                    cues = parsed
                    digest = fingerprint
                    break
                }
                val chosen = origin ?: run {
                    NuvioToastController.show("تعذّرت ترجمة Gemini: ما لكيت ترجمة مصدر صالحة")
                    return@launch
                }
                if (runtime.activeVideoId != videoId) return@launch
                val matching = previous?.takeIf { it.fingerprint == digest && it.lines.size <= cues.size }
                if (matching?.complete == true && GeminiTranslationFiles.exists(translationPath)) {
                    showTranslation(attach = true)
                    NuvioToastController.show("ترجمة Gemini مكتملة 100% ✓")
                    return@launch
                }

                AiAssistantSettingsRepository.ensureLoaded()
                val config = AiAssistantSettingsRepository.uiState.value
                if (config.geminiApiKey.isBlank() || !config.geminiModel.matches(Regex("[a-zA-Z0-9_.-]+"))) {
                    NuvioToastController.show(getString(Res.string.gemini_subtitle_key))
                    return@launch
                }
                val sourceLanguage = if (resumeSelectedTrack) matching?.sourceLanguage ?: chosen.language else chosen.language
                val sourceDisplay = if (resumeSelectedTrack) matching?.sourceDisplay ?: chosen.display else chosen.display
                var batches = 0
                translateSubtitleToArabic(
                    cues = cues,
                    targetLanguage = language.prompt,
                    completedLines = matching?.lines.orEmpty(),
                    saveBatch = { lines, partialSrt ->
                        if (runtime.activeVideoId != videoId) throw CancellationException("Playback item changed")
                        val complete = lines.size == cues.size
                        val payload = JSONObject()
                            .put("fingerprint", digest)
                            .put("language", sourceLanguage)
                            .put("display", sourceDisplay)
                            .put("cues", JSONArray().apply {
                                if (!complete) for (cue in cues) {
                                    put(JSONArray().put(cue.startTimeMs).put(cue.endTimeMs).put(cue.text))
                                }
                            })
                            .put("complete", complete)
                            .put("lines", JSONArray(lines))
                            .toString()
                        withContext(Dispatchers.IO) {
                            GeminiTranslationFiles.writeText(translationPath, partialSrt)
                            GeminiTranslationFiles.writeText(checkpointPath, payload)
                        }
                        batches++
                        showTranslation(attach = batches == 1 || batches % 4 == 0 || complete)
                        if (complete) {
                            NuvioToastController.show("اكتملت ترجمة Gemini 100% ✓ وانختارت تلقائياً")
                        }
                    },
                ) { payload ->
                    if (runtime.activeVideoId != videoId) throw CancellationException("Playback item changed")
                    if (!withContext(Dispatchers.IO) { translationPreferences.reserve() }) throw GeminiQuotaExceeded()
                    // Raw request so the real provider reason (quota/key)
                    // reaches the user in Arabic instead of a generic fail.
                    val geminiResponse = httpRequestRaw(
                        "POST",
                        "https://generativelanguage.googleapis.com/v1beta/models/${config.geminiModel}:generateContent",
                        mapOf(
                            "Content-Type" to "application/json",
                            "Accept" to "application/json",
                            "x-goog-api-key" to config.geminiApiKey,
                        ),
                        payload,
                    )
                    if (geminiResponse.status !in 200..299) {
                        throw IllegalStateException(
                            geminiArabicError(geminiResponse.status, geminiResponse.body),
                        )
                    }
                    geminiResponse.body
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GeminiQuotaExceeded) {
                NuvioToastController.show(getString(Res.string.gemini_subtitle_daily_limit_reached))
            } catch (error: Exception) {
                NuvioToastController.show(
                    getString(Res.string.gemini_subtitle_failed) +
                        (error.message?.takeIf(String::isNotBlank)?.let { ": $it" } ?: ""),
                )
            } finally {
                runtime.geminiTranslationRunning = false
            }
        }
    }

    val requested = runtime.geminiRequestedSubtitle
    LaunchedEffect(requested, videoId, loading) {
        if (!loading && requested != null && requested.first == videoId) {
            runtime.geminiRequestedSubtitle = null
            // Resolve the requested subtitle directly: requiring it to
            // already be the selected one silently dropped requests when
            // selection had not settled yet.
            val requestedOption = (runtime.addonSubtitles + listOf(translatedOption))
                .firstOrNull { it.selectionKey == requested.second }
            val resume = requested.second == translatedOption.selectionKey
            startTranslation(
                requestedSource = requestedOption?.takeIf(AddonSubtitle::isGeminiTextSource) ?: source,
                resumeSelectedTrack = resume,
            )
        }
    }
    val embeddedPath = remember(translationPath) {
        translationPath.removeSuffix(".srt") + ".embedded.srt"
    }
    val embeddedUri = remember(embeddedPath) {
        NSURL.fileURLWithPath(embeddedPath).absoluteString ?: "file://$embeddedPath"
    }
    val embeddedOption = remember(embeddedUri, language.code) {
        AddonSubtitle(embeddedUri, embeddedUri, language.code, "${language.label} · AI (مدمجة)", "Gemini")
    }
    LaunchedEffect(embeddedPath) {
        val existing = withContext(Dispatchers.IO) {
            GeminiTranslationFiles.exists(embeddedPath) &&
                GeminiTranslationFiles.fileSize(embeddedPath) > 0
        }
        if (existing && runtime.activeVideoId == videoId) runtime.geminiEmbeddedSubtitle = videoId to embeddedOption
    }

    val embeddedRequest = runtime.geminiEmbeddedRequest
    val selectedIndex = runtime.selectedSubtitleIndex
    val controller = runtime.playerController
    LaunchedEffect(embeddedRequest, videoId, selectedIndex, selected?.selectionKey, controller, language.code) {
        if (controller == null || selected != null || selectedIndex < 0 ||
            embeddedRequest != (videoId to selectedIndex)) return@LaunchedEffect
        AiAssistantSettingsRepository.ensureLoaded()
        val config = AiAssistantSettingsRepository.uiState.value
        if (config.geminiApiKey.isBlank() || !config.geminiModel.matches(Regex("[a-zA-Z0-9_.-]+"))) {
            NuvioToastController.show(getString(Res.string.gemini_subtitle_key))
            return@LaunchedEffect
        }
        val translated = mutableMapOf<String, String>()
        val recorded = withContext(Dispatchers.IO) {
            runCatching {
                PlayerSubtitleCueParser.parse(
                    GeminiTranslationFiles.readText(embeddedPath).orEmpty(),
                    embeddedUri,
                )
            }.getOrDefault(emptyList()).associateByTo(mutableMapOf()) { it.startTimeMs }
        }
        var last: String? = null
        try {
            while (isActive && runtime.activeVideoId == videoId) {
                val line = controller.geminiCurrentSubtitleText()?.trim()?.takeIf { it.length in 1..1_500 }
                if (line != last) {
                    last = line
                    val cueStart = runtime.playbackSnapshot.positionMs.coerceAtLeast(0)
                    if (line != null && line !in translated) {
                        translateSubtitleToArabic(
                            listOf(SubtitleSyncCue(0, 2000, line)),
                            targetLanguage = language.prompt,
                            saveBatch = { rows, _ -> translated[line] = rows.single() },
                        ) { payload ->
                            if (!withContext(Dispatchers.IO) { translationPreferences.reserve() }) throw GeminiQuotaExceeded()
                            httpPostJsonWithHeaders(
                                "https://generativelanguage.googleapis.com/v1beta/models/${config.geminiModel}:generateContent",
                                payload, mapOf("x-goog-api-key" to config.geminiApiKey),
                            )
                        }
                    }
                    val text = line?.let(translated::get)
                    if (text != null && runtime.activeVideoId == videoId) {
                        recorded[cueStart] = SubtitleSyncCue(cueStart, cueStart + 2200, text)
                        withContext(Dispatchers.IO) {
                            val cues = recorded.values.sortedBy { it.startTimeMs }
                            GeminiTranslationFiles.writeText(
                                embeddedPath,
                                renderTranslatedSrt(cues, cues.map { it.text }),
                            )
                        }
                        runtime.geminiEmbeddedSubtitle = videoId to embeddedOption
                    }
                }
                delay(250)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: GeminiQuotaExceeded) {
            NuvioToastController.show(getString(Res.string.gemini_subtitle_daily_limit_reached))
        } catch (_: Exception) {
            NuvioToastController.show(getString(Res.string.gemini_subtitle_failed))
        }
    }
}

private class GeminiQuotaExceeded : Exception()

private data class GeminiProgress(
    val fingerprint: String,
    val sourceLanguage: String,
    val sourceDisplay: String,
    val complete: Boolean,
    val lines: List<String>,
    val cues: List<SubtitleSyncCue>,
)

private fun readGeminiProgress(path: String): GeminiProgress? = runCatching {
    if (!GeminiTranslationFiles.exists(path) ||
        GeminiTranslationFiles.fileSize(path) > 20_000_000
    ) return null
    val data = JSONObject(GeminiTranslationFiles.readText(path) ?: return null)
    val rows = data.optJSONArray("lines") ?: return null
    val savedCues = data.optJSONArray("cues")
    val cues = List(savedCues?.length() ?: 0) { index ->
        val cue = checkNotNull(savedCues).optJSONArray(index) ?: error("Bad checkpoint cue")
        val start = cue.optLong(0)
        SubtitleSyncCue(
            start,
            if (cue.isNull(1)) start + 5_000L else cue.optLong(1),
            cue.optString(2),
        )
    }
    GeminiProgress(
        data.optString("fingerprint"), data.optString("language"), data.optString("display"),
        data.optBoolean("complete"), List(rows.length()) { rows.optString(it) }, cues,
    )
}.getOrNull()

@OptIn(ExperimentalForeignApi::class)
private fun geminiSha256Hex(value: String): String {
    // CC_SHA256 needs a non-null pointer; a single zero byte stands in for
    // the empty input (only used for internal fingerprints/file names).
    val input = value.encodeToByteArray().ifEmpty { byteArrayOf(0) }
    val output = UByteArray(CC_SHA256_DIGEST_LENGTH.toInt())
    CC_SHA256(input.refTo(0), input.size.toUInt(), output.refTo(0))
    return output.joinToString(separator = "") { byte ->
        byte.toString(16).padStart(2, '0')
    }
}

private fun geminiCueFingerprint(cues: List<SubtitleSyncCue>): String {
    val builder = StringBuilder()
    for (cue in cues) {
        builder.append(cue.startTimeMs).append(':').append(cue.endTimeMs)
            .append(':').append(cue.text.length).append(':').append(cue.text)
    }
    return geminiSha256Hex(builder.toString())
}

/** Arabic user-facing reason for a Gemini API failure (quota/key/model). */
internal fun geminiArabicError(status: Int, body: String): String {
    val providerMessage = runCatching {
        JSONObject(body).optJSONObject("error")?.optString("message")
    }.getOrNull()?.takeIf(String::isNotBlank)
    val providerStatus = runCatching {
        JSONObject(body).optJSONObject("error")?.optString("status")
    }.getOrNull().orEmpty()
    return when {
        status == 429 || providerStatus.contains("RESOURCE_EXHAUSTED", true) ||
            providerMessage?.contains("quota", true) == true ->
            "وصل مفتاح Gemini لحد الاستخدام (الكوتا) — انتظر تجديد الحد أو بدّل المفتاح من الإعدادات."
        status == 400 && providerMessage?.contains("API key", true) == true ->
            "مفتاح Gemini غير صالح — تأكد منه بإعدادات Gemini."
        status == 403 ->
            "Gemini رفض المفتاح (صلاحية/منطقة) — تأكد من المفتاح وإعداداته."
        status == 404 ->
            "موديل Gemini المختار غير متاح لهذا المفتاح — بدّل الموديل من الإعدادات."
        status >= 500 -> "خدمة Gemini بيها خلل مؤقت — جرّب بعد شوية."
        !providerMessage.isNullOrBlank() -> "رفضت خدمة Gemini الطلب: $providerMessage"
        else -> "تعذّرت ترجمة Gemini — رد غير متوقع من الخدمة."
    }
}
