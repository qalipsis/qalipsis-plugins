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

package io.qalipsis.plugins.sql.descriptor

import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isEmpty
import assertk.assertions.isTrue
import assertk.assertions.messageContains
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.sql.SqlConnection
import io.qalipsis.plugins.sql.dialect.Protocol
import io.qalipsis.plugins.sql.poll.SqlPollStepSpecificationImpl
import io.qalipsis.plugins.sql.save.SqlSaveRecord
import io.qalipsis.plugins.sql.save.SqlSaveStepSpecificationImpl
import io.qalipsis.plugins.sql.search.SqlSearchStepSpecificationImpl
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.time.Instant

/**
 * Verifies the binding of the SQL steps written in declarative scenarios.
 */
internal class SqlBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @Test
    fun `should bind a poll step with all its options`() {
        val step = bind(
            """
            - sql.poll:
                protocol: MARIADB
                connection:
                  host: db.local
                  port: 3306
                  database: shop
                  username: user
                  password: pass
                  maxSize: 4
                  maxIdleTime: 2m
                  maxCreateConnectionTime: 3s
                  applicationName: tests
                  ssl: true
                  options: { sslMode: REQUIRED }
                query: select * from orders where status = ? and quantity > ? and comment = ? order by id
                parameters: [ OPEN, 2, null ]
                pollDelay: 500ms
                flatten: true
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.protocol }.isEqualTo(Protocol.MARIADB)
            transform { it.connection }.isEqualTo(
                SqlConnection(
                    host = "db.local", port = 3306, database = "shop", username = "user", password = "pass",
                    maxSize = 4, maxIdleTime = Duration.ofMinutes(2), maxCreateConnectionTime = Duration.ofSeconds(3),
                    applicationName = "tests", ssl = true, options = mapOf("sslMode" to "REQUIRED")
                )
            )
            transform { it.query }.isEqualTo("select * from orders where status = ? and quantity > ? and comment = ? order by id")
            transform { it.parameters }.containsExactly("OPEN", 2, null)
            transform { it.pollDelay }.isEqualTo(Duration.ofMillis(500))
            transform { it.flattenOutput }.isTrue()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
    }

    @Test
    fun `should complete the poll step with the defaults of the scenario`() {
        val step = bind(
            """
            - sql.poll:
                connection: { port: 5433, username: other }
                query: select * from orders order by id
                pollDelay: 1s
            """,
            scenario = "defaults: { sql: { protocol: POSTGRESQL, connection: { host: db, port: 5432, database: shop, username: user } } }"
        )

        assertThat(step).all {
            transform { it.protocol }.isEqualTo(Protocol.POSTGRESQL)
            transform { it.connection }.all {
                transform { it.host to it.port }.isEqualTo("db" to 5433)
                transform { it.database to it.username }.isEqualTo("shop" to "other")
            }
            transform { it.parameters }.isEqualTo(mutableListOf())
            transform { it.flattenOutput }.isFalse()
        }
    }

    @Test
    fun `should bind a save step with a literal list of rows`() = runTest {
        val step = next<SqlSaveStepSpecificationImpl<Any?>>(
            """
            - sql.save:
                protocol: MYSQL
                connection: { host: db.local, port: 3306, database: shop, username: user, password: pass }
                table: "{{ input.table }}"
                columns: [ timestamp, action, username, enabled ]
                records:
                  - values: [ "{{ toInstant('2020-10-20T12:34:21Z') }}", IN, "{{ input.name }}", true ]
                  - values: [ "{{ toInstant('2020-10-20T12:44:10Z') }}", OUT, "{{ context.minionId }}", null ]
                monitoring: { events: true, meters: false }
            """
        )
        val input = mapOf("table" to "entries", "name" to "alice")

        assertThat(step).all {
            transform { it.protocol }.isEqualTo(Protocol.MYSQL)
            transform { it.connection }.isEqualTo(
                SqlConnection(host = "db.local", port = 3306, database = "shop", username = "user", password = "pass")
            )
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.tableNameFactory(context, input)).isEqualTo("entries")
        assertThat(step.columnsFactory(context, input)).containsExactly("timestamp", "action", "username", "enabled")
        assertThat(step.rowsFactory(context, input)).containsExactly(
            SqlSaveRecord(listOf(Instant.parse("2020-10-20T12:34:21Z"), "IN", "alice", true)),
            SqlSaveRecord(listOf(Instant.parse("2020-10-20T12:44:10Z"), "OUT", "minion-1", null) as List<Any>)
        )
    }

    @Test
    fun `should bind a save step creating a row for each item with the defaults of the scenario`() = runTest {
        val step = next<SqlSaveStepSpecificationImpl<Any?>>(
            """
            - sql.save:
                table: entries
                columns: "{{ ['action', 'username'] }}"
                forEach: input.users
                as: user
                record: { values: [ IN, "{{ user }}" ] }
            """,
            scenario = "defaults: { sql: { protocol: POSTGRESQL, connection: { port: 5432, database: shop } } }"
        )
        val input = mapOf("users" to listOf("alice", "bob"))

        assertThat(step).all {
            transform { it.protocol }.isEqualTo(Protocol.POSTGRESQL)
            transform { it.connection.port to it.connection.database }.isEqualTo(5432 to "shop")
        }
        assertThat(step.columnsFactory(context, input)).containsExactly("action", "username")
        assertThat(step.rowsFactory(context, input)).containsExactly(SqlSaveRecord("IN", "alice"), SqlSaveRecord("IN", "bob"))
        assertThat(step.rowsFactory(context, mapOf("users" to emptyList<String>()))).isEmpty()
    }

    @Test
    fun `should refuse a row whose values are not a list when executing the save step`() = runTest {
        val step = next<SqlSaveStepSpecificationImpl<Any?>>(
            """
            - sql.save:
                table: entries
                columns: [ action ]
                records: [ { values: "{{ input }}" } ]
            """
        )

        assertFailure { step.rowsFactory(context, "IN") }.messageContains("The 'values' of a row should be a list")
    }

    @Test
    fun `should bind a search step with the query and parameters as templates`() = runTest {
        val step = next<SqlSearchStepSpecificationImpl<Any?>>(
            """
            - sql.search:
                protocol: MARIADB
                connection: { port: 3306, database: shop }
                query: "select * from {{ input.table }} where action = ? and enabled = ? and comment = ?"
                parameters: [ "{{ input.action }}", false, null ]
                monitoring: { events: false, meters: true }
            """
        )
        val input = mapOf("table" to "entries", "action" to "IN")

        assertThat(step).all {
            transform { it.protocol }.isEqualTo(Protocol.MARIADB)
            transform { it.connection.port to it.connection.database }.isEqualTo(3306 to "shop")
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
        assertThat(step.queryFactory!!(context, input)).isEqualTo("select * from entries where action = ? and enabled = ? and comment = ?")
        assertThat(step.parametersFactory!!(context, input)).containsExactly("IN", false, null)
    }

    @Test
    fun `should bind a search step without parameters`() = runTest {
        val step = next<SqlSearchStepSpecificationImpl<Any?>>("- sql.search: { protocol: POSTGRESQL, query: select * from entries }")

        assertThat(step.parametersFactory!!(context, Unit)).isEmpty()
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun bind(load: String, scenario: String = ""): SqlPollStepSpecificationImpl =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single() as SqlPollStepSpecificationImpl

    /**
     * Binds a step following a root step returning a constant.
     */
    @Suppress("UNCHECKED_CAST")
    private fun <T : StepSpecification<*, *, *>> next(load: String, scenario: String = ""): T =
        assembler.assemble(scenario = scenario, load = "- returns: { value: 1 }\n${load.trimIndent()}")
            .rootSteps.single().nextSteps.single() as T

    companion object {

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler()
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        private const val SAVE = "- returns: { value: 1 }\n- sql.save:\n"

        private const val POLL = "- sql.poll:\n    query: select * from orders order by id\n"

        @JvmStatic
        fun errors() = listOf(
            Arguments.of("$POLL    pollDelay: 1s\n    protocol: DB2", "8:15: The value 'DB2' is not a valid Protocol"),
            Arguments.of("$POLL    pollDelay: 0s", "7:16: The duration 'pollDelay' should be positive"),
            Arguments.of("$POLL    pollDelay: 1s\n    connection: { port: 0 }", "8:25: The value of 'port' should be at least 1"),
            Arguments.of("$POLL    pollDelay: 1s\n    parameters: OPEN", "8:17: A list is expected, but was 'OPEN'"),
            Arguments.of(POLL, "6:5: The property 'pollDelay' is missing"),
            Arguments.of("$SAVE    columns: [ a ]\n    records: [ { values: [ 1 ] } ]", "7:5: The property 'table' is missing"),
            Arguments.of("$SAVE    table: entries\n    records: [ { values: [ 1 ] } ]", "7:5: The property 'columns' is missing"),
            Arguments.of("$SAVE    table: entries\n    columns: [ a ]", "7:5: One of the properties records, forEach is expected"),
            Arguments.of("$SAVE    table: entries\n    columns: [ a ]\n    records: [ { } ]", "9:16: The property 'values' is missing"),
            Arguments.of("- returns: { value: 1 }\n- sql.search: { parameters: [ 1 ] }", "6:15: The property 'query' is missing")
        )
    }
}
