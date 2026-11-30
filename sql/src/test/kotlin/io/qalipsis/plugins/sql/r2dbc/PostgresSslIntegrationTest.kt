/*
 * QALIPSIS
 * Copyright (C) 2026 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.sql.r2dbc

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.rootCause
import io.qalipsis.plugins.sql.SqlConnection
import io.qalipsis.plugins.sql.dialect.DialectConfigurations
import io.r2dbc.pool.ConnectionPool
import java.security.cert.CertPathBuilderException
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

/**
 * Verifies the TLS and the driver options of the connections to PostgreSQL.
 */
@Testcontainers
internal class PostgresSslIntegrationTest {

    @Test
    internal fun `given ssl and the mode require when connecting then the connection is encrypted with the application name`() =
        runBlocking {
            val connection = connection(ssl = true, options = mapOf("sslMode" to "require"), applicationName = "my-scenario")

            val session = withPool(connection) { it.executePreparedQuery(SESSION_QUERY, emptyList()).single() }

            assertThat(session["ssl"]).isEqualTo(true)
            assertThat(session["application_name"]).isEqualTo("my-scenario")
        }

    @Test
    internal fun `given ssl only when the certificate of the server is not trusted then the connection fails`(): Unit = runBlocking {
        val connection = connection(ssl = true)

        assertFailure { withPool(connection) { it.executePreparedQuery(SESSION_QUERY, emptyList()) } }
            .rootCause().isInstanceOf(CertPathBuilderException::class)
    }

    @Test
    internal fun `given no ssl when connecting then the connection is not encrypted`() = runBlocking {
        val connection = connection(ssl = false)

        val session = withPool(connection) { it.executePreparedQuery(SESSION_QUERY, emptyList()).single() }

        assertThat(session["ssl"]).isEqualTo(false)
    }

    private fun connection(ssl: Boolean, options: Map<String, String> = emptyMap(), applicationName: String? = null) =
        SqlConnection(
            host = db.host,
            port = db.firstMappedPort,
            username = db.username,
            password = db.password,
            database = db.databaseName,
            applicationName = applicationName,
            ssl = ssl,
            options = options,
        )

    private suspend fun <T> withPool(connection: SqlConnection, block: suspend (ConnectionPool) -> T): T {
        val pool = DialectConfigurations.POSTGRESQL.createConnectionPool(connection)
        return try {
            block(pool)
        } finally {
            pool.disposeLater().awaitFirstOrNull()
        }
    }

    private companion object {

        const val SESSION_QUERY =
            "select ssl, current_setting('application_name') as application_name from pg_stat_ssl where pid = pg_backend_pid()"

        /**
         * The Debian images of PostgreSQL contain the self-signed certificate of the package ssl-cert, which no trust
         * store accepts.
         */
        @Container
        @JvmStatic
        val db = PostgreSQLContainer(DockerImageName.parse("postgres:16")).withCommand(
            "postgres",
            "-c", "ssl=on",
            "-c", "ssl_cert_file=/etc/ssl/certs/ssl-cert-snakeoil.pem",
            "-c", "ssl_key_file=/etc/ssl/private/ssl-cert-snakeoil.key",
        )
    }
}
