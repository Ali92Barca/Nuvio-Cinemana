package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadResponseValidationTest {
    @Test fun rejectsSmallErrorDocumentsAndPlaylistsByMediaType() {
        assertTrue(isNonVideoDownloadResponse("text/html; charset=utf-8"))
        assertTrue(isNonVideoDownloadResponse("application/vnd.apple.mpegurl"))
        assertTrue(isNonVideoDownloadResponse("application/problem+json"))
        assertFalse(isNonVideoDownloadResponse("video/mp4"))
        assertFalse(isNonVideoDownloadResponse("application/octet-stream"))
    }

    @Test fun onlyAppendsAtTheExactResumeOffset() {
        assertTrue(matchesDownloadRange("bytes 100-199/200", 100))
        assertFalse(matchesDownloadRange("bytes 0-199/200", 100))
        assertFalse(matchesDownloadRange("bytes 100-200/200", 100))
        assertFalse(matchesDownloadRange(null, 100))
    }

    @Test fun rangeMustAgreeWithContentLengthAndExpectedSize() {
        assertTrue(isConsistentDownloadRange("bytes 100-199/200", 100, 100, 200))
        assertFalse(isConsistentDownloadRange("bytes 100-199/200", 100, 99, 200))
        assertFalse(isConsistentDownloadRange("bytes 100-199/200", 100, 100, 2_000_000_000))
        assertTrue(isConsistentDownloadRange("bytes 100-199/*", 100, null, null))
        assertFalse(isConsistentDownloadRange("bytes 100-199/100", 100, 100, null))
    }

    @Test fun rejectsPlaylistsAndErrorsByFinalName() {
        assertTrue(isNonVideoDownloadName("https://proxy.example/stream.m3u8?token=x", null))
        assertTrue(isNonVideoDownloadName("https://proxy.example/watch", "attachment; filename=\"error.json\""))
        assertFalse(isNonVideoDownloadName("https://proxy.example/movie.mkv?token=x", null))
        assertFalse(isNonVideoDownloadName("https://proxy.example/download/12345", null))
    }

    @Test fun rejectsMislabeledPlaylistAndErrorBodiesByPrefix() {
        assertTrue(isNonVideoDownloadPrefix("#EXTM3U\n#EXT-X-VERSION:3".encodeToByteArray()))
        assertTrue(isNonVideoDownloadPrefix("<!DOCTYPE html><html>error".encodeToByteArray()))
        assertTrue(isNonVideoDownloadPrefix("{\"error\":\"not found\"}".encodeToByteArray()))
        assertTrue(isNonVideoDownloadPrefix("<?xml version=\"1.0\"?><MPD></MPD>".encodeToByteArray()))
        assertFalse(isNonVideoDownloadPrefix(byteArrayOf(0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70)))
    }

    @Test fun tinyBodyNeverCompletesAgainstAdvertisedSize() {
        assertFalse(isCompleteDownloadSize(8_192, 8_192, 2_000_000_000))
        assertFalse(isCompleteDownloadSize(8_192, null, null))
        assertTrue(isCompleteDownloadSize(2_000_000_000, 2_000_000_000, 2_000_000_000))
        assertTrue(isCompleteDownloadSize(500_000_000, null, 500_400_000))
        assertFalse(isCompleteDownloadSize(499_000_000, 500_000_000, null))
        assertTrue(isCompleteDownloadSize(5_000_000, 5_000_000, null))
    }

    @Test fun subtitleBodiesAreSniffed() {
        assertTrue(isPlausibleSubtitleBytes("1\n00:00:01,000 --> 00:00:02,000\nHello".encodeToByteArray()))
        assertTrue(isPlausibleSubtitleBytes("WEBVTT\n\n00:01.000 --> 00:02.000\nHello".encodeToByteArray()))
        assertFalse(isPlausibleSubtitleBytes("<html>not found</html>".encodeToByteArray()))
        assertFalse(isPlausibleSubtitleBytes("{\"error\":1}".encodeToByteArray()))
        assertFalse(isPlausibleSubtitleBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2)))
    }
}
