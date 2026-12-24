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

package de.letheapp.driftlock.lethe

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.letheapp.driftlock.ime.keyboard.FlorisImeSizing
import de.letheapp.driftlock.ime.theme.FlorisImeUi
import org.florisboard.lib.snygg.ui.SnyggBox

/**
 * Graphical "/"-command menu that takes over the keyboard's key area while Lethe reports that the
 * user has typed a "/" at the start of the message (see [LetheCommandBridge]). Lethe's own in-app
 * dropdown stays hidden in that case (see `ChatScreen.kt`'s `driftLockActive` gate).
 *
 * Tapping a tile reports the choice back to Lethe via [LetheCommandBridge.selectCommand]; Lethe
 * briefly shows it in the chat's text field, then sends it. "Tastatur" closes the menu via
 * [LetheCommandBridge.cancel].
 * The panel keeps the full keyboard height so Lethe's input bar doesn't jump.
 */
@Composable
fun LetheCommandMenuPanel(commands: List<LetheCommand>) {
    val context = LocalContext.current

    SnyggBox(
        elementName = FlorisImeUi.SmartbarActionsOverflow.elementName,
        modifier = Modifier
            .fillMaxWidth()
            .height(FlorisImeSizing.keyboardUiHeight()),
    ) {
        LazyVerticalGrid(
            modifier = Modifier.fillMaxWidth(),
            columns = GridCells.Adaptive(150.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(8.dp),
        ) {
            items(commands) { command ->
                LetheCommandTile(
                    icon = iconFor(command.command),
                    title = command.command,
                    subtitle = command.label,
                    background = colorFor(command.command),
                    onClick = { LetheCommandBridge.selectCommand(context, command.command) },
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                LetheCommandTile(
                    icon = "\u2328\uFE0F",
                    title = "Tastatur",
                    subtitle = "",
                    background = Color(0xFF455A64),
                    onClick = { LetheCommandBridge.cancel(context) },
                )
            }
        }
    }
}

/** Compact one-row tile; text color follows the tile's brightness so it always stays readable. */
@Composable
private fun LetheCommandTile(
    icon: String,
    title: String,
    subtitle: String,
    background: Color,
    onClick: () -> Unit,
) {
    val textColor = contentColorFor(background)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = icon, fontSize = 16.sp)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = textColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = textColor.copy(alpha = 0.8f),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Dark text on light tiles, light text on dark tiles (same 0.5 luminance cut as ImeSystemUi). */
private fun contentColorFor(background: Color): Color =
    if (background.luminance() >= 0.5f) Color(0xFF111111) else Color.White

/** Small local lookup so each command gets a recognizable glyph - Lethe doesn't ship icon ids. */
private fun iconFor(command: String): String = when (command.lowercase()) {
    "/roboter" -> "\uD83E\uDD16"
    "/ranking" -> "\uD83C\uDFC6"
    "/würfeln" -> "\uD83C\uDFB2"
    "/loveornot" -> "\uD83D\uDC95"
    "/help" -> "\u2753"
    "/start" -> "\u25B6\uFE0F"
    else -> "\u2328\uFE0F"
}

private val tilePalette = listOf(
    Color(0xFF26C6DA), Color(0xFFFFCA28), Color(0xFFE53935), Color(0xFFEC407A),
    Color(0xFF7E57C2), Color(0xFF66BB6A), Color(0xFF29B6F6), Color(0xFFFF7043),
)

/** Fixed color per known command, otherwise a stable pick from [tilePalette]. */
private fun colorFor(command: String): Color = when (command.lowercase()) {
    "/roboter" -> Color(0xFF26C6DA)
    "/ranking" -> Color(0xFFFFCA28)
    "/würfeln" -> Color(0xFFE53935)
    "/loveornot" -> Color(0xFFEC407A)
    else -> tilePalette[(command.lowercase().hashCode() and 0x7fffffff) % tilePalette.size]
}
