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
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.prop
import com.influxdb.query.FluxRecord
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.slot
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.report.TimeSeriesAggregationResult
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.api.report.TimeSeriesRecord
import io.qalipsis.plugins.influxdb.dataprovider.events.InfluxDbEventRecordConverter
import io.qalipsis.test.mockk.WithMockk
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

@WithMockk
internal class FluxQueryExecutorTest {

    @MockK
    private lateinit var queryRunner: InfluxDbQueryRunner

    private val start = Instant.parse("2024-06-01T00:00:00Z")

    @Test
    fun `given meter results when aggregating then the elapsed time is computed per campaign and scope and the summary is split`() =
        runBlocking<Unit> {
            every { queryRunner.bucket } returns "my-bucket"
            val executedQuery = slot<String>()
            coEvery { queryRunner.execute(capture(executedQuery)) } returns listOf(
                result(start, "c1", "period", 1.0),
                result(start.plusSeconds(1), "c1", "campaign", 10.0),
                result(start.plusSeconds(2), "c1", "period", 2.0),
                result(start.plusSeconds(5), "c2", "period", 3L)
            )
            val query = InfluxDbPreparedQuery(1, DataType.METER, "from(bucket: %bucket%) %start% %stop% %every%\n%context-filters%", "", "")

            val values = FluxQueryExecutor(queryRunner).aggregate(
                query, AggregationQueryExecutionContext(
                    tenant = "my-tenant", campaignsReferences = setOf("c1", "c2"),
                    from = start.plusMillis(300), until = start.plusSeconds(6), aggregationTimeframe = Duration.ofSeconds(2)
                )
            )

            assertThat(values.values).containsExactly(
                TimeSeriesAggregationResult(start, Duration.ZERO, "c1", BigDecimal.valueOf(1.0)),
                TimeSeriesAggregationResult(start.plusSeconds(2), Duration.ofSeconds(2), "c1", BigDecimal.valueOf(2.0)),
                TimeSeriesAggregationResult(start.plusSeconds(5), Duration.ZERO, "c2", BigDecimal.valueOf(3L))
            )
            assertThat(values.summary).isEqualTo(
                TimeSeriesAggregationResult(start.plusSeconds(1), Duration.ZERO, "c1", BigDecimal.valueOf(10.0))
            )
            assertThat(executedQuery.captured).isEqualTo(
                """from(bucket: "my-bucket") time(v: "2024-06-01T00:00:00Z") time(v: "2024-06-01T00:00:08Z") 2000ms""" + "\n" +
                        """|> filter(fn: (r) => r["tenant"] == "my-tenant" and (r["campaign"] == "c1" or r["campaign"] == "c2"))""" +
                        "\n  " + """|> filter(fn: (r) => not exists r["scenario"] and not exists r["zone"])"""
            )
        }

    @Test
    fun `given event results when aggregating then there is no summary`() = runBlocking<Unit> {
        every { queryRunner.bucket } returns "my-bucket"
        coEvery { queryRunner.execute(any()) } returns listOf(result(start, "c1", null, 4L))

        val values = FluxQueryExecutor(queryRunner).aggregate(
            InfluxDbPreparedQuery(1, DataType.EVENT, "", "", ""),
            AggregationQueryExecutionContext("my-tenant", setOf("c1"), from = start, until = start, aggregationTimeframe = Duration.ofSeconds(1))
        )

        assertThat(values.values).containsExactly(TimeSeriesAggregationResult(start, Duration.ZERO, "c1", BigDecimal.valueOf(4L)))
        assertThat(values.summary).isNull()
    }

    @Test
    fun `given a page request when retrieving then the count and the records are combined`() = runBlocking<Unit> {
        every { queryRunner.bucket } returns "my-bucket"
        coEvery { queryRunner.execute("count") } returns
                listOf(FluxRecord(0).apply { values["_measurement"] = 21L })
        coEvery { queryRunner.execute("select false 5 10") } returns
                listOf(FluxRecord(0).apply { values += mapOf("_time" to this@FluxQueryExecutorTest.start, "_measurement" to "my-event", "level" to "info") })

        val page = FluxQueryExecutor(queryRunner).retrieve(
            InfluxDbPreparedQuery(1, DataType.EVENT, "", "count", "select %descending% %limit% %offset%"),
            DataRetrievalQueryExecutionContext(
                "my-tenant", setOf("c1"), from = start, until = start, aggregationTimeframe = Duration.ofSeconds(1),
                page = 2, size = 5, sort = "ASC"
            ),
            InfluxDbEventRecordConverter()
        )

        assertThat(page).all {
            prop("page") { it.page }.isEqualTo(2)
            prop("totalElements") { it.totalElements }.isEqualTo(21L)
            prop("totalPages") { it.totalPages }.isEqualTo(5)
            prop("elements") { it.elements }.containsExactly(TimeSeriesEvent("my-event", "info", start))
        }
    }

    @Test
    fun `given a page query when retrieving then the records are retrieved in the time range of the page only`() =
        runBlocking<Unit> {
            val newest = start.plusSeconds(10)
            val oldest = start.plusSeconds(8)
            every { queryRunner.bucket } returns "my-bucket"
            coEvery { queryRunner.execute("count") } returns listOf(FluxRecord(0).apply { values["_value"] = 21L })
            // The page starts with the second of the two records sharing the newest time.
            coEvery { queryRunner.execute("page true 3 6") } returns listOf(time(newest), time(start.plusSeconds(9)), time(oldest))
            coEvery {
                queryRunner.execute("select true ${Int.MAX_VALUE} 0 ${FluxLiterals.time(oldest)} ${FluxLiterals.time(newest.plusNanos(1))}")
            } returns listOf(event("e1", newest), event("e2", newest), event("e3", start.plusSeconds(9)), event("e4", oldest))

            val page = FluxQueryExecutor(queryRunner).retrieve(
                InfluxDbPreparedQuery(
                    1, DataType.EVENT, "", "count",
                    "select %descending% %limit% %offset% %start% %stop%", "page %descending% %limit% %offset%"
                ),
                DataRetrievalQueryExecutionContext(
                    "my-tenant", setOf("c1"), from = start, until = start, aggregationTimeframe = Duration.ofSeconds(1),
                    page = 2, size = 3, sort = null
                ),
                InfluxDbEventRecordConverter()
            )

            assertThat(page).all {
                prop("totalElements") { it.totalElements }.isEqualTo(21L)
                prop("totalPages") { it.totalPages }.isEqualTo(7)
                prop("names") { it.elements.map(TimeSeriesRecord::name) }.containsExactly("e2", "e3", "e4")
            }
        }

    @Test
    fun `given a page query returning no time when retrieving then no record is retrieved`() = runBlocking<Unit> {
        every { queryRunner.bucket } returns "my-bucket"
        coEvery { queryRunner.execute("count") } returns listOf(FluxRecord(0).apply { values["_value"] = 0L })
        coEvery { queryRunner.execute("page true 3 0") } returns emptyList()

        val page = FluxQueryExecutor(queryRunner).retrieve(
            InfluxDbPreparedQuery(1, DataType.EVENT, "", "count", "select", "page %descending% %limit% %offset%"),
            DataRetrievalQueryExecutionContext(
                "my-tenant", setOf("c1"), from = start, until = start, aggregationTimeframe = Duration.ofSeconds(1), size = 3
            ),
            InfluxDbEventRecordConverter()
        )

        assertThat(page.elements).isEmpty()
        coVerify(exactly = 0) { queryRunner.execute("select") }
    }

    private fun time(time: Instant) = FluxRecord(0).apply { values["_time"] = time }

    private fun event(name: String, time: Instant) = FluxRecord(0).apply {
        values += mapOf("_time" to time, "_measurement" to name, "level" to "info")
    }

    private fun result(time: Instant, campaign: String, scope: String?, value: Number) = FluxRecord(0).apply {
        values += listOfNotNull("_time" to time, "campaign" to campaign, scope?.let { "scope" to it }, "_value" to value)
    }
}
