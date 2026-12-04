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

package io.qalipsis.plugins.influxdb.dataprovider

import java.time.Duration
import java.time.Instant

/**
 * Builders of safe Flux literals and expressions.
 *
 * Every value coming from a user is rendered through these functions, so that it can never escape its literal.
 * Beside the standard Flux escapes, the characters `%` and `$` are written as hexadecimal byte escapes:
 * `%` is reserved for the placeholders of the prepared queries (see [FluxPlaceholders]) and `$` for the Flux
 * string interpolation.
 *
 * @author Eric Jessé
 */
internal object FluxLiterals {

    private const val WILDCARD_ANY = ".*"

    private const val WILDCARD_SINGLE = "."

    private const val CASE_INSENSITIVE_FLAG = "(?i)"

    /**
     * Characters escaped with a backslash by the line protocol in tag values.
     *
     * Before QALI-800, the events publisher escaped them before the client escaped them again, so that the tag values
     * of the events published until then are stored with a backslash before each of these characters.
     */
    private val LINE_PROTOCOL_ESCAPED_CHARS = setOf(' ', ',')

    private val MULTIPLE_CHARS_WILDCARDS = setOf('*', '%')

    private val SINGLE_CHAR_WILDCARDS = setOf('?', '_')

    /**
     * Creates a Flux string literal, quotes included.
     */
    fun string(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '$', '%' -> append(hexEscape(char))
                else -> append(char)
            }
        }
        append('"')
    }

    /**
     * Creates a case-insensitive Flux regular expression literal matching the whole value against a pattern,
     * where `*` and `%` match any sequence of characters and `?` and `_` any single character.
     *
     * The spaces and commas also match their escaped form, which is stored in the events published before QALI-800.
     */
    fun wildcardRegex(pattern: String, literalPrefix: String = ""): String = buildString {
        append('/').append(CASE_INSENSITIVE_FLAG).append('^')
        literalPrefix.forEach { append(regexChar(it)) }
        pattern.forEach { char ->
            when (char) {
                in MULTIPLE_CHARS_WILDCARDS -> append(WILDCARD_ANY)
                in SINGLE_CHAR_WILDCARDS -> append(WILDCARD_SINGLE)
                else -> append(regexChar(char))
            }
        }
        append("$/")
    }

    private fun regexChar(char: Char): String = when {
        char in LINE_PROTOCOL_ESCAPED_CHARS -> "\\\\?" + hexEscape(char)
        char.isLetterOrDigit() || char.code > ASCII_MAX -> "$char"
        else -> hexEscape(char)
    }

    private fun hexEscape(char: Char) = "\\x%02x".format(char.code)

    /**
     * Creates a Flux float literal from a numeric value, failing when the value is not a number.
     */
    fun float(value: String): String {
        val number = requireNotNull(value.trim().toBigDecimalOrNull()) { "The value '$value' is not a valid number" }
        val plain = number.toPlainString()
        return if ('.' in plain) plain else "$plain.0"
    }

    /**
     * Creates a Flux boolean literal, failing when the value is not a boolean.
     */
    fun boolean(value: String): String {
        val normalized = value.trim().lowercase()
        require(normalized == "true" || normalized == "false") { "The value '$value' is not a valid boolean" }
        return normalized
    }

    /**
     * Creates a Flux time literal.
     */
    fun time(instant: Instant): String = "time(v: ${string(instant.toString())})"

    /**
     * Creates a Flux duration literal.
     */
    fun duration(duration: Duration): String = "${duration.toMillis()}ms"

    /**
     * Creates the Flux expression to access a column of the record `r`.
     */
    fun column(name: String): String = "r[${string(name)}]"

    /**
     * Returns the different forms that a tag value might have been stored with: as is, or escaped by the line protocol
     * for the events published before QALI-800.
     */
    fun tagValueVariants(value: String): Set<String> =
        linkedSetOf(value, LINE_PROTOCOL_ESCAPED_CHARS.fold(value) { acc, char -> acc.replace("$char", "\\$char") })

    /**
     * Removes the line-protocol escaping that remains in the tag values of the events published before QALI-800.
     */
    fun unescapeTagValue(value: String): String =
        LINE_PROTOCOL_ESCAPED_CHARS.fold(value) { acc, char -> acc.replace("\\$char", "$char") }

    private const val ASCII_MAX = 127
}
