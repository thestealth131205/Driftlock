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

import androidx.compose.ui.geometry.Offset
import de.letheapp.driftlock.ime.keyboard3.touch.TouchKey
import org.k3lp.lib.text.K3String

/**
 * Finds the key under a touch point using a normalized-distance search over shifted key centers (the visual
 * center plus the learned per-character offset from [KeyOffsetStore]) instead of plain hitbox containment.
 * Key boundaries therefore move smoothly with the learned correction instead of leaving gaps or overlaps, the
 * way fixed rectangles would.
 */
object DynamicKeyResolver {
    fun resolve(keys: List<TouchKey>, position: Offset, offsetStore: KeyOffsetStore?): TouchKey? {
        var best: TouchKey? = null
        var bestDistance = Float.MAX_VALUE
        for (key in keys) {
            val bounds = key.hitbox
            val radiusX = (bounds.width / 2f).takeIf { it > 0f } ?: KeyRadius.FallbackEstimate.x
            val radiusY = (bounds.height / 2f).takeIf { it > 0f } ?: KeyRadius.FallbackEstimate.y
            val radius = KeyRadius(radiusX, radiusY)
            val offset = key.representativeChar()?.let { offsetStore?.getOffset(it, radius) } ?: OffsetVector.Zero
            val dx = (position.x - (bounds.center.x + offset.dx)) / radiusX
            val dy = (position.y - (bounds.center.y + offset.dy)) / radiusY
            val distance = dx * dx + dy * dy
            if (distance < bestDistance) {
                bestDistance = distance
                best = key
            }
        }
        return best
    }
}

/** The single lowercase letter this key produces, or null for non-letter keys (shift, backspace, etc.). */
fun TouchKey.representativeChar(): Char? {
    val output = attrs.output as? K3String ?: return null
    return output.toText().singleOrNull()?.takeIf { it.isLetter() }?.lowercaseChar()
}
