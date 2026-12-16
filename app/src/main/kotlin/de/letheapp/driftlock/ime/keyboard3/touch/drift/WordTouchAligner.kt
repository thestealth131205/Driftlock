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
 * Retroactively maps a sequence of raw per-character touches recorded while a word was being composed to the
 * word the user actually ended up with (e.g. after autocorrect, or tapping a suggestion), even when the
 * number of touches doesn't match the word length (a letter was skipped, doubled, or later deleted via
 * backspace).
 *
 * Uses a Levenshtein edit-distance DP table plus backtracking. Only genuine 1:1 alignments (match or
 * substitution) are returned as training pairs - insertions/deletions carry no information about where a
 * specific character's key actually is, so they're dropped.
 */
object WordTouchAligner {
    fun align(samples: List<TouchSample>, confirmedWord: String): List<Pair<TouchSample, Char>> {
        if (samples.isEmpty() || confirmedWord.isEmpty()) return emptyList()
        val n = samples.size
        val m = confirmedWord.length

        fun isMatch(i: Int, j: Int) = samples[i - 1].char.equals(confirmedWord[j - 1], ignoreCase = true)

        val cost = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) cost[i][0] = i
        for (j in 0..m) cost[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val substitutionCost = if (isMatch(i, j)) 0 else 1
                cost[i][j] = minOf(
                    cost[i - 1][j] + 1, // sample[i-1] was an extra touch (deletion from the typed sequence)
                    cost[i][j - 1] + 1, // confirmedWord[j-1] has no corresponding touch (insertion)
                    cost[i - 1][j - 1] + substitutionCost, // match or substitution, a genuine 1:1 pair
                )
            }
        }

        val pairs = mutableListOf<Pair<TouchSample, Char>>()
        var i = n
        var j = m
        while (i > 0 && j > 0) {
            val substitutionCost = if (isMatch(i, j)) 0 else 1
            when {
                cost[i][j] == cost[i - 1][j - 1] + substitutionCost -> {
                    pairs.add(samples[i - 1] to confirmedWord[j - 1].lowercaseChar())
                    i--
                    j--
                }
                cost[i][j] == cost[i - 1][j] + 1 -> i--
                else -> j--
            }
        }
        return pairs.asReversed()
    }
}
