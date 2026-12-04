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

package io.qalipsis.plugins.influxdb

import assertk.assertThat
import assertk.assertions.containsOnly
import com.github.dockerjava.api.model.ExposedPort
import com.github.dockerjava.api.model.PortBinding
import com.github.dockerjava.api.model.Ports
import com.influxdb.client.InfluxDBClientFactory
import io.aerisconsulting.catadioptre.coInvokeInvisible
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.events.Event
import io.qalipsis.api.events.EventLevel
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.api.meters.MeasurementMetric
import io.qalipsis.api.meters.Meter
import io.qalipsis.api.meters.MeterSnapshot
import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.meters.Statistic
import io.qalipsis.plugins.influxdb.events.InfluxDbEventsConfiguration
import io.qalipsis.plugins.influxdb.events.InfluxDbEventsPublisher
import io.qalipsis.plugins.influxdb.meters.InfluxDbMeasurementConfiguration
import io.qalipsis.plugins.influxdb.meters.InfluxdbMeasurementPublisher
import io.qalipsis.test.mockk.relaxedMockk
import java.net.ServerSocket
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.InfluxDBContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

/**
 * Verifies that the publishers authenticated with username and password still write to InfluxDB after its restart,
 * which drops the sessions opened before.
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(120)
internal class InfluxDbPublishersSessionIntegrationTest {

    private val publicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val meterRegistry: CampaignMeterRegistry = relaxedMockk {
        every { timer(any<String>(), any<String>(), any<String>(), any<Map<String, String>>()) } returns relaxedMockk {
            coJustRun { record(any<Duration>()) }
        }
    }

    @AfterAll
    fun tearDown() {
        publicationScope.cancel()
    }

    @Test
    fun `given a session dropped by a restart of InfluxDB when publishing meters then they are saved`() = runBlocking<Unit> {
        val publisher = InfluxdbMeasurementPublisher(
            InfluxDbMeasurementConfiguration().apply {
                url = CONTAINER.url
                userName = USERNAME
                password = PASSWORD
                org = ORGANIZATION
                bucket = BUCKET
            },
            publicationScope
        )
        publisher.init()
        publisher.coInvokeInvisible<Unit>("performPublish", listOf(snapshot("meter-before-restart")))

        restartInfluxDb()
        publisher.coInvokeInvisible<Unit>("performPublish", listOf(snapshot("meter-after-restart")))
        publisher.stop()

        assertThat(measurements("qalipsis.meter-")).containsOnly("qalipsis.meter-before-restart", "qalipsis.meter-after-restart")
    }

    @Test
    fun `given a session dropped by a restart of InfluxDB when publishing events then they are saved`() = runBlocking<Unit> {
        val publisher = InfluxDbEventsPublisher(
            publicationScope,
            publicationScope.coroutineContext,
            InfluxDbEventsConfiguration().apply {
                url = CONTAINER.url
                username = USERNAME
                password = PASSWORD
                org = ORGANIZATION
                bucket = BUCKET
                lingerPeriod = Duration.ofMinutes(10)
            },
            meterRegistry
        )
        publisher.start()
        publisher.coInvokeInvisible<Unit>("performPublish", listOf(event("event-before-restart")))

        restartInfluxDb()
        publisher.coInvokeInvisible<Unit>("performPublish", listOf(event("event-after-restart")))
        publisher.stop()

        assertThat(measurements("event-")).containsOnly("event-before-restart", "event-after-restart")
    }

    private fun snapshot(name: String) = mockk<MeterSnapshot> {
        every { timestamp } returns NOW
        every { meterId } returns Meter.Id(name, MeterType.COUNTER, mapOf("campaign" to "my-campaign"))
        every { measurements } returns listOf(MeasurementMetric(1.0, Statistic.COUNT))
    }

    private fun event(name: String) = Event(name, EventLevel.INFO, value = 1.0, timestamp = NOW)

    /**
     * Restarts the container of InfluxDB, keeping its data and its port, then waits until it is ready.
     */
    private suspend fun restartInfluxDb() {
        CONTAINER.dockerClient.restartContainerCmd(CONTAINER.containerId).exec()
        withTimeout(RESTART_TIMEOUT.toMillis()) {
            while (!isReady()) {
                delay(READINESS_POLL_INTERVAL.toMillis())
            }
        }
    }

    private fun isReady(): Boolean = runCatching {
        InfluxDBClientFactory.create(CONTAINER.url, USERNAME, PASSWORD.toCharArray()).use { it.ping() }
    }.getOrDefault(false)

    /**
     * Lists the measurements starting with [prefix], once the publications are completed.
     */
    private suspend fun measurements(prefix: String): Set<String> {
        delay(QUERY_DELAY.toMillis())
        return InfluxDBClientFactory.create(CONTAINER.url, USERNAME, PASSWORD.toCharArray()).use { client ->
            client.queryApi.query("""from(bucket: "$BUCKET") |> range(start: 0) |> keep(columns: ["_measurement"])""", ORGANIZATION)
                .flatMap { table -> table.records.mapNotNull { it.measurement } }
                .filter { it.startsWith(prefix) }
                .toSet()
        }
    }

    private companion object {

        const val USERNAME = "user"

        const val PASSWORD = "passpasspass"

        const val ORGANIZATION = "theorganization"

        const val BUCKET = "thebucket"

        const val INFLUXDB_PORT = 8086

        val RESTART_TIMEOUT: Duration = Duration.ofSeconds(60)

        val READINESS_POLL_INTERVAL: Duration = Duration.ofMillis(500)

        val QUERY_DELAY: Duration = Duration.ofSeconds(2)

        val NOW: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

        /**
         * Host port bound explicitly, so that it does not change when the container restarts.
         */
        val HOST_PORT = ServerSocket(0).use { it.localPort }

        @Container
        @JvmStatic
        val CONTAINER = InfluxDBContainer<Nothing>(DockerImageName.parse("influxdb:2.8")).apply {
            waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(60)))
            withCreateContainerCmdModifier { cmd ->
                cmd.hostConfig!!
                    .withMemory(512 * 1024.0.pow(2).toLong())
                    .withCpuCount(2)
                    .withPortBindings(PortBinding(Ports.Binding.bindPort(HOST_PORT), ExposedPort(INFLUXDB_PORT)))
            }
            withUsername(USERNAME)
            withPassword(PASSWORD)
            withOrganization(ORGANIZATION)
            withBucket(BUCKET)
        }
    }
}
