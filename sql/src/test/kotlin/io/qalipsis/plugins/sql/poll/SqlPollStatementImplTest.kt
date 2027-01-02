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

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.prop
import io.qalipsis.plugins.sql.SqlRow
import io.qalipsis.plugins.sql.dialect.Dialect
import io.qalipsis.plugins.sql.dialect.DialectConfigurations
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/**
 *
 * @author Eric Jesse
 */
internal class SqlPollStatementImplTest {

    @Test
    internal fun `should add the tie-breaker clause when there is no where clause for PgSQL`() {
        val sqlPollStatement = SqlPollStatementImpl(
                DialectConfigurations.POSTGRESQL,
                """SELECT "timestamp", device, eventname FROM events ORDER by "timestamp" DESC""",
            listOf("Value 1", true)
        )

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT \"timestamp\", device, eventname FROM events ORDER by \"timestamp\" DESC")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true))
        }

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf("timestamp"), listOf(12)))

        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                "SELECT \"timestamp\", device, eventname FROM events WHERE \"timestamp\" >= ? ORDER by \"timestamp\" DESC"
            )
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true, 12))
        }

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf("timestamp"), listOf(20)))

        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                "SELECT \"timestamp\", device, eventname FROM events WHERE \"timestamp\" >= ? ORDER by \"timestamp\" DESC"
            )
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true, 20))
        }

        // when
        sqlPollStatement.reset()

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT \"timestamp\", device, eventname FROM events ORDER by \"timestamp\" DESC")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true))
        }
    }

    @Test
    internal fun `should add the tie-breaker clause when there is already a where clause with OR operator for PgSQL`() {
        val sqlPollStatement = SqlPollStatementImpl(
                DialectConfigurations.POSTGRESQL,
                """SELECT "timestamp", device, eventname FROM events WHERE (device <> ? AND enabled = ?) OR isTool = ? ORDER by "timestamp" """,
            listOf("Value 1", true)
        )

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT \"timestamp\", device, eventname FROM events WHERE (device <> ? AND enabled = ?) OR isTool = ? ORDER by \"timestamp\" ")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true))
        }

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf("timestamp"), listOf(12)))

        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT \"timestamp\", device, eventname FROM events WHERE ((device <> ? AND enabled = ?) OR isTool = ?) AND \"timestamp\" >= ? ORDER by \"timestamp\" ")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true, 12))
        }

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf("timestamp"), listOf(20)))

        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT \"timestamp\", device, eventname FROM events WHERE ((device <> ? AND enabled = ?) OR isTool = ?) AND \"timestamp\" >= ? ORDER by \"timestamp\" ")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true, 20))
        }

        // when
        sqlPollStatement.reset()

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT \"timestamp\", device, eventname FROM events WHERE (device <> ? AND enabled = ?) OR isTool = ? ORDER by \"timestamp\" ")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true))
        }
    }

    @Test
    internal fun `should add the tie-breaker clause when there is already a where clause with AND operator for MySQL`() {
        // given
        val sqlPollStatement = SqlPollStatementImpl(
                DialectConfigurations.MYSQL,
                """SELECT `timestamp`, device, eventname FROM events WHERE device <> ? AND enabled = ? ORDER by `timestamp` """,
            listOf("Value 1", true)
        )

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT `timestamp`, device, eventname FROM events WHERE device <> ? AND enabled = ? ORDER by `timestamp` ")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true))
        }

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf("timestamp"), listOf(12)))

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                "SELECT `timestamp`, device, eventname FROM events WHERE device <> ? AND enabled = ? AND `timestamp` >= ? ORDER by `timestamp` "
            )
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true, 12))
        }

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf("timestamp"), listOf(20)))

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                "SELECT `timestamp`, device, eventname FROM events WHERE device <> ? AND enabled = ? AND `timestamp` >= ? ORDER by `timestamp` "
            )
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true, 20))
        }

        // when
        sqlPollStatement.reset()

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT `timestamp`, device, eventname FROM events WHERE device <> ? AND enabled = ? ORDER by `timestamp` ")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true))
        }
    }


    @Test
    internal fun `should add the tie-breaker clause when there is a join and a where clause with AND operator for MySQL`() {
        // given
        val sqlPollStatement = SqlPollStatementImpl(
                DialectConfigurations.MYSQL,
                """SELECT `timestamp`, devices.name, eventname FROM events INNER JOIN devices ON events.device = devices.id WHERE devices.name <> ? AND devices.enabled = ? ORDER by `timestamp` DESC""",
            listOf("Value 1", true)
        )

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT `timestamp`, devices.name, eventname FROM events INNER JOIN devices ON events.device = devices.id WHERE devices.name <> ? AND devices.enabled = ? ORDER by `timestamp` DESC")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true))
        }

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf("timestamp"), listOf(12)))

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                "SELECT `timestamp`, devices.name, eventname FROM events INNER JOIN devices ON events.device = devices.id WHERE devices.name <> ? AND devices.enabled = ? AND `timestamp` >= ? ORDER by `timestamp` DESC"
            )
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true, 12))
        }

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf("timestamp"), listOf(20)))

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                "SELECT `timestamp`, devices.name, eventname FROM events INNER JOIN devices ON events.device = devices.id WHERE devices.name <> ? AND devices.enabled = ? AND `timestamp` >= ? ORDER by `timestamp` DESC"
            )
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true, 20))
        }

        // when
        sqlPollStatement.reset()

        // then
        assertThat(sqlPollStatement).all {
            prop(SqlPollStatementImpl::query).isEqualTo(
                    "SELECT `timestamp`, devices.name, eventname FROM events INNER JOIN devices ON events.device = devices.id WHERE devices.name <> ? AND devices.enabled = ? ORDER by `timestamp` DESC")
            prop(SqlPollStatementImpl::parameters).isEqualTo(listOf("Value 1", true))
        }
    }

    @ParameterizedTest
    @MethodSource("completedQueries")
    internal fun `should add the tie-breaker clause at the right place`(dialect: Dialect, query: String, column: String, expected: String) {
        // given
        val sqlPollStatement = SqlPollStatementImpl(dialect, query, emptyList())

        // when
        sqlPollStatement.saveTiebreaker(SqlRow(listOf(column), listOf(12)))

        // then
        assertThat(sqlPollStatement.query).isEqualTo(expected)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "SELECT id FROM events",
            "SELECT rank() OVER (ORDER BY id) FROM events",
            "SELECT id FROM events ORDER BY 1",
            "SELECT id FROM events ORDER BY lower(name)",
            "SELECT id FROM events ORDER BY",
            "SELECT id FROM events UNION SELECT id FROM others ORDER BY id",
            "SELECT 'unclosed FROM events ORDER BY id"
        ]
    )
    internal fun `should refuse the queries without a usable tie-breaker`(query: String) {
        assertThrows<IllegalArgumentException> {
            SqlPollStatementImpl(DialectConfigurations.POSTGRESQL, query, emptyList())
        }
    }

    private companion object {

        @JvmStatic
        fun completedQueries() = listOf(
            // Several lines, with comments and values containing keywords.
            arguments(
                DialectConfigurations.POSTGRESQL,
                "SELECT id -- where or order by\nFROM events /* where */\nWHERE name = 'it''s (an) or order by'\nORDER BY id",
                "id",
                "SELECT id -- where or order by\nFROM events /* where */\nWHERE name = 'it''s (an) or order by' AND \"id\" >= ?\nORDER BY id"
            ),
            // The clauses of the sub-queries are ignored.
            arguments(
                DialectConfigurations.POSTGRESQL,
                "SELECT id FROM (SELECT id FROM events WHERE a OR b ORDER BY a) e ORDER BY id NULLS LAST LIMIT 10",
                "id",
                "SELECT id FROM (SELECT id FROM events WHERE a OR b ORDER BY a) e WHERE \"id\" >= ? ORDER BY id NULLS LAST LIMIT 10"
            ),
            arguments(
                DialectConfigurations.POSTGRESQL,
                "WITH e AS (SELECT id FROM events WHERE a) SELECT id FROM e ORDER BY id, name",
                "id",
                "WITH e AS (SELECT id FROM events WHERE a) SELECT id FROM e WHERE \"id\" >= ? ORDER BY id, name"
            ),
            // The condition precedes the grouping.
            arguments(
                DialectConfigurations.MYSQL,
                "SELECT id, count(*) FROM events WHERE a OR b GROUP BY id HAVING count(*) > 1 ORDER BY id",
                "id",
                "SELECT id, count(*) FROM events WHERE (a OR b) AND `id` >= ? GROUP BY id HAVING count(*) > 1 ORDER BY id"
            ),
            // Qualified and quoted columns.
            arguments(
                DialectConfigurations.MSSQL,
                "SELECT e.[order by] FROM events e JOIN devices d ON e.id = d.id ORDER BY e.[order by] DESC",
                "order by",
                "SELECT e.[order by] FROM events e JOIN devices d ON e.id = d.id WHERE e.[order by] >= ? ORDER BY e.[order by] DESC"
            )
        )
    }
}
