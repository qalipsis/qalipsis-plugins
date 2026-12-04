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
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.prop
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.slot
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.report.TimeSeriesAggregationResult
import io.qalipsis.api.report.TimeSeriesValues
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MockKExtension::class)
internal class AggregationExecutorsTest {

    @MockK
    private lateinit var client: ElasticsearchDataClient

    private val start = Instant.parse("2026-01-01T00:00:00Z")

    private val scope = ExecutionScope(
        "tenant", setOf("Campaign-1", "Campaign-2"), emptySet(), emptySet(), start, start.plusSeconds(60), Duration.ofSeconds(10)
    )

    @Test
    fun `given events buckets when aggregating then the values and elapsed times are computed per campaign`() = runBlocking {
        // given
        val request = slot<JsonNode>()
        every { client.maxRecords } returns 100
        coEvery { client.supportsFixedInterval() } returns true
        coEvery { client.search(capture(request)) } returns json(
            """{"aggregations":{"campaigns":{"buckets":[
                {"key":"campaign-1","buckets":{"buckets":[
                    {"key":${start.toEpochMilli()},"doc_count":2,"metric":{"values":{"99.0":12.5}}},
                    {"key":${start.plusSeconds(10).toEpochMilli()},"doc_count":1,"metric":{"values":{"99.0":null}}}
                ]}},
                {"key":"campaign-2","buckets":{"buckets":[
                    {"key":${start.plusSeconds(20).toEpochMilli()},"doc_count":4,"metric":{"values":{"99.0":3}}}
                ]}}
            ]}}}"""
        )
        val preparedQuery = ElasticsearchPreparedQuery(
            dataType = ElasticsearchDataType.EVENTS,
            filter = json("{}"),
            fieldPath = "number",
            aggregation = QueryAggregationOperator.PERCENTILE_99,
            metric = json("""{"percentiles":{"field":"number","percents":[99.0]}}""")
        )

        // when
        val result = EventAggregationExecutor(client, preparedQuery, scope).execute()

        // then
        assertThat(result).all {
            prop(TimeSeriesValues::summary).isNull()
            prop(TimeSeriesValues::values).containsExactly(
                TimeSeriesAggregationResult(start, Duration.ZERO, "Campaign-1", BigDecimal("12.5")),
                TimeSeriesAggregationResult(start.plusSeconds(10), Duration.ofSeconds(10), "Campaign-1", null),
                TimeSeriesAggregationResult(start.plusSeconds(20), Duration.ZERO, "Campaign-2", BigDecimal("3"))
            )
        }
        assertThat(request.captured.path("aggs").path("campaigns")).isJsonEqualTo(
            """{"terms":{"field":"tags.campaign","size":2,"order":{"_key":"asc"}},
                "aggs":{"buckets":{"date_histogram":{"field":"@timestamp","fixed_interval":"10000ms","min_doc_count":1},
                "aggs":{"metric":{"percentiles":{"field":"number","percents":[99.0]}}}}}}"""
        )
    }

    @Test
    fun `given a count on an old Elasticsearch when aggregating then the legacy interval and doc count are used`() = runBlocking {
        // given
        val request = slot<JsonNode>()
        coEvery { client.supportsFixedInterval() } returns false
        coEvery { client.search(capture(request)) } returns json(
            """{"aggregations":{"campaigns":{"buckets":[{"key":"campaign-1","buckets":{"buckets":[{"key":${start.toEpochMilli()},"doc_count":7}]}}]}}}"""
        )
        val preparedQuery = ElasticsearchPreparedQuery(dataType = ElasticsearchDataType.EVENTS, filter = json("{}"))

        // when
        val result = EventAggregationExecutor(client, preparedQuery, scope).execute()

        // then
        assertThat(result.values).containsExactly(TimeSeriesAggregationResult(start, Duration.ZERO, "Campaign-1", BigDecimal.valueOf(7)))
        assertThat(request.captured.path("aggs").path("campaigns").path("aggs").path("buckets")).isJsonEqualTo(
            """{"date_histogram":{"field":"@timestamp","interval":"10000ms","min_doc_count":1}}"""
        )
    }

    @Test
    fun `given extended stats when aggregating the standard deviation then the sample standard deviation is returned`() =
        runBlocking {
            // given
            coEvery { client.supportsFixedInterval() } returns true
            // Values 2, 4, 4, 4, 5, 5, 7, 9: population variance 4, sample standard deviation sqrt(32/7).
            coEvery { client.search(any()) } returns json(
                """{"aggregations":{"campaigns":{"buckets":[{"key":"campaign-1","buckets":{"buckets":[
                    {"key":${start.toEpochMilli()},"doc_count":8,"metric":{"count":8,"variance":4.0,"std_deviation":2.0}},
                    {"key":${start.plusSeconds(10).toEpochMilli()},"doc_count":1,"metric":{"count":1,"variance":0.0,"std_deviation":0.0}}
                ]}}]}}}"""
            )
            val preparedQuery = ElasticsearchPreparedQuery(
                dataType = ElasticsearchDataType.EVENTS,
                filter = json("{}"),
                fieldPath = "number",
                aggregation = QueryAggregationOperator.STANDARD_DEVIATION,
                metric = json("""{"extended_stats":{"field":"number"}}""")
            )

            // when
            val result = EventAggregationExecutor(client, preparedQuery, scope).execute()

            // then
            assertThat(result.values).containsExactly(
                TimeSeriesAggregationResult(start, Duration.ZERO, "Campaign-1", BigDecimal("2.138089935299395")),
                TimeSeriesAggregationResult(start.plusSeconds(10), Duration.ofSeconds(10), "Campaign-1", null)
            )
        }

    @Test
    fun `given meters snapshots when aggregating then the campaign scope provides the summary`() = runBlocking {
        // given
        val request = slot<ObjectNode>()
        coEvery { client.searchAll(capture(request)) } returns listOf(
            json(meterHit(start, "campaign-1", "period", 1.0)),
            json(meterHit(start.plusSeconds(10), "campaign-1", "period", 2.0)),
            json(meterHit(start.plusSeconds(15), "campaign-1", "campaign", 3.0)),
            json(meterHit(start.plusSeconds(20), "campaign-2", "period", 4.0))
        )
        val preparedQuery = ElasticsearchPreparedQuery(
            dataType = ElasticsearchDataType.METERS, filter = json("{}"), fieldPath = "metrics.count"
        )

        // when
        val result = MeterAggregationExecutor(client, preparedQuery, scope).execute()

        // then
        assertThat(result).all {
            prop(TimeSeriesValues::values).containsExactly(
                TimeSeriesAggregationResult(start, Duration.ZERO, "Campaign-1", BigDecimal("1.0")),
                TimeSeriesAggregationResult(start.plusSeconds(10), Duration.ofSeconds(10), "Campaign-1", BigDecimal("2.0")),
                TimeSeriesAggregationResult(start.plusSeconds(20), Duration.ZERO, "Campaign-2", BigDecimal("4.0"))
            )
            prop(TimeSeriesValues::summary).isEqualTo(
                TimeSeriesAggregationResult(start.plusSeconds(15), Duration.ZERO, "Campaign-1", BigDecimal("3.0"))
            )
        }
        // All the snapshots are read, without a limit of size in the request.
        assertThat(request.captured.has("size")).isFalse()
        // Only the doc values are read, the stored fields are too expensive to load.
        assertThat(request.captured.path("stored_fields").asText()).isEqualTo("_none_")
        assertThat(request.captured.path("_source").asBoolean(true)).isFalse()
    }

    private fun meterHit(timestamp: Instant, campaign: String, scope: String, value: Double) =
        """{"fields":{"@timestamp":["${timestamp.toEpochMilli()}"],"tags.campaign":["$campaign"],"tags.scope":["$scope"],"metrics.count":[$value]}}"""
}
