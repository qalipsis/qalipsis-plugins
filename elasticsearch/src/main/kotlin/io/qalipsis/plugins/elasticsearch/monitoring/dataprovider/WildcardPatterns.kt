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

package io.qalipsis.plugins.elasticsearch.monitoring.dataprovider

/**
 * Conversions of the wildcard patterns of the UI (`*` for any sequence, `?` for any character, `%` as SQL-like alias
 * of `*`) into the different syntaxes supported by Elasticsearch and Kotlin.
 *
 * @author Eric Jessé
 */
internal object WildcardPatterns {

    private const val ANY_SEQUENCE = '*'

    private const val ANY_CHARACTER = '?'

    private const val SQL_ANY_SEQUENCE = '%'

    /**
     * Characters having a special meaning in the Lucene regular expressions.
     */
    private const val LUCENE_REGEX_RESERVED = ".?+*|{}[]()\"\\#@&<>~"

    /**
     * Converts the pattern into the syntax of the `wildcard` query.
     */
    fun toWildcard(pattern: String): String = pattern.trim().replace(SQL_ANY_SEQUENCE, ANY_SEQUENCE)

    /**
     * Converts the patterns into a single Lucene regular expression, as supported by the `include` clause
     * of the `terms` aggregations, matching any of them in lowercase.
     */
    fun toLuceneRegex(patterns: Collection<String>): String =
        patterns.joinToString("|") { pattern ->
            toWildcard(pattern).lowercase().map { char ->
                when (char) {
                    ANY_SEQUENCE -> ".*"
                    ANY_CHARACTER -> "."
                    in LUCENE_REGEX_RESERVED -> "\\$char"
                    else -> "$char"
                }
            }.joinToString("")
        }

    /**
     * Converts the pattern into a case-insensitive Kotlin [Regex] matching the whole value.
     */
    fun toRegex(pattern: String): Regex =
        toWildcard(pattern).split(ANY_SEQUENCE).joinToString(".*") { part ->
            part.split(ANY_CHARACTER).joinToString(".") { Regex.escape(it) }
        }.toRegex(RegexOption.IGNORE_CASE)
}
