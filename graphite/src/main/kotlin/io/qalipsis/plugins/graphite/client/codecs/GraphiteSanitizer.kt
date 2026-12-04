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

import java.text.Normalizer

/**
 * Transformation of the paths, tag names and tag values into the forms accepted by Graphite, shared by the
 * encoders of the write path and the queries of the read path so that both always match.
 *
 * Graphite refuses a whole batch of series to tag as soon as one of them is invalid, which hides all the other
 * series of the batch from the tags API: the invalid characters are therefore replaced and the empty tags removed
 * before the publication.
 *
 * See [the specification of the tags](https://graphite.readthedocs.io/en/latest/tags.html).
 *
 * @author Eric Jessé
 */
internal object GraphiteSanitizer {

    private val WHITESPACE = Regex("\\s+")

    private const val SUBSTITUTE_FOR_WHITESPACE = "-"

    private const val SUBSTITUTE_FOR_INVALID_CHARACTER = '_'

    /**
     * Characters forbidden in the names of the tags.
     */
    private const val INVALID_TAG_NAME_CHARACTERS = ";!^="

    /**
     * Character forbidden in the paths and the values of the tags.
     */
    private const val TAGS_SEPARATOR = ';'

    /**
     * Character forbidden at the beginning of the values of the tags.
     */
    private const val INVALID_TAG_VALUE_START = '~'

    /**
     * Sanitizes a path or the value of a tag: lower-cases, replaces the whitespaces by hyphens, the separator of
     * tags by an underscore, as well as a tilde at the beginning.
     */
    fun value(value: String): String = normalize(value)
        .replace(TAGS_SEPARATOR, SUBSTITUTE_FOR_INVALID_CHARACTER)
        .let { if (it.startsWith(INVALID_TAG_VALUE_START)) SUBSTITUTE_FOR_INVALID_CHARACTER + it.substring(1) else it }

    /**
     * Sanitizes the name of a tag: lower-cases, replaces the whitespaces by hyphens and the forbidden characters
     * by underscores.
     */
    fun tagName(name: String): String = normalize(name).map { char ->
        if (char in INVALID_TAG_NAME_CHARACTERS) SUBSTITUTE_FOR_INVALID_CHARACTER else char
    }.joinToString("")

    /**
     * Sanitizes the tags, ignoring the ones with an empty name or value, which Graphite refuses.
     */
    fun tags(tags: Map<String, String>): Map<String, String> = tags.entries.mapNotNull { (name, value) ->
        val sanitizedName = tagName(name)
        val sanitizedValue = value(value)
        if (sanitizedName.isNotEmpty() && sanitizedValue.isNotEmpty()) sanitizedName to sanitizedValue else null
    }.toMap()

    private fun normalize(value: String) = Normalizer.normalize(
        value.trim().replace(WHITESPACE, SUBSTITUTE_FOR_WHITESPACE).lowercase(),
        Normalizer.Form.NFKD
    )
}
