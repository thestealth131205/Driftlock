/*
 * Copyright (C) 2021-2026 The FlorisBoard Contributors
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

package de.letheapp.driftlock

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Handler
import android.util.Log
import androidx.core.os.UserManagerCompat
import de.letheapp.driftlock.app.FlorisPreferenceModel
import de.letheapp.driftlock.app.FlorisPreferenceStore
import de.letheapp.driftlock.app.NoBackupPreferenceModel
import de.letheapp.driftlock.app.NoBackupPreferenceStore
import de.letheapp.driftlock.ime.clipboard.ClipboardManager
import de.letheapp.driftlock.ime.core.SubtypeManager
import de.letheapp.driftlock.ime.dictionary.DictionaryManager
import de.letheapp.driftlock.ime.extension.ExtensionController
import de.letheapp.driftlock.ime.io.AndroidStorageController
import de.letheapp.driftlock.ime.keyboard3.ImeController
import de.letheapp.driftlock.ime.keyboard3.touch.drift.KeyOffsetStore
import de.letheapp.driftlock.ime.keyboard3.touch.drift.WordCalibrationSession
import de.letheapp.driftlock.ime.media.emoji.FlorisEmojiCompat
import de.letheapp.driftlock.ime.nlp.NlpManager
import de.letheapp.driftlock.ime.nlp.history.EmojiUsageStore
import de.letheapp.driftlock.ime.nlp.history.UrlEmailHistoryStore
import de.letheapp.driftlock.ime.text.gestures.GlideTypingManager
import de.letheapp.driftlock.ime.theme.SystemThemeMode
import de.letheapp.driftlock.ime.theme.ThemeController
import de.letheapp.driftlock.lib.crashutility.CrashUtility
import de.letheapp.driftlock.lib.devtools.Flog
import de.letheapp.driftlock.lib.devtools.LogTopic
import de.letheapp.driftlock.lib.devtools.flogError
import dev.patrickgold.jetpref.datastore.runtime.initAndroid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.florisboard.lib.kotlin.io.deleteContentsRecursively
import org.florisboard.lib.kotlin.tryOrNull
import org.florisboard.libnative.dummyAdd
import java.lang.ref.WeakReference

/**
 * Global weak reference for the [FlorisApplication] class. This is needed as in certain scenarios an application
 * reference is needed, but the Android framework hasn't finished setting up
 */
private var FlorisApplicationReference = WeakReference<FlorisApplication?>(null)

// TODO this class is a mess
@Suppress("unused")
class FlorisApplication : Application() {
    companion object {
        init {
            try {
                System.loadLibrary("fl_native")
            } catch (_: Exception) {
            }
        }

        fun getHack(): FlorisApplication = FlorisApplicationReference.get()!!
    }

    private val mainHandler by lazy { Handler(mainLooper) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val preferenceStoreLoaded = MutableStateFlow(false)

    lateinit var storageController: AndroidStorageController
    lateinit var extensionController: ExtensionController
    lateinit var imeController: ImeController
    lateinit var themeController: ThemeController

    val clipboardManager = lazy { ClipboardManager(this) }
    val glideTypingManager = lazy { GlideTypingManager(this) }
    val nlpManager = lazy { NlpManager(this) }
    val subtypeManager = lazy { SubtypeManager(this) }
    val keyOffsetStore = lazy { KeyOffsetStore() }
    val wordCalibrationSession = lazy { WordCalibrationSession() }
    val urlEmailHistoryStore = lazy { UrlEmailHistoryStore() }
    val emojiUsageStore = lazy { EmojiUsageStore() }

    override fun onCreate() {
        super.onCreate()
        FlorisApplicationReference = WeakReference(this)

        try {
            Flog.install(
                context = this,
                isFloggingEnabled = BuildConfig.DEBUG,
                flogTopics = LogTopic.ALL,
                flogLevels = Flog.LEVEL_ALL,
                flogOutputs = Flog.OUTPUT_CONSOLE,
            )
            CrashUtility.install(this)

            storageController = AndroidStorageController(this)
            extensionController = ExtensionController(storageController)
            imeController = ImeController(storageController, clipboardManager.value)
            themeController = ThemeController(
                storageController,
                extensionController,
                initialSystemThemeMode = resources.configuration.determineSystemThemeMode(),
            )

            FlorisEmojiCompat.init(this)
            flogError { "dummy result: ${dummyAdd(3,4)}" }

            if (!UserManagerCompat.isUserUnlocked(this)) {
                cacheDir?.deleteContentsRecursively()
                registerReceiver(BootComplete(), IntentFilter(Intent.ACTION_USER_UNLOCKED))
                return
            }

            init()
        } catch (e: Exception) {
            CrashUtility.stageException(e)
            return
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        themeController.activeSystemThemeMode.value = newConfig.determineSystemThemeMode()
    }

    fun init() {
        cacheDir?.deleteContentsRecursively()
        scope.launch {
            val resultAppPrefs = FlorisPreferenceStore.initAndroid(
                context = this@FlorisApplication,
                datastoreName = FlorisPreferenceModel.NAME,
            )
            Log.i("PREFS", resultAppPrefs.toString())
            val resultNoBackupPrefs = NoBackupPreferenceStore.initAndroid(
                context = this@FlorisApplication,
                datastoreName = NoBackupPreferenceModel.NAME,
            )
            Log.i("PREFS", resultNoBackupPrefs.toString())
            preferenceStoreLoaded.value = true
        }
        clipboardManager.value.initializeForContext(this)
        DictionaryManager.init(this)
    }

    private fun Configuration.determineSystemThemeMode(): SystemThemeMode {
        return when (uiMode and Configuration.UI_MODE_NIGHT_MASK) {
            Configuration.UI_MODE_NIGHT_YES -> SystemThemeMode.NIGHT
            Configuration.UI_MODE_NIGHT_NO -> SystemThemeMode.DAY
            else -> SystemThemeMode.UNKNOWN
        }
    }

    private inner class BootComplete : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            if (intent.action == Intent.ACTION_USER_UNLOCKED) {
                try {
                    unregisterReceiver(this)
                } catch (e: Exception) {
                    flogError { e.toString() }
                }
                storageController.notifyUserUnlocked()
                mainHandler.post {
                    init()
                }
            }
        }
    }
}

tailrec fun Context.inferFlorisApplication(): FlorisApplication {
    return when (this) {
        is FlorisApplication -> this
        is ContextWrapper -> when {
            this.baseContext != null -> this.baseContext.inferFlorisApplication()
            else -> FlorisApplicationReference.get()!!
        }
        else -> tryOrNull { this.applicationContext as FlorisApplication } ?: FlorisApplicationReference.get()!!
    }
}

fun Context.appContext() = lazyOf(this.inferFlorisApplication())

fun Context.clipboardManager() = this.inferFlorisApplication().clipboardManager

fun Context.glideTypingManager() = this.inferFlorisApplication().glideTypingManager

fun Context.nlpManager() = this.inferFlorisApplication().nlpManager

fun Context.subtypeManager() = this.inferFlorisApplication().subtypeManager

fun Context.urlEmailHistoryStore() = this.inferFlorisApplication().urlEmailHistoryStore

fun Context.emojiUsageStore() = this.inferFlorisApplication().emojiUsageStore
