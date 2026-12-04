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
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import assertk.assertions.key
import assertk.assertions.prop
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.slot
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.query.Page
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.api.report.TimeSeriesRecord
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MockKExtension::class)
internal class GraphiteTimeSeriesDataProviderTest {

    @MockK
    private lateinit var eventsClient: GraphiteHttpApiClient

    @MockK
    private lateinit var metersClient: GraphiteHttpApiClient

    @MockK
    private lateinit var eventsConfiguration: GraphiteEventDataProviderConfiguration

    @MockK
    private lateinit var metersConfiguration: GraphiteMeterDataProviderConfiguration

    private val t0 = Instant.parse("2026-01-01T10:00:00Z")

    private val eventQuery = GraphiteEventQueryGenerator("qalipsis.")
        .prepareQuery("tenant", QueryDescription(QueryClause("name", value = "my-event"))).serialize()

    private val meterQuery = GraphiteMeterQueryGenerator("qalipsis.")
        .prepareQuery("tenant", QueryDescription(fieldName = "count")).serialize()

    private val aggregationContext = AggregationQueryExecutionContext(
        tenant = "tenant", campaignsReferences = setOf("camp-1"), from = t0, until = t0.plusSeconds(60),
        aggregationTimeframe = Duration.ofSeconds(10)
    )

    @BeforeEach
    internal fun setUp() {
        clearMocks(eventsClient, metersClient, eventsConfiguration, metersConfiguration)
        every { eventsConfiguration.prefix } returns "qalipsis."
        every { eventsConfiguration.queryTimeout } returns Duration.ofSeconds(5)
        every { metersConfiguration.prefix } returns "qalipsis."
        every { metersConfiguration.queryTimeout } returns Duration.ofSeconds(5)
        every { metersConfiguration.campaignMetersLookback } returns Duration.ofDays(1)
    }

    /**
     * Scope supervising its jobs, as the IO scope of the recent versions of QALIPSIS does.
     */
    private fun TestScope.ioScope() = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))

    private fun series(tags: Map<String, String>, vararg points: Pair<Long, Double>) =
        GraphiteRenderedSeries("", tags, points.map { (offset, value) -> listOf(value, (t0.epochSecond + offset).toDouble()) })

    @Test
    internal fun `given a failing query when executing aggregations then the other results are returned`() = runTest {
        val provider = GraphiteTimeSeriesDataProvider(eventsClient, metersClient, eventsConfiguration, metersConfiguration, ioScope())
        val target = slot<String>()
        coEvery { eventsClient.render(capture(target), t0.minusSeconds(1), t0.plusSeconds(61)) } returns listOf(
            series(mapOf("campaign" to "camp-1"), 10L to 2.0)
        )
        coEvery { metersClient.render(any(), any(), any()) } throws RuntimeException("Graphite is down")

        val result = provider.executeAggregations(
            mapOf("events" to eventQuery, "meters" to meterQuery, "invalid" to "{}"), aggregationContext
        )

        assertThat(result).all {
            hasSize(1)
            key("events").prop("values") { it.values }.hasSize(1)
        }
        assertThat(target.captured).isEqualTo(
            "groupByTags(setXFilesFactor(summarize(setXFilesFactor(seriesByTag('name=~^qalipsis\\.','level!=','name=qalipsis.my-event'," +
                    "'tenant=tenant','campaign=~^(camp-1)\$'),0),'10s','count',false),0),'sum','campaign')"
        )
    }

    @Test
    internal fun `given a failing query and an IO scope not supervising its jobs when executing aggregations then neither the other queries nor the scope are cancelled`() =
        runTest {
            // The IO scope of QALIPSIS 0.18.5 and before is not supervised: a failing child cancels it.
            val ioScope = CoroutineScope(Job() + UnconfinedTestDispatcher(testScheduler))
            val provider = GraphiteTimeSeriesDataProvider(eventsClient, metersClient, eventsConfiguration, metersConfiguration, ioScope)
            coEvery { eventsClient.render(any(), any(), any()) } returns listOf(series(mapOf("campaign" to "camp-1"), 10L to 2.0))
            coEvery { metersClient.render(any(), any(), any()) } throws RuntimeException("Graphite is down")
            val unsupportedVersion = eventQuery.replace("\"version\":1", "\"version\":2")

            repeat(2) {
                val result = provider.executeAggregations(
                    mapOf("events" to eventQuery, "meters" to meterQuery, "future" to unsupportedVersion), aggregationContext
                )

                assertThat(result).all {
                    hasSize(1)
                    key("events").prop("values") { it.values }.hasSize(1)
                }
            }
            assertThat(ioScope.isActive).isTrue()
        }

    @Test
    internal fun `given a provider not enabled when executing aggregations then the query is ignored`() = runTest {
        val provider = GraphiteTimeSeriesDataProvider(eventsClient, null, eventsConfiguration, null, ioScope())

        val result = provider.executeAggregations(mapOf("meters" to meterQuery), aggregationContext)

        assertThat(result).isEmpty()
    }

    @Test
    internal fun `given events when retrieving records then they are sorted and paged by the client`() = runTest {
        val provider = GraphiteTimeSeriesDataProvider(eventsClient, metersClient, eventsConfiguration, metersConfiguration, ioScope())
        coEvery { eventsClient.render(any(), any(), any()) } returns listOf(
            series(mapOf("name" to "qalipsis.my-event", "campaign" to "camp-1", "level" to "info"), 1L to 1.0, 3L to 3.0),
            series(mapOf("name" to "qalipsis.my-event", "campaign" to "camp-1", "level" to "warn"), 2L to 2.0, 4L to 4.0, 5L to 5.0)
        )
        val context = DataRetrievalQueryExecutionContext(
            tenant = "tenant", campaignsReferences = setOf("camp-1"), from = t0, until = t0.plusSeconds(60),
            aggregationTimeframe = Duration.ofSeconds(10), page = 1, size = 2
        )

        val result = provider.retrieveRecords(mapOf("events" to eventQuery), context)

        assertThat(result).key("events").all {
            prop(Page<TimeSeriesRecord>::totalElements).isEqualTo(5L)
            prop(Page<TimeSeriesRecord>::totalPages).isEqualTo(3)
            prop(Page<TimeSeriesRecord>::page).isEqualTo(1)
            prop(Page<TimeSeriesRecord>::elements).transform { elements -> elements.map { (it as TimeSeriesEvent).number!!.toInt() } }
                .containsExactly(3, 2)
        }
        val ascending = provider.retrieveRecords(mapOf("events" to eventQuery), context.copy(page = 0, sort = "ASC"))
        assertThat(ascending).key("events").prop(Page<TimeSeriesRecord>::elements)
            .transform { elements -> elements.map { it.timestamp } }.containsExactly(t0.plusSeconds(1), t0.plusSeconds(2))
    }

    @Test
    internal fun `given campaign meters when retrieving them then the campaign scope is selected and the meters sorted`() = runTest {
        val provider = GraphiteTimeSeriesDataProvider(eventsClient, metersClient, eventsConfiguration, metersConfiguration, ioScope())
        val target = slot<String>()
        coEvery { metersClient.render(capture(target), any(), any()) } returns listOf(
            series(mapOf("name" to "qalipsis.b", "campaign" to "camp-1", "type" to "counter", "measurement" to "count"), 2L to 1.0),
            series(mapOf("name" to "qalipsis.a", "campaign" to "camp-1", "type" to "counter", "measurement" to "count"), 3L to 2.0, 1L to 4.0)
        )

        val meters = provider.retrieveCampaignMeters("tenant", listOf("Camp-1"), listOf("Sc 1"))

        assertThat(meters.map { it.name to it.count }).containsExactly("a" to 4L, "a" to 2L, "b" to 1L)
        assertThat(meters.map { it.campaign }.toSet()).containsOnly("Camp-1")
        assertThat(target.captured).isEqualTo(
            "seriesByTag('name=~^qalipsis\\.','measurement!=','tenant=tenant','campaign=~^(camp-1)\$','scope=campaign','scenario=~^(sc-1)\$')"
        )
        coVerify { metersClient.render(any(), any(), any()) }
    }

    @Test
    internal fun `given no scenario when retrieving campaign meters then all the scenarios are selected with their original names`() = runTest {
        val provider = GraphiteTimeSeriesDataProvider(eventsClient, metersClient, eventsConfiguration, metersConfiguration, ioScope())
        val target = slot<String>()
        val tags = mapOf(
            "name" to "qalipsis.a", "campaign" to "camp-1", "type" to "counter", "measurement" to "count",
            "scenario" to "scenario-a", "scenario-original" to "%53cenario-%41", "step" to "step-one", "step-original" to "%53tep%20%4fne"
        )
        coEvery { metersClient.render(capture(target), any(), any()) } returns listOf(series(tags, 1L to 4.0))

        val meters = provider.retrieveCampaignMeters("tenant", listOf("Camp-1"), emptyList())

        assertThat(meters.map { Triple(it.campaign, it.scenario, it.tags) })
            .containsExactly(Triple("Camp-1", "Scenario-A", mapOf("step" to "Step One")))
        assertThat(target.captured).isEqualTo(
            "seriesByTag('name=~^qalipsis\\.','measurement!=','tenant=tenant','campaign=~^(camp-1)\$','scope=campaign')"
        )
    }

    @Test
    internal fun `given no meters provider when retrieving campaign meters then the result is empty`() = runTest {
        val provider = GraphiteTimeSeriesDataProvider(eventsClient, null, eventsConfiguration, null, ioScope())

        assertThat(provider.retrieveCampaignMeters("tenant", listOf("camp-1"))).isEmpty()
    }

    @Test
    internal fun `given any tenant when retrieving the used storage then 0 is returned`() = runTest {
        val provider = GraphiteTimeSeriesDataProvider(eventsClient, metersClient, eventsConfiguration, metersConfiguration, ioScope())

        assertThat(provider.retrieveUsedStorage("tenant")).isEqualTo(0L)
    }
}
