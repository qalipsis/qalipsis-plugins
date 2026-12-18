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
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.sql.SqlConnection
import io.qalipsis.plugins.sql.dialect.Protocol
import io.qalipsis.plugins.sql.poll.SqlPollStepSpecificationImpl
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

/**
 * Verifies the binding of the SQL steps written in declarative scenarios.
 */
internal class SqlBindersTest {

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

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun bind(load: String, scenario: String = ""): SqlPollStepSpecificationImpl =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single() as SqlPollStepSpecificationImpl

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

        private const val POLL = "- sql.poll:\n    query: select * from orders order by id\n"

        @JvmStatic
        fun errors() = listOf(
            Arguments.of("$POLL    pollDelay: 1s\n    protocol: DB2", "8:15: The value 'DB2' is not a valid Protocol"),
            Arguments.of("$POLL    pollDelay: 0s", "7:16: The duration 'pollDelay' should be positive"),
            Arguments.of("$POLL    pollDelay: 1s\n    connection: { port: 0 }", "8:25: The value of 'port' should be at least 1"),
            Arguments.of("$POLL    pollDelay: 1s\n    parameters: OPEN", "8:17: A list is expected, but was 'OPEN'"),
            Arguments.of(POLL, "6:5: The property 'pollDelay' is missing")
        )
    }
}
