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

package io.qalipsis.plugins.influxdb.dataprovider

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEmpty
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.key
import assertk.assertions.prop
import com.fasterxml.jackson.databind.ObjectMapper
import com.influxdb.client.InfluxDBClientFactory
import com.influxdb.client.domain.WritePrecision
import com.influxdb.client.write.Point
import io.aerisconsulting.catadioptre.coInvokeInvisible
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.events.Event
import io.qalipsis.api.events.EventLevel
import io.qalipsis.api.events.EventTag
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.api.meters.DistributionMeasurementMetric
import io.qalipsis.api.meters.Measurement
import io.qalipsis.api.meters.MeasurementMetric
import io.qalipsis.api.meters.Meter
import io.qalipsis.api.meters.MeterSnapshot
import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.meters.Statistic
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.api.report.TimeSeriesAggregationResult
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.plugins.influxdb.AbstractInfluxDbIntegrationTest
import io.qalipsis.plugins.influxdb.dataprovider.events.EventFluxQueryGenerator
import io.qalipsis.plugins.influxdb.dataprovider.events.InfluxDbEventDataProvider
import io.qalipsis.plugins.influxdb.dataprovider.events.InfluxDbEventDataProviderConfiguration
import io.qalipsis.plugins.influxdb.dataprovider.meters.InfluxDbMeterDataProvider
import io.qalipsis.plugins.influxdb.dataprovider.meters.InfluxDbMeterDataProviderConfiguration
import io.qalipsis.plugins.influxdb.events.InfluxDbEventsConfiguration
import io.qalipsis.plugins.influxdb.events.InfluxDbEventsPublisher
import io.qalipsis.plugins.influxdb.meters.InfluxDbMeasurementConfiguration
import io.qalipsis.plugins.influxdb.meters.InfluxdbMeasurementPublisher
import io.qalipsis.test.mockk.relaxedMockk
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout

/**
 * Verifies the providers of the read path against the data written by the publishers of the plugin.
 *
 * @author Eric Jessé
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
internal class InfluxDbTimeSeriesDataProviderIntegrationTest : AbstractInfluxDbIntegrationTest() {

    private val objectMapper = ObjectMapper()

    private val publicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var eventsQueryRunner: InfluxDbQueryRunner

    private lateinit var metersQueryRunner: InfluxDbQueryRunner

    private lateinit var eventDataProvider: InfluxDbEventDataProvider

    private lateinit var meterDataProvider: InfluxDbMeterDataProvider

    private lateinit var timeSeriesDataProvider: InfluxDbTimeSeriesDataProvider

    private lateinit var metersWriteStart: Instant

    @BeforeAll
    fun setUpData(): Unit = runBlocking {
        createBuckets()
        val eventsConfiguration = providerConfiguration(EVENTS_BUCKET)
        val metersConfiguration = providerConfiguration(METERS_BUCKET)
        eventsQueryRunner = InfluxDbQueryRunner(eventsConfiguration)
        metersQueryRunner = InfluxDbQueryRunner(metersConfiguration)
        eventDataProvider = InfluxDbEventDataProvider(eventsQueryRunner, objectMapper)
        meterDataProvider = InfluxDbMeterDataProvider(metersQueryRunner, metersConfiguration, objectMapper)
        timeSeriesDataProvider =
            InfluxDbTimeSeriesDataProvider(objectMapper, eventsQueryRunner, metersQueryRunner, metersConfiguration)

        publishEvents()
        writeLegacyEscapedEvent()
        metersWriteStart = Instant.now().minusSeconds(1)
        publishMeters()
    }

    @AfterAll
    fun tearDownData() {
        eventsQueryRunner.close()
        metersQueryRunner.close()
        publicationScope.cancel()
    }

    @Nested
    inner class EventsMetadata {

        @Test
        fun `given events of several tenants when searching the names then only the campaign events of the tenant are returned`() =
            runBlocking<Unit> {
                assertThat(eventDataProvider.searchNames(TENANT, null, emptyList(), 10).toList())
                    .containsExactly(DURATION_EVENT, REQUEST_EVENT)
                assertThat(eventDataProvider.searchNames(TENANT, null, listOf("*DURA*"), 10).toList())
                    .containsExactly(DURATION_EVENT)
                assertThat(eventDataProvider.searchNames(TENANT, CAMPAIGN_2, emptyList(), 10).toList())
                    .containsExactly(REQUEST_EVENT)
                assertThat(eventDataProvider.searchNames(OTHER_TENANT, null, emptyList(), 10).toList())
                    .containsExactly(OTHER_TENANT_EVENT)
            }

        @Test
        fun `given events with tags when searching the tags then the excluded and reserved tags are hidden`() =
            runBlocking<Unit> {
                assertThat(eventDataProvider.searchTagsAndValues(TENANT, REQUEST_EVENT, emptyList(), 10)).all {
                    key("level").containsOnly("info")
                    key("step").containsOnly("step-1", "step-2")
                    transform { it.keys }.containsOnly("level", "step")
                }
                assertThat(eventDataProvider.searchTagsAndValues(TENANT, null, listOf("*-2"), 10)).all {
                    key("step").containsOnly("step-2")
                    transform { it.keys }.containsOnly("step")
                }
                assertThat(eventDataProvider.searchTagsAndValues(TENANT, DURATION_EVENT, emptyList(), 10).keys)
                    .containsOnly("level")
            }

        @Test
        fun `given the events provider when listing the fields then the fields of the publisher are returned`() =
            runBlocking<Unit> {
                assertThat(eventDataProvider.listFields(TENANT, REQUEST_EVENT).toList()).isEqualTo(EventFluxQueryGenerator.FIELDS)
            }
    }

    @Nested
    inner class EventsAggregation {

        @Test
        fun `given events of several campaigns when counting then the buckets are computed per campaign`() =
            runBlocking<Unit> {
                val result = aggregateEvents(QueryDescription(QueryClause("name", QueryClauseOperator.IS, REQUEST_EVENT)))

                assertThat(result.values).containsExactly(
                    aggregation(EVENTS_START, 0, CAMPAIGN_1, "5"),
                    aggregation(EVENTS_START.plusSeconds(5), 5, CAMPAIGN_1, "5"),
                    aggregation(EVENTS_START.plusSeconds(10), 10, CAMPAIGN_1, "5"),
                    aggregation(EVENTS_START.plusSeconds(15), 15, CAMPAIGN_1, "5"),
                    aggregation(CAMPAIGN_2_BUCKET, 0, CAMPAIGN_2, "2"),
                    aggregation(CAMPAIGN_2_BUCKET.plusSeconds(5), 5, CAMPAIGN_2, "5"),
                    aggregation(CAMPAIGN_2_BUCKET.plusSeconds(10), 10, CAMPAIGN_2, "3")
                )
                assertThat(result.summary).isNull()
            }

        @Test
        fun `given a tag filter and a scenario when averaging a field then only the matching events are aggregated`() =
            runBlocking<Unit> {
                val query = QueryDescription(
                    filters = listOf(
                        QueryClause("name", QueryClauseOperator.IS, REQUEST_EVENT),
                        QueryClause("tag.step", QueryClauseOperator.IS_IN, "step-1, step-3")
                    ),
                    fieldName = "number",
                    aggregationOperation = QueryAggregationOperator.AVERAGE
                )

                val result = aggregateEvents(query, Duration.ofSeconds(10), setOf(CAMPAIGN_1), setOf(SCENARIO))

                assertThat(result.values).containsExactly(
                    aggregation(EVENTS_START, 0, CAMPAIGN_1, "4.0"),
                    aggregation(EVENTS_START.plusSeconds(10), 10, CAMPAIGN_1, "14.0")
                )
                assertThat(aggregateEvents(query, Duration.ofSeconds(10), setOf(CAMPAIGN_1), setOf("other")).values).isEmpty()
            }

        @Test
        fun `given negated filters on a tag when counting then the events without the tag are excluded`() =
            runBlocking<Unit> {
                listOf(
                    QueryClauseOperator.IS_NOT to "step-1",
                    QueryClauseOperator.IS_NOT_IN to "step-1, step-3",
                    QueryClauseOperator.IS_NOT_LIKE to "*-1"
                ).forEach { (operator, value) ->
                    val result = aggregateEvents(QueryDescription(QueryClause("tag.step", operator, value)), campaigns = setOf(CAMPAIGN_1))

                    assertThat(result.values.sumOf { it.value!! }, "count with $operator").isEqualTo(BigDecimal("10"))
                }
            }

        @Test
        fun `given a filter on a field when counting then only the events matching the field are counted`() =
            runBlocking<Unit> {
                val query = QueryDescription(
                    QueryClause("name", QueryClauseOperator.IS_LIKE, "http.req*"),
                    QueryClause("number", QueryClauseOperator.IS_GREATER_THAN, "15")
                )

                val result = aggregateEvents(query)

                assertThat(result.values.map { it.campaign to it.value }).containsExactly(
                    CAMPAIGN_1 to BigDecimal("4"),
                    CAMPAIGN_2 to BigDecimal("2"),
                    CAMPAIGN_2 to BigDecimal("5"),
                    CAMPAIGN_2 to BigDecimal("3")
                )
            }

        @Test
        fun `given any aggregation operator when aggregating a numeric field then values are returned`() =
            runBlocking<Unit> {
                QueryAggregationOperator.values().forEach { operator ->
                    val query = QueryDescription(
                        filters = listOf(QueryClause("name", QueryClauseOperator.IS, REQUEST_EVENT)),
                        fieldName = "number",
                        aggregationOperation = operator
                    )

                    assertThat(aggregateEvents(query).values, "values of $operator").isNotEmpty()
                }
            }

        @Test
        fun `given valid, invalid and unsupported queries when aggregating then only the valid one is returned`() =
            runBlocking<Unit> {
                val validQuery = eventDataProvider.createQuery(TENANT, QueryDescription())
                val futureQuery = validQuery.replace("\"version\":1", "\"version\":99")

                val result = timeSeriesDataProvider.executeAggregations(
                    mapOf("valid" to validQuery, "invalid" to "{not a json", "future" to futureQuery),
                    aggregationContext(setOf(CAMPAIGN_1), emptySet(), Duration.ofSeconds(5))
                )

                assertThat(result.keys).containsOnly("valid")
            }
    }

    @Nested
    inner class EventsRetrieval {

        @Test
        fun `given events when retrieving a page then the records are sorted and converted`() = runBlocking<Unit> {
            val query = eventDataProvider.createQuery(
                TENANT, QueryDescription(QueryClause("name", QueryClauseOperator.IS, REQUEST_EVENT))
            )

            val page = timeSeriesDataProvider.retrieveRecords(
                mapOf("events" to query),
                retrievalContext(setOf(CAMPAIGN_1), page = 1, size = 6, sort = null)
            ).getValue("events")

            assertThat(page).all {
                prop("page") { it.page }.isEqualTo(1)
                prop("totalElements") { it.totalElements }.isEqualTo(20L)
                prop("totalPages") { it.totalPages }.isEqualTo(4)
                prop("timestamps") { it.elements.map { record -> record.timestamp } }
                    .isEqualTo((13 downTo 8).map { EVENTS_START.plusSeconds(it.toLong()) })
            }
            assertThat(page.elements.first()).isInstanceOf(TimeSeriesEvent::class).isEqualTo(
                TimeSeriesEvent(
                    name = REQUEST_EVENT,
                    level = "info",
                    timestamp = EVENTS_START.plusSeconds(13),
                    campaign = CAMPAIGN_1,
                    scenario = SCENARIO,
                    tags = mapOf("step" to "step-2", "minion" to "minion-13"),
                    number = BigDecimal("13")
                )
            )
        }

        @Test
        fun `given events with durations when retrieving in ascending order then the durations are converted`() =
            runBlocking<Unit> {
                val query = eventDataProvider.createQuery(
                    TENANT, QueryDescription(QueryClause("name", QueryClauseOperator.IS, DURATION_EVENT))
                )

                val page = timeSeriesDataProvider.retrieveRecords(
                    mapOf("events" to query),
                    retrievalContext(setOf(CAMPAIGN_1), page = 0, size = 10, sort = "asc")
                ).getValue("events")

                assertThat(page.elements.map { (it as TimeSeriesEvent).duration })
                    .isEqualTo((1..5L).map(Duration::ofMillis))
            }
    }

    @Nested
    inner class MetersMetadata {

        @Test
        fun `given meters of several tenants when searching the names then the names without prefix are returned`() =
            runBlocking<Unit> {
                assertThat(meterDataProvider.searchNames(TENANT, null, emptyList(), 10).toList())
                    .containsExactly(TIMER_NAME, COUNTER_NAME)
                assertThat(meterDataProvider.searchNames(TENANT, CAMPAIGN_1, listOf("http*"), 10).toList())
                    .containsExactly(TIMER_NAME)
            }

        @Test
        fun `given a timer when listing its fields then the actual fields are returned with the unit of the durations`() =
            runBlocking<Unit> {
                assertThat(meterDataProvider.listFields(TENANT, TIMER_NAME).toList()).containsExactly(
                    DataField("count", DataFieldType.NUMBER),
                    DataField("max", DataFieldType.NUMBER, "MICROSECONDS"),
                    DataField("mean", DataFieldType.NUMBER, "MICROSECONDS"),
                    DataField("percentile_99.0", DataFieldType.NUMBER, "MICROSECONDS"),
                    DataField("total_time", DataFieldType.NUMBER, "MICROSECONDS")
                )
                assertThat(meterDataProvider.listFields(TENANT, COUNTER_NAME).toList())
                    .containsExactly(DataField("count", DataFieldType.NUMBER))
            }

        @Test
        fun `given an unknown meter when listing its fields then all the statistic fields are returned`() =
            runBlocking<Unit> {
                assertThat(meterDataProvider.listFields(TENANT, "unknown").map { it.name })
                    .containsExactly("count", "max", "mean", "total", "total_time", "value")
            }

        @Test
        fun `given meters with tags when searching the tags then the tags of the tenant are returned`() =
            runBlocking<Unit> {
                assertThat(meterDataProvider.searchTagsAndValues(TENANT, null, emptyList(), 10)).all {
                    key("scope").containsOnly("campaign", "period")
                    key("step").containsOnly("step 1")
                    key("metric_type").containsOnly("counter", "timer")
                    transform { it.keys }.containsOnly("scope", "step", "metric_type")
                }
            }
    }

    @Nested
    inner class MetersData {

        @Test
        fun `given meters of the campaign when aggregating then the periodic values and the summary are returned`() =
            runBlocking<Unit> {
                val query = meterDataProvider.createQuery(
                    TENANT,
                    QueryDescription(fieldName = "count", filters = listOf(QueryClause("name", QueryClauseOperator.IS, COUNTER_NAME)))
                )

                val result = timeSeriesDataProvider.executeAggregations(
                    mapOf("meters" to query),
                    AggregationQueryExecutionContext(
                        tenant = TENANT,
                        campaignsReferences = setOf(CAMPAIGN_1),
                        from = metersWriteStart,
                        until = Instant.now(),
                        aggregationTimeframe = Duration.ofSeconds(1)
                    )
                ).getValue("meters")

                assertThat(result.values.map { it.value }).containsExactly(BigDecimal("5.0"), BigDecimal("7.0"))
                assertThat(result.values.first().elapsed).isEqualTo(Duration.ZERO)
                assertThat(result.summary).isNotNull().prop("value") { it.value }.isEqualTo(BigDecimal("12.0"))
            }

        @Test
        fun `given a timer of a scenario when retrieving the records then the durations are converted`() =
            runBlocking<Unit> {
                val query = meterDataProvider.createQuery(
                    TENANT, QueryDescription(QueryClause("name", QueryClauseOperator.IS, TIMER_NAME))
                )

                val page = timeSeriesDataProvider.retrieveRecords(
                    mapOf("meters" to query),
                    DataRetrievalQueryExecutionContext(
                        tenant = TENANT,
                        campaignsReferences = setOf(CAMPAIGN_1),
                        scenariosNames = setOf(SCENARIO),
                        from = metersWriteStart,
                        until = Instant.now(),
                        aggregationTimeframe = Duration.ofSeconds(1),
                        sort = "asc"
                    )
                ).getValue("meters")

                assertThat(page.totalElements).isEqualTo(2L)
                assertThat(page.elements.first()).isInstanceOf(TimeSeriesMeter::class).all {
                    prop(TimeSeriesMeter::name).isEqualTo(TIMER_NAME)
                    prop(TimeSeriesMeter::type).isEqualTo("timer")
                    prop(TimeSeriesMeter::scenario).isEqualTo(SCENARIO)
                    prop(TimeSeriesMeter::count).isEqualTo(10L)
                    prop(TimeSeriesMeter::meanDuration).isEqualTo(Duration.ofMillis(2))
                    prop(TimeSeriesMeter::maxDuration).isEqualTo(Duration.ofMillis(5))
                    prop(TimeSeriesMeter::sumDuration).isEqualTo(Duration.ofMillis(20))
                    prop(TimeSeriesMeter::percentileDurations).isEqualTo(mapOf("99.0" to Duration.ofMillis(4).plusNanos(900_000)))
                    prop(TimeSeriesMeter::tags).isEqualTo(mapOf("step" to "step 1", "scope" to "period"))
                }
            }

        @Test
        fun `given meters of campaigns when retrieving the campaign meters then only the campaign scope is returned`() =
            runBlocking<Unit> {
                assertThat(timeSeriesDataProvider.retrieveCampaignMeters(TENANT, listOf(CAMPAIGN_1)).map { it.name to it.count })
                    .containsExactly(TIMER_NAME to 30L, COUNTER_NAME to 12L)
                assertThat(timeSeriesDataProvider.retrieveCampaignMeters(TENANT, listOf(CAMPAIGN_1), listOf(SCENARIO)).map { it.name })
                    .containsExactly(TIMER_NAME)
                assertThat(timeSeriesDataProvider.retrieveCampaignMeters(TENANT, listOf(CAMPAIGN_2))).isEmpty()
            }
    }

    @Nested
    inner class EscapedTagValues {

        @Test
        fun `given tag values stored escaped by former publishers or not when searching the tags then the original values are returned`() =
            runBlocking<Unit> {
                assertThat(eventDataProvider.searchTagsAndValues(ESCAPING_TENANT, ESCAPING_EVENT, emptyList(), 10))
                    .key("path").containsOnly(TAG_VALUE_TO_ESCAPE)
            }

        @Test
        fun `given tag values stored escaped by former publishers or not when filtering on them then both forms are read`() =
            runBlocking<Unit> {
                val query = eventDataProvider.createQuery(
                    ESCAPING_TENANT, QueryDescription(QueryClause("tag.path", QueryClauseOperator.IS, TAG_VALUE_TO_ESCAPE))
                )
                val context = DataRetrievalQueryExecutionContext(
                    tenant = ESCAPING_TENANT,
                    campaignsReferences = setOf(CAMPAIGN_1),
                    scenariosNames = setOf(SCENARIO),
                    from = EVENTS_START,
                    until = EVENTS_START.plusSeconds(19),
                    aggregationTimeframe = Duration.ofSeconds(1),
                    page = 0,
                    size = 10,
                    sort = "asc"
                )

                val page = timeSeriesDataProvider.retrieveRecords(mapOf("events" to query), context).getValue("events")

                assertThat(page.elements.map { (it as TimeSeriesEvent).scenario to it.tags }).containsExactly(
                    SCENARIO to mapOf("path" to TAG_VALUE_TO_ESCAPE),
                    SCENARIO to mapOf("path" to TAG_VALUE_TO_ESCAPE)
                )
            }
    }

    @Nested
    inner class Storage {

        @Test
        fun `given data of the tenant when estimating the used storage then a positive size is returned`() =
            runBlocking<Unit> {
                assertThat(timeSeriesDataProvider.retrieveUsedStorage(TENANT)).isGreaterThan(0L)
                assertThat(timeSeriesDataProvider.retrieveUsedStorage("unknown-tenant")).isEqualTo(0L)
            }
    }

    private suspend fun aggregateEvents(
        query: QueryDescription,
        timeframe: Duration = Duration.ofSeconds(5),
        campaigns: Set<String> = setOf(CAMPAIGN_1, CAMPAIGN_2),
        scenarios: Set<String> = emptySet()
    ) = timeSeriesDataProvider.executeAggregations(
        mapOf("events" to eventDataProvider.createQuery(TENANT, query)),
        aggregationContext(campaigns, scenarios, timeframe)
    ).getValue("events")

    private fun aggregationContext(campaigns: Set<String>, scenarios: Set<String>, timeframe: Duration) =
        AggregationQueryExecutionContext(
            tenant = TENANT,
            campaignsReferences = campaigns,
            scenariosNames = scenarios,
            from = EVENTS_START.plusMillis(1),
            until = CAMPAIGN_2_BUCKET.plusSeconds(20),
            aggregationTimeframe = timeframe
        )

    private fun retrievalContext(campaigns: Set<String>, page: Int, size: Int, sort: String?) =
        DataRetrievalQueryExecutionContext(
            tenant = TENANT,
            campaignsReferences = campaigns,
            from = EVENTS_START,
            until = EVENTS_START.plusSeconds(19),
            aggregationTimeframe = Duration.ofSeconds(1),
            page = page,
            size = size,
            sort = sort
        )

    private fun aggregation(start: Instant, elapsedSeconds: Long, campaign: String, value: String) =
        TimeSeriesAggregationResult(start, Duration.ofSeconds(elapsedSeconds), campaign, BigDecimal(value))

    private fun createBuckets() {
        InfluxDBClientFactory.create(influxDBContainer.url, USERNAME, PASSWORD.toCharArray()).use { client ->
            val organization = client.organizationsApi.findOrganizations().first { it.name == ORGANIZATION }
            listOf(EVENTS_BUCKET, METERS_BUCKET).forEach { client.bucketsApi.createBucket(it, organization) }
        }
    }

    private fun providerConfiguration(bucket: String): InfluxDbMeterDataProviderConfiguration =
        object : InfluxDbMeterDataProviderConfiguration, InfluxDbEventDataProviderConfiguration {
            override val url = influxDBContainer.url
            override val org = ORGANIZATION
            override val bucket = bucket
            override val username = USERNAME
            override val password = PASSWORD
            override val token: String? = null
            override val queryTimeout: Duration = Duration.ofSeconds(10)
            override val prefix = "qalipsis."
        }

    private suspend fun publishEvents() {
        val configuration = InfluxDbEventsConfiguration().apply {
            url = influxDBContainer.url
            username = USERNAME
            password = PASSWORD
            org = ORGANIZATION
            bucket = EVENTS_BUCKET
            lingerPeriod = Duration.ofMinutes(10)
        }
        val meterRegistry: CampaignMeterRegistry = relaxedMockk {
            every { timer(any<String>(), any<String>(), any<String>(), any<Map<String, String>>()) } returns relaxedMockk {
                coJustRun { record(any<Duration>()) }
            }
        }
        val publisher = InfluxDbEventsPublisher(publicationScope, publicationScope.coroutineContext, configuration, meterRegistry)
        publisher.start()
        publisher.coInvokeInvisible<Unit>("performPublish", buildEvents())
        publisher.stop()
    }

    /**
     * Writes an event as the publisher did before QALI-800: escaping the tag values by hand, before the client
     * escapes them again, so that the backslashes are stored.
     */
    private fun writeLegacyEscapedEvent() {
        val point = Point(ESCAPING_EVENT)
            .time(EVENTS_START.plusSeconds(3).toEpochMilli(), WritePrecision.MS)
            .addTag("level", "info")
            .addField("number", 1.0)
        tags(ESCAPING_TENANT, CAMPAIGN_1, "path" to TAG_VALUE_TO_ESCAPE).forEach { tag ->
            point.addTag(tag.key, tag.value.replace(" ", "\\ ").replace(",", "\\,"))
        }
        InfluxDBClientFactory.create(influxDBContainer.url, USERNAME, PASSWORD.toCharArray()).use { client ->
            client.writeApiBlocking.writePoint(EVENTS_BUCKET, ORGANIZATION, point)
        }
    }

    private fun buildEvents(): List<Event> {
        val campaign1Requests = (0 until 20).map { index ->
            Event(
                REQUEST_EVENT, EventLevel.INFO,
                tags = tags(TENANT, CAMPAIGN_1, "step" to "step-${index % 2 + 1}", "minion" to "minion-$index"),
                value = index.toDouble(), timestamp = EVENTS_START.plusSeconds(index.toLong())
            )
        }
        val campaign2Requests = (0 until 10).map { index ->
            Event(
                REQUEST_EVENT, EventLevel.INFO,
                tags = tags(TENANT, CAMPAIGN_2, "step" to "step-1", "minion" to "minion-$index"),
                value = 100.0 + index, timestamp = CAMPAIGN_2_BUCKET.plusSeconds(3L + index)
            )
        }
        val durations = (0 until 5).map { index ->
            Event(
                DURATION_EVENT, EventLevel.INFO,
                tags = tags(TENANT, CAMPAIGN_1, "minion" to "minion-$index", "isExhausted" to "${index == 4}"),
                value = Duration.ofMillis(index + 1L), timestamp = EVENTS_START.plusSeconds(index.toLong())
            )
        }
        val others = listOf(
            Event("startup", EventLevel.INFO, tags = listOf(EventTag("tenant", TENANT)), timestamp = EVENTS_START),
            // Too old to be considered when searching the tags: InfluxDB filters the tags by shard group
            // (7 days by default), so the event is older than the period plus a shard group.
            Event(
                REQUEST_EVENT, EventLevel.INFO, tags = tags(TENANT, CAMPAIGN_1, "step" to "step-old"),
                value = 0.0, timestamp = EVENTS_START.minus(Duration.ofDays(30))
            ),
            Event(
                OTHER_TENANT_EVENT, EventLevel.INFO, tags = tags(OTHER_TENANT, CAMPAIGN_1, "step" to "step-1"),
                value = 1000.0, timestamp = EVENTS_START.plusSeconds(1)
            ),
            Event(
                ESCAPING_EVENT, EventLevel.INFO, tags = tags(ESCAPING_TENANT, CAMPAIGN_1, "path" to TAG_VALUE_TO_ESCAPE),
                value = 2.0, timestamp = EVENTS_START.plusSeconds(2)
            )
        )
        return campaign1Requests + campaign2Requests + durations + others
    }

    private fun tags(tenant: String, campaign: String, vararg others: Pair<String, String>) =
        listOf(EventTag("tenant", tenant), EventTag("campaign", campaign), EventTag("scenario", SCENARIO)) +
                others.map { EventTag(it.first, it.second) }

    private suspend fun publishMeters() {
        val configuration = InfluxDbMeasurementConfiguration().apply {
            url = influxDBContainer.url
            userName = USERNAME
            password = PASSWORD
            org = ORGANIZATION
            bucket = METERS_BUCKET
        }
        val publisher = InfluxdbMeasurementPublisher(configuration, publicationScope)
        publisher.init()
        publisher.coInvokeInvisible<Unit>(
            "performPublish", listOf(
                counter(TENANT, "period", 5.0), counter(OTHER_TENANT, "period", 99.0), timer("period", 10.0)
            )
        )
        delay(PUBLICATION_INTERVAL_MS)
        publisher.coInvokeInvisible<Unit>(
            "performPublish", listOf(counter(TENANT, "period", 7.0), counter(TENANT, "campaign", 12.0), timer("campaign", 30.0))
        )
        publisher.stop()
    }

    private fun counter(tenant: String, scope: String, count: Double) = snapshot(
        Meter.Id(COUNTER_NAME, MeterType.COUNTER, mapOf("tenant" to tenant, "campaign" to CAMPAIGN_1, "scope" to scope)),
        listOf(MeasurementMetric(count, Statistic.COUNT))
    )

    private fun timer(scope: String, count: Double) = snapshot(
        Meter.Id(
            TIMER_NAME, MeterType.TIMER,
            mapOf("tenant" to TENANT, "campaign" to CAMPAIGN_1, "scenario" to SCENARIO, "step" to "step 1", "scope" to scope)
        ),
        listOf(
            MeasurementMetric(count, Statistic.COUNT),
            MeasurementMetric(2_000.0, Statistic.MEAN),
            MeasurementMetric(20_000.0, Statistic.TOTAL_TIME),
            MeasurementMetric(5_000.0, Statistic.MAX),
            DistributionMeasurementMetric(4_900.0, Statistic.PERCENTILE, 99.0)
        )
    )

    private fun snapshot(id: Meter.Id, values: List<Measurement>) = mockk<MeterSnapshot> {
        every { timestamp } returns Instant.now()
        every { meterId } returns id
        every { measurements } returns values
    }

    private companion object {

        const val USERNAME = "user"

        const val PASSWORD = "passpasspass"

        const val EVENTS_BUCKET = "events-bucket"

        const val METERS_BUCKET = "meters-bucket"

        const val TENANT = "my-tenant"

        const val OTHER_TENANT = "other-tenant"

        const val CAMPAIGN_1 = "campaign-1"

        const val CAMPAIGN_2 = "campaign-2"

        const val SCENARIO = "my scenario"

        const val REQUEST_EVENT = "http.request"

        const val DURATION_EVENT = "http.duration"

        const val OTHER_TENANT_EVENT = "other.event"

        const val ESCAPING_TENANT = "escaping-tenant"

        const val ESCAPING_EVENT = "escaping.event"

        const val TAG_VALUE_TO_ESCAPE = "a value, with spaces and commas"

        const val COUNTER_NAME = "requests"

        const val TIMER_NAME = "http-duration"

        const val PUBLICATION_INTERVAL_MS = 50L

        /**
         * The events are recent, since the tags are only searched in the last days.
         */
        val EVENTS_START: Instant = Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.HOURS)

        val CAMPAIGN_2_BUCKET: Instant = EVENTS_START.plus(Duration.ofHours(1))
    }
}
