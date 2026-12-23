package com.nuvio.app.features.trakt

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object TraktSettingsStorage {
    private const val preferencesName = "nuvio_trakt_settings"
    private const val payloadKey = "trakt_settings_payload"
    private const val pendingWatchProgressSourceKey = "pending_watch_progress_source"
    private const val customClientIdKey = "trakt_custom_client_id"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey), null)

    actual fun savePayload(payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey), payload)
            ?.apply()
    }

    actual fun loadPendingWatchProgressSourcePayload(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(pendingWatchProgressSourceKey, profileId), null)

    actual fun savePendingWatchProgressSourcePayload(profileId: Int, payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(pendingWatchProgressSourceKey, profileId), payload)
            ?.commit()
    }

    actual fun clearPendingWatchProgressSourcePayload(profileId: Int) {
        preferences
            ?.edit()
            ?.remove(ProfileScopedKey.of(pendingWatchProgressSourceKey, profileId))
            ?.apply()
    }

    // Device-local only: never synced, never leaves this phone.
    actual fun loadCustomClientId(): String? =
        preferences?.getString(customClientIdKey, null)

    actual fun saveCustomClientId(value: String?) {
        val editor = preferences?.edit() ?: return
        if (value.isNullOrBlank()) editor.remove(customClientIdKey)
        else editor.putString(customClientIdKey, value)
        editor.apply()
    }
}
