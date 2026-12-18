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

package de.letheapp.driftlock.ime.extension

import de.letheapp.driftlock.ime.io.FlorisRef
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

class LanguagePackExtension(
    override val manifest: Manifest,
    override val sourceRef: FlorisRef,
) : Extension<LanguagePackExtension.Manifest> {
    @SerialName("ime.extension.languagepack")
    @Serializable
    data class Manifest(
        override val meta: ExtensionMeta,
        override val dependencies: ExtensionDependencyDecl = emptyMap(),
        val items: List<LanguagePackComponent> = emptyList(),
    ) : ExtensionManifest {
        override val type: ExtensionType
            get() = ExtensionType.LANGUAGEPACK

        override fun components(): Sequence<ExtensionComponent> {
            return sequence {
                yieldAll(items)
            }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    data class LanguagePackComponent(
        override val id: String,
        @JsonNames("label")
        override val name: String,
        override val authors: List<String> = emptyList(),
    ) : ExtensionComponent
}
