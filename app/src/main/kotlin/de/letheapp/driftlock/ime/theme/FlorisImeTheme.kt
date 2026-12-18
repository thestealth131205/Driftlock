/*
 * Copyright (C) 2021-2026 The FlorisBoard Contributors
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

package de.letheapp.driftlock.ime.theme

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.core.graphics.ColorUtils
import de.letheapp.driftlock.app.FlorisPreferenceStore
import de.letheapp.driftlock.ime.keyboard3.LocalImeController
import de.letheapp.driftlock.ime.window.LocalWindowController
import dev.patrickgold.jetpref.datastore.model.collectAsState
import org.florisboard.lib.snygg.SnyggAnnotationRule
import org.florisboard.lib.snygg.SnyggSinglePropertySetEditor
import org.florisboard.lib.snygg.SnyggStylesheet
import org.florisboard.lib.snygg.ui.ProvideSnyggTheme
import org.florisboard.lib.snygg.ui.rememberSnyggTheme
import org.florisboard.lib.snygg.value.SnyggStaticColorValue

/**
 * CSS-custom-property-like variable names in the `@defines` block that drive the primary
 * accent color of a theme (e.g. the Enter key, glide trail, active clipboard chip).
 */
private const val PrimaryVar = "--primary"
private const val PrimaryVariantVar = "--primary-variant"

/**
 * Substitutes [accentColor] for the hardcoded `--primary`/`--primary-variant` values of
 * [this] stylesheet, but only if:
 * - the user has actually chosen a custom accent color ([accentColor] is specified), and
 * - the theme currently hardcodes `--primary` as a static color (themes that already use
 *   `dynamic-light-color(...)`/`dynamic-dark-color(...)`, e.g. the Material You variants,
 *   already react to the system/dynamic accent color via [ProvideSnyggTheme] and are left
 *   untouched here to avoid double-applying the override).
 *
 * If the user hasn't set a custom accent color, the original stylesheet (and thus the
 * theme's own hardcoded look) is returned unchanged.
 */
private fun SnyggStylesheet.withAccentColorOverride(accentColor: Color): SnyggStylesheet {
    if (accentColor.isUnspecified) return this
    val editor = this.edit()
    val definesEditor = editor.rules[SnyggAnnotationRule.Defines] as? SnyggSinglePropertySetEditor
        ?: return this
    if (definesEditor.properties[PrimaryVar] !is SnyggStaticColorValue) {
        return this
    }
    definesEditor.properties[PrimaryVar] = SnyggStaticColorValue(accentColor)
    if (definesEditor.properties[PrimaryVariantVar] is SnyggStaticColorValue) {
        definesEditor.properties[PrimaryVariantVar] = SnyggStaticColorValue(accentColor.darkenedVariant())
    }
    return editor.build()
}

/**
 * Darkens [this] color the same way the stock theme stylesheets derive their `--primary-variant`
 * from `--primary` (a ~20% blend towards black), used for pressed/active accent states.
 */
private fun Color.darkenedVariant(): Color {
    val blended = ColorUtils.blendARGB(this.toArgb(), android.graphics.Color.BLACK, 0.2f)
    return Color(blended)
}

@Composable
fun FlorisImeTheme(content: @Composable () -> Unit) {
    val imeController = LocalImeController.current
    val themeController = LocalThemeController.current
    val windowController = LocalWindowController.current

    val prefs by FlorisPreferenceStore
    val accentColor by prefs.theme.accentColor.collectAsState()

    val activeTheme by themeController.effectiveTheme.collectAsState()

    val assetResolver = remember(activeTheme) {
        FlorisAssetResolver(activeTheme)
    }
    val effectiveStylesheet = remember(activeTheme, accentColor) {
        activeTheme.stylesheet.withAccentColorOverride(accentColor)
    }
    val snyggTheme = rememberSnyggTheme(effectiveStylesheet, assetResolver)
    val windowSpec by windowController.activeWindowSpec.collectAsState()
    val fontScale by remember { derivedStateOf { windowSpec.fontScale } }

    val imeState by imeController.activeState.collectAsState()
    val touchLayerId by remember { derivedStateOf { imeState.touchLayerId } }
    val inputShiftState by remember { derivedStateOf { imeState.flags.inputShiftState } }
    val attributes = remember(touchLayerId, inputShiftState) {
        mapOf(
            ImeUiAttrs.Layer.eq(touchLayerId),
            ImeUiAttrs.ShiftState.eq(inputShiftState),
        )
    }

    MaterialTheme {
        CompositionLocalProvider(
            LocalTextStyle provides TextStyle.Default,
        ) {
            ProvideSnyggTheme(
                snyggTheme = snyggTheme,
                dynamicAccentColor = accentColor,
                fontSizeMultiplier = fontScale,
                assetResolver = assetResolver,
                rootAttributes = attributes,
                content = content,
                materialYouFlags = activeTheme.config.materialYouFlags
            )
        }
    }
}
