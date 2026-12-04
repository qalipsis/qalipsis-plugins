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

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import io.mockk.coEvery
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.report.TimeSeriesAggregationResult
import io.qalipsis.api.report.TimeSeriesValues
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MockKExtension::class)
internal class ElasticsearchTimeSeriesDataProviderTest {

    @MockK
    private lateinit var eventsClient: ElasticsearchDataClient

    private val start = Instant.parse("2026-01-01T00:00:00Z")

    private val eventsQuery =
        ElasticsearchPreparedQuery(dataType = ElasticsearchDataType.EVENTS, filter = json("{}")).serialize()

    private val metersQuery =
        ElasticsearchPreparedQuery(dataType = ElasticsearchDataType.METERS, filter = json("{}")).serialize()

    private val aggregationContext = AggregationQueryExecutionContext(
        "tenant", setOf("campaign"), from = start, until = start.plusSeconds(10), aggregationTimeframe = Duration.ofSeconds(1)
    )

    @Test
    fun `given failing, invalid and disabled queries when aggregating then only the successful ones are returned`() =
        runBlocking {
            // given
            every { eventsClient.queryTimeout } returns Duration.ofSeconds(5)
            coEvery { eventsClient.supportsFixedInterval() } returns true
            coEvery { eventsClient.search(match { it.toString().contains("\"term\":{\"name\":\"failing\"}") }) } throws
                    RuntimeException("Failure")
            coEvery { eventsClient.search(match { !it.toString().contains("failing") }) } returns json(
                """{"aggregations":{"campaigns":{"buckets":[{"key":"campaign","buckets":{"buckets":[{"key":${start.toEpochMilli()},"doc_count":2}]}}]}}}"""
            )
            val failingQuery = ElasticsearchPreparedQuery(
                dataType = ElasticsearchDataType.EVENTS, filter = json("""{"term":{"name":"failing"}}""")
            ).serialize()
            val provider = ElasticsearchTimeSeriesDataProvider(eventsClient, null, Dispatchers.Default)

            // when
            val result = provider.executeAggregations(
                mapOf("ok" to eventsQuery, "failing" to failingQuery, "invalid" to "{", "meters" to metersQuery),
                aggregationContext
            )

            // then
            assertThat(result).isEqualTo(
                mapOf(
                    "ok" to TimeSeriesValues(
                        listOf(TimeSeriesAggregationResult(start, Duration.ZERO, "campaign", BigDecimal.valueOf(2)))
                    )
                )
            )
        }

    @Test
    fun `given a query exceeding the timeout when retrieving records then it is ignored`() = runBlocking {
        // given
        every { eventsClient.queryTimeout } returns Duration.ofMillis(100)
        coEvery { eventsClient.count(any()) } coAnswers { awaitCancellation() }
        coEvery { eventsClient.search(any()) } coAnswers { awaitCancellation() }
        val provider = ElasticsearchTimeSeriesDataProvider(eventsClient, null, Dispatchers.Default)

        // when
        val result = provider.retrieveRecords(
            mapOf("slow" to eventsQuery),
            DataRetrievalQueryExecutionContext(
                "tenant", setOf("campaign"), from = start, until = start.plusSeconds(10), aggregationTimeframe = Duration.ofSeconds(1)
            )
        )

        // then
        assertThat(result).isEmpty()
    }

    @Test
    fun `given the meters provider is disabled when retrieving the campaign meters then nothing is returned`() = runBlocking {
        val provider = ElasticsearchTimeSeriesDataProvider(eventsClient, null, Dispatchers.Default)

        assertThat(provider.retrieveCampaignMeters("tenant", listOf("campaign"))).isEmpty()
    }

    @Test
    fun `given the storage statistics when estimating the used storage then the share of the tenant is returned`() = runBlocking {
        // given
        val metersClient = mockk<ElasticsearchDataClient>()
        coEvery { eventsClient.primaryStoreSize() } returns 1000
        coEvery { eventsClient.count(QueryDsl.matchAll()) } returns 10
        coEvery { eventsClient.count(QueryDsl.term(DocumentFields.TENANT, "tenant")) } returns 4
        coEvery { metersClient.primaryStoreSize() } throws RuntimeException("Failure")
        coEvery { metersClient.count(any()) } returns 1
        val provider = ElasticsearchTimeSeriesDataProvider(eventsClient, metersClient, Dispatchers.Default)

        // when
        val storage = provider.retrieveUsedStorage("tenant")

        // then
        assertThat(storage).isEqualTo(400L)
    }

    @Test
    fun `given no document when estimating the used storage then zero is returned`() = runBlocking {
        // given
        coEvery { eventsClient.primaryStoreSize() } returns 1000
        coEvery { eventsClient.count(any()) } returns 0
        val provider = ElasticsearchTimeSeriesDataProvider(eventsClient, null, Dispatchers.Default)

        // then
        assertThat(provider.retrieveUsedStorage("tenant")).isEqualTo(0L)
    }
}
