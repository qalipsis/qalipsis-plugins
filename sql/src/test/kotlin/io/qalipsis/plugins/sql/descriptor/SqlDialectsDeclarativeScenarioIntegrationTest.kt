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
import io.qalipsis.plugins.sql.dialect.Protocol
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.containers.MSSQLServerContainer
import org.testcontainers.containers.MariaDBContainerProvider
import org.testcontainers.containers.MySQLContainerProvider
import org.testcontainers.oracle.OracleContainer
import org.testcontainers.utility.DockerImageName

/**
 * Runs the same declarative scenario with the drivers of the databases other than PostgreSQL, which
 * [SqlDeclarativeScenarioIntegrationTest] covers.
 */
@Timeout(180)
internal class SqlDialectsDeclarativeScenarioIntegrationTest {

    @Test
    fun `should run the declarative scenario with mysql`() = verifyScenario(Protocol.MYSQL, MySQLContainerProvider().newInstance())

    @Test
    fun `should run the declarative scenario with mariadb`() =
        verifyScenario(Protocol.MARIADB, MariaDBContainerProvider().newInstance("latest"))

    @Test
    fun `should run the declarative scenario with oracle`() =
        verifyScenario(Protocol.ORACLE, OracleContainer("gvenzl/oracle-free:slim-faststart"))

    @Test
    fun `should run the declarative scenario with mssql`() = verifyScenario(
        Protocol.MSSQL,
        MSSQLServerContainer(
            DockerImageName.parse("mcr.microsoft.com/azure-sql-edge:latest")
                .asCompatibleSubstituteFor("mcr.microsoft.com/mssql/server")
        ).acceptLicense(),
        "master"
    )

    private fun verifyScenario(protocol: Protocol, container: JdbcDatabaseContainer<*>, database: String? = null) = container.use { db ->
        // given
        db.start()
        db.createConnection("").use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE dialects (id INT, username VARCHAR(20))")
                statement.execute("INSERT INTO dialects (id, username) VALUES (12, 'alice')")
            }
        }

        // when
        val exitCode = QalipsisTestRunner.withScenarios("yaml-sql-dialects")
            .withConfiguration(
                "sql.protocol=$protocol",
                "sql.port=${db.firstMappedPort}",
                "sql.database=${database ?: db.databaseName}",
                "sql.username=${db.username}",
                "sql.password=${db.password}"
            )
            .execute()

        // then
        assertThat(exitCode).isEqualTo(0)
    }
}
