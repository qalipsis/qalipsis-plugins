/*
 * QALIPSIS
 * Copyright (C) 2026 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.graphite.client.codecs

import java.net.URLDecoder

/**
 * Preservation of the values of the tags that [GraphiteSanitizer] alters irreversibly (lower-case, whitespaces...),
 * while the read path has to restore them exactly: the names of the scenarios and steps, which identify the meters
 * in the reports.
 *
 * When the sanitization changes the value of such a tag, the original value is published in an additional tag,
 * named after the tag with the suffix [TAG_SUFFIX], and encoded with characters that the sanitization leaves
 * unchanged: the ASCII lower-case letters, the digits, `-`, `_` and `.` are kept, all the other bytes of the UTF-8
 * form are written `%xx` with lower-case hexadecimal digits. The series whose values are not altered get no
 * additional tag, so that their cardinality is not affected.
 *
 * @author Eric Jessé
 */
internal object GraphiteOriginalValues {

    private const val TAG_SUFFIX = "-original"

    private const val ESCAPE = '%'

    private const val BYTE_MASK = 0xff

    private const val HEX_FORMAT = "%02x"

    /**
     * Tags whose original values are preserved.
     */
    private val PRESERVED_TAGS = setOf("scenario", "step")

    private val UNESCAPED_CHARACTERS = (('a'..'z') + ('0'..'9') + listOf('-', '_', '.')).toSet()

    /**
     * Names of the additional tags holding the original values.
     */
    val ORIGINAL_VALUE_TAGS = PRESERVED_TAGS.map { it + TAG_SUFFIX }.toSet()

    /**
     * Additional tags holding the original values of the preserved [tags] altered by the sanitization.
     */
    fun of(tags: Map<String, String>): Map<String, String> = PRESERVED_TAGS.mapNotNull { name ->
        tags[name]?.takeIf { value -> GraphiteSanitizer.value(value).let { it.isNotEmpty() && it != value } }
            ?.let { value -> name + TAG_SUFFIX to encode(value) }
    }.toMap()

    /**
     * Replaces the values of the preserved [tags] by their original values when known, and removes the additional
     * tags; the stored values are kept when no original value was published.
     */
    fun restore(tags: Map<String, String>): Map<String, String> {
        if (ORIGINAL_VALUE_TAGS.none { it in tags }) return tags
        val originals = PRESERVED_TAGS.mapNotNull { name ->
            tags[name + TAG_SUFFIX]?.let(::decode)?.let { name to it }
        }
        return tags - ORIGINAL_VALUE_TAGS + originals
    }

    private fun encode(value: String) = buildString {
        value.toByteArray(Charsets.UTF_8).forEach { byte ->
            val code = byte.toInt() and BYTE_MASK
            val char = code.toChar()
            if (char in UNESCAPED_CHARACTERS) append(char) else append(ESCAPE).append(HEX_FORMAT.format(code))
        }
    }

    /**
     * Decodes an original value, ignoring a malformed one.
     */
    private fun decode(value: String) = runCatching { URLDecoder.decode(value, Charsets.UTF_8) }.getOrNull()
}
