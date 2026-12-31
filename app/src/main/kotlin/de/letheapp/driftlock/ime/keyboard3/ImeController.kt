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

package de.letheapp.driftlock.ime.keyboard3

import android.icu.text.BreakIterator
import android.text.TextUtils
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.staticCompositionLocalOf
import de.letheapp.driftlock.FlorisApplication
import de.letheapp.driftlock.FlorisImeService
import de.letheapp.driftlock.app.FlorisPreferenceStore
import de.letheapp.driftlock.ime.ImeUiMode
import de.letheapp.driftlock.ime.clipboard.ClipboardManager
import de.letheapp.driftlock.ime.clipboard.provider.ClipboardItem
import de.letheapp.driftlock.ime.clipboard.provider.ItemType
import de.letheapp.driftlock.ime.dictionary.DictionaryManager
import de.letheapp.driftlock.ime.dictionary.FREQUENCY_DEFAULT
import de.letheapp.driftlock.ime.dictionary.UserDictionaryEntry
import de.letheapp.driftlock.ime.editor.FlorisEditorInfo
import de.letheapp.driftlock.ime.editor.ImeOptions
import de.letheapp.driftlock.ime.editor.InputAttributes
import de.letheapp.driftlock.ime.io.StorageController
import de.letheapp.driftlock.ime.keyboard.IncognitoMode
import de.letheapp.driftlock.ime.keyboard3.extension.loadFoundationKeyboard
import de.letheapp.driftlock.ime.keyboard3.hint.FlickKeyHintPlacement
import de.letheapp.driftlock.ime.keyboard3.hint.LongPressKeyHintPlacement
import de.letheapp.driftlock.ime.keyboard3.touch.FnKeyArrangement
import de.letheapp.driftlock.ime.keyboard3.touch.InputShiftState
import de.letheapp.driftlock.ime.keyboard3.touch.ShiftKeyBehavior
import de.letheapp.driftlock.ime.keyboard3.touch.TouchModelCache
import de.letheapp.driftlock.ime.keyboard3.touch.TouchModelOptions
import de.letheapp.driftlock.ime.keyboard3.touch.drift.KeyOffsetStore
import de.letheapp.driftlock.ime.keyboard3.touch.drift.WordCommitEvent
import de.letheapp.driftlock.ime.keyboard3.touch.drift.WordOutcome
import de.letheapp.driftlock.ime.media.emoji.EmojiSuggestionType
import de.letheapp.driftlock.ime.nlp.BreakIterators
import de.letheapp.driftlock.ime.nlp.ClipboardSuggestionCandidate
import de.letheapp.driftlock.ime.nlp.EmojiSuggestionCandidate
import de.letheapp.driftlock.ime.nlp.SuggestionCandidate
import de.letheapp.driftlock.ime.nlp.WordSuggestionCandidate
import de.letheapp.driftlock.ime.text.key.KeyVariation
import de.letheapp.driftlock.lib.FlorisLocale
import de.letheapp.driftlock.lib.devtools.flogDebug
import de.letheapp.driftlock.lib.util.NetworkUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.florisboard.lib.kotlin.collectIn
import org.k3lp.lib.text.K3Descriptor
import org.k3lp.lib.text.K3String
import org.k3lp.lib.text.K3StringOrDescriptor
import org.k3lp.lib.text.asK3String
import org.k3lp.lib.text.normalize
import org.k3lp.lib.text.unicode.NormalizationForm
import org.k3lp.model.K3Model
import org.k3lp.model.layer.K3LayerId
import org.k3lp.runtime.K3Content
import org.k3lp.runtime.K3InputMethod
import org.k3lp.runtime.K3SurroundingText
import org.k3lp.runtime.K3TextRange
import java.lang.ref.WeakReference
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Provides the [ImeController] instance this composition tree is associated with.
 */
val LocalImeController = staticCompositionLocalOf<ImeController> {
    error("No IME controller is associated with this composition tree.")
}

@OptIn(ExperimentalAtomicApi::class)
class ImeController(
    storageController: StorageController,
    val clipboardManager: ClipboardManager, // TODO ClipboardController
    initialState: ImeState = ImeState(),
    val touchModelCache: TouchModelCache = TouchModelCache(),
) : K3InputMethod<ImeState, ImeEditor, ImeController.UpdateImeStateScope>(
    initialState = initialState,
) {
    private val prefs by FlorisPreferenceStore
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val breakIterators = BreakIterators()
    private val expectedContentQueue = ExpectedContentQueue()
    private var emitInterceptor = AtomicReference<EmitInterceptor?>(null)

    // TODO this is a hack, see ImeEditor for the same pattern; ImeController has no Context/DI of its own
    private val nlpManager by lazy { FlorisApplication.getHack().nlpManager.value }
    private val subtypeManager by lazy { FlorisApplication.getHack().subtypeManager.value }
    val keyOffsetStore by lazy { FlorisApplication.getHack().keyOffsetStore.value }
    private val urlEmailHistoryStore by lazy { FlorisApplication.getHack().urlEmailHistoryStore.value }
    private val emojiUsageStore by lazy { FlorisApplication.getHack().emojiUsageStore.value }

    // Emits the word that was just finalized (autocorrected, left as-typed at a word boundary, or replaced by
    // tapping a suggestion) together with how it got finalized, so PointerTracker can retroactively align its raw
    // per-touch samples for that word against it and feed the result into [keyOffsetStore]. Also signals an
    // autocorrection undone via backspace, so its (wrong) training can be taken back. See rememberPointerTracker.
    val wordCommitEvents = MutableSharedFlow<WordCommitEvent>(extraBufferCapacity = 8)

    // True while the current word being composed contains "@" (i.e. an email address). Feeds into
    // activeTouchModelOptions so the bottom row can swap its emoji/period keys for email-typing helpers, see
    // TouchModelOptions.emailDomainModeActive. Updated after every text emit/backspace, reset at a word boundary.
    val isComposingEmailAddress = MutableStateFlow(false)

    // Tracks the most recent autocorrect replacement so a following backspace can undo it instead of just
    // deleting one character. Cleared/consumed after a single use, see [UpdateImeStateScope.emitBackspace].
    private var lastAutoCommit: AutoCommitRecord? = null

    private data class AutoCommitRecord(
        val originalText: String,
        val correctedText: String,
        val boundaryChar: String,
        val positionAfterCommit: Int,
    )

    val activeTouchModelOptions = combine<Any, TouchModelOptions>(
        prefs.keyboard.numberRow.asFlow(),
        prefs.keyboard.fnKeyEnabled.asFlow(),
        prefs.keyboard.fnKeyArrangement.asFlow(),
        prefs.keyboard.longPressKeyHintEnabled.asFlow(),
        prefs.keyboard.longPressKeyHintPlacement.asFlow(),
        prefs.keyboard.multiTapHighlightEnabled.asFlow(),
        prefs.keyboard.flickKeyHintEnabled.asFlow(),
        prefs.keyboard.flickKeyHintPlacement.asFlow(),
        isComposingEmailAddress,
    ) { values ->
        TouchModelOptions(
            showNumberRow = values[0] as Boolean,
            fnKeyEnabled = values[1] as Boolean,
            fnKeyArrangement = values[2] as FnKeyArrangement,
            longPressKeyHintEnabled = values[3] as Boolean,
            longPressKeyHintPlacement = values[4] as LongPressKeyHintPlacement,
            multiTapHighlightEnabled = values[5] as Boolean,
            flickKeyHintEnabled = values[6] as Boolean,
            flickKeyHintPlacement = values[7] as FlickKeyHintPlacement,
            emailDomainModeActive = values[8] as Boolean,
        )
    }.stateIn(scope, SharingStarted.Eagerly, TouchModelOptions.Default)

    // TODO check if we can implement this differently
    val activeSmartbarVisibleDynamicActionsCount = MutableStateFlow(0)

    init {
        combine(
            prefs.devtools.enabled.asFlow(),
            prefs.devtools.showDragAndDropHelpers.asFlow(),
        ) { devtoolsEnabled, showDragAndDropHelpers ->
            devtoolsEnabled && showDragAndDropHelpers
        }.collectIn(scope) { showDragAndDropHelpers ->
            updateState {
                state = state.copy(
                    flags = state.flags
                        .withDebugShowDragAndDropHelpers(showDragAndDropHelpers),
                )
            }
        }

        // TODO proper stateful compilation
        scope.launch {
            combine(
                subtypeManager.activeSubtypeFlow.map { it.primaryLocale.language },
                prefs.keyboard.numberLongPressOnTopRow.asFlow(),
            ) { language, numberLongPress -> language to numberLongPress }
                .distinctUntilChanged()
                .collectLatest { (language, numberLongPress) ->
                    loadFoundationKeyboard(
                        this@ImeController,
                        storageController.activeStorage.value,
                        language,
                        numberLongPressOnTopRow = numberLongPress,
                    )
                }
        }
    }

    fun onHardwareKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event == null) {
            return false
        }
        return when (keyCode) {
            // TODO KeyEvent.KEYCODE_SPACE (auto-commit candidate)
            KeyEvent.KEYCODE_DEL -> true
            KeyEvent.KEYCODE_FORWARD_DEL -> true
            // TODO KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT
            else -> false
        }
    }

    fun onHardwareKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (event == null) {
            return false
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_DEL -> {
                updateStateBlocking {
                    emitBackspace()
                }
                true
            }
            KeyEvent.KEYCODE_FORWARD_DEL -> {
                updateStateBlocking {
                    emitForwardDelete()
                }
                true
            }
            // TODO KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT
            else -> false
        }
    }

    fun setEmitInterceptor(interceptor: EmitInterceptor?) {
        emitInterceptor.store(interceptor)
    }

    fun snapshotState(): ImeState = activeState.value

    // TODO evaluate if we can move to a clean coroutine-based approach in FlorisBoard
    //  for now this helper can be used to update the state from non-suspending contexts
    inline fun updateStateBlocking(crossinline function: UpdateImeStateScope.() -> Unit) {
        runBlocking {
            updateState(function)
        }
    }

    override fun updateStateScopeOf(state: ImeState): UpdateImeStateScope {
        return UpdateImeStateScope(state)
    }

    inner class UpdateImeStateScope(
        state: ImeState,
    ) : UpdateStateScope<ImeState, ImeEditor>(state) {
        fun handleStartInputView(
            ic: WeakReference<InputConnection>,
            info: FlorisEditorInfo,
        ) {
            val newTouchLayerId: K3LayerId
            val keyVariation: KeyVariation
            when (info.inputAttributes.type) {
                InputAttributes.Type.NUMBER -> {
                    keyVariation = KeyVariation.NORMAL
                    newTouchLayerId = ImeLayerIds.Numpad
                }
                InputAttributes.Type.PHONE -> {
                    keyVariation = KeyVariation.NORMAL
                    newTouchLayerId = ImeLayerIds.Telpad
                }
                InputAttributes.Type.TEXT -> {
                    keyVariation = when (info.inputAttributes.variation) {
                        InputAttributes.Variation.EMAIL_ADDRESS,
                        InputAttributes.Variation.WEB_EMAIL_ADDRESS,
                            -> {
                            KeyVariation.EMAIL_ADDRESS
                        }
                        InputAttributes.Variation.PASSWORD,
                        InputAttributes.Variation.VISIBLE_PASSWORD,
                        InputAttributes.Variation.WEB_PASSWORD,
                            -> {
                            KeyVariation.PASSWORD
                        }
                        InputAttributes.Variation.URI -> {
                            KeyVariation.URI
                        }
                        else -> {
                            KeyVariation.NORMAL
                        }
                    }
                    newTouchLayerId = ImeLayerIds.Base
                }
                else -> {
                    keyVariation = KeyVariation.NORMAL
                    newTouchLayerId = ImeLayerIds.Base
                }
            }
            val initialSelection = info.initialSelection
            val initialSurrounding = K3SurroundingText(
                textBefore = info.getInitialTextBeforeCursor(20)?.toString() ?: "",
                textSelected = info.getInitialSelectedText()?.toString() ?: "",
                textAfter = info.getInitialTextAfterCursor(20)?.toString() ?: "",
            )

            val rememberCapsLockState = prefs.typing.rememberCapsLockState.get() &&
                state.flags.inputShiftState == InputShiftState.CAPS_LOCK

            state = state.copy(
                editor = ImeEditor(ic, info),
                touchLayerId = when {
                    rememberCapsLockState && newTouchLayerId.isTextLayer() -> ImeLayerIds.Caps
                    else -> newTouchLayerId
                },
                flags = state.flags
                    .withKeyVariation(keyVariation)
                    .withImeUiMode(
                        if (state.flags.imeUiMode != ImeUiMode.CLIPBOARD || prefs.clipboard.historyHideOnNextTextField.get()) {
                            ImeUiMode.TEXT
                        } else {
                            state.flags.imeUiMode
                        }
                    )
                    .withActionsOverflowVisible(false)
                    .withActionsEditorVisible(false)
                    .withInputShiftState(
                        when {
                            rememberCapsLockState -> InputShiftState.CAPS_LOCK
                            else -> InputShiftState.UNSHIFTED
                        }
                    )
                    .withComposingEnabled(
                        when (newTouchLayerId) {
                            ImeLayerIds.Numpad, ImeLayerIds.Telpad -> false
                            else -> keyVariation != KeyVariation.PASSWORD &&
                                // Suggestions must not depend on what inputType/variation an app declares -
                                // many apps (chat UIs, custom views) set inputType to TYPE_NULL or omit
                                // flagTextAutoCorrect even though they happily accept composed text, which
                                // previously made suggestions silently disappear in those fields.
                                // Chromium (Chrome/Brave) reports almost every web <input>/<textarea> as
                                // WEB_EDIT_TEXT/WEB_EMAIL_ADDRESS regardless of page markup, so blanket-excluding
                                // "isWeb" killed suggestions on virtually all website text fields. Only
                                // WEB_PASSWORD stays excluded (no composing/learning on password fields).
                                // flagTextNoSuggestions is NOT used as a signal here - Chrome/Brave's own
                                // address bar (variation URI, not web) also sets that flag, which previously
                                // disabled composing there too; that regression is why this check was removed.
                                info.inputAttributes.variation != InputAttributes.Variation.WEB_PASSWORD
                        }
                    )
                    .withIncognitoMode(
                        when (prefs.suggestion.incognitoMode.get()) {
                            IncognitoMode.FORCE_OFF -> false
                            IncognitoMode.FORCE_ON -> true
                            IncognitoMode.DYNAMIC_ON_OFF -> {
                                info.imeOptions.flagNoPersonalizedLearning ||
                                    prefs.suggestion.forceIncognitoModeFromDynamic.get()
                            }
                        }
                    )
            )
            resetContent(initialSelection, initialSurrounding)
            expectedContentQueue.clear()
        }

        fun handleUpdateSelection(newSelection: K3TextRange) {
            val content = expectedContentQueue.popUntilOrNull { it.selection == newSelection }
            if (content != null) {
                if (content.hasSufficientCtx()) {
                    flogDebug { "expected content match -> deduplicate" }
                    return
                } else {
                    flogDebug { "expected content match but insufficient ctx -> re-query content" }
                }
            } else {
                flogDebug { "no expected content matched -> re-query content" }
            }
            expectedContentQueue.clear()
            resetContent(newSelection, state.editor.getSurroundingText(50, 10))
            expectedContentQueue.push(state.content)
        }

        private fun K3Content.hasSufficientCtx(): Boolean {
            return offset == 0 || surroundingText.textBefore.length > 8
        }

        override fun emit(value: K3StringOrDescriptor) {
            val interceptor = emitInterceptor.load()
            if (interceptor != null) {
                interceptor.onEmit(value)
                return
            }
            super.emit(value)
        }

        override fun emitText(value: K3String) {
            val committedText = value.toText()
            val isBoundary = isWordBoundaryText(committedText)
            val composingWordBeforeBoundary = if (isBoundary) currentComposingWord() else null
            val correction = if (isBoundary) applyAutoCorrection() else null
            if (correction == null) {
                lastAutoCommit = null
            }
            super.emitText(value)
            expectedContentQueue.push(state.content)
            reevaluateInputShiftState()
            isComposingEmailAddress.value = if (isBoundary) false else currentComposingWord()?.contains('@') == true
            if (correction != null) {
                lastAutoCommit = AutoCommitRecord(
                    originalText = correction.first,
                    correctedText = correction.second,
                    boundaryChar = committedText,
                    positionAfterCommit = state.content.selection.min,
                )
            }
            val confirmedWord = correction?.second ?: composingWordBeforeBoundary
            if (!confirmedWord.isNullOrBlank()) {
                // During the explicit retype-this-sentence calibration exercise (Settings -> Drift compensation),
                // train against the known target word instead of whatever actually got committed - see
                // [WordCalibrationSession].
                val calibrationWord = FlorisApplication.getHack().wordCalibrationSession.value.consumeNext()
                val outcome = when {
                    calibrationWord != null -> WordOutcome.CALIBRATION
                    correction != null -> WordOutcome.AUTOCORRECTED
                    else -> WordOutcome.TYPED
                }
                wordCommitEvents.tryEmit(WordCommitEvent.Confirmed(calibrationWord ?: confirmedWord, outcome))
                recordUrlOrEmailHistoryIfMatch(confirmedWord)
            }
            if (!state.editor.info.isRawInputEditor) {
                nlpManager.suggest(subtypeManager.activeSubtype, state.content)
            }
        }

        /**
         * Mirrors a manual editor replacement into the content state. k3lp's base [emitText] does not build on
         * [K3SurroundingText.textBefore] but on its own [K3Content.inputContext] buffer (normally kept equal to the
         * NFC-normalized textBefore), and diffs the result against textBefore. If only textBefore is updated here,
         * the next keystroke rebuilds the text from the stale inputContext and silently reverts the replacement
         * (e.g. a tapped suggestion "direktor" turning back into the typed "direkt" on the following space).
         */
        private fun K3Content.withReplacedTextBefore(newTextBefore: String, newSelection: K3TextRange): K3Content {
            return copy(
                surroundingText = surroundingText.copy(textBefore = newTextBefore),
                selection = newSelection,
                composition = null,
                inputContext = newTextBefore.asK3String().normalize(NormalizationForm.NFC),
            )
        }

        /** The word currently being composed, if any, read before it is cleared by a word-boundary commit. */
        private fun currentComposingWord(): String? {
            val composition = state.content.composition ?: return null
            val wordLen = composition.end - composition.start
            if (wordLen <= 0) return null
            return state.content.surroundingText.textBefore.takeLast(wordLen)
        }

        /**
         * Checks whether [text] is a word-boundary commit (whitespace or a single punctuation symbol that ends a
         * word per the active punctuation rule), i.e. the point at which an eligible autocorrect candidate should
         * be committed in place of the word just typed.
         */
        private fun isWordBoundaryText(text: String): Boolean {
            if (text.isEmpty()) return false
            if (text.isBlank()) return true
            if (text.length != 1) return false
            val rule = nlpManager.getActivePunctuationRule()
            return rule.symbolsPrecedingAutoSpace.contains(text[0]) ||
                rule.symbolsPrecedingPhantomSpace.contains(text[0])
        }

        /**
         * Replaces the word currently being composed (if any) with the active autocorrect candidate, if one is
         * eligible. Returns the (originalText, correctedText) pair on success, so the caller can remember it for a
         * possible undo-on-backspace, or null if nothing was corrected.
         */
        private fun applyAutoCorrection(): Pair<String, String>? {
            if (!prefs.suggestion.enabled.get() || !prefs.correction.autoCorrectEnabled.get() ||
                state.editor.info.isRawInputEditor
            ) return null
            if (state.content.selection.isNotCollapsed()) return null
            val composition = state.content.composition ?: return null
            val wordLen = composition.end - composition.start
            if (wordLen <= 0) return null
            val candidate = nlpManager.getAutoCommitCandidate() ?: return null
            val correctedText = candidate.text.toString()
            val textBefore = state.content.surroundingText.textBefore
            val originalText = textBefore.takeLast(wordLen)
            if (originalText.isBlank() || correctedText.equals(originalText, ignoreCase = true)) return null
            val newSelection = K3TextRange(composition.start + correctedText.length)
            state.editor.replaceText(
                range = composition.asRange(),
                text = correctedText,
                newSelection = newSelection,
                newComposition = null,
            )
            state = state.copy(
                content = state.content.withReplacedTextBefore(textBefore.dropLast(wordLen) + correctedText, newSelection),
            )
            nlpManager.clearSuggestions()
            scope.launch {
                candidate.sourceProvider?.notifySuggestionAccepted(subtypeManager.activeSubtype, candidate)
            }
            return originalText to correctedText
        }

        override fun emitDescriptor(descriptor: K3Descriptor) {
            val windowController = FlorisImeService.windowControllerOrNull()
            when (descriptor) {
                // TODO once k3lp supports this remove
                ImeActions.Delete -> emitForwardDelete()
                // TODO evaluate use of modern cursor anchor API instead of sending raw key events
                ImeActions.ArrowDown -> state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN)
                ImeActions.ArrowLeft -> state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT)
                ImeActions.ArrowRight -> state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT)
                ImeActions.ArrowUp -> state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_UP)
                // TODO clipboard manager needs a rewrite to match the new state paradigm
                ImeActions.ClipboardCopy -> {
                    if (state.editor.info.isRichInputEditor) {
                        val text = state.content.surroundingText.textSelected
                        if (text.isNotEmpty()) {
                            clipboardManager.addNewPlaintext(text)
                        }
                    } else {
                        state.editor.performClipboardCopy()
                    }
                }
                ImeActions.ClipboardCut -> {
                    if (state.editor.info.isRichInputEditor) {
                        val text = state.content.surroundingText.textSelected
                        if (text.isNotEmpty()) {
                            clipboardManager.addNewPlaintext(text)
                            emitBackspace()
                        }
                    } else {
                        state.editor.performClipboardCut()
                    }
                }
                ImeActions.ClipboardPaste -> {
                    if (state.editor.info.isRichInputEditor) {
                        emitClipboardItem(clipboardManager.primaryClip)
                    } else {
                        state.editor.performClipboardPaste()
                    }
                }
                ImeActions.ClipboardClearHistory -> clipboardManager.clearHistory()
                ImeActions.ClipboardClearFullHistory -> clipboardManager.clearFullHistory()
                ImeActions.ClipboardClearPrimaryClip -> {
                    if (prefs.clipboard.clearPrimaryClipAffectsHistoryIfUnpinned.get()) {
                        clipboardManager.primaryClip?.let { clipboardManager.deleteClip(it, onlyIfUnpinned = true) }
                    }
                    clipboardManager.updatePrimaryClip(null)
                    // TODO we have no ref here:
                    //  appContext.showShortToastSync(R.string.clipboard__cleared_primary_clip)
                }
                ImeActions.SelectAll -> state.editor.performSelectAll()
                ImeActions.Share -> {
                    val text = state.content.surroundingText.textSelected
                    if (text.isNotEmpty()) {
                        state.editor.performTextShare()
                    }
                }
                ImeActions.ShowImeWindow -> FlorisImeService.showUi()
                ImeActions.HideImeWindow -> FlorisImeService.hideUi()
                ImeActions.ShowTextPanel -> {
                    state = state.copy(
                        flags = state.flags.withImeUiMode(ImeUiMode.TEXT),
                    )
                }
                ImeActions.ShowMediaPanel -> {
                    state = state.copy(
                        flags = state.flags.withImeUiMode(ImeUiMode.MEDIA),
                    )
                }
                ImeActions.ShowClipboardPanel -> {
                    state = state.copy(
                        flags = state.flags.withImeUiMode(ImeUiMode.CLIPBOARD),
                    )
                }
                ImeActions.Undo -> state.editor.performUndo()
                ImeActions.Redo -> state.editor.performRedo()
                ImeActions.Settings -> FlorisImeService.launchSettings()
                ImeActions.ShowInputMethodPicker -> FlorisImeService.showImePicker()
                ImeActions.SwitchToPrevInputMethod -> FlorisImeService.switchToPrevInputMethod()
                ImeActions.SwitchToNextInputMethod -> FlorisImeService.switchToNextInputMethod()
                ImeActions.ShowSubtypePicker -> {} // TODO
                ImeActions.SwitchToPrevSubtype -> {} // TODO
                ImeActions.SwitchToNextSubtype -> {} // TODO
                ImeActions.ToggleActionsEditor -> {
                    state = state.copy(
                        flags = state.flags
                            .withActionsEditorVisible(!state.flags.isActionsEditorVisible),
                    )
                }
                ImeActions.ToggleActionsOverflow -> {
                    state = state.copy(
                        flags = state.flags
                            .withActionsOverflowVisible(!state.flags.isActionsOverflowVisible),
                    )
                }
                ImeActions.ToggleCompactLayout -> windowController?.actions?.toggleCompactLayout()
                ImeActions.ToggleFloatingWindow -> windowController?.actions?.toggleFloatingWindow()
                ImeActions.ToggleResizeMode -> windowController?.editor?.toggleEnabled()
                ImeActions.ToggleAutocorrect -> {
                    val newValue = !prefs.correction.autoCorrectEnabled.get()
                    scope.launch { prefs.correction.autoCorrectEnabled.set(newValue) }
                }
                ImeActions.TogglePersonalizedLearning -> {
                    val forced = !prefs.suggestion.forceIncognitoModeFromDynamic.get()
                    scope.launch { prefs.suggestion.forceIncognitoModeFromDynamic.set(forced) }
                    state = state.copy(
                        flags = state.flags.withIncognitoMode(
                            when (prefs.suggestion.incognitoMode.get()) {
                                IncognitoMode.FORCE_OFF -> false
                                IncognitoMode.FORCE_ON -> true
                                IncognitoMode.DYNAMIC_ON_OFF -> {
                                    state.editor.info.imeOptions.flagNoPersonalizedLearning || forced
                                }
                            }
                        ),
                    )
                }
                ImeActions.CompactLayoutToLeft -> windowController?.actions?.compactLayoutToLeft()
                ImeActions.CompactLayoutToRight -> windowController?.actions?.compactLayoutToRight()
                ImeActions.ExternalVoiceInput -> FlorisImeService.switchToVoiceInputMethod()
                else -> super.emitDescriptor(descriptor)
            }
            reevaluateInputShiftState()
        }

        override fun emitBackspace() {
            val info = state.editor.info
            if (info.isRawInputEditor) {
                state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_DEL)
                lastAutoCommit = null
                isComposingEmailAddress.value = false
                return
            }
            val autoCommit = lastAutoCommit
            lastAutoCommit = null
            if (autoCommit != null &&
                state.content.selection.isCollapsed() &&
                state.content.selection.min == autoCommit.positionAfterCommit
            ) {
                val removedLength = autoCommit.correctedText.length + autoCommit.boundaryChar.length
                val rangeStart = autoCommit.positionAfterCommit - removedLength
                val newSelection = K3TextRange(rangeStart + autoCommit.originalText.length)
                state.editor.replaceText(
                    range = K3TextRange(rangeStart, autoCommit.positionAfterCommit).asRange(),
                    text = autoCommit.originalText,
                    newSelection = newSelection,
                    newComposition = null,
                )
                val textBefore = state.content.surroundingText.textBefore
                state = state.copy(
                    content = state.content.withReplacedTextBefore(
                        textBefore.dropLast(removedLength.coerceAtMost(textBefore.length)) + autoCommit.originalText,
                        newSelection,
                    ),
                )
                expectedContentQueue.push(state.content)
                wordCommitEvents.tryEmit(WordCommitEvent.AutoCorrectUndone)
                isComposingEmailAddress.value = currentComposingWord()?.contains('@') == true
                return
            }
            val textBefore = state.content.surroundingText.textBefore
            if (textBefore.isNotEmpty() && textBefore[textBefore.length - 1] == '\n') {
                // TODO check if there is a better solution, for now to properly support web multiline fields we
                //  emulate KEYCODE_DEL
                state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_DEL)
                expectedContentQueue.clear()
                isComposingEmailAddress.value = false
                return
            }
            super.emitBackspace()
            expectedContentQueue.push(state.content)
            isComposingEmailAddress.value = currentComposingWord()?.contains('@') == true
        }

        fun emitForwardDelete() {
            val info = state.editor.info
            if (info.isRawInputEditor) {
                state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_FORWARD_DEL)
                return
            }
            val textAfter = state.content.surroundingText.textAfter
            if (textAfter.isNotEmpty() && textAfter[0] == '\n') {
                // TODO check if there is a better solution, for now to properly support web multiline fields we
                //  emulate KEYCODE_FORWARD_DEL
                state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_FORWARD_DEL)
                expectedContentQueue.clear()
                return
            }
            // TODO below should be properly implemented by k3lp:
            if (state.content.selection.isNotCollapsed()) {
                emitBackspace()
            } else {
                val newSurroundingText = state.content.surroundingText.copy(
                    textAfter = state.content.surroundingText.textAfter.let { text ->
                        // TODO unicode
                        if (text.isEmpty()) text else text.substring(1)
                    },
                )
                state = state.copy(
                    content = state.content.copy(
                        surroundingText = newSurroundingText,
                    ),
                )
                // TODO range selects exactly the first char after without further checks!!
                state.editor.replaceText(
                    range = state.content.selection.min.let { it..it },
                    text = "",
                    newSelection = state.content.selection,
                    newComposition = state.content.composition,
                )
            }
        }

        override fun emitEnter() {
            val info = state.editor.info
            val isShiftPressed = false // TODO inputEventDispatcher.isPressed(KeyCode.SHIFT)
            if (info.imeOptions.flagNoEnterAction || info.inputAttributes.flagTextMultiLine && isShiftPressed) {
                emitEnterKey()
            } else {
                when (val action = info.imeOptions.action) {
                    ImeOptions.Action.UNSPECIFIED,
                    ImeOptions.Action.DONE,
                    ImeOptions.Action.GO,
                    ImeOptions.Action.NEXT,
                    ImeOptions.Action.PREVIOUS,
                    ImeOptions.Action.SEARCH,
                    ImeOptions.Action.SEND -> emitEnterAction(action)
                    else -> emitEnterKey()
                }
            }
        }

        fun emitEnterKey() {
            val info = state.editor.info
            if (info.isRawInputEditor) {
                state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_ENTER)
            } else {
                //emitText(NEWLINE_SEQ)
                // TODO evaluate if it is a good idea to always send KEYCODE_ENTER
                state.editor.sendDownUpKeyEvent(KeyEvent.KEYCODE_ENTER)
            }
        }

        fun emitEnterAction(action: ImeOptions.Action) {
            state.editor.performEditorAction(action)
        }

        fun emitCandidate(candidate: SuggestionCandidate) {
            scope.launch {
                candidate.sourceProvider?.notifySuggestionAccepted(subtypeManager.activeSubtype, candidate)
            }
            when {
                candidate is ClipboardSuggestionCandidate -> emitClipboardItem(candidate.clipboardItem)
                candidate is EmojiSuggestionCandidate && candidate.isContextFavorite -> {
                    emitText(candidate.emoji.value.asK3String())
                }
                else -> emitCompletion(candidate)
            }
            if (candidate is EmojiSuggestionCandidate) {
                noteEmojiUsed(candidate.emoji.value)
            }
        }

        /**
         * Counts [emoji] for the current app/text field in [emojiUsageStore], so it gets suggested again next time
         * the user types there. Skipped in incognito mode, like the rest of the personalized learning.
         */
        fun noteEmojiUsed(emoji: String) {
            if (state.flags.isIncognitoMode || !prefs.emoji.contextSuggestionEnabled.get()) return
            emojiUsageStore.record(state.editor.info, emoji)
        }

        fun emitClipboardItem(item: ClipboardItem?): Boolean {
            return item != null && when (item.type) {
                ItemType.TEXT -> {
                    val text = item.text?.asK3String()
                    if (text != null) {
                        emitText(text)
                        true
                    } else {
                        false
                    }
                }
                ItemType.IMAGE, ItemType.VIDEO -> {
                    state.editor.performClipboardPasteMedia(item)
                }
            }.also {
                if (prefs.clipboard.historyHideOnPaste.get()) {
                    state = state.copy(
                        flags = state.flags.withImeUiMode(ImeUiMode.TEXT)
                    )
                }
            }
        }

        /**
         * Finds the word ending at [cursorPos] directly from the surrounding text, for use when the
         * composition region is stale or missing (some target apps, e.g. plain HTML text fields in a
         * browser, reset it silently without notifying the IME). Mirrors the boundary detection in
         * [evaluateCompositionOf] so the fallback agrees with how a fresh composition would be computed.
         */
        private fun findWordBeforeCursor(cursorPos: Int): K3TextRange? {
            val textBefore = state.content.surroundingText.textBefore
            if (textBefore.isEmpty()) return null
            val locale = subtypeManager.activeSubtype.primaryLocale
            return breakIterators.word(locale) {
                it.setText(textBefore)
                val end = it.last()
                val isWord = it.ruleStatus != BreakIterator.WORD_NONE
                if (isWord) {
                    val start = it.previous()
                    val offset = cursorPos - textBefore.length
                    K3TextRange(start + offset, end + offset)
                } else {
                    null
                }
            }
        }

        fun emitCompletion(candidate: SuggestionCandidate): Boolean {
            val text = candidate.text.toString()
            if (text.isEmpty() || state.editor.info.isRawInputEditor) return false
            if (state.content.selection.isNotCollapsed()) return false
            val cursorPos = state.content.selection.min
            val composition = state.content.composition
            val compositionWordLen = composition?.let { it.end - it.start }?.takeIf { it > 0 } ?: 0
            // Composition tracking may be stale or missing: recover the actual word to replace from the
            // surrounding text instead of assuming there is none, so a tapped suggestion replaces the
            // misrecognized word rather than merely being inserted next to it.
            val fallbackWord = if (compositionWordLen <= 0) findWordBeforeCursor(cursorPos) else null
            val wordLen = when {
                compositionWordLen > 0 -> compositionWordLen
                fallbackWord != null -> fallbackWord.end - fallbackWord.start
                else -> 0
            }
            val range = when {
                compositionWordLen > 0 -> composition!!.asRange()
                fallbackWord != null -> fallbackWord.asRange()
                else -> cursorPos until cursorPos
            }
            val replacementStart = when {
                compositionWordLen > 0 -> composition!!.start
                fallbackWord != null -> fallbackWord.start
                else -> cursorPos
            }
            val newSelection = K3TextRange(replacementStart + text.length)
            state.editor.replaceText(
                range = range,
                text = text,
                newSelection = newSelection,
                newComposition = null,
            )
            val textBefore = state.content.surroundingText.textBefore
            state = state.copy(
                content = state.content.withReplacedTextBefore(textBefore.dropLast(wordLen) + text, newSelection),
            )
            lastAutoCommit = null
            isComposingEmailAddress.value = false
            nlpManager.clearSuggestions()
            expectedContentQueue.push(state.content)
            if (text.isNotBlank()) {
                wordCommitEvents.tryEmit(WordCommitEvent.Confirmed(text, WordOutcome.SUGGESTION))
                recordUrlOrEmailHistoryIfMatch(text)
                if (candidate is WordSuggestionCandidate && candidate.isRawTypedWord) {
                    rememberInPersonalDictionary(text)
                }
            }
            return true
        }

        /** Remembers [text] in [urlEmailHistoryStore] if it is a fully typed URL or email address, see [UrlEmailHistoryStore]. */
        private fun recordUrlOrEmailHistoryIfMatch(text: String) {
            if (NetworkUtils.isUrl(text) || NetworkUtils.isEmailAddress(text)) {
                urlEmailHistoryStore.record(text)
            }
        }

        /**
         * Saves [word] to the personal (Floris user) dictionary for the active subtype's locale, so the
         * autocorrect engine (see [de.letheapp.driftlock.ime.nlp.latin.LatinLanguageProvider.isPersonalWord])
         * treats it as a known word from now on instead of repeatedly "correcting" it away. Triggered when the
         * user taps the raw-typed-word candidate (always first in the bar) to explicitly keep a word the
         * dictionary didn't recognize.
         */
        private fun rememberInPersonalDictionary(word: String) {
            val locale = subtypeManager.activeSubtype.primaryLocale
            val dictionaryManager = DictionaryManager.default()
            scope.launch(Dispatchers.IO) {
                dictionaryManager.loadUserDictionariesIfNecessary()
                val dao = dictionaryManager.florisUserDictionaryDao() ?: return@launch
                if (dao.queryExact(word, locale).isEmpty()) {
                    dao.insert(UserDictionaryEntry(id = 0, word = word, freq = FREQUENCY_DEFAULT, locale = locale.localeTag(), shortcut = null))
                }
            }
        }

        override fun switchTouchLayer(newTouchLayerId: K3LayerId) {
            if (newTouchLayerId.isTextLayer()) {
                super.switchTouchLayer(state.flags.inputShiftState.correspondingLayerId)
            } else {
                super.switchTouchLayer(newTouchLayerId)
            }
        }

        fun cycleInputShiftState(isDoubleTap: Boolean) {
            val shiftKeyBehavior = prefs.typing.shiftKeyBehavior.get()
            val oldInputShiftState = state.flags.inputShiftState
            val newInputShiftState = when (shiftKeyBehavior) {
                ShiftKeyBehavior.CAPSLOCK_BY_DOUBLE_TAP -> when {
                    isDoubleTap -> InputShiftState.CAPS_LOCK
                    oldInputShiftState == InputShiftState.UNSHIFTED -> InputShiftState.SHIFTED_MANUAL
                    else -> InputShiftState.UNSHIFTED
                }
                ShiftKeyBehavior.CAPSLOCK_BY_CYCLE -> when (oldInputShiftState) {
                    InputShiftState.UNSHIFTED -> InputShiftState.SHIFTED_MANUAL
                    InputShiftState.SHIFTED_MANUAL -> InputShiftState.CAPS_LOCK
                    InputShiftState.SHIFTED_AUTOMATIC -> InputShiftState.UNSHIFTED
                    InputShiftState.CAPS_LOCK -> InputShiftState.UNSHIFTED
                }
            }
            state = state.copy(
                touchLayerId = newInputShiftState.correspondingLayerId,
                flags = state.flags.withInputShiftState(newInputShiftState),
            )
        }

        fun revertCycleInputShiftState(
            newTouchLayerId: K3LayerId,
            newInputShiftState: InputShiftState,
        ) {
            state = state.copy(
                touchLayerId = newTouchLayerId,
                flags = state.flags.withInputShiftState(newInputShiftState),
            )
        }

        fun reevaluateInputShiftState() {
            val isPeekOngoing = false // TODO
            if (state.flags.inputShiftState == InputShiftState.CAPS_LOCK || isPeekOngoing) return
            val capsMode = state.content.cursorCapsMode(state.editor.info.inputAttributes)
            val shift = prefs.typing.autoCapitalization.get()
                && capsMode != InputAttributes.CapsMode.NONE
                // && subtypeManager.activeSubtype.primaryLocale.supportsCapitalization
            val inputShiftState = when {
                shift -> InputShiftState.SHIFTED_AUTOMATIC
                else -> InputShiftState.UNSHIFTED
            }
            val touchLayerId = when {
                state.touchLayerId.isTextLayer() -> inputShiftState.correspondingLayerId
                else -> state.touchLayerId
            }
            state = state.copy(
                touchLayerId = touchLayerId,
                flags = state.flags.withInputShiftState(inputShiftState),
            )
        }

        override fun resetContent(newSelection: K3TextRange, newSurrounding: K3SurroundingText) {
            super.resetContent(newSelection, newSurrounding)
            reevaluateInputShiftState()
        }

        override fun resetContent() {
            super.resetContent()
            reevaluateInputShiftState()
        }

        fun handleFinishInputView() {
            resetContent()
            state = state.copy(editor = ImeEditor.Disconnected)
            expectedContentQueue.clear()
        }

        override fun evaluateCompositionOf(
            model: K3Model,
            selection: K3TextRange,
            surroundingText: K3SurroundingText
        ): K3TextRange? {
            if (selection.isNotCollapsed() || !state.flags.isComposingEnabled) {
                return null
            }
            // TODO rework how we get the primary locale
            val locale = FlorisLocale.fromTag(model.locales.getOrElse(0) { "" })
            return breakIterators.word(locale) {
                it.setText(surroundingText.textBefore)
                val end = it.last()
                val isWord = it.ruleStatus != BreakIterator.WORD_NONE
                if (isWord) {
                    val start = it.previous().let { pos ->
                        // Include Emoji indicator in local composing. This is required so that emoji suggestion indicator
                        // can be detected in the composing text.
                        (pos - 1).takeIf { updatedPos ->
                            surroundingText.textBefore.getOrNull(updatedPos) == EmojiSuggestionType.LEADING_COLON.prefix.first()
                        } ?: pos
                    }
                    val offset = (selection.min - surroundingText.textBefore.length).coerceAtLeast(0)
                    K3TextRange(start + offset, end + offset)
                } else {
                    null
                }
            }
        }
    }

    companion object {
        private val NEWLINE_SEQ = "\n".asK3String()
    }
}

enum class OperationUnit {
    CHARACTERS,
    WORDS;
}

enum class OperationScope {
    BEFORE_CURSOR,
    AFTER_CURSOR;
}

fun interface EmitInterceptor {
    fun onEmit(value: K3StringOrDescriptor)
}

private class ExpectedContentQueue {
    private val list = mutableListOf<K3Content>()

    fun popUntilOrNull(predicate: (K3Content) -> Boolean): K3Content? {
        while (list.isNotEmpty()) {
            val item = list[0]
            if (predicate(item)) return item
            list.removeAt(0)
        }
        return null
    }

    fun push(item: K3Content) {
        list.add(item)
    }

    fun clear() {
        list.clear()
    }
}

fun K3Content.cursorCapsMode(inputAttributes: InputAttributes): InputAttributes.CapsMode {
    return InputAttributes.CapsMode.fromFlags(
        TextUtils.getCapsMode(surroundingText.textBefore, surroundingText.textBefore.length, inputAttributes.raw)
    )
}
