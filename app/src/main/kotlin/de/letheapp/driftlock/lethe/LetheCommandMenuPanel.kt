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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.letheapp.driftlock.ime.keyboard.FlorisImeSizing
import de.letheapp.driftlock.ime.theme.FlorisImeUi
import org.florisboard.lib.snygg.ui.SnyggBox
import org.florisboard.lib.snygg.ui.SnyggButton
import org.florisboard.lib.snygg.ui.SnyggText

/**
 * Graphical "/"-command menu that takes over the keyboard's key area - shown instead of
 * [de.letheapp.driftlock.ime.keyboard3.ui.ImeKeyboardBox] whenever Lethe reports that it's the
 * focused editor and has published a non-empty command list via [LetheCommandBridge]. Lethe's own
 * in-app dropdown stays hidden for the whole time this is visible (see `ChatScreen.kt`'s
 * `driftLockActive` gate), so the user only ever sees one of the two.
 *
 * Tapping a tile doesn't touch the text field directly - it reports the choice back to Lethe via
 * [LetheCommandBridge.selectCommand], and Lethe does the actual insertion. That avoids DriftLock
 * having to know (or guess) how much of the partial command Lethe has already typed.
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
            columns = GridCells.Adaptive(96.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp),
        ) {
            items(commands) { command ->
                LetheCommandTile(
                    command = command,
                    onClick = { LetheCommandBridge.selectCommand(context, command.command) },
                )
            }
        }
    }
}

@Composable
private fun LetheCommandTile(command: LetheCommand, onClick: () -> Unit) {
    SnyggButton(
        elementName = FlorisImeUi.SmartbarActionsOverflowCustomizeButton.elementName,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(2.dp),
    ) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(vertical = 6.dp),
        ) {
            SnyggText(text = iconFor(command.command))
            SnyggText(text = command.command)
            if (command.label.isNotBlank()) {
                SnyggText(text = command.label)
            }
        }
    }
}

/** Small local lookup so each command gets a recognizable glyph - Lethe doesn't ship icon ids. */
private fun iconFor(command: String): String = when (command.lowercase()) {
    "/roboter" -> "🤖" // 🤖
    "/ranking" -> "🏆" // 🏆
    "/würfeln" -> "🎲" // 🎲
    "/loveornot" -> "💕" // 💕
    else -> "⌨️" // ⌨️
}
