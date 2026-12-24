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

package de.letheapp.driftlock.ime.keyboard3.interaction

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastCoerceAtLeast
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastFold
import androidx.compose.ui.util.fastForEach
import de.letheapp.driftlock.app.FlorisPreferenceStore
import de.letheapp.driftlock.ime.keyboard3.ImeActions
import de.letheapp.driftlock.ime.keyboard3.ImeController
import de.letheapp.driftlock.ime.keyboard3.LocalImeController
import de.letheapp.driftlock.ime.keyboard3.touch.InputShiftState
import de.letheapp.driftlock.ime.keyboard3.touch.TouchKey
import de.letheapp.driftlock.ime.keyboard3.touch.TouchKeyboard
import de.letheapp.driftlock.ime.keyboard3.touch.drift.KeyRadius
import de.letheapp.driftlock.ime.keyboard3.touch.drift.OffsetVector
import de.letheapp.driftlock.ime.keyboard3.touch.drift.TouchObservation
import de.letheapp.driftlock.ime.keyboard3.touch.drift.TouchSample
import de.letheapp.driftlock.ime.keyboard3.touch.drift.WordCommitEvent
import de.letheapp.driftlock.ime.keyboard3.touch.drift.WordOutcome
import de.letheapp.driftlock.ime.keyboard3.touch.drift.WordTouchAligner
import de.letheapp.driftlock.ime.keyboard3.touch.drift.representativeChar
import dev.patrickgold.jetpref.datastore.model.collectAsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.k3lp.lib.text.K3String
import org.k3lp.lib.text.K3StringOrDescriptor
import org.k3lp.model.K3Model
import org.k3lp.model.layer.K3LayerId
import kotlin.math.abs
import kotlin.math.pow
import kotlin.time.Duration

private const val MAX_WORD_TOUCH_SAMPLES = 48

sealed interface TrackedPointer {
    val id: PointerId
    val down: PointerInputChange
    val downKey: TouchKey

    data class Peek(
        override val id: PointerId,
        override val down: PointerInputChange,
        override val downKey: TouchKey,
        val downLayerId: K3LayerId,
        val downInputShiftState: InputShiftState,
        val peekLayerId: K3LayerId,
        val peekKey: TouchKey?,
        val peekLine: PeekLine?,
        val peekMustSwitchBack: Boolean,
    ) : TrackedPointer

    data class Output(
        override val id: PointerId,
        override val down: PointerInputChange,
        override val downKey: TouchKey,
        val longPress: LongPress,
        val repeatJob: Job?,
    ) : TrackedPointer
}

data class TrackedMultiTapSeq(
    val touchKey: TouchKey,
    val multiTapIndex: Int,
    val commitJob: Job?,
    val commit: suspend () -> Unit,
    val cycleNext: suspend () -> Unit,
)

data class PeekLine(
    val start: Offset,
    val end: Offset,
)

private data class LastUpKey(
    val touchKey: TouchKey,
    val uptimeMillis: Long,
)

// Long-press the space bar, then drag horizontally to move the cursor left/right; the cursor position
// tracks the finger 1:1 (every [spaceScrubPxPerChar] of absolute drag distance moves the cursor by one
// character), it does not accelerate the further the finger strays from the initial touch point. A tap
// (released before the long-press timeout, without entering scrub mode) still inserts a normal space.
data class TrackedSpaceScrub(
    val id: PointerId,
    val downKey: TouchKey,
    val downPosition: Offset,
    val lastPosition: Offset,
    val isScrubbing: Boolean,
    val activationJob: Job,
    val appliedSteps: Int,
)

// TODO the sync of this class is a bit messy
class PointerTracker(
    val touchKeyboard: TouchKeyboard,
    val imeController: ImeController,
    val interactionController: InteractionController,
    val showSimplePopups: Boolean,
    val peekDistanceSqMin: Float,
    val spaceScrubDeadZonePx: Float,
    val spaceScrubPxPerChar: Float,
) {
    private val mutationGuard = Mutex()

    val trackedPeekPointer: StateFlow<TrackedPointer.Peek?>
        field = MutableStateFlow(null)

    val trackedOutputPointer: StateFlow<TrackedPointer.Output?>
        field = MutableStateFlow(null)

    val trackedMultiTapSeq: StateFlow<TrackedMultiTapSeq?>
        field = MutableStateFlow(null)

    val trackedSpaceScrub: StateFlow<TrackedSpaceScrub?>
        field = MutableStateFlow(null)

    private var lastUpKeyState: LastUpKey? = null

    // Raw touches for the word currently being composed, used to train [de.letheapp.driftlock.ime.keyboard3
    // .touch.drift.KeyOffsetStore] once the word is finalized, see [onWordCommitEvent].
    private val wordTouchSamples = mutableListOf<TouchSample>()

    // Raw touches of the last word trained as autocorrected, kept so they can be re-trained as typed if the user
    // undoes that autocorrection, see [onWordCommitEvent].
    private var lastAutoCorrectedSamples: List<TouchSample>? = null

    suspend fun mutateLocked(action: suspend PointerTracker.() -> Unit) {
        mutationGuard.withLock { action() }
    }

    context(scope: CoroutineScope)
    suspend fun handleDown(down: PointerInputChange, size: IntSize) {
        val lastUpKey = lastUpKeyState

        trackedPeekPointer.value?.let { trackedPointer ->
            if (trackedPointer.peekKey != null) {
                handleUp(down.copy(id = trackedPointer.id), size)
            }
        }
        trackedOutputPointer.value?.let { trackedPointer ->
            handleUp(down.copy(id = trackedPointer.id), size)
        }

        val downLayerId = imeController.snapshotState().touchLayerId
        val downKey = touchKeyboard.findKey(downLayerId, down.position.normalized(size), imeController.keyOffsetStore)
            ?: return

        val timingOptions = interactionController.activeTimingOptions.value
        val keyRepeatTimeout = timingOptions.getKeyRepeatTimeout(downKey.attrs.output)
        val keyRepeatDelay = timingOptions.getKeyRepeatDelay(downKey.attrs.output)
        val longPressTimeout = timingOptions.getLongPressTimeout(downKey.attrs.output)
        val doubleTapTimeout = timingOptions.doubleTapTimeout

        if (downKey.isSuitableForSpaceBarDisplayOverride) {
            handleSpaceBarDown(down, downKey, longPressTimeout)
            return
        }

        val peekLayerId = downKey.attrs.layerId
        if (peekLayerId != null) {
            // this is a peek key action
            trackedMultiTapSeq.value?.let { multiTapSeq ->
                multiTapSeq.commit()
            }
            val downInputShiftState: InputShiftState
            imeController.updateState {
                downInputShiftState = state.flags.inputShiftState
                if (downKey.isShiftKey) {
                    val isDoubleTap = lastUpKey != null && lastUpKey.touchKey.isShiftKey &&
                        (down.uptimeMillis - lastUpKey.uptimeMillis) < doubleTapTimeout.inWholeMilliseconds
                    cycleInputShiftState(isDoubleTap)
                } else {
                    switchTouchLayer(peekLayerId)
                }
            }
            trackedPeekPointer.value = TrackedPointer.Peek(
                id = down.id,
                down = down,
                downKey = downKey,
                downLayerId = downLayerId,
                downInputShiftState = downInputShiftState,
                peekLayerId = peekLayerId,
                peekKey = null,
                peekLine = null,
                peekMustSwitchBack = false,
            )
            interactionController.performFeedback(InteractionKind.KeyPress)
        } else {
            trackedOutputPointer.value = TrackedPointer.Output(
                id = down.id,
                down = down,
                downKey = downKey,
                longPress = if (downKey.isSuitableForPopup) {
                    val anchorBounds = downKey.bounds.let { bounds ->
                        // TODO this is only tested for PHONE_PORTRAIT, test+fix other form factors!
                        val w = 0.1f
                        val h = bounds.height * 0.9f
                        val x = bounds.bottomCenter.x - w / 2f
                        val y = bounds.bottom - h * 2.3f
                        Rect(
                            offset = Offset(x, y),
                            size = Size(w, h),
                        )
                    }
                    LongPress(
                        anchorBounds = anchorBounds,
                        simpleBounds = if (showSimplePopups && downKey.isSuitableForSimplePopup) {
                            anchorBounds.copy(
                                bottom = anchorBounds.bottom + anchorBounds.height * 1.2f,
                            )
                        } else Rect.Zero,
                        simpleLabel = downKey.display,
                        simpleIndicateExtended = downKey.isSuitableForExtendedPopup,
                        extendedBounds = Rect.Zero,
                        extendedKeys = downKey.extendedPopupKeys,
                        extendedFocusedIndex = 0,
                        extendedJob = if (downKey.isSuitableForExtendedPopup) {
                            launchExtendedLongPressJob(longPressTimeout)
                        } else null,
                    )
                } else LongPress.None,
                repeatJob = if (downKey.isRepeatable) {
                    scope.launch {
                        delay(keyRepeatTimeout)
                        while (isActive) {
                            imeController.updateState {
                                downKey.attrs.output?.let { emit(it) }
                            }
                            interactionController.performFeedback(InteractionKind.KeyRepeat)
                            delay(keyRepeatDelay)
                        }
                    }
                } else null,
            )
            trackedMultiTapSeq.value.let { multiTapSeq ->
                if (multiTapSeq != null) {
                    if (multiTapSeq.touchKey !== downKey) {
                        multiTapSeq.commit()
                    } else if (downKey.multiTapKeys.isNotEmpty()) {
                        multiTapSeq.cycleNext()
                    }
                } else if (downKey.multiTapKeys.isNotEmpty()) {
                    val commit = suspend commit@{
                        val multiTapSeq = trackedMultiTapSeq.value ?: return@commit
                        val multiTapKey = multiTapSeq.touchKey.multiTapKeys.getOrNull(multiTapSeq.multiTapIndex)
                            ?: return@commit
                        val output = multiTapKey.data.output ?: return@commit
                        imeController.updateState {
                            emit(output)
                        }
                        trackedMultiTapSeq.value = null
                    }
                    val cycleNext = suspend cycleNext@{
                        val multiTapSeq = trackedMultiTapSeq.value ?: return@cycleNext
                        multiTapSeq.commitJob?.cancel()
                        val newIndex = (multiTapSeq.multiTapIndex + 1) % multiTapSeq.touchKey.multiTapKeys.size.fastCoerceAtLeast(1)
                        trackedMultiTapSeq.value = multiTapSeq.copy(
                            multiTapIndex = newIndex,
                            commitJob = null,
                        )
                    }
                    trackedMultiTapSeq.value = TrackedMultiTapSeq(
                        touchKey = downKey,
                        multiTapIndex = 0,
                        commitJob = null,
                        commit = commit,
                        cycleNext = cycleNext,
                    )
                }
            }
            interactionController.performFeedback(InteractionKind.KeyPress)
        }
    }

    context(scope: CoroutineScope)
    private fun handleSpaceBarDown(down: PointerInputChange, downKey: TouchKey, longPressTimeout: Duration) {
        trackedMultiTapSeq.value?.let { multiTapSeq ->
            scope.launch { mutateLocked { multiTapSeq.commit() } }
        }
        val activationJob = scope.launch {
            delay(longPressTimeout)
            mutateLocked {
                val scrub = trackedSpaceScrub.value?.takeIf { it.id == down.id } ?: return@mutateLocked
                interactionController.performFeedback(InteractionKind.LongPress)
                trackedSpaceScrub.value = scrub.copy(isScrubbing = true)
            }
        }
        trackedSpaceScrub.value = TrackedSpaceScrub(
            id = down.id,
            downKey = downKey,
            downPosition = down.position,
            lastPosition = down.position,
            isScrubbing = false,
            activationJob = activationJob,
            appliedSteps = 0,
        )
        interactionController.performFeedback(InteractionKind.KeyPress)
    }

    suspend fun handleMove(move: PointerInputChange, size: IntSize) {
        trackedSpaceScrub.value?.takeIf { it.id == move.id }?.let { scrub ->
            if (scrub.isScrubbing) {
                val dx = move.position.x - scrub.downPosition.x
                val overshoot = abs(dx) - spaceScrubDeadZonePx
                val targetSteps = if (overshoot > 0f) {
                    (overshoot / spaceScrubPxPerChar).toInt() * (if (dx < 0f) -1 else 1)
                } else 0
                val diff = targetSteps - scrub.appliedSteps
                if (diff != 0) {
                    imeController.updateState {
                        repeat(abs(diff)) {
                            emit(if (diff < 0) ImeActions.ArrowLeft else ImeActions.ArrowRight)
                        }
                    }
                    interactionController.performFeedback(InteractionKind.KeyRepeat)
                }
                trackedSpaceScrub.value = scrub.copy(lastPosition = move.position, appliedSteps = targetSteps)
            } else {
                trackedSpaceScrub.value = scrub.copy(lastPosition = move.position)
            }
        }
        trackedPeekPointer.value?.takeIf { it.id == move.id }?.let { trackedPointer ->
            val distanceSq = (move.position - trackedPointer.down.position).getDistanceSquared()
            if (trackedPointer.peekLine != null || distanceSq >= peekDistanceSqMin) {
                val newPeekKey = touchKeyboard.findKey(
                    trackedPointer.peekLayerId, move.position.normalized(size), imeController.keyOffsetStore,
                )
                trackedPeekPointer.value = trackedPointer.copy(
                    peekKey = newPeekKey,
                    peekLine = PeekLine(trackedPointer.down.position, move.position),
                    peekMustSwitchBack = true,
                )
            }
        }
        trackedOutputPointer.value?.takeIf { it.id == move.id }?.let { trackedPointer ->
            val longPress = trackedPointer.longPress
            if (longPress.shouldShowExtendedPopup()) {
                val position = move.position.normalized(size).let { position ->
                    Offset(
                        x = (position.x)
                            .fastCoerceIn(longPress.extendedBounds.left, longPress.extendedBounds.right),
                        y = (position.y - longPress.anchorBounds.height)
                            .fastCoerceIn(longPress.extendedBounds.top, longPress.extendedBounds.bottom - 0.01f),
                    )
                }
                val newFocusedIndex = longPress.getNearestKeyIndex(position)
                if (newFocusedIndex != longPress.extendedFocusedIndex) {
                    trackedOutputPointer.value = trackedPointer.copy(
                        longPress = longPress.copy(extendedFocusedIndex = newFocusedIndex),
                    )
                }
            }
        }
    }

    context(scope: CoroutineScope)
    suspend fun handleUp(up: PointerInputChange, size: IntSize) {
        trackedSpaceScrub.value?.takeIf { it.id == up.id }?.let { scrub ->
            scrub.activationJob.cancel()
            if (!scrub.isScrubbing) {
                imeController.updateState {
                    scrub.downKey.attrs.output?.let { emit(it) }
                }
            }
            trackedSpaceScrub.value = null
            lastUpKeyState = LastUpKey(scrub.downKey, up.uptimeMillis)
        }
        trackedPeekPointer.value?.takeIf { it.id == up.id }?.let { trackedPointer ->
            imeController.updateState {
                trackedPointer.peekKey?.attrs?.output?.let { emit(it) }
                if (trackedPointer.peekMustSwitchBack) {
                    if (trackedPointer.downKey.isShiftKey) {
                        revertCycleInputShiftState(
                            trackedPointer.downLayerId, trackedPointer.downInputShiftState
                        )
                    } else {
                        switchTouchLayer(trackedPointer.downLayerId)
                    }
                }
            }
            trackedPeekPointer.value = null
            lastUpKeyState = LastUpKey(trackedPointer.downKey, up.uptimeMillis)
        }
        trackedOutputPointer.value?.takeIf { it.id == up.id }?.let { trackedPointer ->
            trackedPointer.longPress.extendedJob?.cancel()
            trackedPointer.repeatJob?.cancel()
            val output = when {
                trackedPointer.downKey == trackedMultiTapSeq.value?.touchKey -> null
                trackedPointer.longPress.shouldShowExtendedPopup() -> {
                    trackedPointer.longPress.extendedKeys.getOrNull(trackedPointer.longPress.extendedFocusedIndex)
                        ?.data?.output
                }
                else -> trackedPointer.downKey.attrs.output
            }
            imeController.updateState {
                output?.let { emit(it) }
            }
            recordKeyTouchIfLetter(trackedPointer.down.position.normalized(size), output)
            trackedPeekPointer.update { it?.copy(peekMustSwitchBack = true) }
            trackedOutputPointer.value = null
            lastUpKeyState = LastUpKey(trackedPointer.downKey, up.uptimeMillis)
        }
        trackedMultiTapSeq.update { multiTapSeq ->
            if (multiTapSeq != null) {
                multiTapSeq.commitJob?.cancel() // should never happen, but still ensure we never have 2 active jobs
                multiTapSeq.copy(
                    commitJob = scope.launch {
                        val timingOptions = interactionController.activeTimingOptions.value
                        delay(timingOptions.multiTapTimeout)
                        mutateLocked {
                            if (trackedOutputPointer.value?.longPress?.extendedBounds?.isEmpty == false) {
                                return@mutateLocked
                            }
                            multiTapSeq.commit()
                        }
                    }
                )
            } else null
        }
    }

    suspend fun cancelNonPresent(changes: List<PointerInputChange>) {
        trackedPeekPointer.value?.id?.let { id ->
            if (changes.fastAll { it.id != id }) {
                cancelPeek()
            }
        }
        trackedOutputPointer.value?.id?.let { id ->
            if (changes.fastAll { it.id != id }) {
                cancelOutput()
            }
        }
        trackedSpaceScrub.value?.id?.let { id ->
            if (changes.fastAll { it.id != id }) {
                cancelSpaceScrub()
            }
        }
    }

    suspend fun cancelAll() {
        cancelPeek()
        cancelOutput()
        cancelSpaceScrub()
    }

    private fun cancelSpaceScrub() {
        val scrub = trackedSpaceScrub.getAndUpdate { null } ?: return
        scrub.activationJob.cancel()
    }

    private suspend fun cancelPeek() {
        val trackedPointer = trackedPeekPointer.getAndUpdate { null } ?: return
        imeController.updateState {
            if (trackedPointer.downKey.isShiftKey) {
                revertCycleInputShiftState(
                    trackedPointer.downLayerId, trackedPointer.downInputShiftState
                )
            } else {
                switchTouchLayer(trackedPointer.downLayerId)
            }
        }
    }

    private suspend fun cancelOutput() {
        cancelMultiTap()
        val trackedPointer = trackedOutputPointer.getAndUpdate { null } ?: return
        trackedPointer.longPress.extendedJob?.cancel()
        trackedPointer.repeatJob?.cancel()
    }

    private suspend fun cancelMultiTap() {
        val multiTapSeq = trackedMultiTapSeq.getAndUpdate { null } ?: return
        multiTapSeq.commitJob?.cancel()
    }

    private fun Offset.normalized(size: IntSize): Offset {
        return Offset(x / size.width, y / size.height)
    }

    private fun recordKeyTouchIfLetter(position: Offset, output: K3StringOrDescriptor?) {
        val text = (output as? K3String)?.toText() ?: return
        val char = text.singleOrNull()?.takeIf { it.isLetter() }?.lowercaseChar() ?: return
        wordTouchSamples.add(TouchSample(position, char))
        if (wordTouchSamples.size > MAX_WORD_TOUCH_SAMPLES) {
            wordTouchSamples.removeAt(0)
        }
    }

    /**
     * Called once a word is finalized (autocorrected, committed as-typed at a word boundary, or replaced by
     * tapping a suggestion) or an autocorrection is undone - see
     * [de.letheapp.driftlock.ime.keyboard3.ImeController.wordCommitEvents]. Aligns the raw touches collected for
     * the word against the confirmed word and feeds the resulting per-character deviations into
     * [de.letheapp.driftlock.ime.keyboard3.touch.drift.KeyOffsetStore].
     */
    fun onWordCommitEvent(event: WordCommitEvent) {
        when (event) {
            is WordCommitEvent.Confirmed -> {
                val samples = wordTouchSamples.toList()
                wordTouchSamples.clear()
                val trained = samples.isNotEmpty() && train(samples, event.word, event.outcome)
                lastAutoCorrectedSamples = samples.takeIf { trained && event.outcome == WordOutcome.AUTOCORRECTED }
            }
            WordCommitEvent.AutoCorrectUndone -> {
                val samples = lastAutoCorrectedSamples ?: return
                lastAutoCorrectedSamples = null
                // The correction was wrong, so its training pairs were too. What was typed is what was meant.
                if (imeController.keyOffsetStore.revertLastWord()) {
                    train(samples, samples.joinToString("") { it.char.toString() }, WordOutcome.TYPED)
                }
            }
        }
    }

    private fun train(samples: List<TouchSample>, confirmedWord: String, outcome: WordOutcome): Boolean {
        val pairs = WordTouchAligner.align(samples, confirmedWord)
        if (pairs.isEmpty()) return false
        // Several substituted letters mean the user most likely picked a different word rather than fixing a
        // typo (e.g. "the" -> "they"), which says nothing about where their touches land. The calibration
        // exercise is exempt since its target word is known for sure.
        val misses = pairs.count { (sample, target) -> sample.char != target }
        if (outcome != WordOutcome.CALIBRATION && misses > maxOf(1, pairs.size / 3)) return false
        val observations = pairs.mapNotNull { (sample, targetChar) ->
            val key = findKeyForChar(targetChar) ?: return@mapNotNull null
            val bounds = key.hitbox
            TouchObservation(
                target = targetChar,
                resolved = sample.char,
                raw = OffsetVector(
                    dx = sample.position.x - bounds.center.x,
                    dy = sample.position.y - bounds.center.y,
                ),
                keyRadius = KeyRadius(
                    x = (bounds.width / 2f).coerceAtLeast(0.001f),
                    y = (bounds.height / 2f).coerceAtLeast(0.001f),
                ),
            )
        }
        if (observations.isEmpty()) return false
        imeController.keyOffsetStore.recordWord(observations, outcome)
        return true
    }

    private fun findKeyForChar(char: Char): TouchKey? {
        return touchKeyboard.layers.values.firstNotNullOfOrNull { layer ->
            layer.keys.firstOrNull { it.representativeChar() == char }
        }
    }

    context(scope: CoroutineScope)
    private fun launchExtendedLongPressJob(
        longPressTimeout: Duration,
    ): Job = scope.launch(Dispatchers.Default) {
        delay(longPressTimeout)
        mutateLocked {
            trackedMultiTapSeq.value?.let { multiTapSeq ->
                multiTapSeq.commitJob?.cancel()
                trackedMultiTapSeq.value = null
            }
            val trackedPointer = trackedOutputPointer.value ?: return@mutateLocked
            val longPress = trackedPointer.longPress
            val anchorBounds = longPress.anchorBounds
            val extendedKeys = layoutExtendedLongPressKeys(longPress.extendedKeys, anchorBounds)
            val extendedBounds = anchorBounds.copy(
                left = extendedKeys.fastFold(anchorBounds.left) { acc, key -> minOf(acc, key.bounds.left) },
                top = extendedKeys.fastFold(anchorBounds.top) { acc, key -> minOf(acc, key.bounds.top) },
                right = extendedKeys.fastFold(anchorBounds.right) { acc, key -> maxOf(acc, key.bounds.right) },
                bottom = extendedKeys.fastFold(anchorBounds.bottom) { acc, key -> maxOf(acc, key.bounds.bottom) },
            )
            trackedOutputPointer.value = trackedPointer.copy(
                longPress = trackedPointer.longPress.copy(
                    simpleIndicateExtended = false,
                    extendedBounds = extendedBounds,
                    extendedKeys = extendedKeys,
                ),
            )
        }
    }
}

@Composable
fun rememberPointerTracker(
    touchKeyboard: TouchKeyboard,
): PointerTracker {
    val prefs by FlorisPreferenceStore
    val density = LocalDensity.current
    val imeController = LocalImeController.current
    val interactionController = LocalInteractionController.current

    val showSimplePopups by prefs.keyboard.popupEnabled.collectAsState()
    // TODO make configurable
    val peekDistanceSqMin = with(density) { 30.dp.toPx().pow(2) }
    // TODO make configurable
    val spaceScrubDeadZonePx = with(density) { 10.dp.toPx() }
    val spaceScrubPxPerChar = with(density) { 7.dp.toPx() }

    val pointerTracker = remember(touchKeyboard, showSimplePopups) {
        PointerTracker(
            touchKeyboard,
            imeController,
            interactionController,
            showSimplePopups,
            peekDistanceSqMin,
            spaceScrubDeadZonePx,
            spaceScrubPxPerChar,
        )
    }

    LaunchedEffect(pointerTracker) {
        imeController.wordCommitEvents.collect { event ->
            pointerTracker.mutateLocked { onWordCommitEvent(event) }
        }
    }

    return pointerTracker
}

fun Modifier.trackPointerInput(
    pointerTracker: PointerTracker,
    model: K3Model,
) = this.pointerInput(pointerTracker, model) {
    try {
        coroutineScope {
            val scope = this
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    val sizeAtEvent = size
                    scope.launch {
                        pointerTracker.mutateLocked {
                            cancelNonPresent(event.changes)
                        }
                    }
                    event.changes.fastForEach { change ->
                        if (change.changedToDown()) {
                            scope.launch {
                                pointerTracker.mutateLocked {
                                    handleDown(change, sizeAtEvent)
                                }
                            }
                        } else if (change.changedToUp()) {
                            scope.launch {
                                pointerTracker.mutateLocked {
                                    handleUp(change, sizeAtEvent)
                                }
                            }
                        } else if (!change.isConsumed) {
                            scope.launch {
                                pointerTracker.mutateLocked {
                                    handleMove(change, sizeAtEvent)
                                }
                            }
                        }
                        change.consume()
                    }
                }
            }
        }
    } finally {
        withContext(NonCancellable) {
            pointerTracker.mutateLocked {
                cancelAll()
            }
        }
    }
}
