package com.nuvio.app.features.downloads

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual class DownloadSubtitleStorage actual constructor(localVideoUri: String) {
    private val videoPath = requireNotNull(NSURL(string = localVideoUri).path)
    private val directory = videoPath.substringBeforeLast('/', "")
    private val legacyDirectory = "$videoPath.subtitles"

    actual fun videoBaseName(): String =
        videoPath.substringAfterLast('/').substringBeforeLast('.').ifBlank { "download" }

    actual fun read(fileName: String): String? =
        NSString.stringWithContentsOfFile(path(fileName), NSUTF8StringEncoding, null)

    actual fun readLegacyManifest(): String? =
        NSString.stringWithContentsOfFile(
            "$legacyDirectory/manifest.json",
            NSUTF8StringEncoding,
            null,
        )

    actual fun write(fileName: String, text: String) {
        check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
        check(NSString.create(string = text).writeToFile(path(fileName), true, NSUTF8StringEncoding, null))
    }

    actual fun localFileUri(fileName: String): String? =
        listOf(path(fileName), "$legacyDirectory/$fileName")
            .firstOrNull { NSFileManager.defaultManager.fileExistsAtPath(it) }
            ?.let { NSURL.fileURLWithPath(it).absoluteString }

    actual fun listSiblingFileNames(): List<String> =
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(directory, null)
            ?.mapNotNull { it as? String }
            .orEmpty()

    actual fun remove() {
        val baseName = videoBaseName()
        listSiblingFileNames()
            .filter { it.startsWith("$baseName.") }
            .forEach { NSFileManager.defaultManager.removeItemAtPath(path(it), null) }
        NSFileManager.defaultManager.removeItemAtPath(legacyDirectory, null)
    }

    private fun path(fileName: String): String {
        require(fileName.isNotBlank() && '/' !in fileName && fileName != "." && fileName != "..")
        return "$directory/$fileName"
    }
}
