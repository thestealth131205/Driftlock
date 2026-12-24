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

package de.letheapp.driftlock.ime.keyboard3.touch.drift

/**
 * How a word got finalized. [trainingWeight] is how strongly its touches count when [KeyOffsetStore] fine-tunes
 * a key from the recent-words window: a word that had to be corrected tells us where the key's true boundary is,
 * while a word left as typed was resolved by the current (already shifted) key centers and so partly just
 * confirms them.
 */
enum class WordOutcome(val trainingWeight: Float) {
    /** Committed at a word boundary exactly as resolved, nothing corrected. */
    TYPED(0.6f),
    /** Replaced by the autocorrect candidate at a word boundary. */
    AUTOCORRECTED(1f),
    /** Replaced by tapping a suggestion in the candidate bar. */
    SUGGESTION(1f),
    /** Typed during the retype-this-sentence exercise, trained against the known target word. */
    CALIBRATION(1f),
}

/**
 * Signals from [de.letheapp.driftlock.ime.keyboard3.ImeController] to the touch tracker about finalized words,
 * see [de.letheapp.driftlock.ime.keyboard3.ImeController.wordCommitEvents].
 */
sealed interface WordCommitEvent {
    data class Confirmed(val word: String, val outcome: WordOutcome) : WordCommitEvent

    /** The most recent autocorrection was undone via backspace, i.e. the correction (and its training) was wrong. */
    data object AutoCorrectUndone : WordCommitEvent
}

/**
 * One aligned touch of a confirmed word: the character the user meant ([target]), the character the touch
 * actually resolved to ([resolved]) and the deviation from the target key's center as a fraction of its radius.
 */
data class AlignedTouch(val target: Char, val resolved: Char, val fraction: OffsetVector) {
    val isMiss: Boolean
        get() = target != resolved
}

class WordRecord(val seq: Long, val outcome: WordOutcome, val touches: List<AlignedTouch>)

/** Share of aligned touches that hit a different key than the one meant. */
data class MissRate(val misses: Int, val total: Int) {
    val rate: Float
        get() = if (total == 0) 0f else misses.toFloat() / total

    companion object {
        fun of(touches: Iterable<AlignedTouch>): MissRate {
            var misses = 0
            var total = 0
            for (touch in touches) {
                total++
                if (touch.isMiss) misses++
            }
            return MissRate(misses, total)
        }
    }
}

/**
 * Rolling window over the last [windowSize] confirmed words and their aligned touches. Serves as the ground
 * truth for [KeyOffsetStore]'s self-check (did a calibration change lead to more or fewer missed keys?) and for
 * the window-based fine-tuning of already converged keys. In-memory only: it refills within a few dozen words.
 */
class DriftOutcomeTracker(private val windowSize: Int = 60) {
    private val window = ArrayDeque<WordRecord>()

    /** Sequence number the next recorded word will get. */
    var nextSeq: Long = 0L
        private set

    val size: Int
        get() = window.size

    fun add(outcome: WordOutcome, touches: List<AlignedTouch>): WordRecord {
        val record = WordRecord(nextSeq++, outcome, touches)
        window.addLast(record)
        while (window.size > windowSize) window.removeFirst()
        return record
    }

    fun removeLast(): WordRecord? = window.removeLastOrNull()

    fun clear() {
        window.clear()
    }

    fun allTouches(): List<AlignedTouch> = window.flatMap { it.touches }

    fun wordsSince(seq: Long): Int = window.count { it.seq >= seq }

    fun touchesSince(seq: Long): List<AlignedTouch> = window.filter { it.seq >= seq }.flatMap { it.touches }

    fun missRate(): MissRate = MissRate.of(window.asSequence().flatMap { it.touches }.asIterable())

    /**
     * All window touches meant for [char], weighted for fine-tuning: a miss (the touch landed on a neighbor and
     * had to be corrected) always counts fully, since it is exactly the information about the key's outer
     * boundary that touches resolved by the current centers can't provide.
     */
    fun weightedTouchesFor(char: Char): List<Pair<OffsetVector, Float>> {
        val result = mutableListOf<Pair<OffsetVector, Float>>()
        for (record in window) {
            for (touch in record.touches) {
                if (touch.target != char) continue
                val weight = if (touch.isMiss) 1f else record.outcome.trainingWeight
                result.add(touch.fraction to weight)
            }
        }
        return result
    }
}
