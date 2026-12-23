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

package io.qalipsis.plugins.graphite.monitoring.provider

import io.qalipsis.plugins.graphite.client.codecs.GraphiteSanitizer

/**
 * Builders of the tag expressions of the Graphite function `seriesByTag` and of the tags auto-completion.
 *
 * All the values are sanitized the same way as the plaintext and pickle encoders of the write path do (trimmed,
 * whitespaces replaced by a hyphen, lower-cased), so that the read path matches what was actually stored.
 *
 * @author Eric Jessé
 */
internal object GraphiteTagExpressions {

    const val NAME_TAG = "name"

    const val TENANT_TAG = "tenant"

    const val CAMPAIGN_TAG = "campaign"

    const val SCENARIO_TAG = "scenario"

    const val ZONE_TAG = "zone"

    const val SCOPE_TAG = "scope"

    /**
     * Characters to escape in a Python regular expression, as `re.escape` does for the ASCII punctuation.
     */
    private const val REGEX_SPECIAL_CHARACTERS = "\\.^$|?*+()[]{}/'\"#&~!%,:;<=>@`"

    private const val SINGLE_QUOTE = '\''

    private const val DOUBLE_QUOTE = '"'

    private const val BACKSLASH = '\\'

    /**
     * Applies the same transformation to a value as the encoders of the write path.
     */
    fun sanitize(value: String): String = GraphiteSanitizer.value(value)

    private fun tagName(tag: String) = GraphiteSanitizer.tagName(tag)

    fun isEqualTo(tag: String, value: String) = "${tagName(tag)}=${sanitize(value)}"

    fun isNotEqualTo(tag: String, value: String) = "${tagName(tag)}!=${sanitize(value)}"

    /**
     * Matches the series having the tag, whatever its value.
     */
    fun isPresent(tag: String) = "${tagName(tag)}!="

    /**
     * Matches the series not having the tag.
     */
    fun isAbsent(tag: String) = "${tagName(tag)}="

    fun isIn(tag: String, values: Collection<String>, literalPrefix: String = "") =
        "${tagName(tag)}=~${anyOf(values.map { literal(it) }, literalPrefix)}"

    fun isNotIn(tag: String, values: Collection<String>, literalPrefix: String = "") =
        "${tagName(tag)}!=~${anyOf(values.map { literal(it) }, literalPrefix)}"

    fun isLike(tag: String, patterns: Collection<String>, literalPrefix: String = "") =
        "${tagName(tag)}=~${anyOf(patterns.map { wildcards(it) }, literalPrefix)}"

    fun isNotLike(tag: String, patterns: Collection<String>, literalPrefix: String = "") =
        "${tagName(tag)}!=~${anyOf(patterns.map { wildcards(it) }, literalPrefix)}"

    /**
     * Matches the values starting with [prefix].
     */
    fun startsWith(tag: String, prefix: String) = "${tagName(tag)}=~^${escape(sanitize(prefix))}"

    /**
     * Builds a call to `seriesByTag` with the [expressions], where [placeholder] is added after the last
     * expression to be later replaced by additional quoted expressions, each preceded by a comma.
     */
    fun seriesByTag(expressions: Collection<String>, placeholder: String = "") =
        expressions.joinToString(",", prefix = "seriesByTag(", postfix = "$placeholder)") { quote(it) }

    /**
     * Converts the expressions into arguments to append to a call to `seriesByTag`.
     */
    fun additionalArguments(expressions: Collection<String>) = expressions.joinToString("") { ",${quote(it)}" }

    /**
     * Quotes the expression as a string argument of a Graphite function.
     */
    fun quote(expression: String): String = when {
        // In the grammar of Graphite, a backslash escapes the next character. Inside the quotes, it can only escape
        // a character of the expression itself (the expression contains no quote of the kind wrapping it), except
        // at the end: there, it would escape the closing quote, which no longer ends the string. The string then
        // runs into the next arguments, the restriction to the tenant included, and a `)` in the filter can close
        // the function before them.
        // Backslashes pair from left to right: `\\` is a literal backslash and leaves the closing quote intact.
        // Only an odd count of trailing backslashes leaves the last one unpaired, so that it escapes the quote:
        // `value\\` (2) is safe, `value\` (1) and `value\\\` (3) are not.
        expression.takeLastWhile { it == BACKSLASH }.length % 2 != 0 ->
            throw IllegalArgumentException("An expression cannot end with a backslash: $expression")

        SINGLE_QUOTE !in expression -> "$SINGLE_QUOTE$expression$SINGLE_QUOTE"
        DOUBLE_QUOTE !in expression -> "$DOUBLE_QUOTE$expression$DOUBLE_QUOTE"
        else -> throw IllegalArgumentException("A value cannot contain both single and double quotes: $expression")
    }

    /**
     * Converts the UI wildcards `*` and `?` into a regular expression, escaping all the other characters.
     */
    fun wildcards(pattern: String): String = sanitize(pattern).map { char ->
        when (char) {
            '*' -> ".*"
            '?' -> "."
            else -> escape(char.toString())
        }
    }.joinToString("")

    private fun literal(value: String) = escape(sanitize(value))

    private fun anyOf(regexes: Collection<String>, literalPrefix: String): String {
        require(regexes.isNotEmpty()) { "At least one value is required" }
        return "^${escape(sanitize(literalPrefix))}(${regexes.joinToString("|")})$"
    }

    /**
     * Escapes the special characters of the regular expressions.
     */
    fun escape(value: String): String = buildString {
        value.forEach { char ->
            if (char in REGEX_SPECIAL_CHARACTERS) append('\\')
            append(char)
        }
    }
}
