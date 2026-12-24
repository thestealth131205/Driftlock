/*
 * Copyright (C) 2026 The FlorisBoard Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package de.letheapp.driftlock.app.settings.typing

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.letheapp.driftlock.R
import de.letheapp.driftlock.app.LocalNavController
import de.letheapp.driftlock.app.Routes
import de.letheapp.driftlock.app.components.FlorisScreenNg
import de.letheapp.driftlock.app.components.ScrollableScreenColumn
import de.letheapp.driftlock.app.components.SegmentedListColumn
import de.letheapp.driftlock.ime.keyboard3.touch.drift.DriftCheckVerdict
import de.letheapp.driftlock.ime.keyboard3.touch.drift.DriftStats
import de.letheapp.driftlock.inferFlorisApplication
import dev.patrickgold.jetpref.datastore.ui.Preference
import org.florisboard.lib.compose.stringRes

/**
 * Entry point for the touch-drift calibration feature (see
 * [de.letheapp.driftlock.ime.keyboard3.touch.drift.KeyOffsetStore]): lets the user wipe the learned calibration
 * or jump into the guided retype-this-sentence training exercise ([DriftCompensationTrainScreen]).
 */
@Composable
fun DriftCompensationScreen() {
    val navController = LocalNavController.current
    val context = LocalContext.current
    var showResetConfirm by remember { mutableStateOf(false) }
    var stats by remember { mutableStateOf(context.inferFlorisApplication().keyOffsetStore.value.stats()) }

    FlorisScreenNg(
        title = stringRes(R.string.settings__drift__title),
        previewFieldVisible = true,
    ) { contentPadding ->
        ScrollableScreenColumn(contentPadding) {
            Text(
                text = stringRes(R.string.settings__drift__explanation),
                modifier = Modifier.padding(16.dp),
            )
            DriftStatusText(stats)
            SegmentedListColumn {
                val count = 2
                Preference(
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    title = stringRes(R.string.settings__drift__train__label),
                    summary = stringRes(R.string.settings__drift__train__summary),
                    onClick = {
                        navController.navigate(Routes.Settings.DriftCompensationTrain(fromSetup = false))
                    },
                )
                Preference(
                    shapes = ListItemDefaults.segmentedShapes(1, count),
                    title = stringRes(R.string.settings__drift__reset__label),
                    summary = stringRes(R.string.settings__drift__reset__summary),
                    onClick = { showResetConfirm = true },
                )
            }
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringRes(R.string.settings__drift__reset__confirm_title)) },
            text = { Text(stringRes(R.string.settings__drift__reset__confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    val store = context.inferFlorisApplication().keyOffsetStore.value
                    store.reset()
                    stats = store.stats()
                    showResetConfirm = false
                }) {
                    Text(stringRes(R.string.action__reset))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text(stringRes(R.string.action__cancel))
                }
            },
        )
    }
}

/** Shows how the self-checking drift compensation is doing, based on the recent-words window. */
@Composable
private fun DriftStatusText(stats: DriftStats) {
    val lines = buildList {
        if (stats.wordsObserved == 0 || stats.missRate.total == 0) {
            add(stringRes(R.string.settings__drift__status__empty))
        } else {
            val missRate = String.format(java.util.Locale.getDefault(), "%.1f %%", stats.missRate.rate * 100f)
            add(
                stringRes(
                    R.string.settings__drift__status__summary,
                    "words" to stats.wordsObserved.toString(),
                    "miss_rate" to missRate,
                    "keys" to stats.calibratedKeys.toString(),
                    "fine" to stats.fineTunedKeys.toString(),
                )
            )
        }
        if (stats.isCheckRunning) {
            add(stringRes(R.string.settings__drift__status__check_running))
        } else {
            when (stats.lastVerdict) {
                DriftCheckVerdict.BETTER -> add(stringRes(R.string.settings__drift__status__verdict_better))
                DriftCheckVerdict.WORSE -> add(stringRes(R.string.settings__drift__status__verdict_worse))
                DriftCheckVerdict.NEUTRAL -> add(stringRes(R.string.settings__drift__status__verdict_neutral))
                DriftCheckVerdict.INCONCLUSIVE -> add(stringRes(R.string.settings__drift__status__verdict_inconclusive))
                null -> Unit
            }
        }
    }
    Text(
        text = lines.joinToString("\n"),
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    )
}
