package com.nuvio.app.features.player

internal val PlayerScreenRuntime.subtitleStyle: SubtitleStyleState
    get() = playerSettingsUiState.subtitleStyle

internal val PlayerScreenRuntime.isAssSubtitleStyleActive: Boolean
    get() {
        if (playerController?.rendersAssNatively != true) return false
        if (useCustomSubtitles) return selectedAddonSubtitle?.formatBadge == SubtitleFormatBadge.ASS
        return subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }?.formatBadge == SubtitleFormatBadge.ASS
    }

internal val PlayerScreenRuntime.activeSubtitleStyle: SubtitleStyleState
    get() = if (isAssSubtitleStyleActive) playerSettingsUiState.assSubtitleStyle else subtitleStyle

internal val PlayerScreenRuntime.activeAddonSubtitleType: String
    get() = contentType ?: parentMetaType

internal val PlayerScreenRuntime.addonSubtitleFetchKey: String?
    get() = buildAddonSubtitleFetchKey(
        addons = addonsUiState.addons,
        type = activeAddonSubtitleType,
        videoId = activeVideoId,
    )

internal val PlayerScreenRuntime.visibleAddonSubtitles: List<AddonSubtitle>
    get() {
        val filtered = filterAddonSubtitlesForSettings(
            subtitles = addonSubtitles,
            settings = playerSettingsUiState,
        )
        val selectedId = selectedAddonSubtitleId
        val withSelected = when {
            selectedId == null -> filtered
            filtered.any { it.matchesSelection(selectedId) } -> filtered
            else -> addonSubtitles.findSelectedAddon(selectedId)
                ?.let { selectedSub -> listOf(selectedSub) + filtered }
                ?: filtered
        }
        // Cinemana/CEE subtitles are always pinned to the beginning of the
        // list; pinning is display order only and does not make them the
        // automatic choice for external sources (see SubtitleSourceOrdering).
        return orderAddonSubtitlesForDisplay(withSelected)
    }

/**
 * Kind of the playing source for automatic subtitle selection. The source
 * manifest's id prefixes are included when the installed add-on can be
 * matched by manifest id, so an IPTV add-on with an unrecognizable name/id
 * is still caught by its Xtream/GhostVod prefixes (see classifySubtitleSource).
 */
internal val PlayerScreenRuntime.subtitleSourceKind: SubtitleSourceKind
    get() {
        val manifestId = normalizeSubtitleProviderAddonId(activeProviderAddonId)
        val prefixes = if (manifestId == null) {
            emptyList()
        } else {
            addonsUiState.addons
                .mapNotNull { it.manifest }
                .filter { it.id == manifestId }
                .flatMap { manifest ->
                    manifest.idPrefixes + manifest.resources.flatMap { it.idPrefixes }
                }
        }
        return classifySubtitleSource(
            providerAddonId = activeProviderAddonId,
            providerName = activeProviderName,
            videoId = activeVideoId,
            parentMetaId = parentMetaId,
            manifestIdPrefixes = prefixes,
        )
    }

internal val PlayerScreenRuntime.selectedAddonSubtitle: AddonSubtitle?
    get() {
        val selectedId = selectedAddonSubtitleId ?: return null
        return (addonSubtitles + listOfNotNull(currentGeminiSubtitle, currentGeminiEmbeddedSubtitle))
            .findSelectedAddon(selectedId)
            ?: visibleAddonSubtitles.findSelectedAddon(selectedId)
    }

internal fun PlayerScreenRuntime.updateTrackPreference(
    update: (PersistedPlayerTrackPreference) -> PersistedPlayerTrackPreference,
) {
    if (parentMetaId.isBlank()) return
    val current = PlayerTrackPreferenceStorage.load(parentMetaId) ?: PersistedPlayerTrackPreference()
    PlayerTrackPreferenceStorage.save(parentMetaId, update(current))
}

internal fun PlayerScreenRuntime.persistAudioPreference(track: AudioTrack?) {
    isUserExplicitAudioSelection = true
    preferredAudioSelectionApplied = true
    updateTrackPreference { current ->
        current.copy(
            audioLanguage = track?.language,
            audioName = track?.label,
            audioTrackId = track?.id,
        )
    }
}

internal fun PlayerScreenRuntime.persistInternalSubtitlePreference(track: SubtitleTrack?) {
    updateTrackPreference { current ->
        current.copy(
            subtitleType = if (track == null) {
                PersistedSubtitleSelectionType.DISABLED
            } else {
                PersistedSubtitleSelectionType.INTERNAL
            },
            subtitleLanguage = track?.language,
            subtitleName = track?.label,
            subtitleTrackId = track?.id,
            subtitleIsForced = track?.isForced,
            addonSubtitleId = null,
            addonSubtitleUrl = null,
            addonSubtitleAddonName = null,
        )
    }
}

internal fun PlayerScreenRuntime.persistAddonSubtitlePreference(subtitle: AddonSubtitle) {
    updateTrackPreference { current ->
        current.copy(
            subtitleType = PersistedSubtitleSelectionType.ADDON,
            subtitleLanguage = subtitle.language,
            subtitleName = subtitle.display,
            subtitleTrackId = null,
            addonSubtitleId = subtitle.id,
            addonSubtitleUrl = subtitle.url,
            addonSubtitleAddonName = subtitle.addonName,
            subtitleIsForced = null,
        )
    }
}

internal fun PlayerScreenRuntime.restorePersistedTrackPreferenceIfNeeded(): Boolean {
    if (trackPreferenceRestoreApplied) return true
    // A pending carry-over describes the selection playing right now; it wins over the stored
    // preference (same ordering as NuvioTV).
    if (pendingEngineSwitchTrackPreference?.sourceIdentity == activePlaybackIdentity) return true
    val preference = PlayerTrackPreferenceStorage.load(parentMetaId)
    if (preference == null) {
        trackPreferenceRestoreApplied = true
        return true
    }

    restorePersistedAudioPreference(preference)

    when (preference.subtitleType) {
        PersistedSubtitleSelectionType.DISABLED -> {
            playerController?.selectSubtitleTrack(-1)
            selectedSubtitleIndex = -1
            selectedAddonSubtitleId = null
            useCustomSubtitles = false
            preferredSubtitleSelectionApplied = true
            isUserExplicitSubtitleSelection = true
        }
        PersistedSubtitleSelectionType.INTERNAL -> {
            if (subtitleTracks.isNotEmpty()) {
                val restoredSubtitleIndex = findPersistedSubtitleTrackIndex(subtitleTracks, preference)
                if (restoredSubtitleIndex >= 0) {
                    if (useCustomSubtitles) {
                        playerController?.clearExternalSubtitleAndSelect(restoredSubtitleIndex)
                    } else {
                        playerController?.selectSubtitleTrack(restoredSubtitleIndex)
                    }
                    selectedSubtitleIndex = restoredSubtitleIndex
                    selectedAddonSubtitleId = null
                    useCustomSubtitles = false
                    preferredSubtitleSelectionApplied = true
                    isUserExplicitSubtitleSelection = true
                }
            }
        }
        PersistedSubtitleSelectionType.ADDON -> {
            if (!isUserExplicitSubtitleSelection) {
                val fetchKey = addonSubtitleFetchKey.takeUnless {
                    activeSourceUrl.startsWith("file:") && externalSubtitles.isNotEmpty()
                }
                if (fetchKey != null && autoFetchedAddonSubtitlesForKey != fetchKey) return false

                val subtitle = findPersistedAddonSubtitle(addonSubtitles, preference)
                val canRestoreWhileLoading = subtitle != null && (
                    subtitle.url == preference.addonSubtitleUrl ||
                        preference.addonSubtitleAddonName.isNullOrBlank() ||
                        subtitle.addonName.equals(preference.addonSubtitleAddonName, ignoreCase = true)
                    )
                if (isLoadingAddonSubtitles && !canRestoreWhileLoading) return false
                if (subtitle != null) {
                    selectedAddonSubtitleId = subtitle.selectionKey
                    selectedSubtitleIndex = -1
                    useCustomSubtitles = true
                    if (!maybeAutoSyncRestoredSubtitleAtStart(subtitle.url)) { // AutoSync hook
                        playerController?.setSubtitleUri(subtitle.url)
                    }
                    preferredSubtitleSelectionApplied = true
                    isUserExplicitSubtitleSelection = true
                }
            }
        }
    }

    trackPreferenceRestoreApplied = audioTracks.isNotEmpty() ||
        (preference.audioTrackId.isNullOrBlank() && preference.audioLanguage.isNullOrBlank() &&
            preference.audioName.isNullOrBlank())
    return true
}

internal fun PlayerScreenRuntime.refreshTracks() {
    val ctrl = playerController ?: return
    val previousAudioIndex = selectedAudioIndex
    audioTracks = ctrl.getAudioTracks()
    subtitleTracks = ctrl.getSubtitleTracks()
    val selectedAudio = audioTracks.firstOrNull { it.isSelected }
    if (selectedAudio != null) selectedAudioIndex = selectedAudio.index
    val selectedSub = subtitleTracks.firstOrNull { it.isSelected }
    if (selectedSub != null && !useCustomSubtitles) selectedSubtitleIndex = selectedSub.index
    if (!playbackSnapshot.isLoading) {
        hasScannedTextTracksOnce = true
    }

    if (selectedAudioIndex != previousAudioIndex && !isUserExplicitSubtitleSelection) {
        preferredSubtitleSelectionApplied = false
    }

    val subtitlePreferenceReady = restorePersistedTrackPreferenceIfNeeded()

    val preferredAudioTargets = preferredAudioLanguageTargets

    applyPreferredAudioTrack(preferredAudioTargets)

    if (subtitlePreferenceReady && (preferredAudioSelectionApplied || audioTracks.isEmpty())) {
        tryAutoSelectPreferredSubtitleFromAvailableTracks(preferredAudioTargets)
    }

    // The engine may have just switched: restore the selection captured before the switch.
    applyPendingEngineSwitchTrackPreference()
}

private fun PlayerScreenRuntime.tryAutoSelectPreferredSubtitleFromAvailableTracks(
    preferredAudioTargets: List<String>,
) {
    // A manual pick (including one restored from the track preference, which
    // sets this flag) always stays; automatic selection never replaces it.
    if (isUserExplicitSubtitleSelection) return

    val sourceKind = subtitleSourceKind
    val isIptvSource = sourceKind == SubtitleSourceKind.IPTV
    if (isIptvSource && selectedAddonSubtitleId != null) {
        // IPTV add-on video starts with no external subtitle selected. The
        // selection here is not manual (guard above), so clear it and fall
        // through to embedded-only selection below.
        disableAutomaticSubtitleSelection()
    }

    val preferredSubtitleLanguage = normalizeLanguageCode(
        playerSettingsUiState.preferredSubtitleLanguage,
    )
    val preferredSubtitleTargets = if (
        preferredSubtitleLanguage == SubtitleLanguageOption.NONE ||
        preferredSubtitleLanguage == SubtitleLanguageOption.FORCED
    ) {
        emptyList()
    } else {
        resolvePreferredSubtitleLanguageTargets(
            preferredSubtitleLanguage = playerSettingsUiState.preferredSubtitleLanguage,
            secondaryPreferredSubtitleLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
            deviceLanguages = DeviceLanguagePreferences.preferredLanguageCodes(),
        )
    }
    // Source-matched bundled subtitle always auto-selects (basic and
    // Enhanced selector styles alike): a CEE video picks the CEE subtitle, a
    // Cinemana video picks the Cinemana subtitle, preserving language tiers.
    // This runs even when the preferred-subtitle setting is None, which
    // previously left bundled sources with no subtitle selected.
    if (!subtitleStyle.useForcedSubtitles && isBundledSubtitleSource(activeProviderAddonId)) {
        val sourceMatch = sourceMatchedBundledSubtitle(
            subtitles = addonSubtitles,
            sourceProviderAddonId = activeProviderAddonId,
            targets = bundledSourceSubtitleTargets(
                preferredTargets = preferredSubtitleTargets,
                deviceLanguages = DeviceLanguagePreferences.preferredLanguageCodes(),
            ),
        )
        if (sourceMatch != null) {
            if (selectedAddonSubtitleId != sourceMatch.selectionKey) {
                selectedAddonSubtitleId = sourceMatch.selectionKey
                selectedSubtitleIndex = -1
                useCustomSubtitles = true
                if (!maybeAutoSyncPreferredSubtitleAtStart(sourceMatch)) { // AutoSync hook
                    playerController?.setSubtitleUri(sourceMatch.url)
                }
            }
            preferredSubtitleSelectionApplied = true
            return
        }
        if (isLoadingAddonSubtitles) {
            // Bundled subtitle may still be arriving; do not settle on none
            // or on a lower-tier choice yet.
            return
        }
    }
    if (preferredSubtitleSelectionApplied) {
        // Addon subtitles can arrive after the first pass settled on a lower-ranked language or on none;
        // run the selection again when one ranks higher than the current choice.
        fun targetRank(language: String?): Int {
            if (language == null) return Int.MAX_VALUE
            val rank = preferredSubtitleTargets.indexOfFirst { target ->
                SubtitleLanguageMatching.matchesLanguageCode(language, target)
            }
            return if (rank >= 0) rank else Int.MAX_VALUE
        }
        val currentSelectedLang = when {
            selectedAddonSubtitle != null -> selectedAddonSubtitle?.language
            selectedSubtitleIndex >= 0 -> subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }?.language
            else -> null
        }
        val currentRank = targetRank(currentSelectedLang)
        // Provider-aware score: language tier first, then the source-aware
        // provider order; for a non-bundled source the pinned Cinemana/CEE
        // subtitles score as a last resort after every language tier, so a
        // later external subtitle can still replace them (and vice versa
        // never downgrades an external/embedded choice to a bundled one).
        val tierOrder = autoSubtitleTierOrder(activeProviderAddonId)
        val bundledSource = normalizeSubtitleProviderAddonId(activeProviderAddonId) in
            setOf(CINEMANA_SUBTITLE_ADDON_ID, CEE_SUBTITLE_ADDON_ID)
        fun addonScore(subtitle: AddonSubtitle): Int {
            // IPTV: an add-on subtitle never upgrades the automatic choice.
            if (isIptvSource) return Int.MAX_VALUE
            val rank = targetRank(subtitle.language)
            if (rank == Int.MAX_VALUE) return Int.MAX_VALUE
            val lastResort = if (!bundledSource &&
                subtitle.providerTier != SubtitleProviderTier.EXTERNAL
            ) {
                1_000
            } else {
                0
            }
            return lastResort + rank * 10 + tierOrder.indexOf(subtitle.providerTier)
        }
        val currentScore = when {
            selectedAddonSubtitle != null -> addonScore(selectedAddonSubtitle!!)
            currentRank == Int.MAX_VALUE -> Int.MAX_VALUE
            else -> currentRank * 10 - 1 // embedded wins inside its language tier
        }
        val bestAddonScore = addonSubtitles
            .filter { !subtitleStyle.useForcedSubtitles || !addonSubtitleIsForced(it) }
            .minOfOrNull { addonScore(it) } ?: Int.MAX_VALUE
        if (bestAddonScore >= currentScore) {
            // IPTV settled on none/a lower tier before its embedded tracks
            // were scanned: still allow a better embedded track to win.
            val betterEmbeddedAvailable = isIptvSource &&
                preferredSubtitleTargets.withIndex().any { (rank, target) ->
                    rank < currentRank && subtitleTracks.any { track ->
                        track.isForced == subtitleStyle.useForcedSubtitles &&
                            subtitleTrackMatchesLanguage(track, target)
                    }
                }
            if (!betterEmbeddedAvailable) return
        }
        // Wait for the full addon list unless it already holds a primary-language subtitle.
        if (isLoadingAddonSubtitles && bestAddonScore > 9 && !isIptvSource) return
    }

    val selectedAudioTrack = audioTracks.firstOrNull { track -> track.index == selectedAudioIndex }
        ?: audioTracks.firstOrNull { it.isSelected }
    val selectionPlan = resolveSubtitleAutoSelectionPlan(
        selectedAudioTrack = selectedAudioTrack,
        preferredAudioTargets = preferredAudioTargets,
        preferredSubtitleTargets = preferredSubtitleTargets,
        useForcedSubtitles = subtitleStyle.useForcedSubtitles,
    )
    if (selectionPlan == null) {
        disableAutomaticSubtitleSelection()
        return
    }
    if (selectionPlan.targets.isEmpty()) {
        disableAutomaticSubtitleSelection()
        preferredSubtitleSelectionApplied = true
        return
    }

    val internalIndex = findPreferredSubtitleTrackIndex(
        tracks = subtitleTracks,
        targets = selectionPlan.targets,
        mode = selectionPlan.mode,
        selectedAudioTrack = selectedAudioTrack,
    )
    if (internalIndex >= 0 && hasScannedTextTracksOnce) {
        val matchedTrack = subtitleTracks[internalIndex]
        val trackVariant = SubtitleLanguageMatching.detectTrackLanguageVariant(
            language = matchedTrack.language,
            name = matchedTrack.label,
            trackId = matchedTrack.id,
        )
        val matchedTargetPosition = selectionPlan.targets.indexOfFirst { target ->
            val normalizedTarget = SubtitleLanguageMatching.normalizeLanguageCode(target)
            trackVariant == normalizedTarget ||
                SubtitleLanguageMatching.matchesLanguageCode(trackVariant, target)
        }
        if (matchedTargetPosition > 0 && isLoadingAddonSubtitles && !isIptvSource) {
            return
        }
        if (matchedTargetPosition > 0 && (!isLoadingAddonSubtitles || isIptvSource)) {
            // Language-tier + source-aware provider policy: a primary
            // external add-on subtitle beats this secondary embedded track,
            // but a pinned bundled subtitle is only a last resort and does
            // not (see SubtitleSourceOrdering).
            val primaryAddonMatch = (resolveAutoSubtitleChoice(
                embeddedTracks = subtitleTracks,
                addonSubtitles = visibleAddonSubtitles,
                sourceProviderAddonId = activeProviderAddonId,
                targets = selectionPlan.targets,
                forcedOnly = selectionPlan.mode == SubtitleAutoSelectionMode.FORCED_ONLY,
                selectedAudioTrack = selectedAudioTrack,
                sourceKind = sourceKind,
            ) as? AutoSubtitleChoice.Addon)?.subtitle
            if (primaryAddonMatch != null) {
                preferredSubtitleSelectionApplied = true
                selectedAddonSubtitleId = primaryAddonMatch.selectionKey
                selectedSubtitleIndex = -1
                useCustomSubtitles = true
                if (!maybeAutoSyncPreferredSubtitleAtStart(primaryAddonMatch)) { // AutoSync hook
                    playerController?.setSubtitleUri(primaryAddonMatch.url)
                }
                return
            }
        }
        preferredSubtitleSelectionApplied = true
        if (selectedSubtitleIndex != internalIndex || selectedAddonSubtitleId != null) {
            if (useCustomSubtitles) {
                playerController?.clearExternalSubtitleAndSelect(internalIndex)
            } else {
                playerController?.selectSubtitleTrack(internalIndex)
            }
            selectedSubtitleIndex = internalIndex
            selectedAddonSubtitleId = null
            useCustomSubtitles = false
        }
        return
    }

    if (selectionPlan.mode == SubtitleAutoSelectionMode.FORCED_ONLY) {
        val requiredForcedTarget = selectionPlan.targets.firstOrNull() ?: return
        if (!hasScannedTextTracksOnce) return
        if (isLoadingAddonSubtitles && !isIptvSource) {
            val currentTrack = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }
            if (currentTrack != null && !currentTrack.isForced) {
                disableAutomaticSubtitleSelection()
            }
            return
        }
        val forcedAddonMatch = if (selectedAudioTrack != null) {
            selectAutoAddonSubtitle(
                subtitles = visibleAddonSubtitles,
                sourceProviderAddonId = activeProviderAddonId,
                targets = listOf(requiredForcedTarget),
                forcedOnly = true,
                selectedAudioTrack = selectedAudioTrack,
                sourceKind = sourceKind,
            )
        } else {
            null
        }
        preferredSubtitleSelectionApplied = true
        if (forcedAddonMatch != null) {
            selectedAddonSubtitleId = forcedAddonMatch.selectionKey
            selectedSubtitleIndex = -1
            useCustomSubtitles = true
            playerController?.setSubtitleUri(forcedAddonMatch.url)
        } else {
            disableAutomaticSubtitleSelection()
        }
        return
    }

    val selectedAddon = selectedAddonSubtitle
    val selectedAddonMatchesTarget = selectedAddon != null &&
        (!subtitleStyle.useForcedSubtitles || !addonSubtitleIsForced(selectedAddon)) &&
        selectionPlan.targets.any { target ->
            SubtitleLanguageMatching.matchesLanguageCode(selectedAddon.language, target)
        }
    if (selectedAddonMatchesTarget && selectedAddon != null) {
        val selectedMatchesPrimary = SubtitleLanguageMatching.matchesLanguageCode(
            selectedAddon.language,
            selectionPlan.targets.first(),
        )
        if (selectedMatchesPrimary) {
            preferredSubtitleSelectionApplied = true
            maybeAutoSyncPreferredSubtitleAtStart(selectedAddon) // AutoSync hook
            return
        }
    }

    if (!hasScannedTextTracksOnce) return
    if (playbackSnapshot.isLoading) return

    val addonMatch = if (isLoadingAddonSubtitles && !isIptvSource) {
        null
    } else {
        selectAutoAddonSubtitle(
            subtitles = visibleAddonSubtitles,
            sourceProviderAddonId = activeProviderAddonId,
            targets = selectionPlan.targets,
            forcedOnly = false,
            selectedAudioTrack = selectedAudioTrack,
            sourceKind = sourceKind,
        )
    }
    if (addonMatch != null) {
        preferredSubtitleSelectionApplied = true
        if (addonMatch.selectionKey == selectedAddonSubtitleId) return
        selectedAddonSubtitleId = addonMatch.selectionKey
        selectedSubtitleIndex = -1
        useCustomSubtitles = true
        if (!maybeAutoSyncPreferredSubtitleAtStart(addonMatch)) { // AutoSync hook
            playerController?.setSubtitleUri(addonMatch.url)
        }
    } else if (!preferredSubtitleSelectionApplied) {
        disableAutomaticSubtitleSelection()
        // Slower add-ons may still return a match, so only finish once loading
        // is done. IPTV never auto-selects an add-on subtitle, so it settles
        // on embedded/none without waiting for the add-on fetch.
        preferredSubtitleSelectionApplied = !isLoadingAddonSubtitles || isIptvSource
    }
}

private fun PlayerScreenRuntime.disableAutomaticSubtitleSelection() {
    if (selectedSubtitleIndex != -1 || subtitleTracks.any { it.isSelected }) {
        playerController?.selectSubtitleTrack(-1)
    }
    selectedSubtitleIndex = -1
    selectedAddonSubtitleId = null
    useCustomSubtitles = false
}

internal val PlayerScreenRuntime.isLiveTv: Boolean
    get() = contentType.equals("live-tv", ignoreCase = true) ||
        contentType.equals("livetv", ignoreCase = true) ||
        parentMetaType.equals("live-tv", ignoreCase = true) ||
        parentMetaType.equals("livetv", ignoreCase = true)


internal val PlayerScreenRuntime.currentGeminiSubtitle: AddonSubtitle?
    get() = geminiSubtitle?.takeIf { it.first == activeVideoId }?.second

internal val PlayerScreenRuntime.currentGeminiEmbeddedSubtitle: AddonSubtitle?
    get() = geminiEmbeddedSubtitle?.takeIf { it.first == activeVideoId }?.second
