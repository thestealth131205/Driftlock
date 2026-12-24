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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.core.graphics.ColorUtils
import de.letheapp.driftlock.app.FlorisPreferenceStore
import de.letheapp.driftlock.ime.keyboard3.LocalImeController
import de.letheapp.driftlock.ime.window.LocalWindowController
import dev.patrickgold.jetpref.datastore.model.collectAsState
import org.florisboard.lib.snygg.Snygg
import org.florisboard.lib.snygg.SnyggAnnotationRule
import org.florisboard.lib.snygg.SnyggElementRule
import org.florisboard.lib.snygg.SnyggSelector
import org.florisboard.lib.snygg.SnyggSinglePropertySetEditor
import org.florisboard.lib.snygg.SnyggStylesheet
import org.florisboard.lib.snygg.ui.ProvideSnyggTheme
import org.florisboard.lib.snygg.ui.rememberSnyggTheme
import org.florisboard.lib.snygg.value.SnyggDefinedVarValue
import org.florisboard.lib.snygg.value.SnyggStaticColorValue
import org.florisboard.lib.snygg.value.SnyggValue

/**
 * CSS-custom-property-like variable names in the `@defines` block that drive the primary
 * accent color of a theme (e.g. the Enter key, glide trail, active clipboard chip).
 */
private const val PrimaryVar = "--primary"
private const val PrimaryVariantVar = "--primary-variant"
private const val OnPrimaryVar = "--on-primary"

/**
 * Substitutes [accentColor] for the hardcoded `--primary`/`--primary-variant` values of
 * [this] stylesheet, but only if:
 * - the user has actually chosen a custom accent color ([accentColor] is specified), and
 * - the theme currently hardcodes `--primary` as a static color (themes that already use
 *   `dynamic-light-color(...)`/`dynamic-dark-color(...)`, e.g. the Material You variants,
 *   already react to the system/dynamic accent color via [ProvideSnyggTheme] and are left
 *   untouched here to avoid double-applying the override).
 *
 * Also recomputes `--on-primary` (the Enter key's icon/label color) from [accentColor]'s own
 * luminance, so a light accent color (e.g. yellow) gets a dark icon and a dark accent color gets
 * a light one, instead of keeping the theme's own fixed `--on-primary` which was only tuned for
 * that theme's original primary color.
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
    if (definesEditor.properties[OnPrimaryVar] is SnyggStaticColorValue) {
        definesEditor.properties[OnPrimaryVar] = SnyggStaticColorValue(autoSymbolColorFor(accentColor))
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

/**
 * Chooses a light or dark symbol color based on [keyBackground]'s brightness, for the design
 * editor's "automatic symbol color" switch. Mirrors how [withKeyDesignOverrides] already picks a
 * readable label text color per key, just driven by luminance instead of a fixed theme default.
 */
private fun autoSymbolColorFor(keyBackground: Color): Color {
    val luminance = ColorUtils.calculateLuminance(keyBackground.toArgb())
    return if (luminance > 0.5) Color(0xFF212121) else Color(0xFFEEEEEE)
}

/**
 * User overrides from the DriftLock design editor (Settings → Theme → Design editor).
 * [Color.Unspecified] means "keep the theme's own value"; [keyOpacity] < 1 is only used while a
 * keyboard background image is set, so the image (drawn behind all keys) shines through.
 */
data class KeyDesignOverrides(
    val keyBackground: Color = Color.Unspecified,
    val keyText: Color = Color.Unspecified,
    val keySymbol: Color = Color.Unspecified,
    val keyOpacity: Float = 1f,
) {
    val isEmpty: Boolean
        get() = keyBackground.isUnspecified && keyText.isUnspecified && keyOpacity >= 1f
}

/**
 * Applies [overrides] to every `key` rule of [this] stylesheet:
 * - background: replaced by the custom key color (pressed rules get a darkened variant), except for
 *   accent keys (Enter) whose background refers to `--primary*` — those keep following the accent color.
 * - foreground (label text): replaced by the custom text color, except for rules using `--secondary*`
 *   (e.g. the caps-lock highlight), which stay a status indicator, and accent keys (Enter), which keep
 *   following `--on-primary` so their icon/label stays readable against the accent-colored background.
 * - opacity: multiplied into every resolved key background while a background image is active.
 *
 * Symbol (icon) color can't be expressed here, because Snygg uses `foreground` for both text and icons;
 * it is applied as a tint in [de.letheapp.driftlock.ime.keyboard3.ui.Icon3] via [LocalKeySymbolColor].
 */
private fun SnyggStylesheet.withKeyDesignOverrides(overrides: KeyDesignOverrides): SnyggStylesheet {
    if (overrides.isEmpty) return this
    val editor = this.edit()
    val defines = (editor.rules[SnyggAnnotationRule.Defines] as? SnyggSinglePropertySetEditor)?.properties
        ?: emptyMap()

    fun SnyggValue?.varKey(): String? = (this as? SnyggDefinedVarValue)?.key
    fun SnyggValue?.resolveColor(): Color? = when (this) {
        is SnyggStaticColorValue -> color
        is SnyggDefinedVarValue -> (defines[key] as? SnyggStaticColorValue)?.color
        else -> null
    }

    for ((rule, propertySet) in editor.rules) {
        if (rule !is SnyggElementRule || rule.elementName != FlorisImeUi.Key.elementName) continue
        val properties = (propertySet as? SnyggSinglePropertySetEditor)?.properties ?: continue

        val background = properties[Snygg.Background]
        val isAccentKey = background.varKey()?.startsWith(PrimaryVar) == true
        var newBackground = when {
            !isAccentKey && overrides.keyBackground.isSpecified -> {
                if (rule.selector == SnyggSelector.PRESSED) {
                    overrides.keyBackground.darkenedVariant()
                } else {
                    overrides.keyBackground
                }
            }
            overrides.keyOpacity < 1f -> background.resolveColor()
            else -> null
        }
        if (newBackground != null && overrides.keyOpacity < 1f) {
            newBackground = newBackground.copy(alpha = newBackground.alpha * overrides.keyOpacity)
        }
        if (newBackground != null) {
            properties[Snygg.Background] = SnyggStaticColorValue(newBackground)
        }

        val foreground = properties[Snygg.Foreground]
        val isStatusForeground = foreground.varKey()?.startsWith("--secondary") == true
        if (overrides.keyText.isSpecified && !isStatusForeground && !isAccentKey &&
            (foreground != null || rule.attributes.isEmpty())
        ) {
            properties[Snygg.Foreground] = SnyggStaticColorValue(overrides.keyText)
        }
    }
    return editor.build()
}

/** Active design-editor overrides, provided for the whole IME UI. */
val LocalKeyDesignOverrides = staticCompositionLocalOf { KeyDesignOverrides() }

/**
 * Tint for symbol (icon) keys chosen in the design editor. Only provided inside keyboard key boxes
 * (not the Smartbar, whose icons use the accent color as on/off status) and consumed by
 * [de.letheapp.driftlock.ime.keyboard3.ui.Icon3]. [Color.Unspecified] = theme foreground.
 */
val LocalKeySymbolColor = staticCompositionLocalOf { Color.Unspecified }

@Composable
fun FlorisImeTheme(content: @Composable () -> Unit) {
    val imeController = LocalImeController.current
    val themeController = LocalThemeController.current
    val windowController = LocalWindowController.current

    val prefs by FlorisPreferenceStore
    val accentColor by prefs.theme.accentColor.collectAsState()
    val keyBackgroundColor by prefs.theme.keyBackgroundColor.collectAsState()
    val keyTextColor by prefs.theme.keyTextColor.collectAsState()
    val keySymbolColor by prefs.theme.keySymbolColor.collectAsState()
    val keySymbolColorAuto by prefs.theme.keySymbolColorAuto.collectAsState()
    val keyboardBackgroundImage by prefs.theme.keyboardBackgroundImage.collectAsState()
    val keyOpacityOverImage by prefs.theme.keyOpacityOverImage.collectAsState()
    val keyDesignOverrides = remember(
        keyBackgroundColor, keyTextColor, keySymbolColor, keySymbolColorAuto, keyboardBackgroundImage,
        keyOpacityOverImage,
    ) {
        val resolvedSymbolColor = if (keySymbolColorAuto && keyBackgroundColor.isSpecified) {
            autoSymbolColorFor(keyBackgroundColor)
        } else {
            keySymbolColor
        }
        KeyDesignOverrides(
            keyBackground = keyBackgroundColor,
            keyText = keyTextColor,
            keySymbol = resolvedSymbolColor,
            keyOpacity = if (keyboardBackgroundImage.isNotBlank()) {
                (keyOpacityOverImage / 100f).coerceIn(0f, 1f)
            } else 1f,
        )
    }

    val activeTheme by themeController.effectiveTheme.collectAsState()

    val assetResolver = remember(activeTheme) {
        FlorisAssetResolver(activeTheme)
    }
    val effectiveStylesheet = remember(activeTheme, accentColor, keyDesignOverrides) {
        activeTheme.stylesheet
            .withAccentColorOverride(accentColor)
            .withKeyDesignOverrides(keyDesignOverrides)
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
            LocalKeyDesignOverrides provides keyDesignOverrides,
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
