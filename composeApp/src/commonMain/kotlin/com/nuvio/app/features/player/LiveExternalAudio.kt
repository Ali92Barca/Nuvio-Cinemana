package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.features.livetv.LiveTvChannel
import com.nuvio.app.features.livetv.LiveTvStorage
import com.nuvio.app.features.livetv.parseM3uPlaylist
import com.nuvio.app.features.settings.NuvioEnhancedBackupFileBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.time.TimeSource

private const val audioPlaylistKey = "external_audio_m3u"

/**
 * Live TV settings entry: import/remove the external-audio (commentary
 * station) M3U playlist. The station choice itself is never saved and never
 * auto-started; only the offset per channel+station pair is saved.
 */
@Composable
internal fun LiveExternalAudioSettings() {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var hasPlaylist by remember {
        mutableStateOf(!LiveTvStorage.loadXtreamCatalogPreference(audioPlaylistKey).isNullOrBlank())
    }
    Column {
    TextButton(onClick = {
        status = "جارٍ قراءة قائمة الصوتيات…"
        NuvioEnhancedBackupFileBridge.importBackup { result ->
            scope.launch {
                result.onSuccess { playlist ->
                    val channels = withContext(Dispatchers.Default) { parseM3uPlaylist(playlist) }
                    if (channels.isEmpty()) {
                        status = "ما لكيت محطات بالملف — اختر قائمة M3U لمحطات الصوت الخارجي."
                    } else if (playlist.lineSequence().any { it.startsWith("#EXT-X-") }) {
                        status = "هذا ملف بث HLS مو قائمة محطات — اختر ملف M3U بيه محطات."
                    } else {
                        LiveTvStorage.saveXtreamCatalogPreference(audioPlaylistKey, playlist)
                        hasPlaylist = true
                        status = "تم استيراد " + channels.size + " محطة صوتية ✓"
                    }
                }.onFailure { error ->
                    status = if (error.message?.contains("cancelled", ignoreCase = true) == true) {
                        "انلغى الاستيراد."
                    } else {
                        "تعذر قراءة قائمة الصوتيات: " + (error.message ?: "خطأ غير معروف")
                    }
                }
            }
        }
    }) { Text("استيراد قائمة الصوت الخارجي") }
    if (hasPlaylist) {
        TextButton(onClick = {
            LiveTvStorage.saveXtreamCatalogPreference(audioPlaylistKey, "")
            hasPlaylist = false
            status = ""
        }) { Text("حذف قائمة الصوتيات") }
    }
    if (status.isNotEmpty()) Text(status)
    }
}

/**
 * The ball-button dialog, rebuilt from scratch to Ali's approved mockup
 * (2026-12-23): dark translucent card bottom-left, uniformly scaled, «التعليق الخارجي» title
 * with wave mark + red underline, X top-start, right «مصدر الصوت» column
 * (original-audio card, selected station red frame + red ✓ + «متصل»,
 * other stations empty radio), left adjustment column (sync value in red
 * frame, red -120/+120 slider with value bubble, one row of 5 buttons
 * from the right +5 / +0.1 / round red ⏸ / -0.1 / -5, red
 * «مزامنة تلقائية» + «تصفير», volume slider with percent, footer line).
 * The pause button stops the commentary and its stopped duration counts
 * as offset on resume. Sync behaviour itself is unchanged.
 */
@Composable
internal fun LiveExternalAudioBallDialog(
    state: LiveExternalAudioUiState,
    onSelectStation: (LiveTvChannel?) -> Unit,
    onOffsetChange: (Int) -> Unit,
    onVolumeChange: (Int) -> Unit,
    onToggleAudioPaused: () -> Unit = {},
    onToggleAutoSync: () -> Unit,
    onDismiss: () -> Unit,
) {
    var entries by remember { mutableStateOf<List<LiveTvChannel>?>(null) }
    LaunchedEffect(Unit) {
        entries = withContext(Dispatchers.Default) {
            parseM3uPlaylist(LiveTvStorage.loadXtreamCatalogPreference(audioPlaylistKey).orEmpty())
        }
    }
    // Live pause counter: while paused the stopped seconds accumulate and
    // become offset on resume (session applies it; here it is shown).
    var pauseElapsedSec by remember { mutableStateOf(0) }
    LaunchedEffect(state.audioPaused) {
        pauseElapsedSec = 0
        if (state.audioPaused) {
            val start = TimeSource.Monotonic.markNow()
            while (true) {
                delay(200)
                pauseElapsedSec = start.elapsedNow().inWholeSeconds.toInt()
            }
        }
    }
    val accent = Color(0xFFE50914)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // Physical bottom-left, whatever the app layout direction is.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().padding(12.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                // Uniform scale (Ali, 2026-12-23): the whole card AND
                // everything inside it shrink by the same factor, so the
                // mockup proportions stay exact instead of the content
                // staying big inside a squeezed window. Design size is
                // 640x460dp; the card takes at most 58% of the width and
                // 82% of the height. Scaling LocalDensity scales every
                // dp and sp inside by the same factor.
                val baseDensity = LocalDensity.current
                val scale = minOf(
                    maxWidth.value * 0.58f / 640f,
                    maxHeight.value * 0.82f / 460f,
                    0.80f,
                ).coerceAtLeast(0.45f)
                CompositionLocalProvider(
                    LocalDensity provides Density(
                        density = baseDensity.density * scale,
                        fontScale = baseDensity.fontScale,
                    ),
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                Column(
                    modifier = Modifier
                        .width(640.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF101216).copy(alpha = 0.78f))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    // Title row: wave + «التعليق الخارجي» right, X left.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("≋", color = Color.White, style = MaterialTheme.typography.titleLarge)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "التعليق الخارجي",
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Box(
                                Modifier
                                    .padding(top = 4.dp)
                                    .width(72.dp)
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(accent),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.10f))
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "إغلاق", tint = Color.White)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        // Right column: audio source.
                        Column(modifier = Modifier.weight(1.15f)) {
                            Text(
                                "مصدر الصوت",
                                color = Color.White.copy(alpha = 0.75f),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                            LazyColumn(
                                modifier = Modifier.heightIn(max = 252.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                item {
                                    MockupStationCard(
                                        name = "الصوت الأصلي",
                                        subtitle = "تعليق الملعب",
                                        selected = !state.active,
                                        connected = false,
                                        original = true,
                                        onClick = { onSelectStation(null) },
                                    )
                                }
                                val channels = entries
                                when {
                                    channels == null -> item {
                                        Text("جارٍ تحميل المحطات…", color = Color.White)
                                    }
                                    channels.isEmpty() -> item {
                                        Text(
                                            "استورد قائمة الصوتيات من إعدادات البث المباشر أولًا.",
                                            color = Color.White,
                                        )
                                    }
                                    else -> items(channels, key = { it.id + it.streamUrl }) { channel ->
                                        val selected = state.active &&
                                            channel.streamUrl == state.selectedStationUrl
                                        MockupStationCard(
                                            name = channel.name,
                                            subtitle = if (selected) "تعليق خارجي" else "تعليق خارجي",
                                            selected = selected,
                                            connected = selected && !state.loading && !state.recovering,
                                            original = false,
                                            onClick = { onSelectStation(channel) },
                                        )
                                    }
                                }
                            }
                            if (state.recovering) {
                                Text(
                                    ExternalAudioRecoveryPolicy.RECOVERING_LABEL_AR,
                                    color = Color.White,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            } else if (state.loading) {
                                Text(
                                    "جارٍ تشغيل الصوتية…",
                                    color = Color.White,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                            if (state.active) {
                                Text(
                                    "بفر الصوتية: " + state.bufferedSeconds + " ثانية",
                                    color = Color.White.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                                if (state.delayCountdownSec > 0) {
                                    Text(
                                        "يجهز الصوت المتأخر خلال " +
                                            state.delayCountdownSec + " ثانية",
                                        color = Color.White.copy(alpha = 0.85f),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                state.savedPairOffsetMs?.let { saved ->
                                    Text(
                                        "إزاحة محفوظة لهذا الزوج (قناة + محطة): " +
                                            formatLiveOffsetAr(saved) +
                                            if (saved == state.offsetMs) " · مطبقة الآن" else "",
                                        color = Color.White.copy(alpha = 0.85f),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            } else {
                                Text(
                                    "اختر محطة بنفسك لتشغيل التعليق؛ لا يبدأ الصوت الخارجي تلقائيًا.",
                                    color = Color.White.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                            state.statusAr?.let {
                                Text(
                                    it,
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        }
                        // Left column: adjustment.
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(max = 460.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column {
                                    Text(
                                        "قيمة المزامنة",
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        if (state.audioPaused) {
                                            "الصوت متوقف · تُحسب الإزاحة: +" + pauseElapsedSec + " ثانية"
                                        } else {
                                            "التأخير الحالي للصوت"
                                        },
                                        color = Color.White.copy(alpha = 0.7f),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                Spacer(Modifier.weight(1f))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.dp, accent, RoundedCornerShape(10.dp))
                                        .background(accent.copy(alpha = 0.12f))
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        formatLiveOffsetSigned(
                                            state.offsetMs +
                                                if (state.audioPaused) pauseElapsedSec * 1000 else 0,
                                        ),
                                        color = accent,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            CompositionLocalProvider(
                                LocalLayoutDirection provides LayoutDirection.Ltr,
                            ) {
                                Column {
                                    Slider(
                                        value = state.offsetMs / 1000f,
                                        onValueChange = { seconds ->
                                            onOffsetChange((seconds * 10).roundToInt() * 100)
                                        },
                                        valueRange = -120f..120f,
                                        enabled = state.active,
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color.White,
                                            activeTrackColor = accent,
                                            inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(modifier = Modifier.fillMaxWidth()) {
                                        Text("-120", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                                        Spacer(Modifier.weight(1f))
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(accent.copy(alpha = 0.85f))
                                                .padding(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                formatLiveOffsetSigned(state.offsetMs),
                                                color = Color.White,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                        Spacer(Modifier.weight(1f))
                                        Text("+120", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            // One row, from the right: +5, +0.1, ⏸, -0.1, -5.
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MockupStepButton("+5", Modifier.weight(1f), state.active && state.offsetMs < 120_000) {
                                    onOffsetChange((state.offsetMs + 5_000).coerceIn(-120_000, 120_000))
                                }
                                MockupStepButton("+0.1", Modifier.weight(1f), state.active && state.offsetMs < 120_000) {
                                    onOffsetChange((state.offsetMs + 100).coerceIn(-120_000, 120_000))
                                }
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(if (state.active) accent else accent.copy(alpha = 0.35f))
                                        .clickable(enabled = state.active, onClick = onToggleAudioPaused),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        if (state.audioPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                        contentDescription = if (state.audioPaused) "استئناف الصوت" else "إيقاف الصوت مؤقتاً",
                                        tint = Color.White,
                                    )
                                }
                                MockupStepButton("-0.1", Modifier.weight(1f), state.active && state.offsetMs > -120_000) {
                                    onOffsetChange((state.offsetMs - 100).coerceIn(-120_000, 120_000))
                                }
                                MockupStepButton("-5", Modifier.weight(1f), state.active && state.offsetMs > -120_000) {
                                    onOffsetChange((state.offsetMs - 5_000).coerceIn(-120_000, 120_000))
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1.2f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (state.active) accent else accent.copy(alpha = 0.35f))
                                        .clickable(enabled = state.active, onClick = onToggleAutoSync)
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = Color.White)
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            if (state.sync.enabled) "إيقاف المزامنة" else "مزامنة تلقائية",
                                            color = Color.White,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                                        .background(Color.White.copy(alpha = 0.06f))
                                        .clickable(enabled = state.active && state.offsetMs != 0) { onOffsetChange(0) }
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("↺  تصفير", color = Color.White, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            if (state.sync.enabled || state.sync.phase == "failed") {
                                LiveAudioSyncProgress(state.sync)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = "مستوى صوت التعليق",
                                    tint = Color.White,
                                )
                                Spacer(Modifier.width(8.dp))
                                CompositionLocalProvider(
                                    LocalLayoutDirection provides LayoutDirection.Ltr,
                                ) {
                                    Slider(
                                        value = state.volume.toFloat(),
                                        onValueChange = { onVolumeChange(it.roundToInt().coerceIn(0, 100)) },
                                        valueRange = 0f..100f,
                                        enabled = state.active,
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color.White,
                                            activeTrackColor = accent,
                                            inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                                        ),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(state.volume.toString() + "%", color = Color.White)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.6f),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "يتم تطبيق التعديل فوراً على الصوت الخارجي",
                                    color = Color.White.copy(alpha = 0.7f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

/** Mockup station card: dark card, red frame + red ✓ + «متصل» when selected. */
@Composable
private fun MockupStationCard(
    name: String,
    subtitle: String,
    selected: Boolean,
    connected: Boolean,
    original: Boolean,
    onClick: () -> Unit,
) {
    val accent = Color(0xFFE50914)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) accent.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.05f))
            .border(
                1.dp,
                if (selected) accent else Color.White.copy(alpha = 0.16f),
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (original) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    tint = Color.White,
                )
            }
            Spacer(Modifier.width(10.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (connected) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.size(8.dp).clip(CircleShape).background(accent),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("متصل", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                subtitle,
                color = Color.White.copy(alpha = 0.65f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (selected) {
            Icon(Icons.Filled.CheckCircle, contentDescription = "مختارة", tint = accent)
        } else {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .border(2.dp, Color.White.copy(alpha = 0.45f), CircleShape),
            )
        }
    }
}

/** Mockup offset step button with small «s» under the number. */
@Composable
private fun MockupStepButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = if (enabled) 0.07f else 0.03f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Number and unit on one line, smaller so they fit side by side.
        Text(
            "$label s",
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.4f),
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}


@Composable
private fun LiveAudioSyncProgress(sync: LiveAudioSyncUiState) {
    Column {
        val target = sync.captureTargetSec.coerceAtLeast(1)
        Text(
            color = Color.White,
            text = when (sync.phase) {
                "collecting" -> "جارٍ التقاط الصوت للمقارنة…"
                "collecting-extended" -> "الفرق كبير؛ الالتقاط مستمر حتى يتداخل الصوتان…"
                "analysing" -> "جارٍ مقارنة بصمة القناة والصوتية…"
                "verifying" -> "طُبقت أول قراءة؛ قراءة تصحيح ضيقة بعد صوت جديد…"
                "tracking" -> "المزامنة تعمل؛ فحص انحراف كل دقيقتين داخل ±5 ثوانٍ"
                "failed" -> "توقفت المزامنة التلقائية"
                else -> "المزامنة التلقائية"
            },
        )
        Text(color = Color.White, text = "التقاط القناة: " + sync.referenceCapturedSec + "/" + target + " ثانية")
        LinearProgressIndicator(
            progress = { (sync.referenceCapturedSec.toFloat() / target).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Text(color = Color.White, text = "التقاط الصوتية: " + sync.externalCapturedSec + "/" + target + " ثانية")
        LinearProgressIndicator(
            progress = { (sync.externalCapturedSec.toFloat() / target).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (sync.extendedCapture) {
            Text(color = Color.White, text = "اكتمل 60/60؛ التاريخ يمتد حتى " + target + " ثانية لفرق أكبر من 60 ثانية.")
        }
        sync.diffMs?.let { diff ->
            Text(
                "النتيجة: " + formatLiveOffsetAr(diff.toInt()) +
                    (sync.matchPercent?.let { " · تطابق $it%" } ?: "") +
                    (sync.rivalMarginPercent?.let { " · هامش المنافس $it%" } ?: "") +
                    if (sync.matchedAudioMs > 0) {
                        " · صوت متطابق " + (sync.matchedAudioMs / 1000) + " ثانية"
                    } else {
                        ""
                    },
            )
        }
        sync.driftMs?.takeIf { it != 0L }?.let { drift ->
            Text(color = Color.White, text = "انحراف آخر فحص: " + formatLiveOffsetSigned(drift.toInt()))
        }
        sync.nextCheckSec?.takeIf { sync.phase == "tracking" || sync.phase == "verifying" }?.let { next ->
            Text(color = Color.White, text = "الفحص التالي بعد " + next + " ثانية")
        }
        sync.rejectionAr?.takeIf { it.isNotBlank() }?.let { Text(it, color = Color.White) }
    }
}

/**
 * Hosts the external-audio session for one live channel (Android actual owns
 * the station player, warm buffer, silent recovery and fingerprint auto-sync;
 * iOS is a no-op stub — the ball button is Android-only for now).
 *
 * [playing] is the user's play intent for the picture, not the snapshot's
 * isPlaying: during a picture-delay pause-hold the commentary must keep
 * playing. [onOriginalMuted] mutes/unmutes the channel's own audio; it is
 * only ever unmuted by the user's explicit original-audio choice, channel
 * change or leaving Live TV — never by an error. [onStateChange] reports the
 * session state (active/offset) so the runtime can apply the picture delay
 * and silent main-channel recovery.
 */
@Composable
internal expect fun LiveExternalAudioHost(
    channelKey: String,
    channelName: String,
    playing: Boolean,
    showDialog: Boolean,
    onDismissDialog: () -> Unit,
    onOriginalMuted: (Boolean) -> Unit,
    onStateChange: (LiveExternalAudioUiState) -> Unit,
)

/**
 * Marks composition inside the Live TV section. While it is present, leaving
 * the player for the catalogue parks the station muted/filling; disposing it
 * (leaving Live TV) zeroes the warm buffer. Android actual; iOS no-op.
 */
@Composable
internal expect fun LiveExternalAudioSectionEffect()

/**
 * Negative-offset picture delay, best-effort on the existing player
 * pause/seek/speed mechanisms (mobile has no disk recording of the channel):
 *
 *  - Increasing delay: seek back inside the live/DVR window when that
 *    picture exists (instant), otherwise hold the picture paused for the
 *    remainder while the commentary keeps playing, then resume without
 *    jumping to the live edge. Limit: on a non-seekable live stream whose
 *    window does not cover the hold, the provider/ExoPlayer may jump to the
 *    live edge on resume and the applied delay is then only approximate.
 *  - Decreasing delay: seek forward when buffered picture allows, otherwise
 *    play at 1.04x until the delay has shrunk.
 *
 * One loop reads the latest target continuously (TV MainDelayController):
 * extra slider moves extend/shorten the current hold, never restart it.
 * [resetKey] changes per channel so a channel switch starts from zero
 * applied delay (the new channel is at its live edge).
 */
@Composable
internal fun LivePictureDelayEffect(
    targetDelayMs: Int,
    resetKey: String,
    controller: PlayerEngineController?,
    snapshot: PlayerPlaybackSnapshot,
    userWantsPlay: Boolean,
    onAppliedChange: (appliedMs: Int, holding: Boolean) -> Unit,
) {
    val latestTarget by rememberUpdatedState(targetDelayMs.coerceIn(0, 120_000))
    val latestSnapshot by rememberUpdatedState(snapshot)
    val latestUserWantsPlay by rememberUpdatedState(userWantsPlay)
    val latestOnApplied by rememberUpdatedState(onAppliedChange)

    DisposableEffect(controller, resetKey) {
        onDispose {
            // Leaving the channel/player: never leave speed or a hold behind.
            runCatching { controller?.setPlaybackSpeed(1f) }
            if (latestUserWantsPlay) runCatching { controller?.play() }
            latestOnApplied(0, false)
        }
    }

    LaunchedEffect(controller, resetKey) {
        val engine = controller ?: return@LaunchedEffect
        var applied = 0
        while (true) {
            val target = latestTarget
            if (target == applied || !latestUserWantsPlay) {
                latestOnApplied(applied, false)
                delay(150)
                continue
            }
            if (target > applied) {
                var remaining = (target - applied).toLong()
                val snap = latestSnapshot
                // Instant part: seek back into buffered/DVR picture.
                if (snap.durationMs > 0 && snap.positionMs > 250) {
                    val back = minOf(remaining, snap.positionMs)
                    if (back > 250) {
                        runCatching { engine.seekBy(-back) }
                        applied += back.toInt()
                        remaining -= back
                        latestOnApplied(applied, false)
                    }
                }
                if (remaining > 0 && latestUserWantsPlay) {
                    // Calculated pause-hold for the rest; commentary keeps playing.
                    runCatching { engine.pause() }
                    var mark = TimeSource.Monotonic.markNow()
                    try {
                        while (applied < latestTarget && latestUserWantsPlay) {
                            delay(100)
                            val elapsed = mark.elapsedNow().inWholeMilliseconds
                            mark = TimeSource.Monotonic.markNow()
                            applied = minOf(latestTarget, applied + elapsed.toInt())
                            latestOnApplied(applied, true)
                        }
                    } finally {
                        latestOnApplied(applied, false)
                        if (latestUserWantsPlay) runCatching { engine.play() }
                    }
                }
            } else {
                var remaining = (applied - target).toLong()
                val snap = latestSnapshot
                val bufferedAhead = (snap.bufferedPositionMs - snap.positionMs).coerceAtLeast(0L)
                if (snap.durationMs > 0 && bufferedAhead > 250) {
                    val forward = minOf(remaining, bufferedAhead)
                    if (forward > 250) {
                        runCatching { engine.seekBy(forward) }
                        applied -= forward.toInt()
                        remaining -= forward
                        latestOnApplied(applied, false)
                    }
                }
                if (remaining > 0 && latestUserWantsPlay) {
                    // 4% faster closes 40 ms of delay per second.
                    runCatching { engine.setPlaybackSpeed(ExternalAudioSyncPolicy.DRIFT_CORRECTION_SPEED) }
                    var mark = TimeSource.Monotonic.markNow()
                    try {
                        while (applied > latestTarget && latestUserWantsPlay) {
                            delay(200)
                            val elapsed = mark.elapsedNow().inWholeMilliseconds
                            mark = TimeSource.Monotonic.markNow()
                            val closed = (elapsed * 4 / 100).toInt().coerceAtLeast(0)
                            applied = maxOf(latestTarget, applied - closed)
                            latestOnApplied(applied, false)
                        }
                    } finally {
                        runCatching { engine.setPlaybackSpeed(1f) }
                    }
                }
            }
            delay(120)
        }
    }
}
