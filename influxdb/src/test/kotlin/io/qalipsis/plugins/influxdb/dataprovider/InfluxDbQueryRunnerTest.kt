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
import assertk.assertions.containsExactly
import assertk.assertions.each
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import com.influxdb.client.kotlin.InfluxDBClientKotlin
import com.influxdb.exceptions.UnauthorizedException
import com.influxdb.query.FluxRecord
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.verify
import io.qalipsis.test.mockk.WithMockk
import java.time.Duration
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@WithMockk
internal class InfluxDbQueryRunnerTest {

    @MockK
    private lateinit var refusedClient: InfluxDBClientKotlin

    @MockK
    private lateinit var renewedClient: InfluxDBClientKotlin

    @MockK
    private lateinit var clientFactory: () -> InfluxDBClientKotlin

    private val record = FluxRecord(0)

    @Test
    fun `given a session refused as unauthorized when executing then the client is renewed and the query retried once`() =
        runBlocking<Unit> {
            every { clientFactory() } returnsMany listOf(refusedClient, renewedClient)
            every { refusedClient.getQueryKotlinApi().query(QUERY, ORG) } returns refusedChannel()
            every { refusedClient.close() } returns Unit
            every { renewedClient.getQueryKotlinApi().query(QUERY, ORG) } answers { channelOf(record) }
            val runner = InfluxDbQueryRunner(clientFactory, ORG, "bucket", Duration.ofSeconds(5), renewOnUnauthorized = true)

            assertThat(runner.execute(QUERY)).containsExactly(record)
            assertThat(runner.execute(QUERY)).containsExactly(record)

            verify(exactly = 2) { clientFactory() }
            verify(exactly = 1) {
                refusedClient.getQueryKotlinApi().query(QUERY, ORG)
                refusedClient.close()
            }
            verify(exactly = 2) { renewedClient.getQueryKotlinApi().query(QUERY, ORG) }
        }

    @Test
    fun `given a token refused as unauthorized when executing then the query fails without renewal`() = runBlocking<Unit> {
        every { clientFactory() } returns refusedClient
        every { refusedClient.getQueryKotlinApi().query(QUERY, ORG) } returns refusedChannel()
        val runner = InfluxDbQueryRunner(clientFactory, ORG, "bucket", Duration.ofSeconds(5), renewOnUnauthorized = false)

        assertThat(runCatching { runner.execute(QUERY) }.exceptionOrNull()).isNotNull().isInstanceOf(UnauthorizedException::class)

        verify(exactly = 1) { clientFactory() }
        verify(exactly = 0) { refusedClient.close() }
        confirmVerified(renewedClient)
    }

    @Test
    fun `given more concurrent queries than allowed when executing then they wait for their turn out of the timeout`() = runTest {
        val testScope = this
        var running = 0
        var maxRunning = 0
        every { clientFactory() } returns renewedClient
        every { renewedClient.getQueryKotlinApi().query(QUERY, ORG) } answers {
            maxRunning = maxOf(maxRunning, ++running)
            Channel<FluxRecord>(1).also { channel ->
                testScope.launch {
                    delay(QUERY_DURATION_MS)
                    running--
                    channel.send(record)
                    channel.close()
                }
            }
        }
        val runner = InfluxDbQueryRunner(
            clientFactory, ORG, "bucket", Duration.ofMillis(QUERY_DURATION_MS * 3 / 2), renewOnUnauthorized = true, maxConcurrentQueries = 2
        )

        val results = (1..6).map { async { runner.execute(QUERY) } }.awaitAll()

        assertThat(results).each { it.containsExactly(record) }
        assertThat(maxRunning).isEqualTo(2)
        assertThat(currentTime).isEqualTo(QUERY_DURATION_MS * 3)
    }

    private fun refusedChannel() = Channel<FluxRecord>().apply { close(UnauthorizedException(null)) }

    private fun channelOf(vararg records: FluxRecord) =
        Channel<FluxRecord>(records.size).apply { records.forEach { trySend(it) }; close() }

    private companion object {

        const val QUERY = "my-query"

        const val ORG = "my-org"

        const val QUERY_DURATION_MS = 100L
    }
}
