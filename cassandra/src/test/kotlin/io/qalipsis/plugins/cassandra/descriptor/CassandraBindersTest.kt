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
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.datastax.oss.driver.api.core.type.reflect.GenericType
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.cassandra.configuration.CassandraServerConfiguration
import io.qalipsis.plugins.cassandra.configuration.DriverProfile
import io.qalipsis.plugins.cassandra.poll.CassandraPollStepSpecificationImpl
import io.qalipsis.plugins.cassandra.poll.TieBreaker
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

/**
 * Verifies the binding of the Cassandra steps written in declarative scenarios.
 */
internal class CassandraBindersTest {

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

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun bind(load: String, scenario: String = ""): CassandraPollStepSpecificationImpl =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single() as CassandraPollStepSpecificationImpl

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
            Arguments.of(POLL, "6:5: The property 'tieBreaker' is missing")
        )
    }
}
