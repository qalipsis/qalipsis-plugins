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


package io.qalipsis.plugins.image

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import com.sun.net.httpserver.HttpServer
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.KafkaContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.pow

/**
 * Verifies that the events, the meters and the reports of a campaign are published by the plugins, with the libraries of
 * the image or with its native executable: contrary to the steps, the publishers are only created by the runtime.
 */
@Testcontainers(parallel = true)
internal class MonitoringDeclarativeScenarioIntegrationTest {

    @Test
    @Timeout(60)
    internal fun `given kafka when running a campaign then the compressed events and meters are published`() {
        // when
        val exitCode = run(
            "events.export.kafka.enabled=true",
            "events.export.kafka.bootstrap=${kafka.bootstrapServers}",
            "events.export.kafka.configuration.compression.type=zstd",
            "meters.export.kafka.enabled=true",
            "meters.export.kafka.bootstrap=${kafka.bootstrapServers}",
            "meters.export.kafka.configuration.compression.type=snappy",
            // Has to be longer than the default timeout of the requests.
            "meters.export.kafka.configuration.delivery.timeout.ms=60000"
        )

        // then
        assertThat(exitCode).isEqualTo(0)
        listOf("qalipsis-events", "qalipsis-meters").forEach { topic ->
            val offsets = kafka.execute("kafka-get-offsets", "--bootstrap-server", "localhost:9092", "--topic", topic)
            assertThat(offsets.trim().substringAfterLast(':').toInt(), topic).isGreaterThan(0)
        }
    }

    @Test
    @Timeout(60)
    internal fun `given elasticsearch when running a campaign then the events and meters are published`() {
        // given
        val url = elasticsearch.url(ELASTICSEARCH_PORT)

        // when
        val exitCode = run(
            "events.export.elasticsearch.enabled=true",
            "events.export.elasticsearch.urls=$url",
            "meters.export.elasticsearch.enabled=true",
            "meters.export.elasticsearch.urls=$url"
        )

        // then
        assertThat(exitCode).isEqualTo(0)
        get("$url/_refresh")
        listOf("qalipsis-events", "qalipsis-meters").forEach { index ->
            val count = COUNT_REGEX.find(get("$url/$index-*/_count"))!!.groupValues[1]
            assertThat(count.toInt(), index).isGreaterThan(0)
        }
    }

    @Test
    @Timeout(60)
    internal fun `given influxdb when running a campaign then the events and meters are published`() {
        // given
        val settings = mapOf(
            "enabled" to "true", "url" to influxDb.url(INFLUXDB_PORT), "username" to USER, "password" to PASSWORD,
            "org" to ORGANIZATION
        )
        influxDb.execute("influx", "bucket", "create", "--name", "the-meters", "--org", ORGANIZATION)

        // when
        val exitCode = run(
            *settings.map { (key, value) -> "events.export.influxdb.$key=$value" }.toTypedArray(),
            "events.export.influxdb.bucket=the-events",
            *settings.map { (key, value) -> "meters.export.influxdb.$key=$value" }.toTypedArray(),
            "meters.export.influxdb.user-name=$USER",
            "meters.export.influxdb.bucket=the-meters"
        )

        // then
        assertThat(exitCode).isEqualTo(0)
        listOf("the-events", "the-meters").forEach { bucket ->
            val query = """from(bucket: "$bucket") |> range(start: -1h) |> limit(n: 1)"""
            assertThat(influxDb.execute("influx", "query", "--org", ORGANIZATION, query), bucket).contains("campaign")
        }
    }

    @Test
    @Timeout(60)
    internal fun `given graphite when running a campaign then the events and meters are published`() {
        // given
        val settings = mapOf("enabled" to "true", "host" to graphite.host, "port" to "${graphite.getMappedPort(PICKLE_PORT)}")

        // when
        val exitCode = run(
            *settings.map { (key, value) -> "events.export.graphite.$key=$value" }.toTypedArray(),
            "events.export.graphite.prefix=the-events.",
            *settings.map { (key, value) -> "meters.export.graphite.$key=$value" }.toTypedArray(),
            "meters.export.graphite.prefix=the-meters."
        )

        // then
        assertThat(exitCode).isEqualTo(0)
        listOf("the-events", "the-meters").forEach { prefix ->
            // The series are ingested asynchronously, and the database of Graphite can be locked in the meantime.
            awaitUntil { prefix in get("${graphite.url(HTTP_PORT)}/tags/findSeries?expr=name=~$prefix.*") }
        }
    }

    @Test
    @Timeout(60)
    internal fun `given timescaledb when running a campaign then the events and meters are published`() {
        // given
        val settings = mapOf(
            "enabled" to "true", "host" to timescaleDb.host, "port" to "${timescaleDb.getMappedPort(POSTGRESQL_PORT)}",
            "database" to DATABASE, "username" to USER, "password" to PASSWORD
        )
        listOf("events", "meters").forEach { schema ->
            timescaleDb.execute("psql", "-U", USER, "-d", DATABASE, "-c", "CREATE SCHEMA IF NOT EXISTS $schema")
        }

        // when
        val exitCode = run(
            *settings.map { (key, value) -> "events.export.timescaledb.$key=$value" }.toTypedArray(),
            *settings.map { (key, value) -> "meters.export.timescaledb.$key=$value" }.toTypedArray()
        )

        // then
        assertThat(exitCode).isEqualTo(0)
        listOf("events.events", "meters.meters").forEach { table ->
            val count = timescaleDb.execute("psql", "-U", USER, "-d", DATABASE, "-tAc", "SELECT count(*) FROM $table")
            assertThat(count.trim().toInt(), table).isGreaterThan(0)
        }
    }

    @Test
    @Timeout(60)
    internal fun `given a mail server when running a campaign then the report is sent`() {
        // when
        val exitCode = run(
            "report.export.mail.enabled=true",
            "report.export.mail.host=${mailServer.host}",
            "report.export.mail.port=${mailServer.getMappedPort(SMTP_PORT)}",
            "report.export.mail.username=the-user@example.com",
            "report.export.mail.password=$PASSWORD",
            "report.export.mail.to=the-recipient@example.com",
            "report.export.html.folder=build"
        )

        // then
        assertThat(exitCode).isEqualTo(0)
        assertThat(get("${mailServer.url(HTTP_PORT)}/email")).contains("the-recipient@example.com")
    }

    @Test
    @Timeout(60)
    internal fun `given a slack server when running a campaign then the report is sent`() {
        // given
        val messages = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/chat.postMessage") { exchange ->
            messages += exchange.requestBody.readBytes().decodeToString()
            val response = """{"ok":true,"channel":"the-channel","ts":"1.1","message":{"type":"message"}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()

        // when
        val exitCode = try {
            run(
                "report.export.slack.enabled=true",
                "report.export.slack.url=http://localhost:${server.address.port}/api/chat.postMessage",
                "report.export.slack.token=the-token",
                "report.export.slack.channel=the-channel"
            )
        } finally {
            server.stop(0)
        }

        // then
        assertThat(exitCode).isEqualTo(0)
        assertThat(messages.single()).contains("image-monitoring")
    }

    private fun run(vararg configuration: String) = QalipsisTestRunner.withScenarios("image-monitoring")
        .withConfiguration(*configuration)
        .execute()

    /**
     * Blocks until the condition is met, in the limits of the timeout of the test.
     */
    private fun awaitUntil(condition: () -> Boolean) {
        while (!condition()) {
            Thread.sleep(RETRY_DELAY)
        }
    }

    private fun get(url: String): String = httpClient.send(
        HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()
    ).body()

    private fun GenericContainer<*>.url(port: Int) = "http://$host:${getMappedPort(port)}"

    private fun GenericContainer<*>.execute(vararg command: String): String = execInContainer(*command).let {
        check(it.exitCode == 0) { it.stderr }
        it.stdout
    }

    private companion object {

        const val USER = "the-user"

        const val PASSWORD = "the-password"

        const val ORGANIZATION = "the-organization"

        const val DATABASE = "the-database"

        const val ELASTICSEARCH_PORT = 9200

        const val INFLUXDB_PORT = 8086

        const val PICKLE_PORT = 2004

        const val POSTGRESQL_PORT = 5432

        const val HTTP_PORT = 80

        const val SMTP_PORT = 25

        const val RETRY_DELAY = 500L

        val COUNT_REGEX = Regex("\"count\":(\\d+)")

        val httpClient: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

        @Container
        @JvmStatic
        val kafka = KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.0")).apply {
            limitMemory(768)
            withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m")
        }

        @Container
        @JvmStatic
        val elasticsearch = container("docker.elastic.co/elasticsearch/elasticsearch:8.18.3", 1024, ELASTICSEARCH_PORT).apply {
            withEnv("ES_JAVA_OPTS", "-Xms256m -Xmx256m")
            withEnv("discovery.type", "single-node")
            withEnv("xpack.security.enabled", "false")
            waitingFor(Wait.forHttp("/_cluster/health?wait_for_status=yellow"))
        }

        @Container
        @JvmStatic
        val influxDb = container("influxdb:2.8", 512, INFLUXDB_PORT).apply {
            withEnv("DOCKER_INFLUXDB_INIT_MODE", "setup")
            withEnv("DOCKER_INFLUXDB_INIT_USERNAME", USER)
            withEnv("DOCKER_INFLUXDB_INIT_PASSWORD", PASSWORD)
            withEnv("DOCKER_INFLUXDB_INIT_ORG", ORGANIZATION)
            withEnv("DOCKER_INFLUXDB_INIT_BUCKET", "the-events")
            waitingFor(Wait.forHttp("/ping").forStatusCode(204))
        }

        @Container
        @JvmStatic
        val graphite = container("graphiteapp/graphite-statsd:latest", 512, HTTP_PORT, PICKLE_PORT).apply {
            // Does not limit the number of series created per minute.
            withCopyFileToContainer(
                MountableFile.forHostPath("../graphite/src/test/resources/carbon.conf"), "/opt/graphite/conf/carbon.conf"
            )
            waitingFor(Wait.forHttp("/render").forPort(HTTP_PORT))
        }

        @Container
        @JvmStatic
        val timescaleDb = container("timescale/timescaledb:latest-pg16", 512, POSTGRESQL_PORT).apply {
            withEnv("POSTGRES_USER", USER)
            withEnv("POSTGRES_PASSWORD", PASSWORD)
            withEnv("POSTGRES_DB", DATABASE)
            // The server is restarted once the database is initialized.
            waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2))
        }

        @Container
        @JvmStatic
        val mailServer = container("djfarrelly/maildev", 256, HTTP_PORT, SMTP_PORT)

        fun container(image: String, memoryMb: Int, vararg ports: Int) = GenericContainer<Nothing>(DockerImageName.parse(image)).apply {
            limitMemory(memoryMb)
            withExposedPorts(*ports.toTypedArray())
        }

        fun GenericContainer<*>.limitMemory(megabytes: Int) {
            withCreateContainerCmdModifier { it.hostConfig!!.withMemory(megabytes * 1024.0.pow(2).toLong()).withCpuCount(2) }
        }
    }
}
