package com.nuvio.app.features.library

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeCatalogRowSection
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal fun libraryHomePinKey(source: LibrarySourceMode, sectionType: String): String =
    "${source.name}:$sectionType"

@Composable
internal fun LibraryHomePinControls(
    source: LibrarySourceMode,
    sections: List<LibrarySection>,
    pins: Set<String>,
) {
    if (sections.isEmpty()) return
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        sections.distinctBy { it.type }.forEach { section ->
            val pinned = libraryHomePinKey(source, section.type) in pins
            FilterChip(
                selected = pinned,
                onClick = { LibraryDisplaySettingsRepository.toggleHomePin(source, section.type) },
                label = {
                    Text(stringResource(
                        if (pinned) Res.string.library_unpin_from_home else Res.string.library_pin_to_home,
                        section.displayTitle,
                    ))
                },
            )
        }
    }
}

internal fun LazyListScope.pinnedLibraryHomeRows(
    source: LibrarySourceMode,
    sections: List<LibrarySection>,
    padding: Dp,
    settings: LibraryDisplaySettingsUiState,
    onPosterClick: ((MetaPreview) -> Unit)?,
    onPosterLongClick: ((MetaPreview) -> Unit)?,
    onCatalogClick: ((HomeCatalogSection) -> Unit)?,
) {
    sections.distinctBy { it.type }.filter {
        it.items.isNotEmpty() && libraryHomePinKey(source, it.type) in settings.homePins
    }.forEach { section ->
        val key = libraryHomePinKey(source, section.type)
        item(key = "library-pin:$key") {
            val entries = section.items.take(24).map(LibraryItem::toMetaPreview)
            val row = HomeCatalogSection(
                key = "library-pin:$key",
                title = section.displayTitle,
                subtitle = "",
                addonName = "",
                target = CatalogTarget.Library(
                    contentType = section.items.first().type,
                    sectionType = section.type,
                    sortOption = settings.sortOption,
                ),
                items = entries,
                availableItemCount = section.items.size,
                hasMore = section.items.size > entries.size,
            )
            HomeCatalogRowSection(
                section = row,
                sectionPadding = padding,
                onViewAllClick = onCatalogClick?.let { { it(row) } },
                onPosterClick = onPosterClick,
                onPosterLongClick = onPosterLongClick,
            )
        }
    }
}
