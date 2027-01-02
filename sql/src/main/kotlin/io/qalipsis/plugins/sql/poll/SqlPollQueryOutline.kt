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

package io.qalipsis.plugins.sql.poll

import io.qalipsis.plugins.sql.dialect.Quoting

/**
 * Locates, in a query, the clauses that the poll has to read or complete. The query is not validated: this is left to the
 * database, whose specific syntax is accepted as long as it does not change the order of the clauses.
 */
internal class SqlPollQueryOutline(private val sql: String, private val quoting: Quoting) {

    /**
     * Tokens that are not in parentheses, hence not in the sub-queries or functions.
     */
    private val tokens = topLevelTokens()

    private val orderByIndex = tokens.indices.lastOrNull { isClause(it, "ORDER", "BY") }
        ?: throw IllegalArgumentException("The query should have an ordering clause, starting with the tie-breaker")

    private val whereIndex = tokens.indices.firstOrNull { tokens[it].isKeyword("WHERE") }

    private val orderingColumn = tokens.drop(orderByIndex + 2).takeWhile { !it.endsOrderingColumn() }

    /**
     * First sorting column as written in the query, including its qualifiers and quotes.
     */
    val firstOrderingColumn: String

    /**
     * Name of the first sorting column, without its qualifiers and quotes.
     */
    val firstOrderingColumnName: String

    val isFirstOrderingColumnQualified = orderingColumn.size > 1

    init {
        require(tokens.none { token -> SET_OPERATORS.any(token::isKeyword) }) {
            "The combination of several queries with ${SET_OPERATORS.joinToString()} is not supported, use a sub-query instead"
        }
        require(orderingColumn.isNotEmpty()) { "The tie-breaker should be set as the first sorting column" }
        firstOrderingColumn = sql.substring(orderingColumn.first().start, orderingColumn.last().end)
        require(orderingColumn.withIndex().all { (index, token) -> if (index % 2 == 0) token.isName else token.text == "." }) {
            "The first sorting column should be the tie-breaker and not the expression '$firstOrderingColumn'"
        }
        firstOrderingColumnName = orderingColumn.last().name
    }

    /**
     * Returns the query additionally filtered by [condition].
     */
    fun withCondition(condition: String): String {
        val endOfFilter = tokens[endOfFilterIndex()].end
        val start = whereIndex?.let { tokens[it + 1].start }
        return when {
            start == null -> "${sql.substring(0, endOfFilter)} WHERE $condition${sql.substring(endOfFilter)}"
            hasAlternatives() ->
                "${sql.substring(0, start)}(${sql.substring(start, endOfFilter)}) AND $condition${sql.substring(endOfFilter)}"
            else -> "${sql.substring(0, endOfFilter)} AND $condition${sql.substring(endOfFilter)}"
        }
    }

    /**
     * Index of the last token of the existing WHERE clause, or of the one after which it can be added.
     */
    private fun endOfFilterIndex(): Int =
        ((whereIndex ?: 0) until orderByIndex).first {
            isClause(it + 1, "GROUP", "BY") || tokens[it + 1].isKeyword("HAVING") || it + 1 == orderByIndex
        }

    private fun hasAlternatives() = tokens.subList(whereIndex!!, endOfFilterIndex()).any { it.isKeyword("OR") || it.isKeyword("XOR") }

    private fun isClause(index: Int, first: String, second: String) =
        tokens[index].isKeyword(first) && tokens.getOrNull(index + 1)?.isKeyword(second) == true

    private fun topLevelTokens(): List<Token> {
        val result = mutableListOf<Token>()
        var depth = 0
        var position = 0
        while (position < sql.length) {
            val end = endOfToken(position)
            val character = sql[position]
            if (character == ')') {
                depth--
            }
            // The parentheses themselves are kept, to know where the clauses end.
            if (depth == 0 && !character.isWhitespace() && !isComment(position)) {
                result += Token(position, end)
            }
            if (character == '(') {
                depth++
            }
            position = end
        }
        return result
    }

    private fun endOfToken(start: Int): Int {
        val character = sql[start]
        return when {
            sql.startsWith(LINE_COMMENT, start) -> endAfter("\n", start)
            sql.startsWith(BLOCK_COMMENT, start) -> endAfter("*/", start)
            character == '\'' || character == '"' -> endAfterQuote(character, start)
            quoting.isOpenedBy(character) -> endAfterQuote(quoting.closing, start)
            character.isNamePart() -> (start until sql.length).firstOrNull { !sql[it].isNamePart() } ?: sql.length
            else -> start + 1
        }
    }

    private fun isComment(position: Int) = sql.startsWith(LINE_COMMENT, position) || sql.startsWith(BLOCK_COMMENT, position)

    private fun endAfter(delimiter: String, start: Int) =
        sql.indexOf(delimiter, start).let { if (it < 0) sql.length else it + delimiter.length }

    /**
     * A doubled quote is an escaped one, and is read as two consecutive quoted parts.
     */
    private fun endAfterQuote(quote: Char, start: Int): Int {
        var end = sql.indexOf(quote, start + 1)
        while (end >= 0 && sql.getOrNull(end + 1) == quote) {
            end = sql.indexOf(quote, end + 2)
        }
        require(end >= 0) { "The quote $quote opened at the position ${start + 1} is not closed in the query: $sql" }
        return end + 1
    }

    private fun Char.isNamePart() = isLetterOrDigit() || this == '_' || this == '$' || this == '#' || this == '@'

    private inner class Token(val start: Int, val end: Int) {

        val text: String
            get() = sql.substring(start, end)

        private val isQuotedName: Boolean
            get() = quoting.isOpenedBy(sql[start])

        val isName: Boolean
            get() = isQuotedName || (sql[start].isNamePart() && !sql[start].isDigit())

        val name: String
            get() = if (isQuotedName) sql.substring(start + 1, end - 1) else text

        fun isKeyword(keyword: String) = text.equals(keyword, ignoreCase = true)

        fun endsOrderingColumn() = text in ORDERING_COLUMN_DELIMITERS || ORDERING_COLUMN_END.any(::isKeyword)
    }

    private companion object {

        const val LINE_COMMENT = "--"

        const val BLOCK_COMMENT = "/*"

        val SET_OPERATORS = listOf("UNION", "INTERSECT", "EXCEPT", "MINUS")

        val ORDERING_COLUMN_DELIMITERS = setOf(",", ";")

        val ORDERING_COLUMN_END = listOf("ASC", "DESC", "NULLS", "LIMIT", "OFFSET", "FETCH", "FOR")
    }
}
