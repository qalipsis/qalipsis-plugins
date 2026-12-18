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

package io.qalipsis.plugins.cassandra.descriptor

import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isEmpty
import assertk.assertions.isTrue
import assertk.assertions.messageContains
import com.datastax.oss.driver.api.core.type.reflect.GenericType
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.cassandra.configuration.CassandraServerConfiguration
import io.qalipsis.plugins.cassandra.configuration.DriverProfile
import io.qalipsis.plugins.cassandra.poll.CassandraPollStepSpecificationImpl
import io.qalipsis.plugins.cassandra.poll.TieBreaker
import io.qalipsis.plugins.cassandra.save.CassandraSaveStepSpecificationImpl
import io.qalipsis.plugins.cassandra.search.CassandraSearchStepSpecificationImpl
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
 * Verifies the binding of the Cassandra steps written in declarative scenarios.
 */
internal class CassandraBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @Test
    fun `should bind a poll step with all its options`() {
        val step = bind(
            """
            - cassandra.poll:
                connect:
                  servers: [ "db1:9042", "db2:9042" ]
                  keyspace: tracking
                  datacenterProfile: PEER
                  datacenterName: dc1
                query: SELECT * FROM tracker WHERE node = ? AND device = ? ORDER BY event_timestamp ASC
                parameters: [ 42, Car ]
                tieBreaker: { name: event_timestamp, type: timestamp }
                pollDelay: 500ms
                flatten: true
                monitoring: { events: false, meters: true }
            """
        )

        assertThat(step).all {
            transform { it.serversConfig }.isEqualTo(
                CassandraServerConfiguration(listOf("db1:9042", "db2:9042"), "tracking", DriverProfile.PEER, "dc1")
            )
            transform { it.query }.isEqualTo("SELECT * FROM tracker WHERE node = ? AND device = ? ORDER BY event_timestamp ASC")
            transform { it.parameters }.containsExactly(42, "Car")
            transform { it.tieBreakerConfig }.isEqualTo(TieBreaker("event_timestamp", GenericType.INSTANT))
            transform { it.pollPeriod }.isEqualTo(Duration.ofMillis(500))
            transform { it.flattenOutput }.isTrue()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
    }

    @Test
    fun `should complete the poll step with the defaults of the scenario`() {
        val step = bind(
            """
            - cassandra.poll:
                connect: { keyspace: other }
                query: SELECT * FROM tracker WHERE node = ? ORDER BY id DESC
                parameters: [ 42 ]
                tieBreaker: { name: id, type: bigint }
            """,
            scenario = "defaults: { cassandra: { connect: { servers: [ \"db:9042\" ], keyspace: tracking, datacenterName: dc1 }, " +
                    "monitoring: { events: false, meters: false } } }"
        )

        assertThat(step).all {
            transform { it.serversConfig }.isEqualTo(
                CassandraServerConfiguration(listOf("db:9042"), "other", DriverProfile.DEFAULT, "dc1")
            )
            transform { it.tieBreakerConfig }.isEqualTo(TieBreaker("id", GenericType.LONG))
            transform { it.pollPeriod }.isEqualTo(Duration.ofSeconds(10))
            transform { it.flattenOutput }.isFalse()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = false))
        }
    }

    @Test
    fun `should bind a save step with a literal list of rows`() = runTest {
        val step = next<CassandraSaveStepSpecificationImpl<Any?>>(
            """
            - cassandra.save:
                connect: { servers: [ "db:9042" ], keyspace: tracking, datacenterName: dc1 }
                table: "{{ input.table }}"
                columns: [ dummy_node_id, event_timestamp, device_name, event_name ]
                records:
                  - values: [ 42, "{{ toInstant('2020-10-20T12:38:56Z') }}", "{{ input.device }}", Leaving ]
                  - values: [ 43, "{{ toInstant('2020-10-20T12:40:14Z') }}", "{{ context.minionId }}", null ]
                monitoring: { events: true, meters: false }
            """
        )
        val input = mapOf("table" to "tracker", "device" to "Truck #1")

        assertThat(step).all {
            transform { it.serversConfig }.isEqualTo(
                CassandraServerConfiguration(listOf("db:9042"), "tracking", DriverProfile.DEFAULT, "dc1")
            )
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.tableName(context, input)).isEqualTo("tracker")
        assertThat(step.columnsConfig(context, input)).containsExactly("dummy_node_id", "event_timestamp", "device_name", "event_name")
        assertThat(step.rowsFactory(context, input).map { it.args }).containsExactly(
            listOf(42, Instant.parse("2020-10-20T12:38:56Z"), "Truck #1", "Leaving"),
            listOf(43, Instant.parse("2020-10-20T12:40:14Z"), "minion-1", null)
        )
    }

    @Test
    fun `should bind a save step creating a row for each item with the defaults of the scenario`() = runTest {
        val step = next<CassandraSaveStepSpecificationImpl<Any?>>(
            """
            - cassandra.save:
                table: tracker
                columns: [ dummy_node_id, device_name ]
                forEach: input.devices
                record: { values: [ 42, "{{ item }}" ] }
            """,
            scenario = "defaults: { cassandra: { connect: { servers: [ \"db:9042\" ], keyspace: tracking, datacenterName: dc1 } } }"
        )
        val input = mapOf("devices" to listOf("Car #1", "Car #2"))

        assertThat(step.serversConfig).isEqualTo(CassandraServerConfiguration(listOf("db:9042"), "tracking", DriverProfile.DEFAULT, "dc1"))
        assertThat(step.rowsFactory(context, input).map { it.args }).containsExactly(listOf(42, "Car #1"), listOf(42, "Car #2"))
        assertThat(step.rowsFactory(context, mapOf("devices" to emptyList<String>()))).isEmpty()
    }

    @Test
    fun `should refuse a row whose values are not a list when executing the save step`() = runTest {
        val step = next<CassandraSaveStepSpecificationImpl<Any?>>(
            """
            - cassandra.save:
                table: tracker
                columns: [ device_name ]
                records: [ { values: "{{ input }}" } ]
            """
        )

        assertFailure { step.rowsFactory(context, "Car") }.messageContains("The 'values' of a row should be a list")
    }

    @Test
    fun `should bind a search step with the query and parameters as templates`() = runTest {
        val step = next<CassandraSearchStepSpecificationImpl<Any?>>(
            """
            - cassandra.search:
                connect: { servers: [ "db:9042" ], keyspace: tracking, datacenterName: dc1 }
                query: "SELECT * FROM {{ input.table }} WHERE dummy_node_id = ? AND device_name = ?"
                parameters: [ "{{ input.node }}", Car ]
                monitoring: { events: false, meters: true }
            """
        )
        val input = mapOf("table" to "tracker", "node" to 42)

        assertThat(step.monitoringConfig).isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        assertThat(step.queryFactory(context, input)).isEqualTo("SELECT * FROM tracker WHERE dummy_node_id = ? AND device_name = ?")
        assertThat(step.parametersFactory(context, input)).containsExactly(42L, "Car")
    }

    @Test
    fun `should bind a search step without parameters`() = runTest {
        val step = next<CassandraSearchStepSpecificationImpl<Any?>>("- cassandra.search: { query: SELECT * FROM tracker }")

        assertThat(step.parametersFactory(context, Unit)).isEmpty()
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun bind(load: String, scenario: String = ""): CassandraPollStepSpecificationImpl =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single() as CassandraPollStepSpecificationImpl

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

        private const val SAVE = "- returns: { value: 1 }\n- cassandra.save:\n"

        private const val POLL = "- cassandra.poll:\n    query: SELECT * FROM tracker ORDER BY id\n    parameters: [ 1 ]\n"

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(
                "$POLL    tieBreaker: { name: id, type: number }",
                "8:35: The CQL type 'number' is unknown, expected: ascii, bigint, blob, boolean, counter, date, decimal, " +
                        "double, duration, float, inet, int, smallint, text, time, timestamp, timeuuid, tinyint, uuid, varchar, varint"
            ),
            Arguments.of(
                "$POLL    tieBreaker: { name: id, type: int }\n    pollDelay: -1s",
                "9:16: The duration 'pollDelay' should be positive"
            ),
            Arguments.of(
                "$POLL    tieBreaker: { name: id, type: int }\n    connect: { datacenterProfile: REMOTE }",
                "9:35: The value 'REMOTE' is not a valid DriverProfile"
            ),
            Arguments.of(POLL, "6:5: The property 'tieBreaker' is missing"),
            Arguments.of("$SAVE    columns: [ a ]\n    records: [ { values: [ 1 ] } ]", "7:5: The property 'table' is missing"),
            Arguments.of("$SAVE    table: tracker\n    records: [ { values: [ 1 ] } ]", "7:5: The property 'columns' is missing"),
            Arguments.of(
                "$SAVE    table: tracker\n    columns: [ a ]\n    records: [ { values: [ 1 ] } ]\n    forEach: input",
                "10:5: The properties 'records' and 'forEach' cannot be used together"
            ),
            Arguments.of("$SAVE    table: tracker\n    columns: [ a ]\n    forEach: input", "7:5: The property 'record' is missing"),
            Arguments.of("- returns: { value: 1 }\n- cassandra.search: { parameters: [ 1 ] }", "6:21: The property 'query' is missing")
        )
    }
}
