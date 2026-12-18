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

package de.letheapp.driftlock.app

import de.letheapp.driftlock.ime.keyboard3.touch.drift.KeyOffsetSnapshot
import de.letheapp.driftlock.ime.nlp.history.EmojiUsageSnapshot
import de.letheapp.driftlock.ime.nlp.history.UrlEmailHistorySnapshot
import de.letheapp.driftlock.lib.util.VersionName
import dev.patrickgold.jetpref.datastore.annotations.Preferences
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import dev.patrickgold.jetpref.datastore.model.PreferenceMigrationEntry
import dev.patrickgold.jetpref.datastore.model.PreferenceModel
import dev.patrickgold.jetpref.datastore.model.PreferenceType

val NoBackupPreferenceStore = jetprefDataStoreOf(NoBackupPreferenceModel::class)

@Preferences
abstract class NoBackupPreferenceModel : PreferenceModel() {
    companion object {
        const val NAME = "no-backup-prefs"
    }

    val homeIsBetaToolboxCollapsed = boolean(
        key = "internal__home_is_beta_toolbox_collapsed_040a01",
        default = false,
    )
    val isImeSetUp = boolean(
        key = "internal__is_ime_set_up",
        default = false,
    )
    val versionOnInstall = string(
        key = "internal__version_on_install",
        default = VersionName.DEFAULT_RAW,
    )
    val versionLastUse = string(
        key = "internal__version_last_use",
        default = VersionName.DEFAULT_RAW,
    )
    val versionLastChangelog = string(
        key = "internal__version_last_changelog",
        default = VersionName.DEFAULT_RAW,
    )
    val notificationPermissionScreenSeen = boolean(
        key = "internal__notification_permission_screen_seen",
        default = false,
    )

    // Per-character touch drift calibration, see de.letheapp.driftlock.ime.keyboard3.touch.drift.KeyOffsetStore.
    // Device-local by design, since the calibration is tied to one user's finger/device and shouldn't travel
    // with a backup/restore onto a different device.
    val touchOffsetHistory = custom(
        key = "internal__touch_offset_history",
        default = KeyOffsetSnapshot.Empty,
        serializer = KeyOffsetSnapshot.Serializer,
    )

    // Typed-and-committed URLs/email addresses, see de.letheapp.driftlock.ime.nlp.history.UrlEmailHistoryStore.
    // Device-local by design, since this history can contain personal addresses that shouldn't travel with a
    // backup/restore onto a different device.
    val urlEmailHistory = custom(
        key = "internal__url_email_history",
        default = UrlEmailHistorySnapshot.Empty,
        serializer = UrlEmailHistorySnapshot.Serializer,
    )

    // Per-app/per-field emoji usage counts, see de.letheapp.driftlock.ime.nlp.history.EmojiUsageStore.
    // Device-local by design, since it reveals which apps the user writes in.
    val emojiUsageHistory = custom(
        key = "internal__emoji_usage_history",
        default = EmojiUsageSnapshot.Empty,
        serializer = EmojiUsageSnapshot.Serializer,
    )
}
