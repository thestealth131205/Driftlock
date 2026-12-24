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

import de.letheapp.driftlock.app.NoBackupPreferenceStore
import dev.patrickgold.jetpref.datastore.model.PreferenceSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.jvm.Synchronized
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A dx/dy deviation expressed as a fraction of the key radius it was measured against (not an absolute
 * layer-coordinate offset). Storing it radius-relative means it keeps meaning when the keyboard is resized or
 * its key geometry changes (compact mode, floating window) - [getOffset] re-scales it against whatever radius
 * is current at read time instead of silently over/under-correcting against a radius that no longer applies.
 */
@Serializable
data class OffsetVector(val dx: Float = 0f, val dy: Float = 0f) {
    operator fun times(factor: Float) = OffsetVector(dx * factor, dy * factor)

    companion object {
        val Zero = OffsetVector(0f, 0f)
    }
}

/** Half-width/half-height of a key in normalized layer coordinates. */
data class KeyRadius(val x: Float, val y: Float) {
    companion object {
        // Rough fallback for a single-letter key, only used if a radius of zero would otherwise cause a
        // division by zero (e.g. a key with degenerate bounds).
        val FallbackEstimate = KeyRadius(0.05f, 0.07f)
    }
}

@Serializable
data class KeyOffsetSnapshot(
    val history: Map<String, List<OffsetVector>> = emptyMap(),
    // Per-key confidence in the learned offset, lowered by the self-check when a change made typing worse.
    val trust: Map<String, Float> = emptyMap(),
    // Window-based fine-tuned offsets of converged keys, kept so they survive a restart until the window refills.
    val fineOffsets: Map<String, OffsetVector> = emptyMap(),
) {
    object Serializer : PreferenceSerializer<KeyOffsetSnapshot> {
        override fun serialize(value: KeyOffsetSnapshot): String = Json.encodeToString(value)
        override fun deserialize(value: String): KeyOffsetSnapshot = Json.decodeFromString(value)
    }

    companion object {
        val Empty = KeyOffsetSnapshot()
    }
}

/** Outcome of the most recent self-check, see [KeyOffsetStore]. */
enum class DriftCheckVerdict { BETTER, NEUTRAL, WORSE, INCONCLUSIVE }

/** Snapshot of the store's state for display in the settings. */
data class DriftStats(
    val wordsObserved: Int,
    val missRate: MissRate,
    val calibratedKeys: Int,
    val fineTunedKeys: Int,
    val isCheckRunning: Boolean,
    val lastVerdict: DriftCheckVerdict?,
)

/** One aligned touch handed to [KeyOffsetStore.recordWord], with the raw deviation still in layer coordinates. */
data class TouchObservation(val target: Char, val resolved: Char, val raw: OffsetVector, val keyRadius: KeyRadius)

/**
 * Learns, per target character, how far a user's touches tend to land from the visually drawn key center, so
 * [DynamicKeyResolver] can shift key hit-testing towards where the user actually taps instead of where the key
 * is drawn. Persisted via [de.letheapp.driftlock.app.NoBackupPreferenceStore] (device-local, not backed up -
 * this calibration is tied to a specific user's finger/device, so it shouldn't travel with a backup/restore).
 *
 * On top of the per-key median, two mechanisms refine the result:
 *
 * - **Self-check:** whenever a key's active offset moves noticeably, the miss rate (touches that hit a neighbor
 *   and had to be corrected) of the affected keys before the change is compared against the following words.
 *   If the change made things measurably worse, the trust in those keys' offsets is halved; if it helped (or
 *   at least didn't hurt), trust recovers. Keys with lowered trust are re-probed after a while.
 * - **Fine-tuning:** once a key is converged (enough samples, low spread), its offset is periodically re-derived
 *   from the weighted touches of the last [DriftOutcomeTracker] window of words - including words that were
 *   simply typed correctly, not just corrected ones - so it keeps creeping towards the true center of where the
 *   user hits that key without needing explicit suggestion picks.
 */
class KeyOffsetStore(
    private val minSamples: Int = 5,
    private val maxHistory: Int = 25,
    private val maxOffsetFraction: Float = 0.3f,
    private val madDampingThresholdFraction: Float = 0.85f,
    private val madDampingFactor: Float = 0.35f,
    private val fineMinSamples: Int = 15,
    private val fineMadThresholdFraction: Float = 0.35f,
    private val fineMinWindowTouches: Int = 8,
    private val fineRecomputeEveryWords: Int = 10,
    private val windowSize: Int = 60,
    private val checkChangeThreshold: Float = 0.08f,
    private val checkMinBaselineWords: Int = 20,
    private val checkEvaluateAfterWords: Int = 25,
    private val checkMinTouches: Int = 12,
    private val probeAfterWords: Int = 60,
    private val minTrust: Float = 0.1f,
) {
    private val noBackupPrefs by NoBackupPreferenceStore
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val history = mutableMapOf<Char, MutableList<OffsetVector>>()
    private val activeOffsets = mutableMapOf<Char, OffsetVector>()
    private val trust = mutableMapOf<Char, Float>()
    private val fineOffsets = mutableMapOf<Char, OffsetVector>()

    private val outcomes = DriftOutcomeTracker(windowSize)
    // Active offset of each key as of the last time it was checked (or accepted unchecked) - a key whose active
    // offset drifts more than [checkChangeThreshold] away from this starts a new self-check.
    private val checkedOffsets = mutableMapOf<Char, OffsetVector>()
    private var check: SelfCheck? = null
    private var lastVerdict: DriftCheckVerdict? = null
    private var wordsSinceFineRecompute = 0
    private var wordsSinceLastCheck = 0

    private class SelfCheck(
        val startSeq: Long,
        val baselineTouches: List<AlignedTouch>,
        val chars: MutableSet<Char>,
    )

    init {
        val snapshot = runCatching { noBackupPrefs.touchOffsetHistory.get() }.getOrDefault(KeyOffsetSnapshot.Empty)
        for ((key, samples) in snapshot.history) {
            val char = key.singleOrNull() ?: continue
            history[char] = samples.takeLast(maxHistory).toMutableList()
        }
        for ((key, value) in snapshot.trust) {
            val char = key.singleOrNull() ?: continue
            trust[char] = value.coerceIn(minTrust, 1f)
        }
        for ((key, value) in snapshot.fineOffsets) {
            val char = key.singleOrNull() ?: continue
            fineOffsets[char] = value
        }
        for (char in history.keys) {
            recompute(char)
        }
        checkedOffsets.putAll(activeOffsets)
    }

    /**
     * Returns the currently active offset for [char] in absolute layer coordinates, scaled against [keyRadius] -
     * the half-width/half-height of the key as currently laid out. Pass the radius of the key the caller is
     * about to apply the offset to, so the correction stays proportionate even if the keyboard's geometry has
     * changed (resize, compact mode, floating window) since the offset was learned.
     */
    @Synchronized
    fun getOffset(char: Char, keyRadius: KeyRadius): OffsetVector {
        val fraction = activeOffsets[char] ?: return OffsetVector.Zero
        return OffsetVector(fraction.dx * keyRadius.x, fraction.dy * keyRadius.y)
    }

    /**
     * Records the aligned touches of one confirmed word. Each raw touch-vs-target-center deviation is converted
     * to a fraction of the radius of the key it was measured against before being stored, so samples recorded
     * against different key geometries remain comparable.
     */
    @Synchronized
    fun recordWord(observations: List<TouchObservation>, outcome: WordOutcome) {
        if (observations.isEmpty()) return
        val touches = observations.map { observation ->
            val radiusX = observation.keyRadius.x.takeIf { it > 0f } ?: KeyRadius.FallbackEstimate.x
            val radiusY = observation.keyRadius.y.takeIf { it > 0f } ?: KeyRadius.FallbackEstimate.y
            AlignedTouch(
                target = observation.target,
                resolved = observation.resolved,
                fraction = OffsetVector(observation.raw.dx / radiusX, observation.raw.dy / radiusY),
            )
        }
        for (touch in touches) {
            val samples = history.getOrPut(touch.target) { mutableListOf() }
            samples.add(touch.fraction)
            while (samples.size > maxHistory) samples.removeAt(0)
        }
        outcomes.add(outcome, touches)

        wordsSinceFineRecompute++
        if (wordsSinceFineRecompute >= fineRecomputeEveryWords) {
            wordsSinceFineRecompute = 0
            for (char in history.keys) refreshFineOffset(char)
            for (char in history.keys) recompute(char)
        } else {
            for (char in touches.mapTo(mutableSetOf()) { it.target }) recompute(char)
        }
        updateSelfCheck()
        persist()
    }

    /**
     * Takes back the most recently recorded word, e.g. because the autocorrection it was trained against got
     * undone by the user. Returns false if there was nothing to revert.
     */
    @Synchronized
    fun revertLastWord(): Boolean {
        val record = outcomes.removeLast() ?: return false
        for (touch in record.touches) {
            val samples = history[touch.target] ?: continue
            val index = samples.lastIndexOf(touch.fraction)
            if (index >= 0) samples.removeAt(index)
        }
        for (char in record.touches.mapTo(mutableSetOf()) { it.target }) {
            refreshFineOffset(char)
            recompute(char)
        }
        persist()
        return true
    }

    @Synchronized
    fun stats(): DriftStats {
        return DriftStats(
            wordsObserved = outcomes.size,
            missRate = outcomes.missRate(),
            calibratedKeys = activeOffsets.size,
            fineTunedKeys = fineOffsets.keys.count { it in activeOffsets },
            isCheckRunning = check != null,
            lastVerdict = lastVerdict,
        )
    }

    /** Discards all learned offsets, e.g. when the user wants to start the touch calibration over. */
    @Synchronized
    fun reset() {
        history.clear()
        activeOffsets.clear()
        trust.clear()
        fineOffsets.clear()
        outcomes.clear()
        checkedOffsets.clear()
        check = null
        lastVerdict = null
        wordsSinceFineRecompute = 0
        wordsSinceLastCheck = 0
        persist()
    }

    private fun recompute(char: Char) {
        val samples = history[char]
        if (samples == null || samples.size < minSamples) {
            activeOffsets.remove(char)
            return
        }
        val base = fineOffsets[char] ?: dampedMedianOffset(samples)
        val keyTrust = trust[char] ?: 1f
        activeOffsets[char] = OffsetVector(
            dx = base.dx.coerceIn(-maxOffsetFraction, maxOffsetFraction) * keyTrust,
            dy = base.dy.coerceIn(-maxOffsetFraction, maxOffsetFraction) * keyTrust,
        )
    }

    private fun dampedMedianOffset(samples: List<OffsetVector>): OffsetVector {
        val medianDx = median(samples.map { it.dx })
        val medianDy = median(samples.map { it.dy })
        val madX = median(samples.map { abs(it.dx - medianDx) })
        val madY = median(samples.map { abs(it.dy - medianDy) })
        val offset = OffsetVector(medianDx, medianDy)
        return if (madX > madDampingThresholdFraction || madY > madDampingThresholdFraction) {
            offset * madDampingFactor
        } else {
            offset
        }
    }

    /**
     * Re-derives the fine-tuned offset of [char] from the recent-words window, if the key is converged. Keys
     * that stop being converged (spread grew, history got reset) fall back to the plain median.
     */
    private fun refreshFineOffset(char: Char) {
        val samples = history[char]
        if (samples == null || samples.size < fineMinSamples) {
            fineOffsets.remove(char)
            return
        }
        val medianDx = median(samples.map { it.dx })
        val medianDy = median(samples.map { it.dy })
        val madX = median(samples.map { abs(it.dx - medianDx) })
        val madY = median(samples.map { abs(it.dy - medianDy) })
        if (madX > fineMadThresholdFraction || madY > fineMadThresholdFraction) {
            fineOffsets.remove(char)
            return
        }
        val touches = outcomes.weightedTouchesFor(char)
        // Too few touches in the window yet (e.g. right after a restart): keep the previous fine-tuned value.
        if (touches.size < fineMinWindowTouches) return
        fineOffsets[char] = OffsetVector(
            dx = weightedMedian(touches.map { it.first.dx to it.second }),
            dy = weightedMedian(touches.map { it.first.dy to it.second }),
        )
    }

    private fun updateSelfCheck() {
        val running = check
        if (running != null) {
            running.chars.addAll(changedChars())
            val words = outcomes.wordsSince(running.startSeq)
            if (words >= checkEvaluateAfterWords) evaluate(running, words)
            return
        }

        wordsSinceLastCheck++
        if (wordsSinceLastCheck >= probeAfterWords) {
            // Give keys whose trust was lowered by an earlier check another chance; if raising it moves the
            // offset noticeably, this immediately starts a new check for them below.
            wordsSinceLastCheck = 0
            for ((char, keyTrust) in trust.toList()) {
                if (keyTrust < 1f) {
                    trust[char] = (keyTrust + 0.25f).coerceAtMost(1f)
                    recompute(char)
                }
            }
        }

        val changed = changedChars()
        if (changed.isEmpty()) return
        val baseline = outcomes.allTouches()
        val relevantBaseline = baseline.count { it.target in changed || it.resolved in changed }
        if (outcomes.size < checkMinBaselineWords || relevantBaseline < checkMinTouches) {
            // Not enough history to judge against yet (early learning phase): accept the change unchecked.
            for (char in changed) checkedOffsets[char] = activeOffsets[char] ?: OffsetVector.Zero
            return
        }
        check = SelfCheck(startSeq = outcomes.nextSeq, baselineTouches = baseline, chars = changed.toMutableSet())
    }

    private fun changedChars(): Set<Char> {
        val result = mutableSetOf<Char>()
        for (char in activeOffsets.keys + checkedOffsets.keys) {
            val current = activeOffsets[char] ?: OffsetVector.Zero
            val checked = checkedOffsets[char] ?: OffsetVector.Zero
            if (max(abs(current.dx - checked.dx), abs(current.dy - checked.dy)) > checkChangeThreshold) {
                result.add(char)
            }
        }
        return result
    }

    private fun evaluate(running: SelfCheck, words: Int) {
        val chars = running.chars
        val before = MissRate.of(running.baselineTouches.filter { it.target in chars || it.resolved in chars })
        val after = MissRate.of(outcomes.touchesSince(running.startSeq).filter { it.target in chars || it.resolved in chars })
        // Keep collecting until there is enough evidence, at most until the window is full of post-change words.
        if (after.total < checkMinTouches && words < windowSize) return
        check = null
        wordsSinceLastCheck = 0
        val verdict = compare(before, after)
        for (char in chars) {
            val keyTrust = trust[char] ?: 1f
            val newTrust = when (verdict) {
                DriftCheckVerdict.WORSE -> (keyTrust * 0.5f).coerceAtLeast(minTrust)
                DriftCheckVerdict.BETTER -> (keyTrust + 0.25f).coerceAtMost(1f)
                DriftCheckVerdict.NEUTRAL -> (keyTrust + 0.1f).coerceAtMost(1f)
                DriftCheckVerdict.INCONCLUSIVE -> keyTrust
            }
            if (newTrust >= 1f) trust.remove(char) else trust[char] = newTrust
            recompute(char)
            checkedOffsets[char] = activeOffsets[char] ?: OffsetVector.Zero
        }
        lastVerdict = verdict
    }

    /** Two-proportion comparison of the miss rate before vs. after a change, requiring a clear difference. */
    private fun compare(before: MissRate, after: MissRate): DriftCheckVerdict {
        if (before.total < 5 || after.total < 5) return DriftCheckVerdict.INCONCLUSIVE
        val pooled = (before.misses + after.misses).toFloat() / (before.total + after.total)
        val standardError = sqrt(pooled * (1f - pooled) * (1f / before.total + 1f / after.total)).coerceAtLeast(0.01f)
        val difference = after.rate - before.rate
        val z = difference / standardError
        return when {
            z > 1.5f && difference >= 0.02f -> DriftCheckVerdict.WORSE
            z < -1.0f -> DriftCheckVerdict.BETTER
            else -> DriftCheckVerdict.NEUTRAL
        }
    }

    private fun persist() {
        val snapshot = KeyOffsetSnapshot(
            history = history.entries.associate { (char, samples) -> char.toString() to samples.toList() },
            trust = trust.entries.associate { (char, value) -> char.toString() to value },
            fineOffsets = fineOffsets.entries.associate { (char, value) -> char.toString() to value },
        )
        persistScope.launch { noBackupPrefs.touchOffsetHistory.set(snapshot) }
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2f else sorted[mid]
    }

    private fun weightedMedian(values: List<Pair<Float, Float>>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sortedBy { it.first }
        val half = sorted.sumOf { it.second.toDouble() } / 2.0
        var cumulative = 0.0
        for ((value, weight) in sorted) {
            cumulative += weight
            if (cumulative >= half) return value
        }
        return sorted.last().first
    }
}
