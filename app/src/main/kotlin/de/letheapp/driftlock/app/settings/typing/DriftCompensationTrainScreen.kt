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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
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
import de.letheapp.driftlock.app.components.FlorisBottomBar
import de.letheapp.driftlock.app.components.FlorisBottomBarPrimaryButton
import de.letheapp.driftlock.app.components.FlorisBottomBarSecondaryButton
import de.letheapp.driftlock.app.components.FlorisScreenNg
import de.letheapp.driftlock.app.components.ScrollableScreenColumn
import de.letheapp.driftlock.inferFlorisApplication
import org.florisboard.lib.compose.stringRes

// A short per-language sentence that touches most letter keys, used as the ground-truth text for the guided
// drift-calibration exercise (see de.letheapp.driftlock.ime.keyboard3.touch.drift.WordCalibrationSession).
private val trainingSentences = mapOf(
    "de" to "Zwölf Boxkämpfer jagen Eva quer über den Sylter Deich",
    "en" to "The quick brown fox jumps over the lazy dog",
)

private fun trainingSentenceFor(language: String): String =
    trainingSentences[language] ?: trainingSentences.getValue("en")

/**
 * Guided "retype this sentence" exercise for [de.letheapp.driftlock.ime.keyboard3.touch.drift.KeyOffsetStore]:
 * shows a short localized sentence, has the user retype it with this keyboard, and trains the drift calibration
 * against the known target words as each one is committed (see [de.letheapp.driftlock.FlorisApplication.wordCalibrationSession]
 * and its consumption in [de.letheapp.driftlock.ime.keyboard3.ImeController.emitText]).
 */
@Composable
fun DriftCompensationTrainScreen(fromSetup: Boolean) {
    val navController = LocalNavController.current
    val context = LocalContext.current
    val application = remember { context.inferFlorisApplication() }
    val language = remember { application.subtypeManager.value.activeSubtype.primaryLocale.language }
    val sentence = remember(language) { trainingSentenceFor(language) }
    val targetWords = remember(sentence) { sentence.split(" ") }

    var input by remember { mutableStateOf("") }
    var showIntroDialog by remember { mutableStateOf(fromSetup) }
    val remaining by application.wordCalibrationSession.value.remaining.collectAsState()

    DisposableEffect(sentence) {
        application.wordCalibrationSession.value.start(targetWords)
        onDispose { application.wordCalibrationSession.value.cancel() }
    }

    fun finish() {
        application.wordCalibrationSession.value.cancel()
        if (fromSetup) {
            navController.navigate(Routes.Settings.Home) {
                popUpTo(Routes.Settings.DriftCompensationTrain::class) { inclusive = true }
            }
        } else {
            navController.popBackStack()
        }
    }

    FlorisScreenNg(
        title = stringRes(R.string.settings__drift__train__title),
        previewFieldVisible = true,
        bottomBar = {
            FlorisBottomBar {
                Spacer(Modifier.weight(1f))
                if (fromSetup) {
                    FlorisBottomBarSecondaryButton(
                        text = stringRes(R.string.setup__drift_train__skip_btn),
                        onClick = { finish() },
                    )
                }
                FlorisBottomBarPrimaryButton(
                    text = stringRes(R.string.settings__drift__train__save_btn),
                    onClick = { finish() },
                )
            }
        },
    ) { contentPadding ->
        ScrollableScreenColumn(contentPadding) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = stringRes(R.string.settings__drift__train__instructions))
                Spacer(Modifier.height(8.dp))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(text = sentence, modifier = Modifier.padding(16.dp))
                }
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringRes(R.string.settings__drift__train__input_placeholder)) },
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = if (remaining > 0) {
                        stringRes(R.string.settings__drift__train__progress, "remaining" to remaining.toString())
                    } else {
                        stringRes(R.string.settings__drift__train__done)
                    },
                )
            }
        }
    }

    if (showIntroDialog) {
        AlertDialog(
            onDismissRequest = { showIntroDialog = false },
            title = { Text(stringRes(R.string.setup__drift_train__intro_title)) },
            text = { Text(stringRes(R.string.setup__drift_train__intro_message)) },
            confirmButton = {
                TextButton(onClick = { showIntroDialog = false }) {
                    Text(stringRes(R.string.setup__drift_train__intro_continue_btn))
                }
            },
        )
    }
}
