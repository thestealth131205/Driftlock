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

package de.letheapp.driftlock.ime.keyboard3.extension

import android.net.Uri
import de.letheapp.driftlock.ime.io.FlorisRef
import de.letheapp.driftlock.ime.io.Storage
import de.letheapp.driftlock.ime.io.readText
import de.letheapp.driftlock.ime.keyboard3.ImeController
import de.letheapp.driftlock.lib.devtools.flogError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.k3lp.lib.meta.source.SourceFileRef
import org.k3lp.lib.meta.source.TextSourceFile
import org.k3lp.lib.text.K3Descriptor
import org.k3lp.lib.text.WillRequireMigrationToRichErrors
import org.k3lp.model.K3CompileResult
import org.k3lp.model.K3ImpliedImports
import org.k3lp.model.K3ImportResolver
import org.k3lp.model.compileToModel

private val SCOPE_FOUNDATION = K3Descriptor("fl", "ext", "org.florisboard.k3.foundation")

private val SUPPORTED_LAYOUTS_BY_LANGUAGE = mapOf(
    "de" to "keyboard/qwertz.xml",
    "en" to "keyboard/qwerty.xml",
)

// TODO this is just a placeholder testing code, must be replaced by proper logic & extension-aware logic
@OptIn(WillRequireMigrationToRichErrors::class)
suspend fun loadFoundationKeyboard(imeController: ImeController, storage: Storage, language: String = "en") {
    suspend fun loadAssetFile(path: String): TextSourceFile {
        val xml = withContext(Dispatchers.IO) {
            val ref = FlorisRef.assets("extensions/org.florisboard.k3.foundation/$path")
            storage.readText(ref)
        }
        val sourceFile = TextSourceFile(object : SourceFileRef {
            override fun toString(): String {
                return "toString()"
            }
        }, xml)
        return sourceFile
    }
    val importResolver = K3ImportResolver { path, _ ->
        val relPath = "import/" + runCatching { Uri.parse(path).path?.removePrefix("/") ?: "" }.getOrDefault(path)
        loadAssetFile(relPath)
    }
    val impliedImports = K3ImpliedImports(
        displays = listOf("flex://org.florisboard.k3.foundation/displays-implied.xml"),
        keys = listOf("flex://org.florisboard.k3.foundation/keys-implied.xml"),
    )
    val layoutPath = SUPPORTED_LAYOUTS_BY_LANGUAGE[language] ?: SUPPORTED_LAYOUTS_BY_LANGUAGE.getValue("en")
    val file = loadAssetFile(layoutPath)
    val result = file.compileToModel(importResolver, impliedImports)
    for (report in result.reports) {
        flogError { report.cause?.stackTraceToString() ?: "" }
    }
    if (result is K3CompileResult.Success) {
        imeController.updateState {
            switchModel(result.model)
        }
    }
}
