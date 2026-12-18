package com.nuvio.app.features.profiles

import com.nuvio.app.core.ui.NuvioToastController
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.profile_already_active
import org.jetbrains.compose.resources.getString

internal sealed interface RememberedStartup {
    data object None : RememberedStartup
    data class Enter(val profile: NuvioProfile) : RememberedStartup
    data class Unlock(val profile: NuvioProfile) : RememberedStartup
}

internal fun rememberedStartup(
    profiles: List<NuvioProfile>,
    rememberLastProfileEnabled: Boolean,
    hasEverSelectedProfile: Boolean,
    activeProfileIndex: Int,
): RememberedStartup {
    if (!rememberLastProfileEnabled || !hasEverSelectedProfile) return RememberedStartup.None
    val profile = profiles.find { it.profileIndex == activeProfileIndex } ?: return RememberedStartup.None
    return if (profile.pinEnabled) RememberedStartup.Unlock(profile) else RememberedStartup.Enter(profile)
}

/**
 * Which profile stays active after a sync/startup refresh. A profile the
 * user already selected is never replaced by the first profile just
 * because a refresh arrived without it (partial/transient server list);
 * selection only falls back when there was no prior selection, or the
 * selected profile is genuinely gone and no stale copy remains.
 */
internal fun resolveActiveProfile(
    profiles: List<NuvioProfile>,
    preservedIndex: Int,
    hasEverSelectedProfile: Boolean,
    previousActive: NuvioProfile?,
): NuvioProfile? {
    profiles.find { it.profileIndex == preservedIndex }?.let { return it }
    if (hasEverSelectedProfile) {
        previousActive?.takeIf { it.profileIndex == preservedIndex }?.let { return it }
        // Selected profile absent from a non-empty refresh and no stale
        // copy: it was deleted, so fall back to the first remaining.
        return profiles.firstOrNull()
    }
    return profiles.firstOrNull()
}

internal fun routeProfileSelection(
    profile: NuvioProfile,
    isEditMode: Boolean,
    activeProfileIndex: Int? = null,
    onEditProfile: (NuvioProfile) -> Unit,
    onActiveProfileSelected: (NuvioProfile) -> Unit,
    onPinRequired: (NuvioProfile) -> Unit,
    onProfileSelected: (NuvioProfile) -> Unit,
) {
    when {
        isEditMode -> onEditProfile(profile)
        profile.profileIndex == activeProfileIndex -> onActiveProfileSelected(profile)
        profile.pinEnabled -> onPinRequired(profile)
        else -> onProfileSelected(profile)
    }
}

internal suspend fun showAlreadyActiveProfileToast(profile: NuvioProfile) {
    NuvioToastController.show(getString(Res.string.profile_already_active, profile.name))
}
