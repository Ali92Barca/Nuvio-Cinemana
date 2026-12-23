package com.nuvio.app.features.updater

import com.nuvio.app.core.ui.NuvioToastController
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import kotlin.native.Platform

// iOS in-app update support. The common updater checks
// Ali92Barca/Nuvio-Cinemana-Releases (latest / beta channel) exactly like
// Android; this platform layer supplies persistence, the download itself
// (with progress, into Documents) and the hand-off. iOS cannot install an
// IPA in-app, so "install" presents the share sheet for the downloaded
// .ipa (Save to Files / send to a computer for signing) — never an
// automatic install.
//
// Known common-side gaps (outside this file, reported to the parent):
//  - AppFeaturePolicy.inAppUpdaterEnabled is still false on iOS, which
//    gates every updater entry point in common UI;
//  - AppUpdaterRepository.chooseBestApkAsset only picks .apk assets, so
//    the asset handed to downloadApk is an Android APK. downloadApk below
//    therefore resolves the .ipa of the *same* release tag instead
//    (Nuvio-Cinemana.ipa preferred), so the flow works end-to-end once the
//    policy flag is flipped, and fails with a clear Arabic reason when a
//    release has no iPhone build yet.

actual object AppUpdaterPlatform {
    actual val isSupported: Boolean = true
    actual val isDebugBuild: Boolean
        get() = Platform.isDebugBinary

    // No ABIs on iOS; the token documents the asset family we resolve.
    actual fun getSupportedAbis(): List<String> = listOf("ipa")

    actual fun getIgnoredTag(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(KEY_IGNORED_TAG)

    actual fun setIgnoredTag(tag: String?) {
        val defaults = NSUserDefaults.standardUserDefaults
        if (tag == null) {
            defaults.removeObjectForKey(KEY_IGNORED_TAG)
        } else {
            defaults.setObject(tag, forKey = KEY_IGNORED_TAG)
        }
    }

    actual fun getUpdateChannel(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(KEY_UPDATE_CHANNEL)

    actual fun setUpdateChannel(channel: String) {
        NSUserDefaults.standardUserDefaults.setObject(channel, forKey = KEY_UPDATE_CHANNEL)
    }

    actual fun deleteDownloadedApk(path: String) {
        NSFileManager.defaultManager.removeItemAtPath(path, null)
    }

    actual suspend fun downloadApk(
        assetUrl: String,
        assetName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Result<String> {
        return try {
            Result.success(downloadIpa(assetUrl, assetName, onProgress))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(
                IllegalStateException(
                    error.message?.takeIf { it.isNotBlank() }
                        ?: "تعذّر تنزيل تحديث iPhone — جرّب مرة ثانية.",
                ),
            )
        }
    }

    // There is no unknown-sources permission on iOS; returning true keeps
    // the common flow from showing the Android settings dialog and lets it
    // go straight to the share sheet.
    actual fun canRequestPackageInstalls(): Boolean = true

    actual fun openUnknownSourcesSettings() = Unit

    actual fun installDownloadedApk(path: String): Result<Unit> {
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
            return Result.failure(
                IllegalStateException("ملف التحديث غير موجود — نزّله مرة ثانية."),
            )
        }
        dispatch_async(dispatch_get_main_queue()) {
            val presenter = topViewController()
            if (presenter == null) {
                NuvioToastController.show(
                    "نزل ملف التحديث بمجلد Documents — افتحه من تطبيق الملفات ووقّعه للتثبيت.",
                )
            } else {
                val controller = UIActivityViewController(
                    activityItems = listOf(NSURL.fileURLWithPath(path)),
                    applicationActivities = null,
                )
                // iPad popover anchor, otherwise presentation crashes there.
                controller.popoverPresentationController?.sourceView = presenter.view
                presenter.presentViewController(controller, animated = true, completion = null)
                NuvioToastController.show(
                    "نزل التحديث — احفظه بالملفات ووقّعه ثم ثبّته يدوياً.",
                )
            }
        }
        return Result.success(Unit)
    }

    actual fun getLastAutoCheckMs(): Long =
        NSUserDefaults.standardUserDefaults.integerForKey(KEY_LAST_AUTO_CHECK_MS)

    actual fun setLastAutoCheckMs(value: Long) {
        NSUserDefaults.standardUserDefaults.setInteger(value, forKey = KEY_LAST_AUTO_CHECK_MS)
    }

    private const val KEY_IGNORED_TAG = "app_updater_ignored_tag"
    private const val KEY_UPDATE_CHANNEL = "app_updater_update_channel"
    private const val KEY_LAST_AUTO_CHECK_MS = "app_updater_last_auto_check_ms"
    private const val PREFERRED_IPA_NAME = "Nuvio-Cinemana.ipa"
    private const val RELEASES_REPO = "Ali92Barca/Nuvio-Cinemana-Releases"

    private val http = HttpClient(Darwin) {
        followRedirects = true
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 30_000
            // IPA downloads are large; only the socket inactivity is bounded.
            socketTimeoutMillis = 60_000
            requestTimeoutMillis = 30 * 60_000
        }
    }

    private suspend fun downloadIpa(
        assetUrl: String,
        assetName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): String {
        val documents = NSHomeDirectory().trimEnd('/') + "/Documents"
        NSFileManager.defaultManager.createDirectoryAtPath(documents, true, null, null)

        if (assetName.endsWith(".ipa", ignoreCase = true)) {
            return downloadToFile(assetUrl, "$documents/${safeFileName(assetName)}", onProgress)
                ?: error("تعذّر تنزيل تحديث iPhone من GitHub — جرّب مرة ثانية.")
        }

        // The common selector handed us an Android asset; resolve the IPA
        // of the same release. Preferred stable name first…
        val tag = releaseTagFromAssetUrl(assetUrl)
        val sameTagIpaUrl = assetUrl.substringBeforeLast('/', "") + "/" + PREFERRED_IPA_NAME
        if (sameTagIpaUrl.startsWith("https://")) {
            downloadToFile(sameTagIpaUrl, "$documents/$PREFERRED_IPA_NAME", onProgress)
                ?.let { return it }
        }
        // …then ask the GitHub API what .ipa assets that tag actually has.
        if (tag != null) {
            val ipa = findIpaAsset(tag)
            if (ipa != null) {
                return downloadToFile(ipa.first, "$documents/${safeFileName(ipa.second)}", onProgress)
                    ?: error("تعذّر تنزيل تحديث iPhone من GitHub — جرّب مرة ثانية.")
            }
        }
        error("هذه النسخة ما بيها ملف iPhone ‏(IPA)‏ بعد — التحديث متوفر للأندرويد فقط حالياً.")
    }

    /** Returns the downloaded path, or null on HTTP 404 (asset absent). */
    @OptIn(ExperimentalForeignApi::class)
    private suspend fun downloadToFile(
        url: String,
        destinationPath: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): String? {
        val partPath = "$destinationPath.part"
        NSFileManager.defaultManager.removeItemAtPath(partPath, null)
        var downloaded = 0L
        try {
            val completed = http.prepareGet(url) {
                header("User-Agent", "NuvioMobile")
            }.execute { response ->
                when {
                    response.status.value == 404 -> return@execute false
                    response.status.value !in 200..299 ->
                        error("تعذّر تنزيل التحديث (HTTP ${response.status.value}) — جرّب مرة ثانية.")
                }
                val totalBytes = response.contentLength()
                val channel = response.bodyAsChannel()
                val file = fopen(partPath, "wb")
                    ?: error("تعذّر إنشاء ملف التحديث بمجلد Documents.")
                try {
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = channel.readAvailable(buffer, 0, buffer.size)
                        if (read <= 0) break
                        val written = buffer.usePinned { pinned ->
                            fwrite(pinned.addressOf(0), 1.convert(), read.convert(), file)
                        }
                        check(written.toLong() == read.toLong()) {
                            "تعذّرت كتابة ملف التحديث — تأكد من مساحة التخزين."
                        }
                        downloaded += read
                        onProgress(downloaded, totalBytes)
                    }
                } finally {
                    fclose(file)
                }
                true
            }
            if (!completed) {
                NSFileManager.defaultManager.removeItemAtPath(partPath, null)
                return null
            }
            check(downloaded > 0L) { "ملف التحديث المنزّل فارغ — جرّب مرة ثانية." }
            NSFileManager.defaultManager.removeItemAtPath(destinationPath, null)
            check(
                NSFileManager.defaultManager.moveItemAtPath(partPath, destinationPath, null),
            ) { "تعذّر حفظ ملف التحديث بمجلد Documents." }
            return destinationPath
        } catch (error: Exception) {
            NSFileManager.defaultManager.removeItemAtPath(partPath, null)
            throw error
        }
    }

    /** (downloadUrl, assetName) of the tag's IPA asset, preferred name first. */
    private suspend fun findIpaAsset(tag: String): Pair<String, String>? {
        val response = http.get(
            "https://api.github.com/repos/$RELEASES_REPO/releases/tags/$tag",
        ) {
            header("Accept", "application/vnd.github+json")
            header("User-Agent", "NuvioMobile")
        }
        if (response.status.value !in 200..299) return null
        val assets = JSONObject(response.body<String>()).optJSONArray("assets") ?: return null
        var fallback: Pair<String, String>? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            val url = asset.optString("browser_download_url")
            if (!name.endsWith(".ipa", ignoreCase = true) || url.isBlank()) continue
            if (name.equals(PREFERRED_IPA_NAME, ignoreCase = true)) return url to name
            if (fallback == null) fallback = url to name
        }
        return fallback
    }

    private fun releaseTagFromAssetUrl(assetUrl: String): String? {
        val marker = "/releases/download/"
        val start = assetUrl.indexOf(marker)
        if (start < 0) return null
        return assetUrl.substring(start + marker.length)
            .substringBefore('/')
            .takeIf { it.isNotBlank() }
    }

    private fun safeFileName(name: String): String =
        name.substringAfterLast('/').filter { it.isLetterOrDigit() || it in "._-" }
            .ifBlank { PREFERRED_IPA_NAME }

    private fun topViewController(): UIViewController? {
        var controller = UIApplication.sharedApplication.keyWindow?.rootViewController
        while (controller?.presentedViewController != null) {
            controller = controller.presentedViewController
        }
        return controller
    }
}
