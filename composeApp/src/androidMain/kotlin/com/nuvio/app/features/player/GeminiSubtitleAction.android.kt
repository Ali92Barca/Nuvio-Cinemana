package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

import android.net.Uri
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.addons.httpGetBytesWithHeaders
import com.nuvio.app.features.addons.httpPostJsonWithHeaders
import com.nuvio.app.features.ai.AiAssistantSettingsRepository
import com.nuvio.app.features.settings.GeminiTranslationPreferences
import java.io.File
import java.security.MessageDigest
import android.util.AtomicFile
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun GeminiSubtitleAction(runtime: PlayerScreenRuntime, modifier: Modifier) {
    val videoId = runtime.activeVideoId ?: return
    val context = LocalContext.current.applicationContext
    val translationPreferences = remember(context) { GeminiTranslationPreferences(context) }
    val language = translationPreferences.language
    val translationFile = remember(runtime.profileId, runtime.parentMetaId, videoId, language.code) {
        val identity = "${runtime.parentMetaId}\n$videoId"
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
        val name = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        AtomicFile(File(context.filesDir, "gemini-subtitles/${runtime.profileId}/$name.${language.code}.srt"))
    }
    val checkpoint = remember(translationFile) { AtomicFile(File(translationFile.baseFile.path + ".progress.json")) }
    val uri = remember(translationFile) { Uri.fromFile(translationFile.baseFile).toString() }
    val translatedOption = remember(uri, language.code) {
        AddonSubtitle(uri, uri, language.code, "${language.label} · Gemini", "Gemini")
    }
    LaunchedEffect(translationFile) {
        val existing = withContext(Dispatchers.IO) { translationFile.baseFile.isFile && translationFile.baseFile.length() > 0 }
        if (existing && runtime.activeVideoId == videoId) runtime.geminiSubtitle = videoId to translatedOption
    }

    val selected = runtime.selectedAddonSubtitle
    val source = selected?.takeIf(AddonSubtitle::isGeminiTextSource)
    val loading = runtime.geminiTranslationRunning
    fun showTranslation(attach: Boolean) {
        if (runtime.activeVideoId != videoId) return
        runtime.geminiSubtitle = videoId to translatedOption
        if (attach && runtime.selectedAddonSubtitleId == translatedOption.selectionKey) {
            runtime.playerController?.setSubtitleUri(uri)
        }
    }

    fun startTranslation(requestedSource: AddonSubtitle?, resumeSelectedTrack: Boolean) {
        if (runtime.geminiTranslationRunning) return
        runtime.geminiTranslationRunning = true
        runtime.scope.launch {
            try {
                val previous = withContext(Dispatchers.IO) { if (translationFile.baseFile.isFile) readGeminiProgress(checkpoint) else null }
                if (resumeSelectedTrack && (previous == null || previous.complete)) return@launch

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
                                context.contentResolver.openInputStream(Uri.parse(candidate.url))?.use { input ->
                                    val data = ByteArray(2_000_001)
                                    var count = 0
                                    while (count < data.size) {
                                        val read = input.read(data, count, data.size - count)
                                        if (read <= 0) break
                                        count += read
                                    }
                                    require(count <= 2_000_000)
                                    data.copyOf(count)
                                } ?: error("Subtitle file unavailable")
                            }
                        } else {
                            httpGetBytesWithHeaders(candidate.url, maxResponseBodyBytes = 2_000_000)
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
                val chosen = origin ?: return@launch
                if (runtime.activeVideoId != videoId) return@launch
                val matching = previous?.takeIf { it.fingerprint == digest && it.lines.size <= cues.size }
                if (matching?.complete == true && translationFile.baseFile.isFile) {
                    showTranslation(attach = true)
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
                                    put(JSONArray().put(cue.startTimeMs).put(cue.endTimeMs ?: JSONObject.NULL).put(cue.text))
                                }
                            })
                            .put("complete", complete)
                            .put("lines", JSONArray(lines))
                            .toString()
                        withContext(Dispatchers.IO) {
                            translationFile.writeGeminiText(partialSrt)
                            checkpoint.writeGeminiText(payload)
                        }
                        batches++
                        showTranslation(attach = batches == 1 || batches % 4 == 0 || complete)
                    },
                ) { payload ->
                    if (runtime.activeVideoId != videoId) throw CancellationException("Playback item changed")
                    if (!withContext(Dispatchers.IO) { translationPreferences.reserve() }) throw GeminiQuotaExceeded()
                    httpPostJsonWithHeaders(
                        "https://generativelanguage.googleapis.com/v1beta/models/${config.geminiModel}:generateContent",
                        payload, mapOf("x-goog-api-key" to config.geminiApiKey),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GeminiQuotaExceeded) {
                NuvioToastController.show(getString(Res.string.gemini_subtitle_daily_limit_reached))
            } catch (_: Exception) {
                NuvioToastController.show(getString(Res.string.gemini_subtitle_failed))
            } finally {
                runtime.geminiTranslationRunning = false
            }
        }
    }

    val requested = runtime.geminiRequestedSubtitle
    LaunchedEffect(requested, videoId, selected?.selectionKey, loading) {
        if (!loading && requested != null && requested.first == videoId && requested.second == selected?.selectionKey) {
            runtime.geminiRequestedSubtitle = null
            startTranslation(source, resumeSelectedTrack = selected?.selectionKey == translatedOption.selectionKey)
        }
    }
    val embeddedFile = remember(translationFile) {
        AtomicFile(File(translationFile.baseFile.path.removeSuffix(".srt") + ".embedded.srt"))
    }
    val embeddedUri = remember(embeddedFile) { Uri.fromFile(embeddedFile.baseFile).toString() }
    val embeddedOption = remember(embeddedUri, language.code) {
        AddonSubtitle(embeddedUri, embeddedUri, language.code, "${language.label} · AI (مدمجة)", "Gemini")
    }
    LaunchedEffect(embeddedFile) {
        val existing = withContext(Dispatchers.IO) { embeddedFile.baseFile.isFile && embeddedFile.baseFile.length() > 0 }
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
            runCatching { PlayerSubtitleCueParser.parse(embeddedFile.baseFile.readText(), embeddedUri) }
                .getOrDefault(emptyList()).associateByTo(sortedMapOf()) { it.startTimeMs }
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
                            val cues = recorded.values.toList()
                            embeddedFile.writeGeminiText(renderTranslatedSrt(cues, cues.map { it.text }))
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
        } finally {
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

private fun readGeminiProgress(file: AtomicFile): GeminiProgress? = runCatching {
    if (!file.baseFile.isFile || file.baseFile.length() > 20_000_000) return null
    val data = JSONObject(file.openRead().bufferedReader().use { it.readText() })
    val rows = data.getJSONArray("lines")
    val savedCues = data.optJSONArray("cues")
    val cues = List(savedCues?.length() ?: 0) { index ->
        val cue = checkNotNull(savedCues).getJSONArray(index)
        SubtitleSyncCue(cue.getLong(0), if (cue.isNull(1)) cue.getLong(0) + 5_000L else cue.getLong(1), cue.getString(2))
    }
    GeminiProgress(
        data.getString("fingerprint"), data.getString("language"), data.getString("display"),
        data.getBoolean("complete"), List(rows.length()) { rows.getString(it) }, cues,
    )
}.getOrNull()

private fun AtomicFile.writeGeminiText(text: String) {
    val output = startWrite()
    try {
        output.write(text.encodeToByteArray())
        finishWrite(output)
    } catch (error: Exception) {
        failWrite(output)
        throw error
    }
}

private fun geminiCueFingerprint(cues: List<SubtitleSyncCue>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (cue in cues) {
        digest.update("${cue.startTimeMs}:${cue.endTimeMs}:${cue.text.length}:".encodeToByteArray())
        digest.update(cue.text.encodeToByteArray())
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}