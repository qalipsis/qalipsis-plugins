/*
 * QALIPSIS
 * Copyright (C) 2025 AERIS IT Solutions GmbH
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */


package io.qalipsis.gradle.build

import com.github.jengelman.gradle.plugins.shadow.ShadowStats
import com.github.jengelman.gradle.plugins.shadow.relocation.RelocateClassContext
import com.github.jengelman.gradle.plugins.shadow.relocation.RelocatePathContext
import com.github.jengelman.gradle.plugins.shadow.relocation.Relocator
import com.github.jengelman.gradle.plugins.shadow.transformers.Transformer
import com.github.jengelman.gradle.plugins.shadow.transformers.TransformerContext
import org.apache.tools.zip.ZipEntry
import org.apache.tools.zip.ZipOutputStream
import org.gradle.api.file.FileTreeElement
import org.gradle.api.tasks.Input

/**
 * Relocates the factory files that ActiveMQ Classic and Qpid JMS look up by path, such as
 * `META-INF/services/org/apache/activemq/transport/tcp`, and the class they name in their property `class`.
 *
 * Shadow relocates the paths and the class names in the byte code, but not the content of these files: without this
 * transformer, a relocated client would load the factories of the non-relocated client present on the same classpath.
 *
 * @property roots paths under `META-INF/services/` of the factory files to relocate, such as `org/apache/activemq/`
 */
class FactoryFinderResourceTransformer(
    @get:Input val roots: List<String>
) : Transformer {

    private val resources = linkedMapOf<String, ByteArray>()

    override fun getName() = "factory-finder"

    override fun canTransformResource(element: FileTreeElement): Boolean {
        val path = element.relativePath.pathString
        return !element.isDirectory && path.startsWith(SERVICES) &&
                roots.any { path.removePrefix(SERVICES).startsWith(it) }
    }

    override fun transform(context: TransformerContext) {
        val relocators = context.relocators.orEmpty()
        val content = context.`is`.bufferedReader().readLines().joinToString(LINE_SEPARATOR, postfix = LINE_SEPARATOR) {
            relocateClassProperty(it, relocators, context.stats)
        }
        resources[relocatePath(context.path, relocators, context.stats)] = content.toByteArray()
    }

    override fun hasTransformedResource() = resources.isNotEmpty()

    override fun modifyOutputStream(os: ZipOutputStream, preserveFileTimestamps: Boolean) {
        resources.forEach { (path, content) ->
            os.putNextEntry(ZipEntry(path).apply {
                time = TransformerContext.getEntryTimestamp(preserveFileTimestamps, time)
            })
            os.write(content)
            os.closeEntry()
        }
        resources.clear()
    }

    private fun relocatePath(path: String, relocators: List<Relocator>, stats: ShadowStats?) =
        relocators.firstOrNull { it.canRelocatePath(path) }?.relocatePath(RelocatePathContext(path, stats)) ?: path

    private fun relocateClassProperty(line: String, relocators: List<Relocator>, stats: ShadowStats?): String {
        val match = CLASS_PROPERTY.matchEntire(line) ?: return line
        val className = match.groupValues[2]
        val relocated = relocators.firstOrNull { it.canRelocateClass(className) }
            ?.relocateClass(RelocateClassContext(className, stats)) ?: className
        return match.groupValues[1] + relocated
    }

    private companion object {

        const val SERVICES = "META-INF/services/"

        const val LINE_SEPARATOR = "\n"

        val CLASS_PROPERTY = Regex("""^(\s*class\s*=\s*)(\S+)\s*$""")
    }
}
