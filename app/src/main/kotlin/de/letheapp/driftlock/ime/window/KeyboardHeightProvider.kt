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

package de.letheapp.driftlock.ime.window

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Read-only content provider that exposes the real, pixel-exact height of the DriftLock IME window to
 * other apps (e.g. Lethe), so they can size an in-app emoji/sticker picker to match the keyboard exactly
 * instead of guessing via [android.view.WindowInsets] / a fixed padding heuristic.
 *
 * The data is published by [de.letheapp.driftlock.FlorisImeService] every time [android.inputmethodservice.InputMethodService.onComputeInsets]
 * reports a new window height, i.e. whenever the resize handle is dragged, the row/Smartbar count changes,
 * the window mode (fixed/floating) changes, or the keyboard is shown/hidden.
 *
 * Access requires the "normal" permission [PERMISSION_READ_HEIGHT], which is auto-granted to any app
 * that declares it in its manifest - the exposed data is just a few integers, not sensitive content.
 */
class KeyboardHeightProvider : ContentProvider() {
    companion object {
        const val PERMISSION_READ_HEIGHT = "de.letheapp.driftlock.permission.READ_KEYBOARD_HEIGHT"

        const val COLUMN_HEIGHT_PX = "height_px"
        const val COLUMN_VISIBLE = "visible"
        const val COLUMN_UPDATED_AT = "updated_at"
        const val COLUMN_PROTOCOL_VERSION = "protocol_version"

        /** Bump if the column set/semantics ever change in a way that is not backwards compatible. */
        const val PROTOCOL_VERSION = 1

        private const val PATH_HEIGHT = "height"
        private const val PREFS_NAME = "keyboard_height_bridge"
        private const val KEY_HEIGHT = "height_px"
        private const val KEY_VISIBLE = "visible"
        private const val KEY_UPDATED_AT = "updated_at"

        fun authority(context: Context): String = "${context.packageName}.provider.keyboardheight"

        fun contentUri(context: Context): Uri =
            Uri.parse("content://${authority(context)}/$PATH_HEIGHT")

        // In-memory cache so a hot query doesn't have to hit disk. Kept in sync with SharedPreferences,
        // which is the source of truth across process death (the IME and a querying app may run in
        // different processes, and the IME process can be killed by the system while hidden).
        @Volatile
        private var cachedHeightPx: Int = 0
        @Volatile
        private var cachedVisible: Boolean = false
        @Volatile
        private var cachedUpdatedAt: Long = 0L
        @Volatile
        private var cacheLoaded: Boolean = false

        /** Called by FlorisImeService whenever the real IME window height or visibility changes. */
        fun publish(context: Context, heightPx: Int, visible: Boolean) {
            val now = System.currentTimeMillis()
            cachedHeightPx = heightPx
            cachedVisible = visible
            cachedUpdatedAt = now
            cacheLoaded = true
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(KEY_HEIGHT, heightPx)
                .putBoolean(KEY_VISIBLE, visible)
                .putLong(KEY_UPDATED_AT, now)
                .apply()
            context.applicationContext.contentResolver.notifyChange(contentUri(context), null)
        }

        private fun ensureLoaded(context: Context) {
            if (cacheLoaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            cachedHeightPx = prefs.getInt(KEY_HEIGHT, 0)
            cachedVisible = prefs.getBoolean(KEY_VISIBLE, false)
            cachedUpdatedAt = prefs.getLong(KEY_UPDATED_AT, 0L)
            cacheLoaded = true
        }
    }

    override fun onCreate(): Boolean {
        context?.let { ensureLoaded(it) }
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        context?.let { ensureLoaded(it) }
        val cursor = MatrixCursor(
            arrayOf(COLUMN_HEIGHT_PX, COLUMN_VISIBLE, COLUMN_UPDATED_AT, COLUMN_PROTOCOL_VERSION),
        )
        cursor.addRow(arrayOf<Any>(cachedHeightPx, if (cachedVisible) 1 else 0, cachedUpdatedAt, PROTOCOL_VERSION))
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    // Read-only provider: no mutation is ever accepted from the outside, state is only ever
    // written internally via [publish].
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
