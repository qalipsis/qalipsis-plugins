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

package io.qalipsis.plugins.elasticsearch.monitoring.dataprovider

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.key
import assertk.assertions.prop
import io.aerisconsulting.catadioptre.coInvokeInvisible
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.events.Event
import io.qalipsis.api.events.EventJsonConverter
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
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.api.report.TimeSeriesRecord
import io.qalipsis.api.report.TimeSeriesValues
import io.qalipsis.plugins.elasticsearch.monitoring.events.ElasticsearchEventDataProvider
import io.qalipsis.plugins.elasticsearch.monitoring.events.ElasticsearchEventsConfiguration
import io.qalipsis.plugins.elasticsearch.monitoring.events.ElasticsearchEventsPublisher
import io.qalipsis.plugins.elasticsearch.monitoring.meters.ElasticsearchMeasurementConfiguration
import io.qalipsis.plugins.elasticsearch.monitoring.meters.ElasticsearchMeasurementPublisher
import io.qalipsis.plugins.elasticsearch.monitoring.meters.ElasticsearchMeterDataProvider
import io.qalipsis.test.mockk.relaxedMockk
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.apache.http.HttpHost
import org.elasticsearch.client.Request
import org.elasticsearch.client.RestClient
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.testcontainers.elasticsearch.ElasticsearchContainer
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * Integration tests of the read path, querying the data written by the events and meters publishers.
 *
 * Each test uses its own tenant, in order to remain independent of the others without cleaning the indices.
 *
 * @author Eric Jessé
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(3, unit = TimeUnit.MINUTES)
internal abstract class AbstractElasticsearchDataProviderIntegrationTest {

    protected abstract val container: ElasticsearchContainer

    private lateinit var url: String

    private lateinit var restClient: RestClient

    private lateinit var eventsClient: ElasticsearchDataClient

    private lateinit var metersClient: ElasticsearchDataClient

    private lateinit var eventProvider: ElasticsearchEventDataProvider

    private lateinit var meterProvider: ElasticsearchMeterDataProvider

    private lateinit var timeSeriesProvider: ElasticsearchTimeSeriesDataProvider

    private lateinit var publicationScope: CoroutineScope

    private lateinit var tenant: String

    private val base = Instant.now().truncatedTo(ChronoUnit.MINUTES).minus(10, ChronoUnit.MINUTES)

    @BeforeAll
    fun setUpAll() {
        url = "http://${container.httpHostAddress}"
        restClient = RestClient.builder(HttpHost.create(url)).build()
        eventsClient = ElasticsearchDataClient(RestClient.builder(HttpHost.create(url)).build(), TestConfiguration(url, "qalipsis-events"))
        metersClient = ElasticsearchDataClient(RestClient.builder(HttpHost.create(url)).build(), TestConfiguration(url, "qalipsis-meters"))
        eventProvider = ElasticsearchEventDataProvider(eventsClient)
        meterProvider = ElasticsearchMeterDataProvider(metersClient)
        timeSeriesProvider = ElasticsearchTimeSeriesDataProvider(eventsClient, metersClient, Dispatchers.IO)
        publicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @AfterAll
    fun tearDownAll() {
        publicationScope.cancel()
        eventsClient.close()
        metersClient.close()
        restClient.close()
    }

    private fun newTenant() = "tenant-${UUID.randomUUID()}".also { tenant = it }

    @Test
    fun `given published events when searching the names and tags then only the ones of the tenant are returned`() = runBlocking {
        // given
        val tenant = newTenant()
        publishEvents(
            event("my-event-1", "My-Campaign", base, tags = mapOf("key-1" to "Value-A", "minion" to "m1")),
            event("my-event-1", "My-Campaign", base, tags = mapOf("key-1" to "value-b", "zone" to "fr")),
            event("my-event-2", "other-campaign", base, tags = mapOf("key-2" to "value-c")),
            event("my-event-2", "old-campaign", base.minus(8, ChronoUnit.DAYS), tags = mapOf("key-2" to "value-old")),
            event("no-campaign-event", null, base),
            event("other-tenant-event", "My-Campaign", base, tenant = "other-tenant")
        )

        // then
        assertThat(eventProvider.searchNames(tenant, null, emptyList(), 10).toList())
            .containsExactly("my-event-1", "my-event-2")
        assertThat(eventProvider.searchNames(tenant, "My-Campaign", emptyList(), 10).toList()).containsExactly("my-event-1")
        assertThat(eventProvider.searchNames(tenant, null, listOf("*-2", "none"), 10).toList()).containsExactly("my-event-2")
        assertThat(eventProvider.searchNames(tenant, null, emptyList(), 1).toList()).containsExactly("my-event-1")

        assertThat(eventProvider.searchTagsAndValues(tenant, null, emptyList(), 10)).isEqualTo(
            mapOf("key-1" to listOf("value-a", "value-b"), "key-2" to listOf("value-c"), "zone" to listOf("fr"))
        )
        assertThat(eventProvider.searchTagsAndValues(tenant, "my-event-1", emptyList(), 10)).isEqualTo(
            mapOf("key-1" to listOf("value-a", "value-b"), "zone" to listOf("fr"))
        )
        assertThat(eventProvider.searchTagsAndValues(tenant, null, listOf("key-2", "*-b"), 10)).isEqualTo(
            mapOf("key-1" to listOf("value-b"), "key-2" to listOf("value-c"))
        )
        assertThat(eventProvider.searchTagsAndValues("unknown-tenant", null, emptyList(), 10)).isEmpty()
    }

    @Test
    fun `given published events when aggregating then the buckets are computed per campaign`() = runBlocking {
        // given
        val tenant = newTenant()
        publishEvents(
            event("my-event", "My-Campaign", base.plusSeconds(1), value = 10),
            event("my-event", "My-Campaign", base.plusSeconds(2), value = 20),
            event("my-event", "My-Campaign", base.plusSeconds(15), value = 30),
            event("my-event", "Other-Campaign", base.plusSeconds(25), value = 40),
            event("my-event", "Excluded-Campaign", base.plusSeconds(25), value = 50),
            event("other-event", "My-Campaign", base.plusSeconds(1), value = 60)
        )
        val countQuery = eventProvider.createQuery(tenant, QueryDescription(QueryClause("name", value = "my-event")))
        val averageQuery = eventProvider.createQuery(
            tenant,
            QueryDescription(
                fieldName = "number",
                aggregationOperation = QueryAggregationOperator.AVERAGE,
                filters = listOf(QueryClause("name", value = "my-event"))
            )
        )

        val standardDeviationQuery = eventProvider.createQuery(
            tenant,
            QueryDescription(
                fieldName = "number",
                aggregationOperation = QueryAggregationOperator.STANDARD_DEVIATION,
                filters = listOf(QueryClause("name", value = "my-event"))
            )
        )

        // when
        val result = timeSeriesProvider.executeAggregations(
            mapOf("count" to countQuery, "average" to averageQuery, "standard-deviation" to standardDeviationQuery),
            AggregationQueryExecutionContext(
                tenant, setOf("My-Campaign", "Other-Campaign"), from = base, until = base.plusSeconds(60),
                aggregationTimeframe = Duration.ofSeconds(10)
            )
        )

        // then
        assertThat(result).all {
            key("count").isEqualTo(
                TimeSeriesValues(
                    listOf(
                        TimeSeriesAggregationResult(base, Duration.ZERO, "My-Campaign", BigDecimal.valueOf(2)),
                        TimeSeriesAggregationResult(base.plusSeconds(10), Duration.ofSeconds(10), "My-Campaign", BigDecimal.ONE),
                        TimeSeriesAggregationResult(base.plusSeconds(20), Duration.ZERO, "Other-Campaign", BigDecimal.ONE)
                    )
                )
            )
            key("average").transform { it.values.map { value -> value.value?.toDouble() } }.containsExactly(15.0, 30.0, 40.0)
            // Sample standard deviation, undefined for a single value.
            key("standard-deviation").transform { it.values.map { value -> value.value?.toDouble() } }
                .containsExactly(sqrt(50.0), null, null)
        }
    }

    @Test
    fun `given published events when retrieving the records then they are paged and sorted`() = runBlocking {
        // given
        val tenant = newTenant()
        publishEvents(
            event("my-event", "My-Campaign", base.plusSeconds(1), value = "first message"),
            event("my-event", "My-Campaign", base.plusSeconds(2), value = 2.5, tags = mapOf("key" to "value")),
            event("my-event", "My-Campaign", base.plusSeconds(3), value = true),
            event("my-event", "My-Campaign", base.plusSeconds(120), value = "too late")
        )
        val query = eventProvider.createQuery(tenant, QueryDescription(QueryClause("name", QueryClauseOperator.IS_LIKE, "MY-*")))
        val context = DataRetrievalQueryExecutionContext(
            tenant, setOf("My-Campaign"), from = base, until = base.plusSeconds(60),
            aggregationTimeframe = Duration.ofSeconds(1), page = 0, size = 2
        )

        // when
        val firstPage = timeSeriesProvider.retrieveRecords(mapOf("records" to query), context)["records"]
        val secondPage = timeSeriesProvider.retrieveRecords(mapOf("records" to query), context.copy(page = 1, sort = "asc"))["records"]

        // then
        assertThat(firstPage).isNotNull().all {
            prop(Page<TimeSeriesRecord>::totalElements).isEqualTo(3L)
            prop(Page<TimeSeriesRecord>::totalPages).isEqualTo(2)
            prop(Page<TimeSeriesRecord>::elements).containsExactly(
                TimeSeriesEvent("my-event", "info", base.plusSeconds(3), "My-Campaign", "my-scenario", boolean = true),
                TimeSeriesEvent(
                    "my-event", "info", base.plusSeconds(2), "My-Campaign", "my-scenario",
                    tags = mapOf("key" to "value"), number = BigDecimal("2.5")
                )
            )
        }
        assertThat(secondPage).isNotNull().prop(Page<TimeSeriesRecord>::elements).containsExactly(
            TimeSeriesEvent("my-event", "info", base.plusSeconds(3), "My-Campaign", "my-scenario", boolean = true)
        )
    }

    @Test
    fun `given published meters when listing the fields and tags then they are discovered`() = runBlocking {
        // given
        val tenant = newTenant()
        publishMeters(*campaignMeters(tenant))

        // then
        assertThat(meterProvider.searchNames(tenant, "My-Campaign", emptyList(), 10).toList())
            .containsExactly("my-counter", "my-timer")
        assertThat(meterProvider.listFields(tenant, "my-timer").toList()).containsExactly(
            DataField("count", DataFieldType.NUMBER),
            DataField("max", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("mean", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("percentile_99_9", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("total_time", DataFieldType.NUMBER, "MICROSECONDS")
        )
        assertThat(meterProvider.listFields(tenant, "my-counter").toList()).containsExactly(DataField("count", DataFieldType.NUMBER))
        // Without known meter, the complete list is returned.
        assertThat(meterProvider.listFields("unknown-tenant", null).map(DataField::name))
            .containsExactly("count", "max", "mean", "total", "total_time", "value")
        assertThat(meterProvider.searchTagsAndValues(tenant, null, emptyList(), 10)).isEqualTo(
            mapOf("scope" to listOf("campaign", "period"), "step" to listOf("my-step"))
        )
    }

    @Test
    fun `given published meters when aggregating then the values are split by scope`() = runBlocking {
        // given
        val tenant = newTenant()
        publishMeters(*campaignMeters(tenant))
        val query = meterProvider.createQuery(tenant, QueryDescription("count", QueryClause("name", value = "my-timer")))

        // when
        val result = timeSeriesProvider.executeAggregations(
            mapOf("timer" to query),
            AggregationQueryExecutionContext(
                tenant, setOf("My-Campaign"), from = base, until = base.plusSeconds(60), aggregationTimeframe = Duration.ofSeconds(10)
            )
        )

        // then
        assertThat(result).key("timer").isEqualTo(
            TimeSeriesValues(
                values = listOf(
                    TimeSeriesAggregationResult(base, Duration.ZERO, "My-Campaign", BigDecimal("2.0")),
                    TimeSeriesAggregationResult(base.plusSeconds(10), Duration.ofSeconds(10), "My-Campaign", BigDecimal("3.0"))
                ),
                summary = TimeSeriesAggregationResult(base.plusSeconds(20), Duration.ZERO, "My-Campaign", BigDecimal("5.0"))
            )
        )
    }

    @Test
    fun `given more meters snapshots than the max records when aggregating then all of them are returned`() = runBlocking {
        // given
        val tenant = newTenant()
        val tags = mapOf("tenant" to tenant, "campaign" to "My-Campaign", "step" to "my-step")
        publishMeters(
            *(0 until 5).map {
                snapshot("my timer", MeterType.TIMER, base.plusSeconds(10L * it), tags + ("scope" to "period"), timerMeasurements(it + 1.0))
            }.toTypedArray(),
            snapshot("my timer", MeterType.TIMER, base.plusSeconds(50), tags + ("scope" to "campaign"), timerMeasurements(15.0))
        )
        val query = meterProvider.createQuery(tenant, QueryDescription("count", QueryClause("name", value = "my-timer")))
        val pagedClient = ElasticsearchDataClient(
            RestClient.builder(HttpHost.create(url)).build(), TestConfiguration(url, "qalipsis-meters", maxRecords = 2)
        )

        // when
        val result = pagedClient.use {
            ElasticsearchTimeSeriesDataProvider(eventsClient, it, Dispatchers.IO).executeAggregations(
                mapOf("timer" to query),
                AggregationQueryExecutionContext(
                    tenant, setOf("My-Campaign"), from = base, until = base.plusSeconds(60), aggregationTimeframe = Duration.ofSeconds(10)
                )
            )
        }

        // then
        assertThat(result).key("timer").all {
            transform { it.values.map { value -> value.value?.toDouble() } }.containsExactly(1.0, 2.0, 3.0, 4.0, 5.0)
            transform { it.summary?.value?.toDouble() }.isEqualTo(15.0)
        }
    }

    @Test
    fun `given published meters when retrieving the meters of the campaign then only the campaign scope is returned`() =
        runBlocking {
            // given
            val tenant = newTenant()
            publishMeters(*campaignMeters(tenant))

            // when
            val meters = timeSeriesProvider.retrieveCampaignMeters(tenant, listOf("My-Campaign"))
            val metersOfScenario = timeSeriesProvider.retrieveCampaignMeters(tenant, listOf("My-Campaign"), listOf("my-scenario"))

            // then
            assertThat(meters.map { it.name }).containsExactly("my-counter", "my-timer")
            assertThat(meters[1]).isInstanceOf(TimeSeriesMeter::class).all {
                prop(TimeSeriesMeter::campaign).isEqualTo("My-Campaign")
                prop(TimeSeriesMeter::scenario).isNull()
                prop(TimeSeriesMeter::count).isEqualTo(5L)
                prop(TimeSeriesMeter::sumDuration).isEqualTo(Duration.ofMillis(5))
                prop(TimeSeriesMeter::percentileDurations).isEqualTo(mapOf("99.9" to Duration.ofMillis(2)))
            }
            assertThat(metersOfScenario.map { it.name }).containsExactly("my-counter")
            assertThat(timeSeriesProvider.retrieveUsedStorage(tenant)).isGreaterThan(0L)
            assertThat(timeSeriesProvider.retrieveUsedStorage("unknown-tenant")).isEqualTo(0L)
        }

    private fun event(
        name: String,
        campaign: String?,
        timestamp: Instant,
        value: Any? = null,
        tags: Map<String, String> = emptyMap(),
        tenant: String = this.tenant
    ) = Event(
        name = name,
        level = EventLevel.INFO,
        tags = (listOfNotNull("tenant" to tenant, campaign?.let { "campaign" to it }, "scenario" to "my-scenario") + tags.toList())
            .map { EventTag(it.first, it.second) },
        value = value,
        timestamp = timestamp
    )

    private fun campaignMeters(tenant: String): Array<MeterSnapshot> {
        val timerTags = mapOf("tenant" to tenant, "campaign" to "My-Campaign", "step" to "my-step")
        val counterTags = timerTags + ("scenario" to "my-scenario")
        return arrayOf(
            snapshot("my timer", MeterType.TIMER, base, timerTags + ("scope" to "period"), timerMeasurements(2.0)),
            snapshot("my timer", MeterType.TIMER, base.plusSeconds(10), timerTags + ("scope" to "period"), timerMeasurements(3.0)),
            snapshot("my timer", MeterType.TIMER, base.plusSeconds(20), timerTags + ("scope" to "campaign"), timerMeasurements(5.0)),
            snapshot(
                "my counter", MeterType.COUNTER, base.plusSeconds(20), counterTags + ("scope" to "campaign"),
                listOf(MeasurementMetric(7.0, Statistic.COUNT))
            )
        )
    }

    private fun timerMeasurements(count: Double) = listOf(
        MeasurementMetric(count, Statistic.COUNT),
        MeasurementMetric(count * 1000, Statistic.TOTAL_TIME),
        MeasurementMetric(1000.0, Statistic.MEAN),
        MeasurementMetric(2000.0, Statistic.MAX),
        DistributionMeasurementMetric(2000.0, Statistic.PERCENTILE, 99.9)
    )

    private fun snapshot(
        name: String, type: MeterType, timestamp: Instant, tags: Map<String, String>, values: List<Measurement>
    ) = mockk<MeterSnapshot> {
        every { this@mockk.timestamp } returns timestamp
        every { meterId } returns Meter.Id(name, type, tags)
        every { measurements } returns values
    }

    private suspend fun publishEvents(vararg events: Event) {
        val configuration = ElasticsearchEventsConfiguration().apply {
            urls = listOf(url)
            minLevel = EventLevel.TRACE
        }
        val publisher = ElasticsearchEventsPublisher(
            publicationScope, publicationScope.coroutineContext, configuration, relaxedMockk(), EventJsonConverter()
        )
        publisher.start()
        publisher.coInvokeInvisible<Unit>("performPublish", events.toList())
        publisher.stop()
        refresh()
    }

    private suspend fun publishMeters(vararg snapshots: MeterSnapshot) {
        val configuration = ElasticsearchMeasurementConfiguration().apply { urls = listOf(url) }
        val publisher = ElasticsearchMeasurementPublisher(publicationScope, configuration)
        publisher.init()
        publisher.coInvokeInvisible<Unit>("performPublish", snapshots.toList())
        publisher.stop()
        refresh()
    }

    private fun refresh() {
        restClient.performRequest(Request("POST", "/_refresh"))
    }

    private data class TestConfiguration(
        val url: String,
        override val indexPrefix: String,
        override val maxRecords: Int = 10000
    ) : ElasticsearchDataProviderConfiguration {
        override val urls = listOf(url)
        override val pathPrefix = "/"
        override val username: String? = null
        override val password: String? = null
        override val proxy: String? = null
        override val queryTimeout: Duration = Duration.ofSeconds(20)
    }
}
