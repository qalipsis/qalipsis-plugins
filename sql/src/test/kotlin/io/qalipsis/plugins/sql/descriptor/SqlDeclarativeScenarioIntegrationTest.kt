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

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import io.qalipsis.plugins.sql.SqlConnection
import io.qalipsis.plugins.sql.dialect.DialectConfigurations
import io.qalipsis.plugins.sql.poll.AbstractSqlIntegrationTest
import io.qalipsis.runtime.test.QalipsisTestRunner
import io.qalipsis.test.io.readResource
import io.qalipsis.test.io.readResourceLines
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.PostgreSQLContainerProvider
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios and
 * integration tests of the plugin.
 */
@Testcontainers
internal class SqlDeclarativeScenarioIntegrationTest : AbstractSqlIntegrationTest(
    DialectConfigurations.POSTGRESQL, {
        DialectConfigurations.POSTGRESQL.createConnectionPool(
            SqlConnection(
                host = "localhost",
                port = db.firstMappedPort,
                username = db.username,
                password = db.password,
                database = db.databaseName
            )
        )
    }
) {

    @BeforeEach
    override fun setUp() {
        super.setUp()
        runBlocking {
            sendQuery(readResource("$SCRIPTS/create-table-buildingentries.sql").trim())
            execute(readResourceLines("$SCRIPTS/populate-table-buildingentries.sql"))
        }
    }

    @AfterEach
    fun tearDown(): Unit = runBlocking { sendQuery(readResource("$SCRIPTS/drop-table-buildingentries.sql").trim()) }

    @Test
    @Timeout(40)
    fun `should run the declarative poll scenario`() {
        val exitCode = run()

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should fail when the verification of the joined records fails`() {
        // The entries are joined with themselves, so that the durations of the stays are zero.
        val exitCode = run("sql.exit.action=IN")

        assertThat(exitCode).isNotEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should run the declarative save and search scenario`() {
        val exitCode = run(scenario = "yaml-sql-save-search")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should fail when the verification of the searched records fails`() {
        // Only 4 entries of users not enabled exist once the save is done.
        val exitCode = run("sql.search.count=5", scenario = "yaml-sql-save-search")

        assertThat(exitCode).isNotEqualTo(0)
    }

    private fun run(vararg configuration: String, scenario: String = "yaml-sql-poll") = QalipsisTestRunner.withScenarios(scenario)
        .withConfiguration(
            "sql.port=${db.firstMappedPort}",
            "sql.database=${db.databaseName}",
            "sql.username=${db.username}",
            "sql.password=${db.password}",
            *configuration
        )
        .execute()

    companion object {

        private const val SCRIPTS = "schemas/pgsql"

        @Container
        @JvmStatic
        private val db = PostgreSQLContainerProvider().newInstance()
    }
}
