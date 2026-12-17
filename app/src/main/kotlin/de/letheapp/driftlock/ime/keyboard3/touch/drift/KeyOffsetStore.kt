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
import kotlin.math.abs

/** A dx/dy deviation in normalized layer coordinates (same space as [de.letheapp.driftlock.ime.keyboard3.touch.TouchKey.hitbox]). */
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
        // Rough fallback for a single-letter key on a typical phone-portrait layout, used only when restoring
        // persisted offsets at startup, before the real keyboard geometry for the active layout is known.
        val FallbackEstimate = KeyRadius(0.05f, 0.07f)
    }
}

@Serializable
data class KeyOffsetSnapshot(val history: Map<String, List<OffsetVector>> = emptyMap()) {
    object Serializer : PreferenceSerializer<KeyOffsetSnapshot> {
        override fun serialize(value: KeyOffsetSnapshot): String = Json.encodeToString(value)
        override fun deserialize(value: String): KeyOffsetSnapshot = Json.decodeFromString(value)
    }

    companion object {
        val Empty = KeyOffsetSnapshot()
    }
}

/**
 * Learns, per target character, how far a user's touches tend to land from the visually drawn key center, so
 * [DynamicKeyResolver] can shift key hit-testing towards where the user actually taps instead of where the key
 * is drawn. Persisted via [de.letheapp.driftlock.app.NoBackupPreferenceStore] (device-local, not backed up -
 * this calibration is tied to a specific user's finger/device, so it shouldn't travel with a backup/restore).
 */
class KeyOffsetStore(
    private val minSamples: Int = 5,
    private val maxHistory: Int = 25,
    private val maxOffsetFraction: Float = 0.3f,
    private val madDampingThresholdFraction: Float = 0.85f,
    private val madDampingFactor: Float = 0.35f,
) {
    private val noBackupPrefs by NoBackupPreferenceStore
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val history = mutableMapOf<Char, MutableList<OffsetVector>>()
    private val activeOffsets = mutableMapOf<Char, OffsetVector>()

    init {
        val snapshot = runCatching { noBackupPrefs.touchOffsetHistory.get() }.getOrDefault(KeyOffsetSnapshot.Empty)
        for ((key, samples) in snapshot.history) {
            val char = key.singleOrNull() ?: continue
            history[char] = samples.takeLast(maxHistory).toMutableList()
        }
        for ((char, samples) in history) {
            recompute(char, samples, KeyRadius.FallbackEstimate)
        }
    }

    /** Returns the currently active offset for [char], or [OffsetVector.Zero] if not enough samples yet. */
    fun getOffset(char: Char): OffsetVector = activeOffsets[char] ?: OffsetVector.Zero

    /**
     * Records a new raw touch-vs-visual-center deviation for [char]. [keyRadius] is the half-width/half-height
     * of the key the sample was measured against, used to scale the MAD-damping and clamping thresholds.
     */
    fun recordSample(char: Char, raw: OffsetVector, keyRadius: KeyRadius) {
        val samples = history.getOrPut(char) { mutableListOf() }
        samples.add(raw)
        while (samples.size > maxHistory) samples.removeAt(0)
        recompute(char, samples, keyRadius)
        persist()
    }

    private fun recompute(char: Char, samples: List<OffsetVector>, keyRadius: KeyRadius) {
        if (samples.size < minSamples) {
            activeOffsets.remove(char)
            return
        }
        val medianDx = median(samples.map { it.dx })
        val medianDy = median(samples.map { it.dy })
        val madX = median(samples.map { abs(it.dx - medianDx) })
        val madY = median(samples.map { abs(it.dy - medianDy) })
        var offset = OffsetVector(medianDx, medianDy)
        if (madX > keyRadius.x * madDampingThresholdFraction || madY > keyRadius.y * madDampingThresholdFraction) {
            offset *= madDampingFactor
        }
        val maxDx = keyRadius.x * maxOffsetFraction
        val maxDy = keyRadius.y * maxOffsetFraction
        activeOffsets[char] = OffsetVector(
            dx = offset.dx.coerceIn(-maxDx, maxDx),
            dy = offset.dy.coerceIn(-maxDy, maxDy),
        )
    }

    /** Discards all learned offsets, e.g. when the user wants to start the touch calibration over. */
    fun reset() {
        history.clear()
        activeOffsets.clear()
        persist()
    }

    private fun persist() {
        val snapshot = KeyOffsetSnapshot(
            history = history.entries.associate { (char, samples) -> char.toString() to samples.toList() },
        )
        persistScope.launch { noBackupPrefs.touchOffsetHistory.set(snapshot) }
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2f else sorted[mid]
    }
}
