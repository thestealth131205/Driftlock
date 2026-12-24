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

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One "/"-command Lethe currently offers in the open chat, e.g. "/ranking" + a short description. */
data class LetheCommand(val command: String, val label: String)

/** Current state published by Lethe's LetheCommandProvider. */
data class LetheCommandState(val commands: List<LetheCommand>, val mode: String) {
    val isCodeMode: Boolean get() = mode == MODE_CODE

    companion object {
        const val MODE_NORMAL = "normal"
        const val MODE_CODE = "code"
    }
}

/**
 * Mirror of Lethe's `DriftLockHeightBridge`, just in the opposite direction: observes Lethe's
 * `LetheCommandProvider`, which exposes the "/"-commands valid in the currently open chat plus
 * whether the fullscreen code-attachment editor is open. Only meaningful while Lethe
 * (`com.Lethe.app`) is the app the IME is currently attached to - callers should check that via
 * `EditorInfo.packageName` before relying on this data, since the provider keeps returning its
 * last known value even while a different app is focused.
 *
 * Always falls back cleanly: [state] stays null whenever Lethe isn't installed, hasn't published
 * anything yet, or any provider access fails.
 */
object LetheCommandBridge {
    private const val LETHE_PACKAGE = "com.Lethe.app"
    private const val PROVIDER_AUTHORITY = "$LETHE_PACKAGE.provider.commands"
    private const val PROVIDER_PATH = "commands"
    private val CONTENT_URI = Uri.parse("content://$PROVIDER_AUTHORITY/$PROVIDER_PATH")

    private const val COLUMN_COMMANDS_JSON = "commands_json"
    private const val COLUMN_MODE = "mode"

    /** Mirrors Lethe's `LetheCommandProvider.METHOD_SELECT_COMMAND`/`ARG_COMMAND`. */
    private const val METHOD_SELECT_COMMAND = "select_command"
    private const val ARG_COMMAND = "command"
    private const val METHOD_CANCEL = "cancel"

    private val _state = MutableStateFlow<LetheCommandState?>(null)
    val state: StateFlow<LetheCommandState?> = _state

    private var observer: ContentObserver? = null
    private var started = false

    /** True if the given editor package is Lethe - callers gate all use of [state] on this. */
    fun isLetheEditor(packageName: String?): Boolean = packageName == LETHE_PACKAGE

    /** Starts observing. Safe to call repeatedly. */
    fun start(context: Context) {
        val app = context.applicationContext
        if (started) {
            refresh(app)
            return
        }
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                refresh(app)
            }
        }
        observer = obs
        try {
            app.contentResolver.registerContentObserver(CONTENT_URI, false, obs)
            started = true
        } catch (_: Exception) {
            // Lethe not installed or provider unreachable - [state] just stays null.
        }
        refresh(app)
    }

    /**
     * Reports back to Lethe which command the user tapped in DriftLock's own graphical menu.
     * Lethe briefly shows it in the open chat's text field (like a tap on its in-app dropdown
     * would) and then sends it automatically - DriftLock never touches the input field itself for
     * this, it only relays the choice.
     */
    fun selectCommand(context: Context, command: String) {
        try {
            val extras = android.os.Bundle().apply { putString(ARG_COMMAND, command) }
            // Authority-string overload, not the Uri one - that overload needs API 29, minSdk here is 26.
            context.applicationContext.contentResolver.call(PROVIDER_AUTHORITY, METHOD_SELECT_COMMAND, command, extras)
        } catch (_: Exception) {
            // Lethe not installed, or the call failed - nothing to recover, menu just stays open.
        }
    }

    /** Closes the menu without choosing: Lethe removes the typed "/" and the keys come back. */
    fun cancel(context: Context) {
        try {
            context.applicationContext.contentResolver.call(PROVIDER_AUTHORITY, METHOD_CANCEL, null, null)
        } catch (_: Exception) {
            // Lethe unreachable - nothing to do.
        }
    }

    fun stop(context: Context) {
        observer?.let {
            try { context.applicationContext.contentResolver.unregisterContentObserver(it) } catch (_: Exception) {}
        }
        observer = null
        started = false
        _state.value = null
    }

    private fun refresh(context: Context) {
        try {
            context.contentResolver.query(CONTENT_URI, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val jsonIdx = cursor.getColumnIndex(COLUMN_COMMANDS_JSON)
                    val modeIdx = cursor.getColumnIndex(COLUMN_MODE)
                    val json = if (jsonIdx >= 0) cursor.getString(jsonIdx) else null
                    val mode = if (modeIdx >= 0) cursor.getString(modeIdx) else LetheCommandState.MODE_NORMAL
                    val commands = parseCommands(json)
                    _state.value = LetheCommandState(commands, mode ?: LetheCommandState.MODE_NORMAL)
                } else {
                    _state.value = null
                }
            } ?: run { _state.value = null }
        } catch (_: Exception) {
            _state.value = null
        }
    }

    private fun parseCommands(json: String?): List<LetheCommand> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val cmd = obj.optString("cmd").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                LetheCommand(cmd, obj.optString("label"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
