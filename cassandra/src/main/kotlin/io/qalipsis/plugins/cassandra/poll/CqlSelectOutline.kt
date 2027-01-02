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

package io.qalipsis.plugins.cassandra.poll

/**
 * Locates the clauses of a CQL query that the poll has to read or complete. The query is not validated: this is left to
 * the database.
 */
internal class CqlSelectOutline(private val query: String) {

    private val tokens = TOKEN.findAll(query).filterNot { it.value.isComment() }.toList()

    private val orderByIndex = tokens.indices.firstOrNull { isKeyword(it, "ORDER") && isKeyword(it + 1, "BY") }

    init {
        require(isKeyword(0, "SELECT")) { "Query must be a select statement" }
    }

    val hasFilter = tokens.indices.any { isKeyword(it, "WHERE") }

    /**
     * Position of the ORDER BY clause in the query, or its end when there is none.
     */
    val orderByPosition: Int = orderByIndex?.let { tokens[it].range.first } ?: query.length

    /**
     * Columns of the ORDER BY clause, `true` being associated to the ones in descending order.
     */
    val sortingColumns: List<Pair<String, Boolean>> = orderByIndex?.let { index ->
        var next = index + 2
        buildList {
            do {
                val column = requireNotNull(tokens.getOrNull(next)) { "The sorting columns are missing in the query: $query" }
                next++
                val descending = isKeyword(next, "DESC")
                if (descending || isKeyword(next, "ASC")) {
                    next++
                }
                add(column.value to descending)
            } while (isKeyword(next++, ","))
        }
    }.orEmpty()

    private fun isKeyword(index: Int, keyword: String) = tokens.getOrNull(index)?.value.equals(keyword, ignoreCase = true)

    private fun String.isComment() = startsWith("--") || startsWith("//") || startsWith("/*")

    private companion object {

        /**
         * Comments, strings, quoted names, words, then any other character.
         */
        val TOKEN = Regex("""(?:--|//)[^\n]*|/\*[\s\S]*?\*/|'(?:[^']|'')*'|"(?:[^"]|"")*"|\w+|\S""")
    }
}
