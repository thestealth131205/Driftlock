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

package de.letheapp.driftlock.app.settings.localization

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import de.letheapp.driftlock.R
import de.letheapp.driftlock.app.LocalNavController
import de.letheapp.driftlock.app.Routes
import de.letheapp.driftlock.app.components.FlorisScreenNg
import de.letheapp.driftlock.app.components.ScrollableScreenColumn
import de.letheapp.driftlock.app.components.SegmentedListColumn
import de.letheapp.driftlock.app.ext.ExtensionImportScreenType
import de.letheapp.driftlock.ime.extension.ExtensionType
import de.letheapp.driftlock.ime.extension.LanguagePackExtension
import de.letheapp.driftlock.ime.extension.LocalExtensionController
import dev.patrickgold.jetpref.datastore.ui.ExperimentalJetPrefDatastoreUi
import org.florisboard.lib.compose.stringRes

enum class LanguagePackManagerScreenAction(val id: String) {
    MANAGE("manage-installed-language-packs");
}

@OptIn(ExperimentalJetPrefDatastoreUi::class)
@Composable
fun LanguagePackManagerScreen(action: LanguagePackManagerScreenAction?) {
    val navController = LocalNavController.current
    val extensionController = LocalExtensionController.current

    val extensionIndex by extensionController.activeIndex.collectAsState()
    val languagePacks = extensionIndex.extensions.values.filterIsInstance<LanguagePackExtension>()

    FlorisScreenNg(
        title = stringRes(R.string.settings__localization__language_pack_title),
        previewFieldVisible = false,
    ) { contentPadding ->
        ScrollableScreenColumn(contentPadding) {
            SegmentedListColumn {
                val count = 1
                SegmentedListItem(
                    onClick = { navController.navigate(Routes.Ext.Import(ExtensionImportScreenType.EXT_LANGUAGEPACK)) },
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    verticalAlignment = Alignment.CenterVertically,
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.Input, null) },
                    content = { Text(stringRes(R.string.action__import)) },
                    supportingContent = { Text(stringRes(R.string.settings__localization__language_pack_summary)) },
                )
            }

            SegmentedListColumn(title = "Installed language packs") {
                for ((index, extension) in languagePacks.withIndex()) key(extension.manifest.meta.id) {
                    SegmentedListItem(
                        onClick = { navController.navigate(Routes.Ext.Detail(extension.manifest.meta.id)) },
                        shapes = ListItemDefaults.segmentedShapes(index, languagePacks.size),
                        verticalAlignment = Alignment.CenterVertically,
                        leadingContent = { Icon(Icons.Default.Extension, null) },
                        overlineContent = { Text(extension.manifest.meta.id) },
                        content = { Text(extension.manifest.meta.title) },
                        supportingContent = extension.manifest.meta.description?.let { description ->
                            { Text(description, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        },
                    )
                }
            }
        }
    }
}
