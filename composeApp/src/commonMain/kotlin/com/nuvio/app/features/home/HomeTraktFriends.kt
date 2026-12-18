package com.nuvio.app.features.home

import com.nuvio.app.core.ui.NuvioPosterWatchedOverlay
import com.nuvio.app.core.ui.NuvioShelfSection
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktConnectionMode
import com.nuvio.app.navigation.DetailEpisodeFocus
import nuvio.composeapp.generated.resources.*
import kotlinx.datetime.toLocalDateTime
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

internal data class HomeTraktFriend(
    val name: String,
    val episode: String?,
    val isWatching: Boolean,
    val preview: MetaPreview,
    val slug: String? = null,
    val avatar: String? = null,
    // TV parity: the activity timestamp and TMDB id used to be dropped here, so the
    // mobile card could show neither the watch date/age nor an exact episode still.
    val timestamp: String? = null,
    val tmdbId: String? = null,
    val episodeTitle: String? = null,
    val season: Int? = null,
    val episodeNumber: Int? = null,
    val episodeStill: String? = null,
    val year: Int? = null,
    val rating: Double? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
)

internal data class TraktFriendPerson(val slug: String, val name: String, val avatar: String?)
internal expect suspend fun loadTraktFriendPeople(profileId: Int, page: Int): List<TraktFriendPerson>?

internal data class TraktFriendList(val id: String, val name: String)
internal data class TraktFriendListPage(val items: List<MetaPreview>, val hasNext: Boolean)

internal expect suspend fun loadTraktFriendLists(profileId: Int, slug: String): List<TraktFriendList>?
internal expect suspend fun loadTraktFriendListPage(profileId: Int, slug: String, listId: String, page: Int): TraktFriendListPage?

internal expect suspend fun loadHomeTraktFriends(profileId: Int): List<HomeTraktFriend>

/**
 * Exact episode a Friends-activity tap must open, or null for movies and for
 * series cards without a usable season/episode (those keep opening the
 * general show page). The videoId follows the usual parent:season:episode
 * shape; details also matches by season/episode numbers, so a TMDB-keyed
 * card still lands on the right episode after identity resolution.
 */
internal fun friendActivityEpisodeFocus(friend: HomeTraktFriend): DetailEpisodeFocus? {
    val season = friend.season ?: return null
    val episode = friend.episodeNumber ?: return null
    if (season < 0 || episode <= 0) return null
    if (friend.preview.type.lowercase() !in setOf("series", "tv", "show", "tvshow")) return null
    return DetailEpisodeFocus(
        videoId = "${friend.preview.id}:$season:$episode",
        seasonNumber = season,
        episodeNumber = episode,
    )
}

/**
 * Process-lifetime Friends activity/people cache, keyed by profile.
 *
 * Root cause of the section flicker: the activity lived in a produceState
 * that started (and restarted) as emptyList, and Nav3 disposes the Home /
 * Friends entry while details is on top. On back, the section therefore
 * rendered as nothing, re-ran the whole multi-friend network load, then
 * popped back in. Keeping the last loaded rows here lets the section render
 * instantly on return; a stale entry only refreshes in the background and
 * the visible rows are never cleared while that refresh runs.
 */
internal object FriendActivityCache {
    internal const val FRESH_FOR_MS: Long = 5 * 60 * 1000L

    private class Entry<T>(val value: T, val loadedAtMs: Long)

    private val activityByProfile = mutableMapOf<Int, Entry<List<HomeTraktFriend>>>()
    private val peopleByProfilePage = mutableMapOf<Pair<Int, Int>, Entry<List<TraktFriendPerson>>>()

    fun activity(profileId: Int): List<HomeTraktFriend>? = activityByProfile[profileId]?.value

    fun activityIsFresh(profileId: Int, nowMs: Long): Boolean =
        activityByProfile[profileId]?.let { nowMs - it.loadedAtMs < FRESH_FOR_MS } == true

    fun putActivity(profileId: Int, items: List<HomeTraktFriend>, nowMs: Long) {
        activityByProfile[profileId] = Entry(items, nowMs)
    }

    fun people(profileId: Int, page: Int): List<TraktFriendPerson>? =
        peopleByProfilePage[profileId to page]?.value

    fun peopleIsFresh(profileId: Int, page: Int, nowMs: Long): Boolean =
        peopleByProfilePage[profileId to page]?.let { nowMs - it.loadedAtMs < FRESH_FOR_MS } == true

    fun putPeople(profileId: Int, page: Int, items: List<TraktFriendPerson>, nowMs: Long) {
        peopleByProfilePage[profileId to page] = Entry(items, nowMs)
    }

    internal fun clearForTest() {
        activityByProfile.clear()
        peopleByProfilePage.clear()
    }
}

/** Exact local watch moment plus calendar-day age, mirroring the TV friend cards. */
internal data class FriendActivityMoment(val localDateIso: String, val time: String, val daysAgo: Int)

internal fun friendActivityMoment(
    timestamp: String?,
    nowEpochMs: Long,
    zone: kotlinx.datetime.TimeZone,
): FriendActivityMoment? {
    if (timestamp.isNullOrBlank()) return null
    val instant = runCatching { kotlin.time.Instant.parse(timestamp) }.getOrNull() ?: return null
    val local = instant.toLocalDateTime(zone)
    val today = kotlin.time.Instant.fromEpochMilliseconds(nowEpochMs).toLocalDateTime(zone).date
    val daysAgo = (today.toEpochDays() - local.date.toEpochDays()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val time = "${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
    return FriendActivityMoment(local.date.toString(), time, daysAgo)
}

internal fun friendActivityDaysAgo(
    timestamp: String?,
    nowEpochMs: Long,
    zone: kotlinx.datetime.TimeZone,
): Int? = friendActivityMoment(timestamp, nowEpochMs, zone)?.daysAgo

/**
 * Relative-age line under the watched/watching status, e.g. "قبل يومين • 20:45".
 * The exact time is wrapped in a bidi isolate so it stays beside the age in
 * RTL locales instead of jumping to the other end of the line.
 */
internal fun friendActivityAgeLine(age: String, time: String): String =
    "$age \u2022 \u2066$time\u2069"

/**
 * Whether *I* watched the exact episode/movie on a friend's activity card,
 * across linked identities (native/IMDb/TMDB and learned verified routes).
 * Episode cards require the same season/episode; a fully-watched series or a
 * completed progress record for that episode also counts.
 */
internal fun friendActivityWatchedByMe(
    friend: HomeTraktFriend,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String>,
    progressEntries: List<com.nuvio.app.features.watchprogress.WatchProgressEntry>,
): Boolean {
    val identities = listOfNotNull(
        friend.preview.id,
        friend.preview.imdbId,
        friend.tmdbId?.takeIf { it.isNotBlank() }?.let { "tmdb:$it" },
    ).distinct()
    val season = friend.season
    val episode = friend.episodeNumber
    if (season == null || episode == null) {
        return com.nuvio.app.features.watching.application.WatchingState.isPosterWatched(
            watchedKeys = watchedKeys,
            item = friend.preview,
            fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
        )
    }
    val episodeKeys = identities.flatMap { id ->
        com.nuvio.app.features.watched.watchedItemKeys(
            type = friend.preview.type,
            id = id,
            season = season,
            episode = episode,
        )
    }
    if (episodeKeys.any(watchedKeys::contains)) return true
    val seriesKeys = identities.flatMap { id ->
        com.nuvio.app.features.watched.watchedItemKeys(type = friend.preview.type, id = id)
    }
    if (seriesKeys.any(fullyWatchedSeriesKeys::contains)) return true
    val targets = identities.map { id ->
        com.nuvio.app.features.watchprogress.verifiedPlaybackCoordinate(id, season, episode)
    }.toSet()
    return progressEntries.any { entry ->
        entry.isEffectivelyCompleted &&
            com.nuvio.app.features.watchprogress.verifiedPlaybackCoordinate(
                entry.parentMetaId,
                entry.seasonNumber,
                entry.episodeNumber,
            ) in targets
    }
}

private data class FriendEpisodeArtwork(val still: String?, val title: String?)

/**
 * Exact episode stills for friend cards, in the TV order: cached detail videos,
 * TMDB season enrichment, then addon detail videos. Lazily resolved per visible
 * card, at most two at a time, cached (including misses) like on TV.
 */
private object FriendEpisodeArtworkResolver {
    private val slots = kotlinx.coroutines.sync.Semaphore(2)
    private val mutex = kotlinx.coroutines.sync.Mutex()
    private val cache = linkedMapOf<String, FriendEpisodeArtwork>()

    suspend fun resolve(friend: HomeTraktFriend): FriendEpisodeArtwork {
        val season = friend.season ?: return FriendEpisodeArtwork(friend.episodeStill, friend.episodeTitle)
        val episode = friend.episodeNumber ?: return FriendEpisodeArtwork(friend.episodeStill, friend.episodeTitle)
        if (friend.episodeStill != null) return FriendEpisodeArtwork(friend.episodeStill, friend.episodeTitle)
        val key = "${friend.preview.id}:$season:$episode"
        mutex.withLock { cache[key]?.let { return it } }
        return slots.withPermit {
            mutex.withLock { cache[key]?.let { return@withPermit it } }
            val resolved = try {
                kotlinx.coroutines.withTimeoutOrNull(15_000) {
                    exactVideo(friend, season, episode, cachedOnly = true)
                        ?: tmdbArtwork(friend, season, episode)
                        ?: exactVideo(friend, season, episode, cachedOnly = false)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: FriendEpisodeArtwork(null, friend.episodeTitle)
            mutex.withLock {
                if (cache.size >= 128) cache.remove(cache.keys.first())
                cache[key] = resolved
            }
            resolved
        }
    }

    private suspend fun exactVideo(
        friend: HomeTraktFriend,
        season: Int,
        episode: Int,
        cachedOnly: Boolean,
    ): FriendEpisodeArtwork? {
        val meta = if (cachedOnly) {
            com.nuvio.app.features.details.MetaDetailsRepository.peek(friend.preview.type, friend.preview.id)
        } else {
            com.nuvio.app.features.details.MetaDetailsRepository.fetch(friend.preview.type, friend.preview.id)
        } ?: return null
        val video = meta.videos.firstOrNull { it.season == season && it.episode == episode } ?: return null
        val still = video.thumbnail?.takeIf { it.isNotBlank() } ?: return null
        return FriendEpisodeArtwork(still, friend.episodeTitle ?: video.title.takeIf { it.isNotBlank() })
    }

    private suspend fun tmdbArtwork(
        friend: HomeTraktFriend,
        season: Int,
        episode: Int,
    ): FriendEpisodeArtwork? {
        val enrichment = com.nuvio.app.features.tmdb.TmdbMetadataService.fetchFriendEpisodeEnrichment(
            tmdbId = friend.tmdbId,
            fallbackId = friend.preview.id,
            season = season,
            episode = episode,
        ) ?: return null
        val still = enrichment.thumbnail?.takeIf { it.isNotBlank() } ?: return null
        return FriendEpisodeArtwork(still, friend.episodeTitle ?: enrichment.title)
    }
}

@Composable
internal fun HomeTraktFriends(
    profileId: Int,
    sectionPadding: Dp,
    onPosterClick: ((MetaPreview) -> Unit)?,
    onPosterLongClick: ((MetaPreview) -> Unit)? = null,
    // Long-press inside a friend's Trakt lists: the second argument must be
    // invoked when the poster action sheet is dismissed, so the lists dialog
    // (hidden, not dismissed, while the sheet shows) comes back with its
    // section/list/page/scroll state intact.
    onFriendListPosterLongClick: ((MetaPreview, () -> Unit) -> Unit)? = null,
    showStatus: Boolean = false,
    gridLayout: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val account by TraktAuthRepository.uiState.collectAsStateWithLifecycle()
    val connected = account.mode == TraktConnectionMode.CONNECTED
    // My own watched checkmark on friend episode cards, updated immediately
    // when watched/progress/identity state changes.
    val myWatched by com.nuvio.app.features.watched.WatchedRepository.uiState
        .collectAsStateWithLifecycle()
    val myFullyWatched by com.nuvio.app.features.watched.WatchedRepository.fullyWatchedSeriesKeys
        .collectAsStateWithLifecycle()
    val myProgress by com.nuvio.app.features.watchprogress.WatchProgressRepository.uiState
        .collectAsStateWithLifecycle()
    val identityRevision by com.nuvio.app.features.watchprogress.VerifiedSeriesRoutes.revision
        .collectAsStateWithLifecycle()
    var activity by remember(profileId) {
        mutableStateOf(FriendActivityCache.activity(profileId).orEmpty())
    }
    var activityLoaded by remember(profileId) {
        mutableStateOf(FriendActivityCache.activity(profileId) != null)
    }
    LaunchedEffect(profileId, connected) {
        if (!connected) return@LaunchedEffect
        val nowMs = com.nuvio.app.core.time.EpisodeReleaseDatePlatform.nowEpochMs()
        if (FriendActivityCache.activityIsFresh(profileId, nowMs)) {
            activity = FriendActivityCache.activity(profileId).orEmpty()
            activityLoaded = true
            return@LaunchedEffect
        }
        // Background refresh: the cached rows stay on screen throughout, and
        // an empty/failed refresh (the loader cannot tell "no activity" from
        // a network failure) never wipes a section that was already showing.
        val loaded = loadHomeTraktFriends(profileId)
        if (loaded.isNotEmpty() || activity.isEmpty()) {
            FriendActivityCache.putActivity(
                profileId,
                loaded,
                com.nuvio.app.core.time.EpisodeReleaseDatePlatform.nowEpochMs(),
            )
            activity = loaded
        }
        activityLoaded = true
    }
    // Saveable so returning from a title's details (Nav3 disposes this
    // entry; the saveable-state holder retains it) reopens the same
    // friend's lists instead of dropping to Home. Slug is cleared only
    // on explicit dialog dismiss, not on select.
    var friendListsSlug by rememberSaveable(profileId) { mutableStateOf<String?>(null) }
    var friendListsName by rememberSaveable(profileId) { mutableStateOf("") }
    var friendListsAvatar by rememberSaveable(profileId) { mutableStateOf<String?>(null) }
    var friendListsOpen by rememberSaveable(profileId) { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (friendListsSlug != null) friendListsOpen = true
    }
    val openFriendLists: (HomeTraktFriend) -> Unit = { friend ->
        friendListsSlug = friend.slug
        friendListsName = friend.name
        friendListsAvatar = friend.avatar
        friendListsOpen = true
    }
    if (!connected || activity.isEmpty()) {
        if (showStatus) {
            if (connected && !activityLoaded) {
                androidx.compose.material3.CircularProgressIndicator(
                    Modifier.padding(horizontal = sectionPadding),
                )
            } else {
                Text(
                    if (connected) stringResource(Res.string.trakt_friends_no_activity)
                    else stringResource(Res.string.trakt_friends_connect),
                    Modifier.padding(horizontal = sectionPadding),
                )
            }
        }
        return
    }
    val listsSlug = friendListsSlug
    if (friendListsOpen && listsSlug != null) {
        TraktFriendListsDialog(
            profileId,
            TraktFriendPerson(listsSlug, friendListsName, friendListsAvatar),
            onDismiss = { friendListsOpen = false; friendListsSlug = null },
            onSelect = { item ->
                // Keep slug/state: back from details reopens this list.
                friendListsOpen = false
                onPosterClick?.invoke(item)
            },
            onLongSelect = onFriendListPosterLongClick ?: onPosterLongClick?.let { longClick ->
                { item: MetaPreview, _: () -> Unit ->
                    friendListsOpen = false
                    friendListsSlug = null
                    longClick(item)
                }
            },
        )
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (gridLayout) {
            // Friends page: same wide episode card as Home (one column on portrait phones).
            LazyVerticalGrid(
                state = rememberLazyGridState(),
                columns = GridCells.Adaptive(232.dp),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = sectionPadding, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(activity, key = { "${it.slug}:${it.preview.id}:${it.episode}:${it.timestamp}" }) { friend ->
                    FriendActivityCard(
                        friend = friend,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onPosterClick?.let { click ->
                            { click(friend.preview.copy(episodeFocus = friendActivityEpisodeFocus(friend))) }
                        },
                        onLongClick = onPosterLongClick?.let { click -> { click(friend.preview) } },
                        onLists = if (friend.slug != null) ({ openFriendLists(friend) }) else null,
                        isWatchedByMe = remember(
                            friend, myWatched.watchedKeys, myFullyWatched,
                            myProgress.entries, identityRevision,
                        ) {
                            friendActivityWatchedByMe(
                                friend, myWatched.watchedKeys, myFullyWatched, myProgress.entries,
                            )
                        },
                    )
                }
            }
        } else {
            // Match the Continue Watching landscape cards directly above on Home,
            // under the same shelf header (titleLarge, start-aligned in RTL too)
            // as every other Home shelf.
            val cardWidth = com.nuvio.app.features.home.components.continueWatchingLandscapeCardWidth(
                com.nuvio.app.core.ui.rememberPosterCardStyleUiState().widthDp
            )
            NuvioShelfSection(
                title = stringResource(Res.string.home_trakt_activity),
                entries = activity,
                headerHorizontalPadding = sectionPadding,
                rowContentPadding = PaddingValues(horizontal = sectionPadding),
                itemSpacing = 12.dp,
                key = { "${it.slug}:${it.preview.id}:${it.episode}:${it.timestamp}" },
            ) { friend ->
                FriendActivityCard(
                    friend = friend,
                    modifier = Modifier.width(cardWidth),
                    onClick = onPosterClick?.let { click ->
                        { click(friend.preview.copy(episodeFocus = friendActivityEpisodeFocus(friend))) }
                    },
                    onLongClick = onPosterLongClick?.let { click -> { click(friend.preview) } },
                    onLists = if (friend.slug != null) ({ openFriendLists(friend) }) else null,
                    isWatchedByMe = remember(
                        friend, myWatched.watchedKeys, myFullyWatched,
                        myProgress.entries, identityRevision,
                    ) {
                        friendActivityWatchedByMe(
                            friend, myWatched.watchedKeys, myFullyWatched, myProgress.entries,
                        )
                    },
                )
            }
        }
    }
}

/**
 * Friend episode card shared by Home and the Friends page. The card interior
 * mirrors the Continue Watching landscape card directly above it on Home:
 * bottom-left S/E code first, series title under it, episode title under
 * that, same sizes/padding/gradient, and nothing else inside. The friend
 * identity (circular avatar, name, watched/watching + relative watch age/time) and
 * the Lists action live below the card, like on TV.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FriendActivityCard(
    friend: HomeTraktFriend,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)? = null,
    onLists: (() -> Unit)?,
    isWatchedByMe: Boolean = false,
) {
    val artwork by produceState(
        FriendEpisodeArtwork(friend.episodeStill, friend.episodeTitle),
        friend.preview.id, friend.season, friend.episodeNumber, friend.episodeStill,
    ) {
        value = FriendEpisodeArtworkResolver.resolve(friend)
    }
    val status = stringResource(
        if (friend.isWatching) Res.string.home_trakt_watching else Res.string.home_trakt_friend_watched
    )
    val nowEpochMs by produceState(com.nuvio.app.core.time.EpisodeReleaseDatePlatform.nowEpochMs()) {
        while (true) {
            value = com.nuvio.app.core.time.EpisodeReleaseDatePlatform.nowEpochMs()
            kotlinx.coroutines.delay(60_000)
        }
    }
    val moment = remember(friend.timestamp, nowEpochMs) {
        friendActivityMoment(friend.timestamp, nowEpochMs, kotlinx.datetime.TimeZone.currentSystemDefault())
    }
    val age = moment?.let {
        if (it.daysAgo == 0) stringResource(Res.string.home_trakt_today)
        else pluralStringResource(Res.plurals.home_trakt_days_ago, it.daysAgo, it.daysAgo)
    }
    val posterCardStyle = com.nuvio.app.core.ui.rememberPosterCardStyleUiState()
    val cornerRadius = posterCardStyle.cornerRadiusDp.dp
    // Same text metrics as the Continue Watching landscape card above.
    val contentPadding = when {
        posterCardStyle.widthDp <= 108 -> 8.dp
        posterCardStyle.widthDp <= 120 -> 9.dp
        else -> 10.dp
    }
    val textGap = if (posterCardStyle.widthDp <= 120) 1.dp else 2.dp
    val titleTextSize = when {
        posterCardStyle.widthDp <= 108 -> 12.sp
        posterCardStyle.widthDp <= 120 -> 13.sp
        else -> 14.sp
    }
    val metaTextSize = if (posterCardStyle.widthDp <= 108) 9.sp else 10.sp
    val ring = if (friend.isWatching) Color(0xFF48D89B) else Color(0xFFFFBA50)
    val backgroundColor = MaterialTheme.colorScheme.background
    val episodeCode = if (friend.season != null && friend.episodeNumber != null) {
        stringResource(Res.string.streams_episode_badge, friend.season, friend.episodeNumber)
    } else {
        friend.episode
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(com.nuvio.app.core.ui.PosterLandscapeAspectRatio)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(cornerRadius))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .combinedClickable(
                    enabled = onClick != null || onLongClick != null,
                    onClick = { onClick?.invoke() },
                    onLongClick = onLongClick,
                ),
        ) {
            val image = artwork.still ?: friend.preview.banner ?: friend.preview.poster
            if (image != null) {
                AsyncImage(
                    model = image,
                    contentDescription = friend.preview.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            // Continue Watching gradient: clear artwork up top, readable text at the bottom.
            androidx.compose.foundation.layout.Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.45f to Color.Transparent,
                            0.78f to backgroundColor.copy(alpha = 0.70f),
                            1.0f to backgroundColor.copy(alpha = 0.95f),
                        )
                    )
                )
            )
            // My watched checkmark, clear of the refined CW text block below.
            NuvioPosterWatchedOverlay(isWatched = isWatchedByMe)
            Column(
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(textGap),
            ) {
                if (episodeCode != null) {
                    Text(
                        text = episodeCode,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = metaTextSize,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = friend.preview.name,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = titleTextSize,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    // Scrolls in a loop only when the title overflows the card.
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                )
                artwork.title?.takeIf { it.isNotBlank() }?.let { episodeTitle ->
                    Text(
                        text = episodeTitle,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = metaTextSize,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
                        maxLines = 1,
                        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                    )
                }
            }
        }
        // Friend identity below the card, like TV: avatar, name, status, age/time.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.foundation.layout.Box(
                Modifier.size(34.dp)
                    .border(2.dp, ring, CircleShape).padding(2.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = friend.name.trim().take(1).uppercase(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
                friend.avatar?.let { avatar ->
                    AsyncImage(
                        model = avatar,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = friend.name,
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                    ),
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                )
                // Status on its own line; relative age + exact time under it,
                // so neither truncates beside «تمت مشاهدته» on narrow cards.
                Text(
                    text = status,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (moment != null && age != null) {
                    Text(
                        text = friendActivityAgeLine(age, moment.time),
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onLists != null) {
                Text(
                    text = stringResource(Res.string.home_trakt_friend_lists),
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                    ),
                    maxLines = 1,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onLists() }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun TraktFriendListsDialog(
    profileId: Int,
    friend: TraktFriendPerson,
    onDismiss: () -> Unit,
    onSelect: (MetaPreview) -> Unit,
    onLongSelect: ((MetaPreview, () -> Unit) -> Unit)? = null,
) {
    val slug = friend.slug
    val myWatched by com.nuvio.app.features.watched.WatchedRepository.uiState.collectAsStateWithLifecycle()
    val myCompletedSeries by com.nuvio.app.features.watched.WatchedRepository.fullyWatchedSeriesKeys.collectAsStateWithLifecycle()
    var section by rememberSaveable(profileId, slug) { mutableStateOf("history") }
    var listId by rememberSaveable(profileId, slug) { mutableStateOf<String?>(null) }
    var media by rememberSaveable(profileId, slug) { mutableStateOf("all") }
    var page by rememberSaveable(profileId, slug) { mutableStateOf(1) }
    // While the poster action sheet is up, only the dialog *window* is hidden:
    // this composable (and its section/list/page/scroll state) stays composed,
    // so cancelling the sheet returns to exactly the same list. The sheet is
    // a plain overlay in the app composition, so it cannot show above this
    // dialog window; hiding the window is what lets it appear at all.
    var hiddenForActions by rememberSaveable(profileId, slug) { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val lists by produceState<List<TraktFriendList>?>(null, profileId, slug, section) {
        value = if (section == "lists") loadTraktFriendLists(profileId, slug).orEmpty() else null
    }
    val route = when (section) {
        "lists" -> listId
        "history" -> section
        else -> "$section:$media"
    }
    val listPage by produceState<TraktFriendListPage?>(null, profileId, slug, route, page) {
        value = null
        if (route != null) value = loadTraktFriendListPage(profileId, slug, route, page)
            ?: TraktFriendListPage(emptyList(), false)
    }
    val tabs = listOf(
        "history" to stringResource(Res.string.home_trakt_recent_history),
        "watched" to stringResource(Res.string.home_trakt_friend_watched),
        "watchlist" to stringResource(Res.string.home_trakt_friend_watchlist),
        "favorites" to stringResource(Res.string.home_trakt_friend_favorites),
        "lists" to stringResource(Res.string.home_trakt_friend_lists),
    )
    if (!hiddenForActions) Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.home_trakt_lists_back)) }
                AsyncImage(friend.avatar, null, Modifier.size(42.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                Text(friend.name, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleLarge, maxLines = 1)
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(tabs, key = { it.first }) { (key, label) ->
                    FilterChip(section == key, { section = key; media = "all"; page = 1 }, { Text(label) })
                }
            }
            if (section == "lists") {
                val publicLists = lists
                if (publicLists == null) androidx.compose.material3.CircularProgressIndicator()
                else if (publicLists.isEmpty()) Text(stringResource(Res.string.home_trakt_no_public_lists))
                else {
                    val activeList = listId ?: publicLists.first().id
                    androidx.compose.runtime.LaunchedEffect(activeList) { listId = activeList }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(publicLists, key = { it.id }) { list ->
                            FilterChip(activeList == list.id, { listId = list.id; page = 1 }, { Text(list.name) })
                        }
                    }
                }
            }
            if (section in setOf("watched", "watchlist", "favorites")) {
                val filters = listOf(
                    "all" to stringResource(Res.string.home_trakt_filter_all),
                    "movies" to stringResource(Res.string.home_trakt_filter_movies),
                    "shows" to stringResource(Res.string.home_trakt_filter_shows),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    filters.forEach { (key, label) ->
                        FilterChip(media == key, { media = key; page = 1 }, { Text(label) })
                    }
                }
            }
            if (route != null) {
                val content = listPage
                when {
                    content == null -> androidx.compose.material3.CircularProgressIndicator()
                    content.items.isEmpty() -> Text(stringResource(Res.string.home_trakt_no_public_lists))
                    else -> LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(102.dp),
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(content.items) { item ->
                            Column(
                                Modifier.combinedClickable(
                                    onClick = { onSelect(item) },
                                    onLongClick = onLongSelect?.let { longSelect ->
                                        {
                                            hiddenForActions = true
                                            longSelect(item) { hiddenForActions = false }
                                        }
                                    },
                                ),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                androidx.compose.foundation.layout.Box {
                                    AsyncImage(
                                        model = item.poster ?: item.banner,
                                        contentDescription = null,
                                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(MaterialTheme.shapes.medium)
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentScale = ContentScale.Crop,
                                    )
                                    NuvioPosterWatchedOverlay(
                                        isWatched = com.nuvio.app.features.watching.application.WatchingState.isPosterWatched(
                                            myWatched.watchedKeys, item, myCompletedSeries,
                                        ),
                                    )
                                }
                                Text(item.name, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (page > 1 || content?.hasNext == true) Row {
                    if (page > 1) TextButton(onClick = { page-- }) { Text("‹") }
                    if (content?.hasNext == true) TextButton(onClick = { page++ }) { Text("›") }
                }
            }
        }
    }
}
@Composable
internal fun TraktFriendsPage(
    profileId: Int,
    onBack: () -> Unit,
    onPosterClick: (MetaPreview) -> Unit,
    onPosterLongClick: ((MetaPreview) -> Unit)? = null,
    onFriendListPosterLongClick: ((MetaPreview, () -> Unit) -> Unit)? = null,
) {
    val account by TraktAuthRepository.uiState.collectAsStateWithLifecycle()
    val connected = account.mode == TraktConnectionMode.CONNECTED
    var showPeople by rememberSaveable(profileId) { mutableStateOf(false) }
    var selectedSlug by rememberSaveable(profileId) { mutableStateOf<String?>(null) }
    var selectedName by rememberSaveable(profileId) { mutableStateOf("") }
    var selectedAvatar by rememberSaveable(profileId) { mutableStateOf<String?>(null) }
    var listsOpen by rememberSaveable(profileId) { mutableStateOf(false) }
    var page by rememberSaveable(profileId) { mutableStateOf(1) }
    LaunchedEffect(Unit) {
        if (selectedSlug != null) listsOpen = true
    }
    var people by remember(profileId, page) {
        mutableStateOf(FriendActivityCache.people(profileId, page))
    }
    LaunchedEffect(profileId, page, showPeople, connected) {
        if (!showPeople || !connected) return@LaunchedEffect
        val nowMs = com.nuvio.app.core.time.EpisodeReleaseDatePlatform.nowEpochMs()
        if (FriendActivityCache.peopleIsFresh(profileId, page, nowMs)) {
            people = FriendActivityCache.people(profileId, page)
            return@LaunchedEffect
        }
        val loaded = loadTraktFriendPeople(profileId, page)
        if (loaded != null) {
            FriendActivityCache.putPeople(
                profileId,
                page,
                loaded,
                com.nuvio.app.core.time.EpisodeReleaseDatePlatform.nowEpochMs(),
            )
            people = loaded
        } else if (people == null) {
            people = emptyList()
        }
    }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack, modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(Res.string.home_trakt_lists_back))
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!showPeople, { showPeople = false }, { Text(stringResource(Res.string.home_trakt_activity)) })
            FilterChip(showPeople, { showPeople = true }, { Text(stringResource(Res.string.home_trakt_friends)) })
        }
        if (!showPeople) {
            HomeTraktFriends(profileId, 16.dp, onPosterClick, onPosterLongClick, onFriendListPosterLongClick, showStatus = true, gridLayout = true, modifier = Modifier.weight(1f))
        } else if (!connected) {
            Text(stringResource(Res.string.trakt_friends_connect), Modifier.padding(horizontal = 16.dp))
        } else {
            val rows = people
            if (rows == null) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.padding(16.dp))
            } else {
                LazyColumn(state = rememberLazyListState(), modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp)) {
                    items(rows, key = { it.slug }) { friend ->
                        Row(
                            Modifier.fillMaxWidth().clickable { selectedSlug = friend.slug; selectedName = friend.name; selectedAvatar = friend.avatar; listsOpen = true }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AsyncImage(friend.avatar, null, Modifier.size(44.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                            Text(friend.name, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                        }
                    }
                    if (rows.isEmpty()) item { Text(stringResource(Res.string.trakt_friends_no_activity)) }
                }
                if (page > 1 || rows.size >= 40) Row(Modifier.padding(horizontal = 16.dp)) {
                    if (page > 1) TextButton(onClick = { page-- }) { Text("‹") }
                    if (rows.size >= 40) TextButton(onClick = { page++ }) { Text("›") }
                }
            }
        }
    }
    val selSlug = selectedSlug
    if (listsOpen && selSlug != null) {
        TraktFriendListsDialog(
            profileId,
            TraktFriendPerson(selSlug, selectedName, selectedAvatar),
            onDismiss = { listsOpen = false; selectedSlug = null },
            onSelect = {
                // Keep slug/state: back from details reopens this list.
                listsOpen = false
                onPosterClick(it)
            },
            onLongSelect = onFriendListPosterLongClick ?: onPosterLongClick?.let { longClick ->
                { item: MetaPreview, _: () -> Unit ->
                    listsOpen = false
                    selectedSlug = null
                    longClick(item)
                }
            },
        )
    }
}