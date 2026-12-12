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

package io.qalipsis.plugins.graphite.monitoring.provider

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsOnly
import assertk.assertions.each
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isCloseTo
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.key
import assertk.assertions.prop
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.events.Event
import io.qalipsis.api.events.EventLevel
import io.qalipsis.api.events.EventTag
import io.qalipsis.api.meters.DistributionMeasurementMetric
import io.qalipsis.api.meters.Measurement
import io.qalipsis.api.meters.MeasurementMetric
import io.qalipsis.api.meters.Meter
import io.qalipsis.api.meters.MeterSnapshot
import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.meters.Statistic
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.query.Page
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.api.report.TimeSeriesAggregationResult
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.api.report.TimeSeriesRecord
import io.qalipsis.api.report.TimeSeriesValues
import io.qalipsis.plugins.graphite.Constants
import io.qalipsis.plugins.graphite.GraphiteProtocol
import io.qalipsis.plugins.graphite.monitoring.events.GraphiteEventsConfiguration
import io.qalipsis.plugins.graphite.monitoring.events.GraphiteEventsPublisher
import io.qalipsis.plugins.graphite.monitoring.meters.GraphiteMeasurementConfiguration
import io.qalipsis.plugins.graphite.monitoring.meters.GraphiteMeasurementPublisher
import io.qalipsis.test.coroutines.TestDispatcherProvider
import java.math.BigDecimal
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.awaitility.kotlin.await
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.RegisterExtension
import org.testcontainers.containers.BindMode
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.HttpWaitStrategy
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

/**
 * Tests the read path against the data written in Graphite by [GraphiteEventsPublisher] and
 * [GraphiteMeasurementPublisher].
 */
@Testcontainers
internal class GraphiteTimeSeriesDataProviderIntegrationTest {

    @JvmField
    @RegisterExtension
    val testDispatcherProvider = TestDispatcherProvider()

    /**
     * Start of the data, aligned on the minute so that the buckets of 10 seconds are predictable.
     */
    private val base = Instant.now().minus(Duration.ofMinutes(10)).truncatedTo(ChronoUnit.MINUTES)

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var eventsClient: GraphiteHttpApiClient

    private lateinit var metersClient: GraphiteHttpApiClient

    private lateinit var eventDataProvider: GraphiteEventDataProvider

    private lateinit var meterDataProvider: GraphiteMeterDataProvider

    private lateinit var timeSeriesDataProvider: GraphiteTimeSeriesDataProvider

    @BeforeAll
    fun prepare() = testDispatcherProvider.run {
        publishEvents()
        publishMeters()
        awaitAllPoints()

        val url = "http://localhost:${CONTAINER.getMappedPort(Constants.HTTP_PORT)}"
        val eventsConfiguration = mockk<GraphiteEventDataProviderConfiguration> {
            every { this@mockk.url } returns url
            every { prefix } returns PREFIX
            every { queryTimeout } returns QUERY_TIMEOUT
        }
        val metersConfiguration = mockk<GraphiteMeterDataProviderConfiguration> {
            every { this@mockk.url } returns url
            every { prefix } returns PREFIX
            every { queryTimeout } returns QUERY_TIMEOUT
            every { campaignMetersLookback } returns Duration.ofHours(1)
        }
        eventsClient = GraphiteHttpApiClient(url, null, null, HttpClient(CIO))
        metersClient = GraphiteHttpApiClient(url, null, null, HttpClient(CIO))
        eventDataProvider = GraphiteEventDataProvider(eventsClient, eventsConfiguration)
        meterDataProvider = GraphiteMeterDataProvider(metersClient, metersConfiguration)
        timeSeriesDataProvider =
            GraphiteTimeSeriesDataProvider(eventsClient, metersClient, eventsConfiguration, metersConfiguration, ioScope)
    }

    @AfterAll
    fun close() {
        eventsClient.close()
        metersClient.close()
    }

    private suspend fun publishEvents() {
        val configuration = object : GraphiteEventsConfiguration {
            override val minLevel = EventLevel.TRACE
            override val host = "localhost"
            override val port = CONTAINER.getMappedPort(Constants.GRAPHITE_PLAINTEXT_PORT)
            override val protocol = GraphiteProtocol.PLAINTEXT
            override val batchSize = 100
            override val maxPendingEvents = 100_000
            override val lingerPeriod: Duration = Duration.ofSeconds(1)
            override val publishers = 1
            override val prefix = PREFIX
        }
        val publisher = GraphiteEventsPublisher(ioScope, configuration)
        publisher.start()
        publisher.publish(buildEvents())
        publisher.stop()
    }

    /**
     * Events of the tenant 1: 20 numeric events in Camp-1 over 2 minions, 3 textual events in Camp-1 and
     * 5 numeric events in camp-2; 2 events in the tenant 2; 1 event in the tenant 3 with tags that Graphite refuses
     * as is (an empty value, a separator of tags, a leading tilde).
     */
    private fun buildEvents(): List<Event> {
        fun tags(tenant: String, campaign: String, vararg others: Pair<String, String>) =
            listOf(EventTag("tenant", tenant), EventTag("campaign", campaign)) + others.map { EventTag(it.first, it.second) }

        return (0..19).map { index ->
            Event(
                "http-request", EventLevel.INFO,
                tags(TENANT_1, CAMPAIGN_1, "scenario" to "Scenario 1", "minion" to "m${index % 2}", "step" to "step-1"),
                index + 1, base.plusSeconds(index.toLong())
            )
        } + (0..2).map { index ->
            Event("other-event", EventLevel.WARN, tags(TENANT_1, CAMPAIGN_1), "a text", base.plusSeconds(index.toLong()))
        } + (0..4).map { index ->
            Event(
                "http-request", EventLevel.INFO, tags(TENANT_1, CAMPAIGN_2, "minion" to "m0"), 100 + index,
                base.plusSeconds(index.toLong())
            )
        } + (0..1).map { index ->
            Event("tenant2-event", EventLevel.INFO, tags(TENANT_2, CAMPAIGN_3), 1, base.plusSeconds(index.toLong()))
        } + Event(
            "special-event", EventLevel.INFO, tags(TENANT_3, CAMPAIGN_3, "kind" to "~Tilde;Semi", "step" to ""), 3, base
        )
    }

    private suspend fun publishMeters() {
        val configuration = object : GraphiteMeasurementConfiguration {
            override val host = "localhost"
            override val port = CONTAINER.getMappedPort(Constants.GRAPHITE_PLAINTEXT_PORT)
            override val protocol = GraphiteProtocol.PLAINTEXT
            override val publishers = 1
            override val batchSize = 100
            override val prefix = PREFIX
        }
        val publisher = GraphiteMeasurementPublisher(configuration)
        publisher.init()
        publisher.publish(buildMeters())
        publisher.stop()
    }

    /**
     * Meters of the tenant 1 in Camp-1: a timer with 2 periodic snapshots and its campaign summary, a counter
     * of a scenario; a counter of the tenant 2; the campaign summaries of a scenario and of a step of the tenant 4,
     * whose names are altered by the sanitization.
     */
    private fun buildMeters(): List<MeterSnapshot> {
        val timerTags = mapOf("tenant" to TENANT_1, "campaign" to CAMPAIGN_1)
        fun timerMeasurements(factor: Double) = listOf(
            MeasurementMetric(10 * factor, Statistic.COUNT),
            MeasurementMetric(1000 * factor, Statistic.TOTAL_TIME),
            MeasurementMetric(100.0, Statistic.MEAN),
            MeasurementMetric(200 * factor, Statistic.MAX),
            DistributionMeasurementMetric(190 * factor, Statistic.PERCENTILE, 99.0)
        )
        return listOf(
            Snapshot("step-timer", MeterType.TIMER, timerTags + ("scope" to "period"), base.plusSeconds(10), timerMeasurements(1.0)),
            Snapshot("step-timer", MeterType.TIMER, timerTags + ("scope" to "period"), base.plusSeconds(20), timerMeasurements(2.0)),
            Snapshot("step-timer", MeterType.TIMER, timerTags + ("scope" to "campaign"), base.plusSeconds(30), timerMeasurements(3.0)),
            Snapshot(
                "requests", MeterType.COUNTER, timerTags + mapOf("scope" to "period", "scenario" to "scenario-1"),
                base.plusSeconds(10), listOf(MeasurementMetric(7.0, Statistic.COUNT))
            ),
            Snapshot(
                "step-timer", MeterType.COUNTER, mapOf("tenant" to TENANT_2, "campaign" to CAMPAIGN_3, "scope" to "campaign"),
                base.plusSeconds(30), listOf(MeasurementMetric(3.0, Statistic.COUNT))
            ),
            Snapshot(
                "scenario-counter", MeterType.COUNTER, scenarioTags, base.plusSeconds(30),
                listOf(MeasurementMetric(4.0, Statistic.COUNT))
            ),
            Snapshot(
                "step-counter", MeterType.COUNTER, scenarioTags + ("step" to STEP_4), base.plusSeconds(30),
                listOf(MeasurementMetric(5.0, Statistic.COUNT))
            )
        )
    }

    private val scenarioTags =
        mapOf("tenant" to TENANT_4, "campaign" to CAMPAIGN_4, "scope" to "campaign", "scenario" to SCENARIO_4)

    /**
     * Waits until Graphite created all the series and stored all the points, which is asynchronous.
     */
    private fun awaitAllPoints() {
        val httpClient = java.net.http.HttpClient.newHttpClient()
        val target = URLEncoder.encode("seriesByTag('name=~^qalipsis\\.')", Charsets.UTF_8)
        val request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:${CONTAINER.getMappedPort(Constants.HTTP_PORT)}/render?target=$target&from=-1h&format=json&noNullPoints=true"))
            .timeout(Duration.ofSeconds(5))
            .GET().build()
        await.atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500))
            .ignoreException(HttpTimeoutException::class.java)
            .until {
                val series = objectMapper.readValue<List<GraphiteRenderedSeries>>(
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString()).body()
                )
                series.size == EXPECTED_SERIES && series.sumOf { it.points().size } == EXPECTED_POINTS
            }
    }

    @Test
    @Timeout(20)
    fun `should search the names of the events and meters of the tenant`() = testDispatcherProvider.run {
        assertThat(eventDataProvider.searchNames(TENANT_1, null, emptyList(), 10).toList())
            .containsExactly("http-request", "other-event")
        assertThat(eventDataProvider.searchNames(TENANT_1, CAMPAIGN_2, emptyList(), 10).toList())
            .containsExactly("http-request")
        assertThat(eventDataProvider.searchNames(TENANT_1, null, listOf("OTHER*"), 10).toList())
            .containsExactly("other-event")
        assertThat(eventDataProvider.searchNames(TENANT_2, null, emptyList(), 10).toList())
            .containsExactly("tenant2-event")
        assertThat(meterDataProvider.searchNames(TENANT_1, null, emptyList(), 10).toList())
            .containsExactly("requests", "step-timer")
    }

    @Test
    @Timeout(20)
    fun `should search the tags and values without the hidden tags`() = testDispatcherProvider.run {
        assertThat(eventDataProvider.searchTagsAndValues(TENANT_1, "http-request", emptyList(), 10))
            .isEqualTo(mapOf("step" to listOf("step-1")))
        assertThat(eventDataProvider.searchTagsAndValues(TENANT_1, null, listOf("none*"), 10)).isEmpty()
        assertThat(meterDataProvider.searchTagsAndValues(TENANT_1, null, emptyList(), 10))
            .isEqualTo(mapOf("scope" to listOf("campaign", "period")))
    }

    @Test
    @Timeout(20)
    fun `should list the fields of the meters discovered in Graphite`() = testDispatcherProvider.run {
        assertThat(meterDataProvider.listFields(TENANT_1, "step-timer").toList()).containsExactly(
            DataField("count", DataFieldType.NUMBER),
            DataField("max", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("mean", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("sum", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("percentile_99.0", DataFieldType.NUMBER, "MICROSECONDS")
        )
        assertThat(meterDataProvider.listFields(TENANT_1, "requests").toList())
            .containsExactly(DataField("count", DataFieldType.NUMBER))
        assertThat(meterDataProvider.listFields(TENANT_1, "unknown-meter").toList())
            .isEqualTo(GraphiteMeterQueryGenerator.FIELDS)
    }

    @Test
    @Timeout(30)
    fun `should aggregate the events by campaign and time-bucket`() = testDispatcherProvider.run {
        val queries = mapOf(
            "count" to eventQuery(QueryAggregationOperator.COUNT, null),
            "average" to eventQuery(QueryAggregationOperator.AVERAGE, "number"),
            "p99" to eventQuery(QueryAggregationOperator.PERCENTILE_99, "number"),
            "max-above-15" to eventQuery(
                QueryAggregationOperator.MAX, "number", QueryClause("number", QueryClauseOperator.IS_LOWER_THAN, "15")
            ),
            "invalid" to "{}"
        )

        val results = timeSeriesDataProvider.executeAggregations(queries, aggregationContext(setOf(CAMPAIGN_1, CAMPAIGN_2)))

        assertThat(results.keys).containsOnly("count", "average", "p99", "max-above-15")
        assertThat(results).key("count").isEqualTo(
            TimeSeriesValues(listOf(result(CAMPAIGN_1, 0, 0, 10), result(CAMPAIGN_1, 10, 10, 10), result(CAMPAIGN_2, 0, 0, 5)))
        )
        assertThat(results).key("average").prop(TimeSeriesValues::values).transform { values -> values.map { it.value?.toDouble() } }
            .containsExactly(5.5, 15.5, 102.0)
        assertThat(results).key("p99").prop(TimeSeriesValues::values).all {
            hasSize(3)
            index(0).prop(TimeSeriesAggregationResult::value).isNotNull().transform { it.toDouble() }.isCloseTo(9.91, 1e-6)
        }
        assertThat(results).key("max-above-15").prop(TimeSeriesValues::values).transform { values -> values.map { it.value?.toDouble() } }
            .containsExactly(10.0, 14.0)
    }

    @Test
    @Timeout(20)
    fun `should exclude the series without the tag from a negated filter`() = testDispatcherProvider.run {
        val queries = QueryClauseOperator.values()
            .filter { it in setOf(QueryClauseOperator.IS_NOT, QueryClauseOperator.IS_NOT_IN, QueryClauseOperator.IS_NOT_LIKE) }
            .associate { operator ->
                operator.name to eventQuery(QueryAggregationOperator.COUNT, null, QueryClause("tag.step", operator, "other"))
            }

        val results = timeSeriesDataProvider.executeAggregations(queries, aggregationContext(setOf(CAMPAIGN_1, CAMPAIGN_2)))

        // Only the events of Camp-1 have the tag step.
        assertThat(results.keys).hasSize(3)
        results.values.forEach { values ->
            assertThat(values).isEqualTo(TimeSeriesValues(listOf(result(CAMPAIGN_1, 0, 0, 10), result(CAMPAIGN_1, 10, 10, 10))))
        }
    }

    @Test
    @Timeout(20)
    fun `should read the events whose tags were sanitized for Graphite`() = testDispatcherProvider.run {
        assertThat(eventDataProvider.searchTagsAndValues(TENANT_3, "special-event", emptyList(), 10))
            .isEqualTo(mapOf("kind" to listOf("_tilde_semi")))

        val query = eventDataProvider.createQuery(
            TENANT_3, QueryDescription(
                QueryClause("name", QueryClauseOperator.IS, "special-event"),
                QueryClause("tag.kind", QueryClauseOperator.IS, "~Tilde;Semi")
            )
        )
        val results = timeSeriesDataProvider.executeAggregations(
            mapOf("count" to query), aggregationContext(setOf(CAMPAIGN_3), tenant = TENANT_3)
        )

        assertThat(results).key("count").isEqualTo(TimeSeriesValues(listOf(result(CAMPAIGN_3, 0, 0, 1))))
    }

    @Test
    @Timeout(20)
    fun `should not aggregate the events of another tenant`() = testDispatcherProvider.run {
        val results = timeSeriesDataProvider.executeAggregations(
            mapOf("count" to eventDataProvider.createQuery(TENANT_1, QueryDescription())),
            aggregationContext(setOf(CAMPAIGN_1, CAMPAIGN_3), tenant = TENANT_2)
        )

        assertThat(results).key("count").prop(TimeSeriesValues::values).all {
            containsExactly(result(CAMPAIGN_3, 0, 0, 2))
        }
    }

    @Test
    @Timeout(20)
    fun `should return the points of the meters with the campaign summary`() = testDispatcherProvider.run {
        val query = meterDataProvider.createQuery(
            TENANT_1, QueryDescription("max", QueryClause("name", QueryClauseOperator.IS, "step-timer"))
        )

        val results = timeSeriesDataProvider.executeAggregations(mapOf("max" to query), aggregationContext(setOf(CAMPAIGN_1)))

        assertThat(results).key("max").all {
            prop(TimeSeriesValues::values).containsExactly(result(CAMPAIGN_1, 10, 0, 200), result(CAMPAIGN_1, 20, 10, 400))
            prop(TimeSeriesValues::summary).isEqualTo(result(CAMPAIGN_1, 30, 0, 600))
        }
    }

    @Test
    @Timeout(20)
    fun `should retrieve the records of the events in pages`() = testDispatcherProvider.run {
        val query = eventDataProvider.createQuery(
            TENANT_1, QueryDescription(QueryClause("name", QueryClauseOperator.IS_IN, "http-request,other-event"))
        )
        val context = DataRetrievalQueryExecutionContext(
            tenant = TENANT_1, campaignsReferences = setOf(CAMPAIGN_1), from = base, until = base.plusSeconds(59),
            aggregationTimeframe = Duration.ofSeconds(10), page = 2, size = 5, sort = "asc"
        )

        val records = timeSeriesDataProvider.retrieveRecords(mapOf("events" to query), context)

        assertThat(records).key("events").all {
            prop(Page<TimeSeriesRecord>::totalElements).isEqualTo(23L)
            prop(Page<TimeSeriesRecord>::totalPages).isEqualTo(5)
            prop(Page<TimeSeriesRecord>::elements).all {
                hasSize(5)
                each { it.isInstanceOf(TimeSeriesEvent::class).all {
                    prop(TimeSeriesEvent::campaign).isEqualTo(CAMPAIGN_1)
                    prop(TimeSeriesEvent::name).isEqualTo("http-request")
                    prop(TimeSeriesEvent::scenario).isEqualTo("scenario-1")
                    prop(TimeSeriesEvent::tags).isNotNull().key("step").isEqualTo("step-1")
                } }
                transform { elements -> elements.map { (it as TimeSeriesEvent).number?.toInt() } }.containsExactly(8, 9, 10, 11, 12)
            }
        }
    }

    @Test
    @Timeout(20)
    fun `should retrieve the meters of the campaign`() = testDispatcherProvider.run {
        val meters = timeSeriesDataProvider.retrieveCampaignMeters(TENANT_1, listOf(CAMPAIGN_1))

        assertThat(meters).all {
            hasSize(1)
            index(0).all {
                prop("name") { it.name }.isEqualTo("step-timer")
                prop("campaign") { it.campaign }.isEqualTo(CAMPAIGN_1)
                prop("timestamp") { it.timestamp }.isEqualTo(base.plusSeconds(30))
                prop("count") { it.count }.isEqualTo(30L)
                prop("maxDuration") { it.maxDuration }.isEqualTo(Duration.ofNanos(600_000))
                prop("percentileDurations") { it.percentileDurations }.isEqualTo(mapOf("99.0" to Duration.ofNanos(570_000)))
                prop("tags") { it.tags }.isEqualTo(mapOf("scope" to "campaign"))
                prop("scenario") { it.scenario }.isNull()
            }
        }
        assertThat(timeSeriesDataProvider.retrieveCampaignMeters(TENANT_1, listOf(CAMPAIGN_1), listOf("Scenario-1")))
            .transform { meters -> meters.map { it.name } }.isEqualTo(emptyList<String>())
        assertThat(timeSeriesDataProvider.retrieveUsedStorage(TENANT_1)).isEqualTo(0L)
    }

    @Test
    @Timeout(20)
    fun `should retrieve the meters of all the scenarios with their original names`() = testDispatcherProvider.run {
        val meters = timeSeriesDataProvider.retrieveCampaignMeters(TENANT_4, listOf(CAMPAIGN_4), emptyList())

        assertThat(meters).all {
            hasSize(2)
            index(0).all {
                prop("name") { it.name }.isEqualTo("scenario-counter")
                prop("campaign") { it.campaign }.isEqualTo(CAMPAIGN_4)
                prop("scenario") { it.scenario }.isEqualTo(SCENARIO_4)
                prop("tags") { it.tags }.isEqualTo(mapOf("scope" to "campaign"))
                prop("count") { it.count }.isEqualTo(4L)
            }
            index(1).all {
                prop("name") { it.name }.isEqualTo("step-counter")
                prop("campaign") { it.campaign }.isEqualTo(CAMPAIGN_4)
                prop("scenario") { it.scenario }.isEqualTo(SCENARIO_4)
                prop("tags") { it.tags }.isEqualTo(mapOf("scope" to "campaign", "step" to STEP_4))
                prop("count") { it.count }.isEqualTo(5L)
            }
        }
        assertThat(timeSeriesDataProvider.retrieveCampaignMeters(TENANT_4, listOf(CAMPAIGN_4), listOf(SCENARIO_4)))
            .isEqualTo(meters)
    }

    private suspend fun eventQuery(
        aggregation: QueryAggregationOperator,
        field: String?,
        vararg filters: QueryClause
    ) = eventDataProvider.createQuery(
        TENANT_1, QueryDescription(
            filters = listOf(QueryClause("name", QueryClauseOperator.IS, "http-request")) + filters,
            fieldName = field,
            aggregationOperation = aggregation
        )
    )

    private fun aggregationContext(campaigns: Set<String>, tenant: String = TENANT_1) = AggregationQueryExecutionContext(
        tenant = tenant, campaignsReferences = campaigns, from = base, until = base.plusSeconds(59),
        aggregationTimeframe = Duration.ofSeconds(10)
    )

    private fun result(campaign: String, offset: Long, elapsed: Long, value: Number) = TimeSeriesAggregationResult(
        start = base.plusSeconds(offset),
        elapsed = Duration.ofSeconds(elapsed),
        campaign = campaign,
        value = BigDecimal.valueOf(value.toDouble())
    )

    private data class Snapshot(
        val name: String,
        val type: MeterType,
        val tags: Map<String, String>,
        override val timestamp: Instant,
        override val measurements: Collection<Measurement>
    ) : MeterSnapshot {

        override val meterId = Meter.Id(name, type, tags)

        override fun duplicate(meterId: Meter.Id): MeterSnapshot = this
    }

    companion object {

        private const val PREFIX = "qalipsis."

        private const val TENANT_1 = "tenant-1"

        private const val TENANT_2 = "tenant-2"

        private const val TENANT_3 = "tenant-3"

        private const val CAMPAIGN_1 = "Camp-1"

        private const val CAMPAIGN_2 = "camp-2"

        private const val CAMPAIGN_3 = "camp-3"

        private const val TENANT_4 = "tenant-4"

        private const val CAMPAIGN_4 = "camp-4"

        private const val SCENARIO_4 = "Scenario-A"

        private const val STEP_4 = "Step One"

        /**
         * Events: 2 minions of http-request and other-event in Camp-1, http-request in camp-2, the tenants 2 and 3.
         * Meters: 5 measurements of the periodic timer, 5 of its summary, the counter, the counter of tenant 2,
         * the counters of the scenario and step of tenant 4.
         */
        private const val EXPECTED_SERIES = 6 + 14

        private const val EXPECTED_POINTS = 20 + 3 + 5 + 2 + 1 + 10 + 5 + 1 + 1 + 2

        private val QUERY_TIMEOUT = Duration.ofSeconds(10)

        private val objectMapper = jacksonObjectMapper()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

        @Container
        @JvmStatic
        private val CONTAINER = GenericContainer<Nothing>(DockerImageName.parse(Constants.GRAPHITE_IMAGE_NAME)).apply {
            withExposedPorts(Constants.HTTP_PORT, Constants.GRAPHITE_PLAINTEXT_PORT)
            setWaitStrategy(HttpWaitStrategy().forPort(Constants.HTTP_PORT).forPath("/render").forStatusCode(200))
            withStartupTimeout(Duration.ofSeconds(120))
            withCreateContainerCmdModifier { it.hostConfig!!.withMemory(512 * 1024.0.pow(2).toLong()).withCpuCount(2) }
            withClasspathResourceMapping("carbon.conf", Constants.CARBON_CONFIG_PATH, BindMode.READ_ONLY)
            withClasspathResourceMapping("storage-schemas.conf", Constants.STORAGE_SCHEMA_CONFIG_PATH, BindMode.READ_ONLY)
        }
    }
}
