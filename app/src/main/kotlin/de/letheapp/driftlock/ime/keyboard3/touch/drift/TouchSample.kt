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

/**
 * A single raw touch recorded while a word is being composed: where the user actually touched (normalized
 * layer coordinates, same space as [de.letheapp.driftlock.ime.keyboard3.touch.TouchKey.hitbox]) and which
 * character the touch resolved to at the time (always lowercase, since drift is tracked per physical key
 * regardless of shift state).
 */
data class TouchSample(val position: Offset, val char: Char)
