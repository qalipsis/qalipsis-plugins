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

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import io.qalipsis.plugins.cassandra.AbstractCassandraIntegrationTest
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.CassandraContainer

/**
 * Runs the declarative scenarios of the folder `scenarios`, which poll the same data as the Kotlin poll step in
 * [io.qalipsis.plugins.cassandra.poll.CassandraIterativeReaderIntegrationTest].
 */
internal class CassandraDeclarativeScenarioIntegrationTest : AbstractCassandraIntegrationTest() {

    @BeforeEach
    fun setUpEach() {
        session = sessionBuilder.build()
        executeScript("input/batch0.cql")
    }

    @AfterEach
    fun tearDownEach() {
        session.execute("TRUNCATE TRACKER")
        tearDown()
    }

    @Test
    @Timeout(40)
    fun `should poll the records in batches`() {
        val exitCode = run("yaml-cassandra-poll-batch")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should poll the records one by one with the defaults of the scenario`() {
        val exitCode = run("yaml-cassandra-poll-flatten")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should fail when the verification of the polled records fails`() {
        // The table only contains 11 records.
        val exitCode = run("yaml-cassandra-poll-batch", "cassandra.records.count=12")

        assertThat(exitCode).isNotEqualTo(0)
    }

    private fun run(scenario: String, vararg configuration: String) = QalipsisTestRunner.withScenarios(scenario)
        .withConfiguration("cassandra.port=${CONTAINER.getMappedPort(CassandraContainer.CQL_PORT)}", *configuration)
        .execute()
}
