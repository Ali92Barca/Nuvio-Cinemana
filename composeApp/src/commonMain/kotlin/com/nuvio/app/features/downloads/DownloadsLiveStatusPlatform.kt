package com.nuvio.app.features.downloads

internal expect object DownloadsLiveStatusPlatform {
    fun onItemsChanged(items: List<DownloadItem>)

    /**
     * Per-episode completion/failure system notification (series + episode).
     * Returns true when posted; false when notifications are off/denied, in
     * which case the caller still shows an in-app toast.
     */
    fun onEpisodeFinished(item: DownloadItem, success: Boolean, reason: String?): Boolean
}
