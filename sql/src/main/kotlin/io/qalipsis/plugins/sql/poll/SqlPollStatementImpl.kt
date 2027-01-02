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

import io.qalipsis.plugins.sql.SqlRow
import io.qalipsis.plugins.sql.dialect.Dialect

internal class SqlPollStatementImpl(
    dialect: Dialect,
    private val sql: String,
    private val initialParameters: List<Any?>
) : SqlPollStatement {

    private val tieBreakerName: String

    private val sqlWithTieBreaker: String

    /**
     * Backed property that can be reset to null.
     */
    private var tieBreaker: Any? = null

    init {
        val outline = SqlPollQueryOutline(sql, dialect.quotingConfig)
        tieBreakerName = outline.firstOrderingColumnName
        val column = if (outline.isFirstOrderingColumnQualified) outline.firstOrderingColumn else dialect.quote(tieBreakerName)
        sqlWithTieBreaker = outline.withCondition("$column >= ?")
    }

    override fun saveTiebreaker(record: SqlRow) {
        record[tieBreakerName]?.let { tieBreaker = it }
    }

    override val query: String
        get() = if (tieBreaker != null) sqlWithTieBreaker else sql

    override val parameters: List<Any?>
        get() = if (tieBreaker != null) {
            initialParameters + listOf(tieBreaker)
        } else initialParameters

    override fun reset() {
        tieBreaker = null
    }
}
