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

package de.letheapp.driftlock.ime.nlp.history

import de.letheapp.driftlock.app.NoBackupPreferenceStore
import dev.patrickgold.jetpref.datastore.model.PreferenceSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class UrlEmailHistorySnapshot(val entries: List<String> = emptyList()) {
    object Serializer : PreferenceSerializer<UrlEmailHistorySnapshot> {
        override fun serialize(value: UrlEmailHistorySnapshot): String = Json.encodeToString(value)
        override fun deserialize(value: String): UrlEmailHistorySnapshot = Json.decodeFromString(value)
    }

    companion object {
        val Empty = UrlEmailHistorySnapshot()
    }
}

/**
 * Remembers URLs and email addresses the user has fully typed and committed, so [de.letheapp.driftlock.ime.nlp.NlpManager]
 * can suggest them again once enough of the prefix matches, in fields that expect a URL or email address. Persisted
 * via [de.letheapp.driftlock.app.NoBackupPreferenceStore] (device-local, not backed up - this history can contain
 * personal addresses/URLs that shouldn't travel with a backup/restore onto a different device).
 */
class UrlEmailHistoryStore(private val maxEntries: Int = 200) {
    private val noBackupPrefs by NoBackupPreferenceStore
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Insertion order == recency (most-recently-used last); a LinkedHashSet keeps both the order and dedupe for free.
    private val entries: LinkedHashSet<String> = LinkedHashSet()

    init {
        val snapshot = runCatching { noBackupPrefs.urlEmailHistory.get() }.getOrDefault(UrlEmailHistorySnapshot.Empty)
        entries.addAll(snapshot.entries)
    }

    @Synchronized
    fun record(text: String) {
        if (text.isBlank()) return
        entries.remove(text)
        entries.add(text)
        while (entries.size > maxEntries) {
            entries.remove(entries.first())
        }
        persist()
    }

    @Synchronized
    fun suggestionsForPrefix(prefix: String, maxCount: Int): List<String> {
        if (prefix.isBlank()) return emptyList()
        return entries.toList().asReversed()
            .filter { it.startsWith(prefix, ignoreCase = true) && !it.equals(prefix, ignoreCase = true) }
            .take(maxCount)
    }

    @Synchronized
    fun clear() {
        entries.clear()
        persist()
    }

    private fun persist() {
        val snapshot = UrlEmailHistorySnapshot(entries.toList())
        persistScope.launch { noBackupPrefs.urlEmailHistory.set(snapshot) }
    }
}
