package com.nuvio.app.features.downloads

import com.nuvio.app.core.deeplink.buildDownloadsDeepLinkUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.Foundation.NSLock
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter

// iOS counterpart of the Android WorkManager scheduling. iOS has no
// WorkManager equivalent that can run arbitrary code later, so:
//  - while the app is alive, an in-process timer fires at
//    nextAttemptAtEpochMs and calls EpisodeDownloadCoordinator.retryPending
//    exactly like the Android worker;
//  - a local notification is also scheduled for that moment, so if the app
//    was suspended/killed the user is told a download is waiting; tapping it
//    opens the app, DownloadsRepository reloads and re-schedules every
//    active search (past-due ones retry immediately via the timer below).
// notifyManualChoice mirrors the Android notification (same wording, same
// markPendingSourceSearchPrompted bookkeeping) via UNUserNotificationCenter.

internal actual object PendingDownloadSourceSearchPlatform {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val timers = mutableMapOf<String, Job>()
    private val timersLock = NSLock()

    actual fun schedule(search: PendingEpisodeDownload) {
        cancelTimer(search.id)
        val delayMs = (search.nextAttemptAtEpochMs - DownloadsClock.nowEpochMs())
            .coerceAtLeast(0L)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (delayMs > 0) delay(delayMs)
            try {
                EpisodeDownloadCoordinator.retryPending(search.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // retryPending records its own Arabic failure reason on the
                // pending entry; a timer failure must not crash the app.
            } finally {
                timersLock.lock()
                try {
                    timers.remove(search.id)
                } finally {
                    timersLock.unlock()
                }
            }
        }
        timersLock.lock()
        try {
            timers[search.id] = job
        } finally {
            timersLock.unlock()
        }
        job.start()
        // Only arm the wake-up notification for a future attempt; a past-due
        // search retries right away above and needs no alert.
        if (delayMs > 60_000L) {
            scheduleDueNotification(search, delayMs)
        } else {
            removeDueNotification(search.id)
        }
    }

    actual fun cancel(searchId: String) {
        cancelTimer(searchId)
        removeDueNotification(searchId)
    }

    actual fun notifyManualChoice(searches: List<PendingEpisodeDownload>) {
        if (searches.isEmpty()) return
        val count = searches.size
        val title = if (count == 1) {
            "A download needs a source"
        } else {
            "$count downloads need sources"
        }
        val message = if (count == 1) {
            "Choose a provider and quality to continue the pending episode."
        } else {
            "Choose providers and qualities for the pending episodes."
        }
        postNotification(
            identifier = MANUAL_CHOICE_IDENTIFIER,
            title = title,
            body = message,
            trigger = null,
        )
        DownloadsRepository.markPendingSourceSearchPrompted(
            searches.map(PendingEpisodeDownload::id),
        )
    }

    private fun scheduleDueNotification(search: PendingEpisodeDownload, delayMs: Long) {
        val episodeLabel = listOfNotNull(
            search.title.takeIf { it.isNotBlank() },
            search.seasonNumber?.let { season ->
                search.episodeNumber?.let { episode -> "S${season}E$episode" }
            },
        ).joinToString(" · ")
        postNotification(
            identifier = dueIdentifier(search.id),
            title = "A download needs a source",
            body = if (episodeLabel.isBlank()) {
                "Open Nuvio to continue the pending episode download."
            } else {
                "Open Nuvio to continue downloading $episodeLabel."
            },
            trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(
                timeInterval = delayMs / 1_000.0,
                repeats = false,
            ),
        )
    }

    private fun removeDueNotification(searchId: String) {
        UNUserNotificationCenter.currentNotificationCenter()
            .removePendingNotificationRequestsWithIdentifiers(listOf(dueIdentifier(searchId)))
    }

    private fun postNotification(
        identifier: String,
        title: String,
        body: String,
        trigger: UNTimeIntervalNotificationTrigger?,
    ) {
        val center = UNUserNotificationCenter.currentNotificationCenter()
        // Ask once if the user was never prompted (same options as the
        // episode-release notifications); if they decline, the request is
        // simply dropped by the system and in-app prompts still work.
        center.getNotificationSettingsWithCompletionHandler { settings ->
            if (settings?.authorizationStatus == UNAuthorizationStatusNotDetermined) {
                center.requestAuthorizationWithOptions(
                    options = UNAuthorizationOptionAlert or
                        UNAuthorizationOptionSound or UNAuthorizationOptionBadge,
                ) { _, _ -> }
            }
        }
        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setBody(body)
            setUserInfo(mapOf("deeplink" to buildDownloadsDeepLinkUrl()))
        }
        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = trigger,
        )
        center.addNotificationRequest(request) { _ -> }
    }

    private fun cancelTimer(searchId: String) {
        timersLock.lock()
        val job = try {
            timers.remove(searchId)
        } finally {
            timersLock.unlock()
        }
        job?.cancel()
    }

    private fun dueIdentifier(searchId: String): String =
        "pending_download_source_search_$searchId"

    private const val MANUAL_CHOICE_IDENTIFIER = "pending_download_manual_choice"
}
