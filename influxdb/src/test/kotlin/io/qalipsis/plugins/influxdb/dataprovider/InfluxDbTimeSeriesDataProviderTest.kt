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

import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import com.fasterxml.jackson.databind.ObjectMapper
import com.influxdb.query.FluxRecord
import io.mockk.coEvery
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.test.mockk.WithMockk
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

@WithMockk
internal class InfluxDbTimeSeriesDataProviderTest {

    @MockK
    private lateinit var eventsQueryRunner: InfluxDbQueryRunner

    @MockK
    private lateinit var metersQueryRunner: InfluxDbQueryRunner

    private val objectMapper = ObjectMapper()

    private val context = AggregationQueryExecutionContext(
        tenant = "my-tenant", campaignsReferences = setOf("c1"), from = Instant.EPOCH, until = Instant.EPOCH,
        aggregationTimeframe = Duration.ofSeconds(1)
    )

    @Test
    fun `given failing, timing out and valid queries when aggregating then only the valid results are returned`() =
        runBlocking<Unit> {
            every { eventsQueryRunner.bucket } returns "events"
            coEvery { eventsQueryRunner.execute("valid") } returns emptyList()
            coEvery { eventsQueryRunner.execute("failing") } throws RuntimeException("Boom")
            coEvery { eventsQueryRunner.execute("slow") } coAnswers { withTimeout(1) { delay(1000) }; emptyList() }
            val provider = InfluxDbTimeSeriesDataProvider(objectMapper, eventsQueryRunner, null, null)

            val result = provider.executeAggregations(
                mapOf(
                    "valid" to eventQuery("valid"),
                    "failing" to eventQuery("failing"),
                    "slow" to eventQuery("slow"),
                    "meters" to objectMapper.writeValueAsString(InfluxDbPreparedQuery(1, DataType.METER, "valid", "", "")),
                    "invalid" to "{"
                ),
                context
            )

            assertThat(result.keys).containsOnly("valid")
        }

    @Test
    fun `given the meters provider is disabled when retrieving the campaign meters then nothing is returned`() =
        runBlocking<Unit> {
            val provider = InfluxDbTimeSeriesDataProvider(objectMapper, eventsQueryRunner, null, null)

            assertThat(provider.retrieveCampaignMeters("my-tenant", listOf("c1"))).isEmpty()
        }

    @Test
    fun `given a failing estimation when retrieving the used storage then the other estimations are summed`() =
        runBlocking<Unit> {
            every { eventsQueryRunner.bucket } returns "events"
            every { metersQueryRunner.bucket } returns "meters"
            coEvery { eventsQueryRunner.execute(any()) } throws TimeoutCancellationExceptionFactory.create()
            coEvery { metersQueryRunner.execute(any()) } returns listOf(FluxRecord(0).apply { values["_value"] = 10L })
            val provider = InfluxDbTimeSeriesDataProvider(objectMapper, eventsQueryRunner, metersQueryRunner, null)

            assertThat(provider.retrieveUsedStorage("my-tenant")).isEqualTo(160L)
        }

    private fun eventQuery(aggregation: String) =
        objectMapper.writeValueAsString(InfluxDbPreparedQuery(1, DataType.EVENT, aggregation, "", ""))

    private object TimeoutCancellationExceptionFactory {

        fun create(): TimeoutCancellationException = runBlocking {
            runCatching { withTimeout(1) { delay(1000) } }.exceptionOrNull() as TimeoutCancellationException
        }
    }
}
