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

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import com.influxdb.client.kotlin.InfluxDBClientKotlin
import com.influxdb.exceptions.BadRequestException
import com.influxdb.exceptions.UnauthorizedException
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.justRun
import io.mockk.verify
import io.qalipsis.test.mockk.WithMockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

@WithMockk
internal class SessionRenewingClientTest {

    @MockK
    private lateinit var refusedClient: InfluxDBClientKotlin

    @MockK
    private lateinit var renewedClient: InfluxDBClientKotlin

    @MockK
    private lateinit var clientFactory: () -> InfluxDBClientKotlin

    @Test
    fun `given a session refused as unauthorized when executing then the client is renewed and the operation retried once`() =
        runBlocking<Unit> {
            every { clientFactory() } returnsMany listOf(refusedClient, renewedClient)
            justRun { refusedClient.close() }
            val client = SessionRenewingClient(clientFactory)

            val results = (1..2).map {
                client.execute { influxDbClient ->
                    if (influxDbClient === refusedClient) throw UnauthorizedException(null) else RESULT
                }
            }

            assertThat(results).isEqualTo(listOf(RESULT, RESULT))
            verify(exactly = 2) { clientFactory() }
            verify(exactly = 1) { refusedClient.close() }
        }

    @Test
    fun `given a renewed session refused again when executing then the failure is thrown`() = runBlocking<Unit> {
        every { clientFactory() } returnsMany listOf(refusedClient, renewedClient)
        justRun { refusedClient.close() }
        val client = SessionRenewingClient(clientFactory)

        assertFailure { client.execute<String> { throw UnauthorizedException(null) } }
            .isInstanceOf(UnauthorizedException::class)

        verify(exactly = 2) { clientFactory() }
    }

    @Test
    fun `given an operation failing for another reason when executing then the failure is thrown without renewal`() =
        runBlocking<Unit> {
            every { clientFactory() } returns refusedClient
            val client = SessionRenewingClient(clientFactory)

            assertFailure { client.execute<String> { throw BadRequestException(null) } }
                .isInstanceOf(BadRequestException::class)

            verify(exactly = 1) { clientFactory() }
            verify(exactly = 0) { refusedClient.close() }
        }

    private companion object {

        const val RESULT = "the-result"
    }
}
