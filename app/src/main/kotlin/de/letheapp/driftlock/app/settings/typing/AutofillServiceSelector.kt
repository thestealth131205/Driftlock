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

package de.letheapp.driftlock.app.settings.typing

import android.content.Context
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import de.letheapp.driftlock.lib.util.launchActivity
import org.florisboard.lib.compose.FlorisCanvasIcon
import org.florisboard.lib.compose.FlorisSimpleCard
import org.florisboard.lib.compose.FlorisWarningCard
import org.florisboard.lib.compose.stringRes
import de.letheapp.driftlock.R

private fun Context.activeAutofillServicePackageName(): String? {
    val autofillManager = getSystemService(AutofillManager::class.java) ?: return null
    if (!autofillManager.isEnabled) return null
    return autofillManager.autofillServiceComponentName?.packageName
}

@Composable
fun AutofillServiceSelector() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var activeAutofillPkgName by remember { mutableStateOf(context.activeAutofillServicePackageName()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                activeAutofillPkgName = context.activeAutofillServicePackageName()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openSystemAutofillSettings = {
        context.launchActivity {
            it.action = Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE
            it.data = Uri.parse("package:${context.packageName}")
        }
    }

    Column(modifier = Modifier.padding(horizontal = 8.dp)) {
        val pkgName = activeAutofillPkgName
        if (pkgName == null) {
            FlorisWarningCard(
                text = stringRes(R.string.pref__suggestion__autofill_service__summary_none),
                onClick = openSystemAutofillSettings,
            )
        } else {
            var autofillIcon: Drawable?
            var autofillLabel = "Unknown"
            try {
                val pm = context.packageManager
                val remoteAppInfo = pm.getApplicationInfo(pkgName, 0)
                autofillIcon = pm.getApplicationIcon(remoteAppInfo)
                autofillLabel = pm.getApplicationLabel(remoteAppInfo).toString()
            } catch (e: Exception) {
                autofillIcon = null
            }
            FlorisSimpleCard(
                icon = {
                    if (autofillIcon != null) {
                        FlorisCanvasIcon(
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .requiredSize(32.dp),
                            drawable = autofillIcon,
                        )
                    } else {
                        Icon(
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .requiredSize(32.dp),
                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                            contentDescription = null,
                        )
                    }
                },
                text = autofillLabel,
                secondaryText = pkgName,
                contentPadding = PaddingValues(all = 8.dp),
                onClick = openSystemAutofillSettings,
            )
        }
    }
}
