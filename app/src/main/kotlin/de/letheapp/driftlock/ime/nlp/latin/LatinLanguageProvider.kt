/*
 * Copyright (C) 2022-2025 The FlorisBoard Contributors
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

package de.letheapp.driftlock.ime.nlp.latin

import android.content.Context
import de.letheapp.driftlock.appContext
import de.letheapp.driftlock.ime.core.Subtype
import de.letheapp.driftlock.ime.nlp.SpellingProvider
import de.letheapp.driftlock.ime.nlp.SpellingResult
import de.letheapp.driftlock.ime.nlp.SuggestionCandidate
import de.letheapp.driftlock.ime.nlp.SuggestionProvider
import de.letheapp.driftlock.ime.nlp.WordSuggestionCandidate
import de.letheapp.driftlock.lib.FlorisLocale
import de.letheapp.driftlock.lib.devtools.flogDebug
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.florisboard.lib.android.readText
import org.florisboard.lib.kotlin.guardedByLock
import org.k3lp.runtime.K3Content
import kotlin.math.abs
import kotlin.math.min

class LatinLanguageProvider(context: Context) : SpellingProvider, SuggestionProvider {
    companion object {
        // Default user ID used for all subtypes, unless otherwise specified.
        // See `ime/core/Subtype.kt` Line 210 and 211 for the default usage
        const val ProviderId = "org.florisboard.nlp.providers.latin"
    }

    private val appContext by context.appContext()

    // One word->score map per supported dictionary locale (e.g. "de", "en"), loaded on demand.
    private val dictionaries = guardedByLock { mutableMapOf<String, Map<String, Int>>() }
    private val wordDataSerializer = MapSerializer(String.serializer(), Int.serializer())

    override val providerId = ProviderId

    override suspend fun create() {
        // Here we initialize our provider, set up all things which are not language dependent.
    }

    /**
     * Maps a locale to the dictionary language it should use. Falls back to English for any language we don't ship
     * a dedicated dictionary for.
     */
    private fun dictionaryLanguageFor(locale: FlorisLocale): String {
        return when (locale.language) {
            "de" -> "de"
            else -> "en"
        }
    }

    private suspend fun loadDictionary(language: String): Map<String, Int> {
        return dictionaries.withLock { dictionaries ->
            dictionaries.getOrPut(language) {
                val rawData = appContext.assets.readText("ime/dict/$language.json")
                Json.decodeFromString(wordDataSerializer, rawData)
            }
        }
    }

    private suspend fun dictionaryFor(subtype: Subtype): Map<String, Int> {
        return loadDictionary(dictionaryLanguageFor(subtype.primaryLocale))
    }

    override suspend fun preload(subtype: Subtype): Unit = withContext(Dispatchers.IO) {
        // Is kept in sync with the active keyboard subtype of the user, however a new preload does not necessary mean
        // the previous language is not needed anymore (e.g. if the user constantly switches between two subtypes)
        loadDictionary(dictionaryLanguageFor(subtype.primaryLocale))
        Unit
    }

    override suspend fun spell(
        subtype: Subtype,
        word: String,
        precedingWords: List<String>,
        followingWords: List<String>,
        maxSuggestionCount: Int,
        allowPossiblyOffensive: Boolean,
        isPrivateSession: Boolean,
    ): SpellingResult {
        val lowerWord = word.lowercase()
        if (lowerWord.isBlank()) {
            return SpellingResult.validWord()
        }
        val dictionary = dictionaryFor(subtype)
        if (dictionary.containsKey(lowerWord)) {
            return SpellingResult.validWord()
        }
        val corrections = findClosestWords(lowerWord, dictionary, maxSuggestionCount)
        if (corrections.isEmpty()) {
            // We have no idea whether this word is valid or not (e.g. not in our dictionary at all, could be a
            // proper noun or a word from another language), so we don't flag it as a typo.
            return SpellingResult.unspecified()
        }
        return SpellingResult.typo(corrections.map { applyCasing(word, it.word) }.toTypedArray())
    }

    override suspend fun suggest(
        subtype: Subtype,
        content: K3Content,
        maxCandidateCount: Int,
        allowPossiblyOffensive: Boolean,
        isPrivateSession: Boolean,
    ): List<SuggestionCandidate> {
        val word = content.compositionText?.toString()
        if (word.isNullOrBlank()) {
            return emptyList()
        }
        val lowerWord = word.lowercase()
        val dictionary = dictionaryFor(subtype)
        val isKnownWord = dictionary.containsKey(lowerWord)
        val matches = findClosestWords(lowerWord, dictionary, maxCandidateCount)
        if (matches.isEmpty()) {
            return emptyList()
        }
        return matches.mapIndexed { index, match ->
            val isExactOrPrefixMatch = match.distance == 0
            WordSuggestionCandidate(
                text = applyCasing(word, match.word),
                confidence = when {
                    isExactOrPrefixMatch -> 1.0
                    else -> (1.0 - match.distance.toDouble() / (match.maxDistance + 1)).coerceIn(0.1, 0.9)
                },
                // Only ever auto-commit the top candidate, and only if the typed word is not already a known word
                // (otherwise we would "correct" a word the user intentionally typed correctly) and the suggestion is
                // reasonably close to what was typed.
                isEligibleForAutoCommit = index == 0 && !isKnownWord && !isExactOrPrefixMatch && match.frequency > 0,
                sourceProvider = this@LatinLanguageProvider,
            )
        }
    }

    /**
     * Candidate word from the dictionary, together with its edit distance to the queried word (0 means an exact
     * match or the queried word is a valid prefix of this candidate, i.e. a word completion) and its frequency score.
     */
    private data class WordMatch(val word: String, val distance: Int, val maxDistance: Int, val frequency: Int)

    /**
     * Finds the [limit] closest dictionary words to [word], ranked by edit distance first and frequency second.
     * Word completions (dictionary word starts with [word]) are treated as a perfect match (distance 0), since the
     * user simply hasn't finished typing yet. Real typo corrections are found via Levenshtein edit distance, scaled
     * to the length of the queried word so short words aren't over-corrected and long words tolerate more typos.
     */
    private fun findClosestWords(word: String, dictionary: Map<String, Int>, limit: Int): List<WordMatch> {
        if (limit <= 0) {
            return emptyList()
        }
        val maxDistance = when {
            word.length <= 3 -> 1
            word.length <= 6 -> 2
            else -> 3
        }
        return dictionary.entries.asSequence()
            .mapNotNull { (candidate, frequency) ->
                if (abs(candidate.length - word.length) > maxDistance && !candidate.startsWith(word)) {
                    return@mapNotNull null
                }
                val distance = if (candidate.startsWith(word)) 0 else levenshteinDistance(word, candidate, maxDistance)
                if (distance < 0 || distance > maxDistance) null else WordMatch(candidate, distance, maxDistance, frequency)
            }
            .sortedWith(compareBy({ it.distance }, { -it.frequency }))
            .take(limit)
            .toList()
    }

    /**
     * Levenshtein edit distance between [a] and [b], bounded by [maxDistance]. Returns -1 early if the distance is
     * guaranteed to exceed [maxDistance], which keeps this cheap enough to run against a whole dictionary per
     * keystroke.
     */
    private fun levenshteinDistance(a: String, b: String, maxDistance: Int): Int {
        if (abs(a.length - b.length) > maxDistance) {
            return -1
        }
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            var rowMin = curr[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                rowMin = min(rowMin, curr[j])
            }
            if (rowMin > maxDistance) {
                // Every value in this row already exceeds the budget, no need to compute further rows.
                return -1
            }
            System.arraycopy(curr, 0, prev, 0, curr.size)
        }
        return prev[b.length].let { if (it > maxDistance) -1 else it }
    }

    /**
     * Applies the casing pattern of [typed] onto [suggestion], e.g. "Hallo" + "hause" -> "Hause", or "HALLO" +
     * "hallo" -> "HALLO". Dictionary words are stored lowercase, so without this the suggestion would silently
     * lowercase whatever the user capitalized.
     */
    private fun applyCasing(typed: String, suggestion: String): String {
        return when {
            typed.isEmpty() || suggestion.isEmpty() -> suggestion
            typed.all { it.isUpperCase() || !it.isLetter() } && typed.any { it.isLetter() } -> suggestion.uppercase()
            typed.first().isUpperCase() -> suggestion.replaceFirstChar { it.uppercase() }
            else -> suggestion
        }
    }

    override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) {
        // We can use flogDebug, flogInfo, flogWarning and flogError for debug logging, which is a wrapper for Logcat
        flogDebug { candidate.toString() }
    }

    override suspend fun notifySuggestionReverted(subtype: Subtype, candidate: SuggestionCandidate) {
        flogDebug { candidate.toString() }
    }

    override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
        flogDebug { candidate.toString() }
        return false
    }

    override suspend fun getListOfWords(subtype: Subtype): List<String> {
        return dictionaryFor(subtype).keys.toList()
    }

    override suspend fun getFrequencyForWord(subtype: Subtype, word: String): Double {
        return dictionaryFor(subtype).getOrDefault(word, 0) / 255.0
    }

    override suspend fun destroy() {
        // Here we have the chance to de-allocate memory and finish our work. However this might never be called if
        // the app process is killed (which will most likely always be the case).
    }
}
