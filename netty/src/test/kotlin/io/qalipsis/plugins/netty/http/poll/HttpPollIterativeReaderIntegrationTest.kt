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

package io.qalipsis.plugins.netty.http.poll

import assertk.all
import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.each
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isTrue
import assertk.assertions.key
import assertk.assertions.prop
import io.mockk.every
import io.mockk.verify
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpStatusClass
import io.qalipsis.api.context.StepStartStopContext
import io.qalipsis.api.events.EventsLogger
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.api.meters.Counter
import io.qalipsis.api.meters.Throughput
import io.qalipsis.api.meters.Timer
import io.qalipsis.plugins.netty.EventLoopGroupSupplier
import io.qalipsis.plugins.netty.NativeTransportUtils
import io.qalipsis.plugins.netty.ServerUtils
import io.qalipsis.plugins.netty.http.request.SimpleHttpRequest
import io.qalipsis.plugins.netty.http.response.HttpResponse
import io.qalipsis.plugins.netty.http.response.JsonHttpBodyDeserializer
import io.qalipsis.plugins.netty.http.response.ResponseConverter
import io.qalipsis.plugins.netty.http.server.HttpServer
import io.qalipsis.plugins.netty.http.spec.HttpClientConfiguration
import io.qalipsis.test.mockk.relaxedMockk
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.RegisterExtension

/**
 * Polls the test HTTP server, which describes each received request as JSON.
 */
internal class HttpPollIterativeReaderIntegrationTest {

    private lateinit var coroutineScope: CoroutineScope

    private val eventLoopGroupSupplier = relaxedMockk<EventLoopGroupSupplier> {
        every { getGroup() } answers { NativeTransportUtils.getEventLoopGroup() }
    }

    private val failures = relaxedMockk<Counter> { every { report(any()) } returns this }

    private val successes = relaxedMockk<Counter> { every { report(any()) } returns this }

    private val meterRegistry = relaxedMockk<CampaignMeterRegistry> {
        every { counter(any<String>(), any<String>(), any<String>(), any<Map<String, String>>()) } returns
                relaxedMockk<Counter> { every { report(any()) } returns this }
        every { counter(any<String>(), any<String>(), "netty-http-poll-failures", any<Map<String, String>>()) } returns failures
        every { counter(any<String>(), any<String>(), "netty-http-poll-successes", any<Map<String, String>>()) } returns successes
        every { timer(any<String>(), any<String>(), any<String>(), any<Map<String, String>>()) } returns
                relaxedMockk<Timer> { every { report(any()) } returns this }
        every { throughput(any<String>(), any<String>(), any<String>(), any(), any(), any<Map<String, String>>()) } returns
                relaxedMockk<Throughput> { every { report(any()) } returns this }
    }

    private val eventsLogger = relaxedMockk<EventsLogger>()

    private val context = StepStartStopContext("my-campaign", "my-scenario", "my-dag", "my-poll", 1)

    @BeforeEach
    fun setUp() {
        coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @AfterEach
    fun tearDown() {
        coroutineScope.cancel()
    }

    @Test
    @Timeout(20)
    fun `given a server answering when polling then each request is built from the last record of the former poll`() {
        val reader = reader(
            port = httpServer.port,
            requestFactory = { last ->
                val previous = (last?.value as Map<*, *>?)?.let { parameterAfter(it) } ?: -1
                SimpleHttpRequest(HttpMethod.GET, "/poll").addParameter("after", "${previous + 1}")
            }
        )

        val results = try {
            reader.start(context)
            runBlocking { List(3) { reader.next() } }
        } finally {
            reader.stop(context)
        }

        assertThat(results.map { result -> parameterAfter(result.records.single().value as Map<*, *>) })
            .containsOnly(0, 1, 2)
        assertThat(results).each { result ->
            result.prop(HttpPollResults<*>::meters).all {
                prop(HttpPollMeters::fetchedRecords).isEqualTo(1)
                prop(HttpPollMeters::receivedBytes).isGreaterThan(0)
            }
            result.transform { it.records.single() }.all {
                prop(HttpPollRecord<*>::index).isEqualTo(0)
                prop(HttpPollRecord<*>::status).isEqualTo(200)
                prop(HttpPollRecord<*>::headers).key("content-type").isEqualTo("application/json")
            }
        }
        verify(atLeast = 3) { successes.increment() }
    }

    @Test
    @Timeout(20)
    fun `given a response with a refused status when polling then a failure is recorded and the polling goes on`() {
        val reader = reader(
            port = httpServer.port,
            requestFactory = { SimpleHttpRequest(HttpMethod.GET, "/status").addParameter("status", "503") }
        )

        try {
            reader.start(context)

            verify(timeout = 10_000, atLeast = 2) { failures.increment() }
            verify(timeout = 10_000, atLeast = 2) { eventsLogger.warn("netty.http-poll.failure", any(), any(), tags = any<Map<String, String>>()) }
            assertThat(runBlocking { reader.hasNext() }).isTrue()
        } finally {
            reader.stop(context)
        }
        verify(exactly = 0) { successes.increment() }
    }

    @Test
    @Timeout(20)
    fun `given an unreachable server when polling then a failure is recorded and the polling goes on`() {
        val reader = reader(
            port = ServerUtils.availableTcpPort(),
            requestFactory = { SimpleHttpRequest(HttpMethod.GET, "/poll") }
        )

        try {
            reader.start(context)

            verify(timeout = 10_000, atLeast = 2) { failures.increment() }
        } finally {
            reader.stop(context)
        }
    }

    private fun reader(
        port: Int,
        requestFactory: suspend io.qalipsis.plugins.netty.http.HttpRequestBuilder.(HttpPollRecord<*>?) -> io.qalipsis.plugins.netty.http.request.HttpRequest<*>
    ) = HttpPollIterativeReader<Any?>(
        coroutineScope = coroutineScope,
        clientConfiguration = HttpClientConfiguration().apply {
            url("http://localhost:$port")
            keepConnectionAlive = true
            connectTimeout = Duration.ofSeconds(1)
        },
        eventLoopGroupSupplier = eventLoopGroupSupplier,
        requestFactory = requestFactory,
        responseConverter = ResponseConverter(Map::class, listOf(JsonHttpBodyDeserializer())),
        recordsExtractor = { response: HttpResponse<*> -> listOfNotNull(response.body) },
        acceptedStatus = { status: HttpResponseStatus -> status.codeClass() == HttpStatusClass.SUCCESS },
        pollDelay = Duration.ofMillis(50),
        eventsLogger = eventsLogger,
        meterRegistry = meterRegistry
    )

    private fun parameterAfter(body: Map<*, *>): Int =
        ((body["parameters"] as Map<*, *>)["after"] as List<*>).single().toString().toInt()

    companion object {

        @JvmField
        @RegisterExtension
        val httpServer = HttpServer.new()
    }
}
