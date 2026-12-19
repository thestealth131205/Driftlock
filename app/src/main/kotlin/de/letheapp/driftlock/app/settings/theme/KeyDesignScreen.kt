/*
 * Copyright (C) 2026 Dennis Bassy (TheStealth)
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

package de.letheapp.driftlock.app.settings.theme

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.FormatColorText
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Interests
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.letheapp.driftlock.R
import de.letheapp.driftlock.app.FlorisPreferenceStore
import de.letheapp.driftlock.app.components.FlorisScreenNg
import de.letheapp.driftlock.app.components.ScrollableScreenColumn
import de.letheapp.driftlock.app.components.SegmentedListColumn
import dev.patrickgold.jetpref.datastore.model.collectAsState
import dev.patrickgold.jetpref.datastore.ui.ColorPickerPreference
import dev.patrickgold.jetpref.datastore.ui.DialogSliderPreference
import dev.patrickgold.jetpref.datastore.ui.Preference
import dev.patrickgold.jetpref.datastore.ui.SwitchPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.florisboard.lib.compose.stringRes
import org.florisboard.lib.snygg.color.ColorMappings
import java.io.File

private const val BackgroundImageDir = "keyboard_background"

/** Neutral tones on top of the stock accent palette, since keys/labels are usually black/white/grey. */
private val KeyDesignColors = arrayOf(
    Color.White,
    Color(0xFFBDBDBD),
    Color(0xFF616161),
    Color(0xFF212121),
    Color.Black,
) + ColorMappings.colors

/**
 * DriftLock design editor: overrides key background, label text and symbol colors of the active theme
 * and sets one image as background spanning all keys. Applied live in
 * [de.letheapp.driftlock.ime.theme.FlorisImeTheme] and
 * [de.letheapp.driftlock.ime.keyboard3.ui.ImeKeyboardBox]; the preview field lets the user check the result.
 */
@Composable
fun KeyDesignScreen() {
    val prefs by FlorisPreferenceStore
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val backgroundImage by prefs.theme.keyboardBackgroundImage.collectAsState()

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val path = withContext(Dispatchers.IO) { copyBackgroundImage(context, uri) }
            if (path != null) {
                prefs.theme.keyboardBackgroundImage.set(path)
            } else {
                Toast.makeText(context, R.string.settings__key_design__image_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    FlorisScreenNg(
        title = stringRes(R.string.settings__key_design__title),
        previewFieldVisible = true,
    ) { contentPadding ->
        ScrollableScreenColumn(contentPadding) {
            Text(
                text = stringRes(R.string.settings__key_design__explanation),
                modifier = Modifier.padding(16.dp),
            )

            SegmentedListColumn(title = stringRes(R.string.settings__key_design__colors__title)) {
                val count = 4
                KeyDesignColorPreference(
                    pref = prefs.theme.keyBackgroundColor,
                    index = 0,
                    count = count,
                    title = stringRes(R.string.settings__key_design__key_background__label),
                    icon = Icons.Default.FormatColorFill,
                )
                KeyDesignColorPreference(
                    pref = prefs.theme.keyTextColor,
                    index = 1,
                    count = count,
                    title = stringRes(R.string.settings__key_design__key_text__label),
                    icon = Icons.Default.FormatColorText,
                )
                KeyDesignColorPreference(
                    pref = prefs.theme.keySymbolColor,
                    index = 2,
                    count = count,
                    title = stringRes(R.string.settings__key_design__key_symbol__label),
                    icon = Icons.Default.Interests,
                    enabledIf = { prefs.theme.keySymbolColorAuto isEqualTo false },
                )
                SwitchPreference(
                    prefs.theme.keySymbolColorAuto,
                    shapes = ListItemDefaults.segmentedShapes(3, count),
                    icon = Icons.Default.BrightnessAuto,
                    title = stringRes(R.string.settings__key_design__key_symbol_auto__label),
                    summary = stringRes(R.string.settings__key_design__key_symbol_auto__summary),
                )
            }

            SegmentedListColumn(title = stringRes(R.string.settings__key_design__image__title)) {
                val hasImage = backgroundImage.isNotBlank()
                val count = if (hasImage) 3 else 1
                Preference(
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    icon = Icons.Default.Image,
                    title = stringRes(R.string.settings__key_design__image_pick__label),
                    summary = stringRes(
                        if (hasImage) {
                            R.string.settings__key_design__image_pick__summary_set
                        } else {
                            R.string.settings__key_design__image_pick__summary_unset
                        }
                    ),
                    onClick = {
                        imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                )
                if (hasImage) {
                    DialogSliderPreference(
                        prefs.theme.keyOpacityOverImage,
                        shapes = ListItemDefaults.segmentedShapes(1, count),
                        icon = Icons.Default.Opacity,
                        title = stringRes(R.string.settings__key_design__key_opacity__label),
                        valueLabel = { stringRes(R.string.unit__percent__symbol, "v" to it) },
                        min = 0,
                        max = 100,
                        stepIncrement = 5,
                    )
                    Preference(
                        shapes = ListItemDefaults.segmentedShapes(2, count),
                        icon = Icons.Default.HideImage,
                        title = stringRes(R.string.settings__key_design__image_remove__label),
                        onClick = {
                            scope.launch {
                                prefs.theme.keyboardBackgroundImage.set("")
                                withContext(Dispatchers.IO) { clearBackgroundImages(context) }
                            }
                        },
                    )
                }
            }

            SegmentedListColumn {
                Preference(
                    shapes = ListItemDefaults.segmentedShapes(0, 1),
                    icon = Icons.Default.Restore,
                    title = stringRes(R.string.settings__key_design__reset__label),
                    summary = stringRes(R.string.settings__key_design__reset__summary),
                    onClick = {
                        scope.launch {
                            prefs.theme.keyBackgroundColor.set(Color.Unspecified)
                            prefs.theme.keyTextColor.set(Color.Unspecified)
                            prefs.theme.keySymbolColor.set(Color.Unspecified)
                            prefs.theme.keySymbolColorAuto.set(false)
                            prefs.theme.keyOpacityOverImage.reset()
                            prefs.theme.keyboardBackgroundImage.set("")
                            withContext(Dispatchers.IO) { clearBackgroundImages(context) }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun KeyDesignColorPreference(
    pref: dev.patrickgold.jetpref.datastore.model.PreferenceData<Color>,
    index: Int,
    count: Int,
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabledIf: @Composable dev.patrickgold.jetpref.datastore.model.PreferenceDataEvaluatorScope.() -> Boolean = { true },
) {
    ColorPickerPreference(
        pref = pref,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        title = title,
        defaultValueLabel = stringRes(R.string.settings__key_design__theme_default),
        icon = icon,
        defaultColors = KeyDesignColors,
        showAlphaSlider = false,
        enableAdvancedLayout = true,
        enabledIf = enabledIf,
    )
}

/**
 * Copies the picked image into app-private storage (content URIs from the photo picker are not
 * readable from the IME process forever). Uses a fresh file name per pick so the image loader
 * doesn't serve a cached old image for the same path.
 */
private fun copyBackgroundImage(context: Context, uri: Uri): String? {
    return runCatching {
        val dir = File(context.filesDir, BackgroundImageDir).apply { mkdirs() }
        val target = File(dir, "bg_${System.currentTimeMillis()}")
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: return null
        dir.listFiles()?.filter { it != target }?.forEach { it.delete() }
        target.absolutePath
    }.getOrNull()
}

private fun clearBackgroundImages(context: Context) {
    File(context.filesDir, BackgroundImageDir).listFiles()?.forEach { it.delete() }
}
