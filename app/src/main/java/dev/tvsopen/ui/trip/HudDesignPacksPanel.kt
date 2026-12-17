package dev.tvsopen.ui.trip

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.tvsopen.trip.HudDesignPackSummary
import dev.tvsopen.trip.HudDesignPackTemplate
import dev.tvsopen.trip.HudLayout
import dev.tvsopen.trip.HudPreset
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.ui.theme.LocalTilePalette

internal const val IMPORT_DESIGN_PACK_BUTTON_TAG = "import_design_pack_button"
internal const val EXPORT_SAMPLE_PACK_BUTTON_TAG = "export_sample_design_pack_button"

private val PACK_IMPORT_MIME_TYPES = arrayOf("application/zip", "application/octet-stream", "*/*")

internal class DesignPackActions(
    val onOpenPacksDrawer: () -> Unit = {},
    val onSelectLayoutPack: (String?) -> Unit = {},
    val onImportPack: () -> Unit = {},
    val onExportSamplePack: () -> Unit = {},
    val onDeletePack: (String) -> Unit = {},
    val onApplyLayout: (HudPreset) -> Unit = {},
)

@Composable
internal fun rememberDesignPackActions(
    controller: TripReviewController,
    onOpenPacksDrawer: () -> Unit,
): DesignPackActions {
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) controller.importDesignPack(uri)
    }
    val exportSampleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri != null) controller.exportSampleDesignPack(uri)
    }
    return DesignPackActions(
        onOpenPacksDrawer = onOpenPacksDrawer,
        onSelectLayoutPack = controller::setLayoutDesignPack,
        onImportPack = { importLauncher.launch(PACK_IMPORT_MIME_TYPES) },
        onExportSamplePack = { exportSampleLauncher.launch(HudDesignPackTemplate.SUGGESTED_FILE_NAME) },
        onDeletePack = controller::deleteDesignPack,
        onApplyLayout = controller::applyPreset,
    )
}

/**
 * Right-hand drawer body for managing HUD Design Packs (`.hudpack` / `.zip`):
 * selecting the active clip-wide design pack, importing custom packs with SVGs/fonts/manifest,
 * placing the widget layouts a pack bundles, exporting a starter `.hudpack` template, and
 * deleting installed packs.
 */
@Suppress("LongParameterList") // stateless drawer body binding pack list, active selection, and import/export actions
@Composable
internal fun DesignPacksDrawerContent(
    packs: List<HudDesignPackSummary>,
    layoutPresets: List<HudPreset>,
    activePackId: String?,
    activePresetId: String?,
    statusMessage: String?,
    statusIsError: Boolean,
    onSelectPack: (String?) -> Unit,
    onImportPack: () -> Unit,
    onExportSamplePack: () -> Unit,
    onDeletePack: (String) -> Unit,
    onApplyLayout: (HudPreset) -> Unit,
) {
    Text(
        text = "Apply a custom design pack across this clip's HUD, or mix packs per element inside Element Options.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onImportPack,
            modifier = Modifier
                .weight(1f)
                .testTag(IMPORT_DESIGN_PACK_BUTTON_TAG),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Import pack")
        }
        OutlinedButton(
            onClick = onExportSamplePack,
            modifier = Modifier
                .weight(1f)
                .testTag(EXPORT_SAMPLE_PACK_BUTTON_TAG),
        ) {
            Icon(Icons.Filled.FileDownload, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Sample .hudpack")
        }
    }
    if (statusMessage != null) {
        PackStatusPill(message = statusMessage, isError = statusIsError)
    }

    DesignPackRow(
        title = "Default (Built-in)",
        subtitle = "Standard high-contrast telemetry cards, gauges, bars & telltales",
        selected = activePackId == null,
        tag = "design_pack_row_default",
        onSelect = { onSelectPack(null) },
        onDelete = null,
    )
    for (pack in packs) {
        val meta = listOfNotNull(
            pack.author?.let { "by $it" },
            pack.version?.let { "v$it" },
            pack.id,
        ).joinToString(" · ")
        DesignPackRow(
            title = pack.name,
            subtitle = meta,
            selected = activePackId == pack.id,
            tag = "design_pack_row_${pack.id}",
            onSelect = { onSelectPack(pack.id) },
            onDelete = { onDeletePack(pack.id) },
        )
        PackLayoutChips(
            packName = pack.name,
            layouts = layoutPresets.filter { it.designPackId == pack.id },
            activePresetId = activePresetId,
            onApplyLayout = onApplyLayout,
        )
    }
}

/** One chip per widget layout bundled in a pack; tapping replaces the clip's elements with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackLayoutChips(
    packName: String,
    layouts: List<HudPreset>,
    activePresetId: String?,
    onApplyLayout: (HudPreset) -> Unit,
) {
    if (layouts.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Place layout:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (layout in layouts) {
            FilterChip(
                selected = layout.id == activePresetId,
                onClick = { onApplyLayout(layout) },
                label = { Text(layout.name.removePrefix("$packName: ")) },
                modifier = Modifier.testTag("pack_layout_${layout.id}"),
            )
        }
    }
}

@Suppress("LongParameterList") // single selectable pack card row with optional delete action
@Composable
private fun DesignPackRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    tag: String,
    onSelect: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    Surface(
        onClick = onSelect,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
        shape = RoundedCornerShape(12.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Row(
            modifier = Modifier.padding(
                start = 12.dp,
                end = if (onDelete != null) 4.dp else 12.dp,
                top = 10.dp,
                bottom = 10.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete $title")
                }
            }
        }
    }
}

@Composable
private fun PackStatusPill(message: String, isError: Boolean) {
    val border = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline
    val textColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(1.dp, border),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/**
 * Per-element Design Pack override selector inside `SelectedElementPanel`, enabling
 * granular mixing of packs (e.g., following the clip's active pack, pinning one widget
 * back to `Default`, or assigning a specific imported pack to just this widget).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ElementDesignPackSelector(
    packs: List<HudDesignPackSummary>,
    layoutPackId: String?,
    widgetPackId: String?,
    onSelectWidgetPack: (String?) -> Unit,
) {
    if (packs.isEmpty() && widgetPackId == null && layoutPackId == null) return
    val layoutPackName = layoutPackId?.let { id -> packs.firstOrNull { it.id == id }?.name ?: id } ?: "Default"
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Pack:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        FilterChip(
            selected = widgetPackId == null,
            onClick = { onSelectWidgetPack(null) },
            label = { Text("Layout ($layoutPackName)") },
            modifier = Modifier.testTag("element_pack_inherit"),
        )
        if (layoutPackId != null || widgetPackId.equals(HudLayout.DEFAULT_PACK_ID, ignoreCase = true)) {
            FilterChip(
                selected = widgetPackId.equals(HudLayout.DEFAULT_PACK_ID, ignoreCase = true),
                onClick = { onSelectWidgetPack(HudLayout.DEFAULT_PACK_ID) },
                label = { Text("Default") },
                modifier = Modifier.testTag("element_pack_default"),
            )
        }
        for (pack in packs) {
            FilterChip(
                selected = widgetPackId == pack.id,
                onClick = { onSelectWidgetPack(pack.id) },
                label = { Text(pack.name) },
                modifier = Modifier.testTag("element_pack_${pack.id}"),
            )
        }
    }
}
