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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Backs the explicit "retype this sentence" calibration exercise (Settings -> Drift compensation -> Anlernen).
 * While a sentence is queued here, [de.letheapp.driftlock.ime.keyboard3.ImeController] trains each word-boundary
 * commit against the next expected word of the target sentence instead of whatever text actually got committed -
 * the whole point of the exercise is to compare the raw touches against a known ground truth, not against
 * whatever [de.letheapp.driftlock.ime.keyboard3.touch.drift.DynamicKeyResolver] (possibly already drift-affected)
 * resolved the touches to. Held as a single app-wide instance (see
 * [de.letheapp.driftlock.FlorisApplication.wordCalibrationSession]) since the training UI (Settings) and the
 * consuming code (the active IME session) don't share a lifecycle.
 */
class WordCalibrationSession {
    private val expectedWords = ArrayDeque<String>()

    private val _remaining = MutableStateFlow(0)
    val remaining: StateFlow<Int> = _remaining

    val isActive: Boolean
        get() = expectedWords.isNotEmpty()

    /** Starts (or restarts) a calibration run with the given target words, in order. */
    fun start(words: List<String>) {
        expectedWords.clear()
        expectedWords.addAll(words.filter { it.isNotBlank() })
        _remaining.value = expectedWords.size
    }

    fun cancel() {
        expectedWords.clear()
        _remaining.value = 0
    }

    /** Pops and returns the next expected word, or null if no calibration run is active/queued. */
    fun consumeNext(): String? {
        val next = expectedWords.removeFirstOrNull() ?: return null
        _remaining.value = expectedWords.size
        return next
    }
}
