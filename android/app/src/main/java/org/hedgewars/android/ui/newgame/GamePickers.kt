package org.hedgewars.android.ui.newgame

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.hedgewars.android.R
import org.hedgewars.android.config.MapChoice
import org.hedgewars.android.config.MapGen
import org.hedgewars.android.data.PackContentIndex
import org.hedgewars.android.ui.common.HwChip
import org.hedgewars.android.ui.common.PackImage
import org.hedgewars.android.ui.common.SelectableTile
import org.hedgewars.android.ui.theme.HwColors
import java.io.File

/** One of the five map-selection modes shown as chips. */
enum class MapKind { RANDOM, MAZE, PERLIN, FORTS, NAMED }

fun MapKind.toGen(): MapGen = when (this) {
    MapKind.MAZE -> MapGen.MAZE
    MapKind.PERLIN -> MapGen.PERLIN
    MapKind.FORTS -> MapGen.FORTS
    MapKind.RANDOM, MapKind.NAMED -> MapGen.REGULAR
}

/**
 * Map picker: a row of kind chips (Random / Maze / Perlin / Forts / Map), then
 * either a thumbnail strip of named maps or the generated-terrain controls.
 */
@Composable
fun MapPicker(
    dataDir: File,
    packIndex: PackContentIndex,
    kind: MapKind,
    onKind: (MapKind) -> Unit,
    namedMaps: List<String>,
    selectedMap: String?,
    onSelectMap: (String) -> Unit,
    featureSize: Float,
    onFeatureSize: (Float) -> Unit,
    fortDistance: Float,
    onFortDistance: (Float) -> Unit,
    seed: String,
    onReseed: () -> Unit,
    /**
     * Range of the terrain-size slider. The network room uses the desktop's
     * own 1..25, because the value it publishes is read by other players'
     * clients as well.
     */
    featureRange: ClosedFloatingPointRange<Float> = 12f..100f,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Five chips no longer fit a portrait phone: let the row scroll.
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HwChip(stringResource(R.string.map_kind_random), kind == MapKind.RANDOM) { onKind(MapKind.RANDOM) }
            HwChip(stringResource(R.string.map_kind_maze), kind == MapKind.MAZE) { onKind(MapKind.MAZE) }
            HwChip(stringResource(R.string.map_kind_perlin), kind == MapKind.PERLIN) { onKind(MapKind.PERLIN) }
            HwChip(stringResource(R.string.map_kind_forts), kind == MapKind.FORTS) { onKind(MapKind.FORTS) }
            HwChip(stringResource(R.string.map_kind_named), kind == MapKind.NAMED) { onKind(MapKind.NAMED) }
        }

        if (kind == MapKind.NAMED) {
            if (namedMaps.isEmpty()) {
                Text(stringResource(R.string.map_named_empty), color = HwColors.TextMuted,
                    style = MaterialTheme.typography.bodySmall)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(namedMaps, key = { it }) { name ->
                        MapTile(
                            previewRel = "Maps/$name/preview.png",
                            dataDir = dataDir,
                            packIndex = packIndex,
                            name = name,
                            selected = name == selectedMap,
                            onClick = { onSelectMap(name) },
                        )
                    }
                }
            }
        } else {
            // Generated terrain: seed + size, matching the desktop's random controls.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HwChip("🎲  " + stringResource(R.string.map_new_seed), selected = false, onClick = onReseed)
                Text(
                    seed.trim('{', '}').take(8),
                    style = MaterialTheme.typography.bodySmall,
                    color = HwColors.TextMuted,
                )
            }
            if (kind == MapKind.FORTS) {
                // Forts feed the same e$feature_size, but there it is the gap
                // between forts — the desktop's own 1..25 slider (default 12).
                Text(
                    stringResource(R.string.map_fort_distance, fortDistance.toInt()),
                    color = HwColors.TextMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                androidx.compose.material3.Slider(
                    value = fortDistance,
                    onValueChange = onFortDistance,
                    valueRange = 1f..25f,
                    steps = 23,
                )
            } else {
                Text(stringResource(R.string.map_terrain_size), color = HwColors.TextMuted,
                    style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.Slider(
                    value = featureSize.coerceIn(featureRange),
                    onValueChange = onFeatureSize,
                    valueRange = featureRange,
                )
            }
        }
    }
}

@Composable
private fun MapTile(
    previewRel: String,
    dataDir: File,
    packIndex: PackContentIndex,
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(140.dp),
    ) {
        SelectableTile(selected = selected, onClick = onClick, modifier = Modifier.fillMaxWidth().aspectRatio(2f)) {
            PackImage(
                rel = previewRel,
                dataDir = dataDir,
                index = packIndex,
                modifier = Modifier.fillMaxWidth().aspectRatio(2f).clip(RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Crop,
                placeholder = { Text("…", color = HwColors.TextMuted, modifier = Modifier.padding(8.dp)) },
            )
        }
        Text(
            name.replace('_', ' '),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) HwColors.Gold else HwColors.TextLight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp).fillMaxWidth(),
        )
    }
}

/** Theme picker: a horizontal strip of theme icons. */
@Composable
fun ThemePicker(
    dataDir: File,
    packIndex: PackContentIndex,
    themes: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(themes, key = { it }) { theme ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(84.dp),
            ) {
                SelectableTile(
                    selected = theme == selected,
                    onClick = { onSelect(theme) },
                    modifier = Modifier.size(72.dp),
                ) {
                    PackImage(
                        rel = "Themes/$theme/icon.png",
                        dataDir = dataDir,
                        index = packIndex,
                        modifier = Modifier.size(72.dp).padding(8.dp),
                        contentScale = ContentScale.Fit,
                        placeholder = {
                            Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                                Text(theme.take(2), color = HwColors.TextMuted)
                            }
                        },
                    )
                }
                Text(
                    theme,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (theme == selected) HwColors.Gold else HwColors.TextLight,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp).fillMaxWidth(),
                )
            }
        }
    }
}
