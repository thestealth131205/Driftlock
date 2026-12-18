/*
 * Copyright (C) 2021-2025 The FlorisBoard Contributors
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

package de.letheapp.driftlock.ime.nlp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.ContactsContract
import android.util.LruCache
import androidx.core.content.ContextCompat
import de.letheapp.driftlock.app.FlorisPreferenceStore
import de.letheapp.driftlock.clipboardManager
import de.letheapp.driftlock.ime.clipboard.provider.ClipboardItem
import de.letheapp.driftlock.ime.clipboard.provider.ItemType
import de.letheapp.driftlock.ime.core.Subtype
import de.letheapp.driftlock.ime.editor.InputAttributes
import de.letheapp.driftlock.ime.media.emoji.Emoji
import de.letheapp.driftlock.ime.media.emoji.EmojiSuggestionProvider
import de.letheapp.driftlock.ime.nlp.history.EmojiUsageStore
import de.letheapp.driftlock.ime.nlp.history.UrlEmailHistoryStore
import de.letheapp.driftlock.ime.nlp.latin.LatinLanguageProvider
import de.letheapp.driftlock.inferFlorisApplication
import de.letheapp.driftlock.lib.util.NetworkUtils
import de.letheapp.driftlock.subtypeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.florisboard.lib.kotlin.guardedByLock
import org.florisboard.lib.kotlin.collectLatestIn
import org.k3lp.runtime.K3Content
import org.k3lp.runtime.K3TextRange
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.properties.Delegates

private const val BLANK_STR_PATTERN = "^\\s*$"

class NlpManager(context: Context) {
    private val blankStrRegex = Regex(BLANK_STR_PATTERN)

    private val prefs by FlorisPreferenceStore
    val appContext = context.inferFlorisApplication()
    val imeController = appContext.imeController
    private val clipboardManager by context.clipboardManager()
    private val subtypeManager by context.subtypeManager()

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val clipboardSuggestionProvider = ClipboardSuggestionProvider(context)
    private val emojiSuggestionProvider = EmojiSuggestionProvider(context)
    private val urlEmailHistorySuggestionProvider = UrlEmailHistorySuggestionProvider(appContext.urlEmailHistoryStore.value)
    private val contactSuggestionProvider = ContactSuggestionProvider(context)
    private val emojiUsageStore = appContext.emojiUsageStore.value
    private val providers = guardedByLock {
        mapOf(
            LatinLanguageProvider.ProviderId to ProviderInstanceWrapper(LatinLanguageProvider(context)),
            //HanShapeBasedLanguageProvider.ProviderId to ProviderInstanceWrapper(HanShapeBasedLanguageProvider(context)),
        )
    }
    // lock unnecessary because values constant
    private val providersForceSuggestionOn = mutableMapOf<String, Boolean>()

    private val internalSuggestionsGuard = Mutex()
    private var internalSuggestions by Delegates.observable(SystemClock.uptimeMillis() to listOf<SuggestionCandidate>()) { _, _, _ ->
        scope.launch { assembleCandidates() }
    }

    private val _activeCandidatesFlow = MutableStateFlow(listOf<SuggestionCandidate>())
    val activeCandidatesFlow = _activeCandidatesFlow.asStateFlow()
    inline var activeCandidates
        get() = activeCandidatesFlow.value
        private set(v) {
            _activeCandidatesFlow.value = v
        }

    val debugOverlaySuggestionsInfos = LruCache<Long, Pair<String, SpellingResult>>(10)
    var debugOverlayVersion = MutableStateFlow(0)

    init {
        clipboardManager.primaryClipFlow.collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.suggestion.enabled.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.clipboard.suggestionEnabled.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.emoji.suggestionEnabled.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        subtypeManager.activeSubtypeFlow.collectLatestIn(scope) { subtype ->
            preload(subtype)
        }
    }

    /**
     * Gets the punctuation rule from the currently active subtype and returns it. Falls back to a default one if the
     * subtype does not exist or defines an invalid punctuation rule.
     *
     * @return The punctuation rule or a fallback.
     */
    fun getActivePunctuationRule(): PunctuationRule {
        return getPunctuationRule(subtypeManager.activeSubtype)
    }

    /**
     * Gets the punctuation rule from the given subtype and returns it. Falls back to a default one if the subtype does
     * not exist or defines an invalid punctuation rule.
     *
     * @return The punctuation rule or a fallback.
     */
    fun getPunctuationRule(subtype: Subtype): PunctuationRule {
        return PunctuationRule.Fallback
    }

    private suspend fun getSpellingProvider(subtype: Subtype): SpellingProvider {
        return providers.withLock { it[subtype.nlpProviders.spelling] }?.provider as? SpellingProvider
            ?: FallbackNlpProvider
    }

    private suspend fun getSuggestionProvider(subtype: Subtype): SuggestionProvider {
        return providers.withLock { it[subtype.nlpProviders.suggestion] }?.provider as? SuggestionProvider
            ?: FallbackNlpProvider
    }

    fun preload(subtype: Subtype) {
        scope.launch {
            emojiSuggestionProvider.preload(subtype)
            providers.withLock { providers ->
                subtype.nlpProviders.forEach { _, providerId ->
                    providers[providerId]?.let { provider ->
                        provider.createIfNecessary()
                        provider.preload(subtype)
                    }
                }
            }
        }
    }

    /**
     * Spell wrapper helper which calls the spelling provider and returns the result. Coroutine management must be done
     * by the source spell checker service.
     */
    suspend fun spell(
        subtype: Subtype,
        word: String,
        precedingWords: List<String>,
        followingWords: List<String>,
        maxSuggestionCount: Int,
    ): SpellingResult {
        return getSpellingProvider(subtype).spell(
            subtype = subtype,
            word = word,
            precedingWords = precedingWords,
            followingWords = followingWords,
            maxSuggestionCount = maxSuggestionCount,
            allowPossiblyOffensive = !prefs.suggestion.blockPossiblyOffensive.get(),
            isPrivateSession = false// TODO keyboardManager.activeState.isIncognitoMode,
        )
    }

    suspend fun determineLocalComposing(
        textBeforeSelection: CharSequence, breakIterators: BreakIteratorGroup, localLastCommitPosition: Int
    ): K3TextRange {
        return getSuggestionProvider(subtypeManager.activeSubtype).determineLocalComposing(
            subtypeManager.activeSubtype, textBeforeSelection, breakIterators, localLastCommitPosition
        )
    }

    fun providerForcesSuggestionOn(subtype: Subtype): Boolean {
        // Using a cache because I have no idea how fast the runBlocking is
        return providersForceSuggestionOn.getOrPut(subtype.nlpProviders.suggestion) {
            runBlocking {
                getSuggestionProvider(subtype).forcesSuggestionOn
            }
        }
    }

    fun isSuggestionOn(): Boolean =
        prefs.suggestion.enabled.get()
            || prefs.emoji.suggestionEnabled.get()
            || providerForcesSuggestionOn(subtypeManager.activeSubtype)

    fun suggest(subtype: Subtype, content: K3Content) {
        val reqTime = SystemClock.uptimeMillis()
        scope.launch {
            val emojiSuggestions = when {
                prefs.emoji.suggestionEnabled.get() -> {
                    emojiSuggestionProvider.suggest(
                        subtype = subtype,
                        content = content,
                        maxCandidateCount = prefs.emoji.suggestionCandidateMaxCount.get(),
                        allowPossiblyOffensive = !prefs.suggestion.blockPossiblyOffensive.get(),
                        isPrivateSession = false // TODO keyboardManager.activeState.isIncognitoMode,
                    )
                }
                else -> emptyList()
            }
            val suggestions = when {
                emojiSuggestions.isNotEmpty() && prefs.emoji.suggestionType.get().prefix.isNotEmpty() -> {
                    emptyList()
                }
                else -> {
                    val provider = getSuggestionProvider(subtype)
                    val providerSuggestions = provider.suggest(
                        subtype = subtype,
                        content = content,
                        maxCandidateCount = 8,
                        allowPossiblyOffensive = !prefs.suggestion.blockPossiblyOffensive.get(),
                        isPrivateSession = false // TODO keyboardManager.activeState.isIncognitoMode,
                    )
                    // The first candidate in the bar must always be exactly what the user typed, never a
                    // correction/completion - so a wrongly "corrected" word can be kept as-is with one tap
                    // instead of always landing on the (possibly unwanted) top dictionary suggestion.
                    val rawTypedWord = content.compositionText?.toString()?.takeIf { it.isNotBlank() }
                    if (rawTypedWord != null) {
                        buildList {
                            add(
                                WordSuggestionCandidate(
                                    text = rawTypedWord,
                                    isRawTypedWord = true,
                                    sourceProvider = provider,
                                )
                            )
                            addAll(providerSuggestions.filterNot { it.text.toString().equals(rawTypedWord, ignoreCase = true) })
                        }
                    } else {
                        providerSuggestions
                    }
                }
            }
            val historySuggestions = when {
                prefs.suggestion.urlEmailHistoryEnabled.get() -> {
                    urlEmailHistorySuggestionProvider.suggest(
                        subtype = subtype,
                        content = content,
                        maxCandidateCount = 3,
                        allowPossiblyOffensive = true,
                        isPrivateSession = false,
                    )
                }
                else -> emptyList()
            }
            val contactSuggestions = when {
                prefs.suggestion.contactSuggestionsEnabled.get() -> {
                    contactSuggestionProvider.suggest(
                        subtype = subtype,
                        content = content,
                        maxCandidateCount = 5,
                        allowPossiblyOffensive = true,
                        isPrivateSession = false,
                    )
                }
                else -> emptyList()
            }
            val favoriteEmojis = contextFavoriteEmojis(
                content = content,
                exclude = emojiSuggestions.mapTo(mutableSetOf()) { it.text.toString() },
            )
            internalSuggestionsGuard.withLock {
                if (internalSuggestions.first < reqTime) {
                    internalSuggestions = reqTime to buildList {
                        addAll(emojiSuggestions)
                        addAll(historySuggestions)
                        addAll(contactSuggestions)
                        if (content.compositionText.isNullOrEmpty()) {
                            // Between words: the field's favorite emojis are the most useful thing to offer.
                            addAll(favoriteEmojis)
                            addAll(suggestions)
                        } else {
                            // While composing: keep the raw typed word + the best corrections up front (they are
                            // what space/autocorrect act on), then the favorite emojis right after.
                            addAll(suggestions.take(3))
                            addAll(favoriteEmojis)
                            addAll(suggestions.drop(3))
                        }
                    }
                }
            }
        }
    }

    /**
     * The emojis most used in the current app/text field (see [EmojiUsageStore]), as candidates that get inserted
     * at the cursor. Fewer while a word is being composed so they don't crowd out the word suggestions.
     */
    private fun contextFavoriteEmojis(content: K3Content, exclude: Set<String>): List<SuggestionCandidate> {
        if (!prefs.emoji.contextSuggestionEnabled.get()) return emptyList()
        val state = imeController.snapshotState()
        if (state.flags.isIncognitoMode) return emptyList()
        val info = state.editor.info
        if (info.inputAttributes.variation == InputAttributes.Variation.PASSWORD ||
            info.inputAttributes.variation == InputAttributes.Variation.VISIBLE_PASSWORD ||
            info.inputAttributes.variation == InputAttributes.Variation.WEB_PASSWORD ||
            info.inputAttributes.type == InputAttributes.Type.NUMBER ||
            info.inputAttributes.type == InputAttributes.Type.PHONE
        ) {
            return emptyList()
        }
        val maxCount = if (content.compositionText.isNullOrEmpty()) 5 else 2
        return emojiUsageStore.topEmojisFor(info, maxCount + exclude.size)
            .filterNot { it in exclude }
            .take(maxCount)
            .map { value ->
                EmojiSuggestionCandidate(
                    emoji = Emoji(value, "", emptyList()),
                    showName = false,
                    confidence = 0.6,
                    isContextFavorite = true,
                )
            }
    }

    fun suggestDirectly(suggestions: List<SuggestionCandidate>) {
        val reqTime = SystemClock.uptimeMillis()
        runBlocking {
            internalSuggestions = reqTime to suggestions
        }
    }

    fun clearSuggestions() {
        val reqTime = SystemClock.uptimeMillis()
        runBlocking {
            internalSuggestions = reqTime to emptyList()
        }
        // internalSuggestions only schedules an async assembleCandidates() recompute (via the observable
        // delegate), which may not have run yet by the time the very next key event (e.g. the space that
        // follows tapping a suggestion) reads getAutoCommitCandidate() off activeCandidates. Clear it here
        // too, synchronously, so a stale autocommit candidate from before this call can't be applied again
        // and revert the just-accepted word.
        activeCandidates = emptyList()
    }

    fun getAutoCommitCandidate(): SuggestionCandidate? {
        return activeCandidates.firstOrNull { it.isEligibleForAutoCommit }
    }

    fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
        return runBlocking { candidate.sourceProvider?.removeSuggestion(subtype, candidate) == true }.also { result ->
            if (result) {
                scope.launch {
                    // Need to re-trigger the suggestions algorithm
                    if (candidate is ClipboardSuggestionCandidate) {
                        assembleCandidates()
                    } else {
                        suggest(subtypeManager.activeSubtype, imeController.snapshotState().content)
                    }
                }
            }
        }
    }

    fun getListOfWords(subtype: Subtype): List<String> {
        return runBlocking { getSuggestionProvider(subtype).getListOfWords(subtype) }
    }

    fun getFrequencyForWord(subtype: Subtype, word: String): Double {
        return runBlocking { getSuggestionProvider(subtype).getFrequencyForWord(subtype, word) }
    }

    private fun assembleCandidates() {
        runBlocking {
            val candidates = when {
                isSuggestionOn() -> {
                    clipboardSuggestionProvider.suggest(
                        subtype = Subtype.DEFAULT,
                        content = imeController.snapshotState().content,
                        maxCandidateCount = 8,
                        allowPossiblyOffensive = !prefs.suggestion.blockPossiblyOffensive.get(),
                        isPrivateSession = false // TODO keyboardManager.activeState.isIncognitoMode,
                    ).ifEmpty {
                        buildList {
                            internalSuggestionsGuard.withLock {
                                addAll(internalSuggestions.second)
                            }
                        }
                    }
                }
                else -> emptyList()
            }
            activeCandidates = candidates
            autoExpandCollapseSmartbarActions(candidates, NlpInlineAutofill.suggestions.value)
        }
    }

    fun autoExpandCollapseSmartbarActions(list1: List<*>?, list2: List<*>?) {
        if (!prefs.smartbar.enabled.get()) {// || !prefs.smartbar.sharedActionsAutoExpandCollapse.get()) {
            return
        }
        // TODO: this is a mess and needs to be cleaned up in v0.5 with the NLP development
        /*if (keyboardManager.inputEventDispatcher.isRepeatableCodeLastDown()
            && !keyboardManager.inputEventDispatcher.isPressed(KeyCode.DELETE)
            && !keyboardManager.inputEventDispatcher.isPressed(KeyCode.FORWARD_DELETE)
            || keyboardManager.activeState.isActionsOverflowVisible
        ) {
            return // We do not auto switch if a repeatable action key was last pressed or if the actions overflow
                   // menu is visible to prevent annoying UI changes
        }*/
        val isSelection = imeController.snapshotState().content.selection.isNotCollapsed()
        val isExpanded = list1.isNullOrEmpty() && list2.isNullOrEmpty() || isSelection
        scope.launch {
            prefs.smartbar.sharedActionsExpandWithAnimation.set(false)
            prefs.smartbar.sharedActionsExpanded.set(isExpanded)
        }
    }

    fun addToDebugOverlay(word: String, info: SpellingResult) {
        debugOverlaySuggestionsInfos.put(System.currentTimeMillis(), word to info)
        debugOverlayVersion.update { it + 1 }
    }

    fun clearDebugOverlay() {
        debugOverlaySuggestionsInfos.evictAll()
        debugOverlayVersion.update { it + 1 }
    }

    private class ProviderInstanceWrapper(val provider: NlpProvider) {
        private var isInstanceAlive = AtomicBoolean(false)

        suspend fun createIfNecessary() {
            if (!isInstanceAlive.getAndSet(true)) provider.create()
        }

        suspend fun preload(subtype: Subtype) {
            provider.preload(subtype)
        }

        suspend fun destroyIfNecessary() {
            if (isInstanceAlive.getAndSet(true)) provider.destroy()
        }
    }

    inner class ClipboardSuggestionProvider internal constructor(private val context: Context) : SuggestionProvider {
        private var lastClipboardItemId: Long = -1

        override val providerId = "org.florisboard.nlp.providers.clipboard"

        override suspend fun create() {
            // Do nothing
        }

        override suspend fun preload(subtype: Subtype) {
            // Do nothing
        }

        override suspend fun suggest(
            subtype: Subtype,
            content: K3Content,
            maxCandidateCount: Int,
            allowPossiblyOffensive: Boolean,
            isPrivateSession: Boolean,
        ): List<SuggestionCandidate> {
            // Check if enabled
            if (!prefs.clipboard.suggestionEnabled.get()) return emptyList()

            val text = buildString {
                // TODO hack
                append(content.surroundingText.textBefore)
                append(content.surroundingText.textSelected)
                append(content.surroundingText.textAfter)
            }
            val currentItem = validateClipboardItem(clipboardManager.primaryClip, lastClipboardItemId, text)
                ?: return emptyList()

            return buildList {
                val now = System.currentTimeMillis()
                if ((now - currentItem.creationTimestampMs) < prefs.clipboard.suggestionTimeout.get() * 1000) {
                    add(
                        ClipboardSuggestionCandidate(
                            currentItem,
                            sourceProvider = this@ClipboardSuggestionProvider,
                            context = context,
                            showSensitive = prefs.clipboard.historyShowSensitiveEnabled.get(),
                        )
                    )
                    if (currentItem.isSensitive) {
                        return@buildList
                    }
                    if (currentItem.type == ItemType.TEXT) {
                        val text = currentItem.stringRepresentation()
                        val matches = buildList {
                            addAll(NetworkUtils.getEmailAddresses(text))
                            addAll(NetworkUtils.getUrls(text))
                            addAll(NetworkUtils.getPhoneNumbers(text))
                        }
                        matches.forEachIndexed { i, match ->
                            val isUniqueMatch = matches.subList(0, i).all { prevMatch ->
                                prevMatch.value != match.value && prevMatch.range.intersect(match.range).isEmpty()
                            }
                            if (match.value != text && isUniqueMatch) {
                                add(ClipboardSuggestionCandidate(
                                    clipboardItem = currentItem.copy(
                                        // TODO: adjust regex of phone number so we don't need to manually strip the
                                        //  parentheses from the match results
                                        text = if (match.value.startsWith("(") && match.value.endsWith(")")) {
                                            match.value.substring(1, match.value.length - 1)
                                        } else {
                                            match.value
                                        }
                                    ),
                                    sourceProvider = this@ClipboardSuggestionProvider,
                                    context = context,
                                ))
                            }
                        }
                    }
                }
            }
        }

        override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) {
            if (candidate is ClipboardSuggestionCandidate) {
                lastClipboardItemId = candidate.clipboardItem.id
            }
        }

        override suspend fun notifySuggestionReverted(subtype: Subtype, candidate: SuggestionCandidate) {
            // Do nothing
        }

        override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
            if (candidate is ClipboardSuggestionCandidate) {
                lastClipboardItemId = candidate.clipboardItem.id
                return true
            }
            return false
        }

        override suspend fun getListOfWords(subtype: Subtype): List<String> {
            return emptyList()
        }

        override suspend fun getFrequencyForWord(subtype: Subtype, word: String): Double {
            return 0.0
        }

        override suspend fun destroy() {
            // Do nothing
        }

        private fun validateClipboardItem(currentItem: ClipboardItem?, lastItemId: Long, contentText: String) =
            currentItem?.takeIf {
                // Check if already used
                it.id != lastItemId
                    // Check if content is empty
                    && contentText.isBlank()
                    // Check if clipboard content has any valid characters
                    && !currentItem.text.isNullOrBlank()
                    && !blankStrRegex.matches(currentItem.text)
            }
    }

    /**
     * Suggests previously typed-and-committed URLs/email addresses (see [UrlEmailHistoryStore]) once enough of the
     * prefix matches, but only in fields that actually expect a URL or email address - otherwise a half-typed
     * normal word could spuriously match a stored address.
     */
    inner class UrlEmailHistorySuggestionProvider internal constructor(
        private val store: UrlEmailHistoryStore,
    ) : SuggestionProvider {
        override val providerId = "de.letheapp.driftlock.nlp.providers.urlEmailHistory"

        override suspend fun create() {
            // Do nothing
        }

        override suspend fun preload(subtype: Subtype) {
            // Do nothing
        }

        override suspend fun suggest(
            subtype: Subtype,
            content: K3Content,
            maxCandidateCount: Int,
            allowPossiblyOffensive: Boolean,
            isPrivateSession: Boolean,
        ): List<SuggestionCandidate> {
            val composition = content.composition
            val prefix = if (composition != null && composition.end > composition.start) {
                content.surroundingText.textBefore.takeLast(composition.end - composition.start)
            } else {
                content.surroundingText.textBefore.takeLastWhile { !it.isWhitespace() }
            }
            // Require a few chars so we don't dump the whole history after a single keystroke.
            if (prefix.length < 3) return emptyList()
            val variation = imeController.snapshotState().editor.info.inputAttributes.variation
            val isEligibleField = variation == InputAttributes.Variation.URI ||
                variation == InputAttributes.Variation.EMAIL_ADDRESS ||
                variation == InputAttributes.Variation.WEB_EMAIL_ADDRESS ||
                // Fallback for apps that don't set the variation flag correctly (same class of bug as the
                // flagTextAutoCorrect issue that affected autocorrect suggestions): if what's already been typed
                // looks like the start of a URL/email, suggest from history even without the proper field type.
                prefix.contains('@') || prefix.startsWith("http://") || prefix.startsWith("https://") ||
                prefix.startsWith("www.")
            if (!isEligibleField) return emptyList()
            return store.suggestionsForPrefix(prefix, maxCandidateCount).map { match ->
                WordSuggestionCandidate(
                    text = match,
                    confidence = 0.5,
                    isEligibleForAutoCommit = false,
                    isEligibleForUserRemoval = false,
                    sourceProvider = this,
                )
            }
        }

        override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) {
            // Do nothing
        }

        override suspend fun notifySuggestionReverted(subtype: Subtype, candidate: SuggestionCandidate) {
            // Do nothing
        }

        override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
            return false
        }

        override suspend fun getListOfWords(subtype: Subtype): List<String> {
            return emptyList()
        }

        override suspend fun getFrequencyForWord(subtype: Subtype, word: String): Double {
            return 0.0
        }

        override suspend fun destroy() {
            // Do nothing
        }
    }

    /**
     * Suggests contact names/phone numbers/email addresses from [ContactsContract], gated behind the opt-in
     * `prefs.suggestion.contactSuggestionsEnabled` preference and the runtime `READ_CONTACTS` permission (the
     * preference can be true before the permission is granted/after it's revoked, so the permission is re-checked
     * on every call rather than cached). Bound to field type: phone numbers only in phone fields, emails only in
     * email fields, names in any other (non-password, non-raw) text field.
     */
    inner class ContactSuggestionProvider internal constructor(private val context: Context) : SuggestionProvider {
        override val providerId = "de.letheapp.driftlock.nlp.providers.contacts"

        // Contacts rarely change mid-session; cache the full column per type instead of re-querying
        // ContentResolver on every keystroke (was a full table scan each time) and filter in-memory.
        private val cacheTtlMs = 5 * 60_000L
        private var cachedPhoneNumbers: List<String>? = null
        private var cachedPhoneNumbersAt = 0L
        private var cachedEmails: List<String>? = null
        private var cachedEmailsAt = 0L
        private var cachedNames: List<String>? = null
        private var cachedNamesAt = 0L

        override suspend fun create() {
            // Do nothing
        }

        override suspend fun preload(subtype: Subtype) {
            // Do nothing
        }

        override suspend fun suggest(
            subtype: Subtype,
            content: K3Content,
            maxCandidateCount: Int,
            allowPossiblyOffensive: Boolean,
            isPrivateSession: Boolean,
        ): List<SuggestionCandidate> {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return emptyList()
            }
            val composition = content.composition
            val prefix = if (composition != null && composition.end > composition.start) {
                content.surroundingText.textBefore.takeLast(composition.end - composition.start)
            } else {
                content.surroundingText.textBefore.takeLastWhile { !it.isWhitespace() }
            }
            if (prefix.length < 2) return emptyList()
            val inputAttributes = imeController.snapshotState().editor.info.inputAttributes
            return runCatching {
                when {
                    inputAttributes.type == InputAttributes.Type.PHONE -> queryPhoneNumbers(prefix, maxCandidateCount)
                    inputAttributes.variation == InputAttributes.Variation.EMAIL_ADDRESS ||
                        inputAttributes.variation == InputAttributes.Variation.WEB_EMAIL_ADDRESS -> {
                        queryEmails(prefix, maxCandidateCount)
                    }
                    else -> queryNames(prefix, maxCandidateCount)
                }
            }.getOrDefault(emptyList())
        }

        private fun queryPhoneNumbers(prefix: String, maxCount: Int): List<SuggestionCandidate> {
            val digits = prefix.filter { it.isDigit() }
            if (digits.isEmpty()) return emptyList()
            val now = SystemClock.uptimeMillis()
            if (cachedPhoneNumbers == null || now - cachedPhoneNumbersAt > cacheTtlMs) {
                cachedPhoneNumbers = loadAllPhoneNumbers()
                cachedPhoneNumbersAt = now
            }
            val seen = mutableSetOf<String>()
            return cachedPhoneNumbers.orEmpty().asSequence()
                .filter { number ->
                    val normalized = number.filter { it.isDigit() }
                    normalized.startsWith(digits) && normalized != digits && seen.add(number)
                }
                .take(maxCount)
                .map { WordSuggestionCandidate(text = it, confidence = 0.4, sourceProvider = this) }
                .toList()
        }

        private fun loadAllPhoneNumbers(): List<String> {
            val results = mutableListOf<String>()
            val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER)
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null, null,
            )?.use { cursor ->
                val numberIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    cursor.getString(numberIdx)?.let(results::add)
                }
            }
            return results
        }

        private fun queryEmails(prefix: String, maxCount: Int): List<SuggestionCandidate> {
            val now = SystemClock.uptimeMillis()
            if (cachedEmails == null || now - cachedEmailsAt > cacheTtlMs) {
                cachedEmails = loadAllEmails()
                cachedEmailsAt = now
            }
            val seen = mutableSetOf<String>()
            return cachedEmails.orEmpty().asSequence()
                .filter { address ->
                    address.startsWith(prefix, ignoreCase = true) &&
                        !address.equals(prefix, ignoreCase = true) && seen.add(address)
                }
                .take(maxCount)
                .map { WordSuggestionCandidate(text = it, confidence = 0.4, sourceProvider = this) }
                .toList()
        }

        private fun loadAllEmails(): List<String> {
            val results = mutableListOf<String>()
            val projection = arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS)
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI, projection, null, null, null,
            )?.use { cursor ->
                val addressIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
                while (cursor.moveToNext()) {
                    cursor.getString(addressIdx)?.let(results::add)
                }
            }
            return results
        }

        private fun queryNames(prefix: String, maxCount: Int): List<SuggestionCandidate> {
            val now = SystemClock.uptimeMillis()
            if (cachedNames == null || now - cachedNamesAt > cacheTtlMs) {
                cachedNames = loadAllNames()
                cachedNamesAt = now
            }
            val seen = mutableSetOf<String>()
            return cachedNames.orEmpty().asSequence()
                .filter { name ->
                    name.startsWith(prefix, ignoreCase = true) &&
                        !name.equals(prefix, ignoreCase = true) && seen.add(name)
                }
                .take(maxCount)
                .map { WordSuggestionCandidate(text = it, confidence = 0.4, sourceProvider = this) }
                .toList()
        }

        private fun loadAllNames(): List<String> {
            val results = mutableListOf<String>()
            val projection = arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI, projection, null, null, null,
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                while (cursor.moveToNext()) {
                    cursor.getString(nameIdx)?.let(results::add)
                }
            }
            return results
        }

        override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) {
            // Do nothing
        }

        override suspend fun notifySuggestionReverted(subtype: Subtype, candidate: SuggestionCandidate) {
            // Do nothing
        }

        override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
            return false
        }

        override suspend fun getListOfWords(subtype: Subtype): List<String> {
            return emptyList()
        }

        override suspend fun getFrequencyForWord(subtype: Subtype, word: String): Double {
            return 0.0
        }

        override suspend fun destroy() {
            // Do nothing
        }
    }
}
