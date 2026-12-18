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

package de.letheapp.driftlock.ime.nlp.history

import de.letheapp.driftlock.app.NoBackupPreferenceStore
import de.letheapp.driftlock.ime.editor.FlorisEditorInfo
import dev.patrickgold.jetpref.datastore.model.PreferenceSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class EmojiUsage(val count: Int, val lastUsed: Long)

@Serializable
data class EmojiUsageSnapshot(val contexts: Map<String, Map<String, EmojiUsage>> = emptyMap()) {
    object Serializer : PreferenceSerializer<EmojiUsageSnapshot> {
        override fun serialize(value: EmojiUsageSnapshot): String = Json.encodeToString(value)
        override fun deserialize(value: String): EmojiUsageSnapshot = Json.decodeFromString(value)
    }

    companion object {
        val Empty = EmojiUsageSnapshot()
    }
}

/**
 * Counts which emojis the user inserts in which app and which text field, so
 * [de.letheapp.driftlock.ime.nlp.NlpManager] can offer the most-used ones for the current field right away while
 * typing. Every insertion is counted twice: once for the specific field (package + view id + hint) and once for the
 * whole app, so a field that has never seen an emoji still gets the app's favorites as fallback. Persisted via
 * [de.letheapp.driftlock.app.NoBackupPreferenceStore] (device-local, it reveals which apps the user writes in).
 */
class EmojiUsageStore(
    private val maxContexts: Int = 150,
    private val maxEmojisPerContext: Int = 24,
) {
    private val noBackupPrefs by NoBackupPreferenceStore
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val contexts: MutableMap<String, MutableMap<String, EmojiUsage>> = mutableMapOf()

    init {
        val snapshot = runCatching { noBackupPrefs.emojiUsageHistory.get() }.getOrDefault(EmojiUsageSnapshot.Empty)
        snapshot.contexts.forEach { (key, usages) -> contexts[key] = usages.toMutableMap() }
    }

    @Synchronized
    fun record(info: FlorisEditorInfo, emoji: String) {
        if (emoji.isBlank()) return
        val now = System.currentTimeMillis()
        contextKeysOf(info).forEach { key ->
            val usages = contexts.getOrPut(key) { mutableMapOf() }
            val prev = usages[emoji]
            usages[emoji] = EmojiUsage(count = (prev?.count ?: 0) + 1, lastUsed = now)
            if (usages.size > maxEmojisPerContext) {
                usages.minWithOrNull(usageComparator)?.let { usages.remove(it.key) }
            }
        }
        while (contexts.size > maxContexts) {
            val oldest = contexts.minByOrNull { (_, usages) -> usages.values.maxOf { it.lastUsed } } ?: break
            contexts.remove(oldest.key)
        }
        persist()
    }

    /** Most-used emojis for the given field first, topped up with the app-wide favorites. */
    @Synchronized
    fun topEmojisFor(info: FlorisEditorInfo, maxCount: Int): List<String> {
        if (maxCount <= 0) return emptyList()
        val result = LinkedHashSet<String>()
        for (key in contextKeysOf(info)) {
            val usages = contexts[key] ?: continue
            usages.entries.sortedWith(usageComparator.reversed()).forEach { result.add(it.key) }
            if (result.size >= maxCount) break
        }
        return result.take(maxCount)
    }

    @Synchronized
    fun clear() {
        contexts.clear()
        persist()
    }

    /** Field key first (most specific), then the app key. Empty if the editor doesn't report a package. */
    private fun contextKeysOf(info: FlorisEditorInfo): List<String> {
        val pkg = info.packageName?.takeIf { it.isNotBlank() } ?: return emptyList()
        val fieldKey = "$pkg|${info.fieldId}|${info.fieldName.orEmpty()}|${info.hintText?.toString().orEmpty()}"
        return listOf(fieldKey, pkg)
    }

    private fun persist() {
        val snapshot = EmojiUsageSnapshot(contexts.mapValues { (_, usages) -> usages.toMap() })
        persistScope.launch { noBackupPrefs.emojiUsageHistory.set(snapshot) }
    }

    private companion object {
        val usageComparator: Comparator<Map.Entry<String, EmojiUsage>> =
            compareBy<Map.Entry<String, EmojiUsage>> { it.value.count }.thenBy { it.value.lastUsed }
    }
}
