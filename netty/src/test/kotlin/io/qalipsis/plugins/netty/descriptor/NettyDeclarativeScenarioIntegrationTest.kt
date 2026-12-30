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

package io.qalipsis.plugins.netty.descriptor

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isNotEqualTo
import io.qalipsis.plugins.netty.ServerUtils
import io.qalipsis.plugins.netty.http.server.HttpServer
import io.qalipsis.plugins.netty.tcp.server.TcpServer
import io.qalipsis.plugins.netty.udp.server.UdpServer
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of the plugin.
 */
internal class NettyDeclarativeScenarioIntegrationTest {

    @AfterEach
    fun tearDown() {
        tcpRequests.clear()
        udpRequests.set(0)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative HTTP scenario`() {
        val requestsBefore = httpServer.requestCount

        val exitCode = run("yaml-netty-simple-http1-world", "netty.http.port=${httpServer.port}")

        assertThat(exitCode).isEqualTo(0)
        assertThat(httpServer.requestCount - requestsBefore).isEqualTo(20 * (1 + 50))
    }

    @Test
    @Timeout(30)
    fun `should run the declarative HTTP scenario with pooling`() {
        val requestsBefore = httpServer.requestCount

        val exitCode = run("yaml-netty-pooled-http1-world", "netty.http.port=${httpServer.port}")

        assertThat(exitCode).isEqualTo(0)
        assertThat(httpServer.requestCount - requestsBefore).isEqualTo(200 * (1 + 50))
    }

    @Test
    @Timeout(30)
    fun `should run the declarative HTTP scenario with connections opened at start`() {
        val requestsBefore = httpServer.requestCount

        val exitCode = run("yaml-netty-warmup-http1-world", "netty.http.port=${httpServer.port}")

        assertThat(exitCode).isEqualTo(0)
        assertThat(httpServer.requestCount - requestsBefore).isEqualTo(20 * (1 + 50))
    }

    @Test
    @Timeout(30)
    fun `should send the requests built from templates and verify their JSON responses`() {
        val requestsBefore = httpServer.requestCount

        val exitCode = run("yaml-netty-http-json", "netty.http.json.port=${httpServer.port}")

        assertThat(exitCode).isEqualTo(0)
        assertThat(httpServer.requestCount - requestsBefore).isEqualTo(2 * 2)
    }

    @Test
    @Timeout(30)
    fun `should fail when a verification of the JSON response fails`() {
        // The body sent contains another quantity than the one verified.
        val exitCode = run(
            "yaml-netty-http-json", "netty.http.json.port=${httpServer.port}", "netty.http.json.quantity=3"
        )

        assertThat(exitCode).isNotEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should poll the HTTP server with requests built from the last record`() {
        val requestsBefore = httpServer.requestCount

        val exitCode = run("yaml-netty-http-poll", "netty.http.poll.port=${httpServer.port}")

        assertThat(exitCode).isEqualTo(0)
        assertThat(httpServer.requestCount - requestsBefore).isGreaterThanOrEqualTo(3)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative TCP scenario`() {
        val exitCode = run("yaml-netty-simple-tcp-world", "netty.tcp.port=${tcpServer.port}")

        assertThat(exitCode).isEqualTo(0)
        assertThat(tcpRequests.size).isEqualTo(20 * (1 + 100))
        assertThat(tcpRequests.groupingBy { it }.eachCount()).isEqualTo(
            mapOf("My first TCP request" to 20, "My second TCP request" to 20 * 100)
        )
    }

    @Test
    @Timeout(30)
    fun `should run the declarative TCP scenario with pooling and binary requests`() {
        val exitCode = run("yaml-netty-pooled-tcp-world", "netty.tcp.port=${tcpServer.port}")

        assertThat(exitCode).isEqualTo(0)
        assertThat(tcpRequests.groupingBy { it }.eachCount()).isEqualTo(
            mapOf("My first TCP request" to 200, "My second TCP request" to 200 * 100)
        )
    }

    @Test
    @Timeout(30)
    fun `should run the declarative UDP scenario`() {
        val exitCode = run("yaml-netty-udp-world", "netty.udp.port=${udpServer.port}")

        assertThat(exitCode).isEqualTo(0)
        assertThat(udpRequests.get()).isEqualTo(20 * 5)
    }

    private fun run(scenario: String, vararg configuration: String) =
        QalipsisTestRunner.withScenarios(scenario).withEnvironments("scenario").withConfiguration(*configuration).execute()

    companion object {

        private val tcpRequests = ConcurrentLinkedQueue<String>()

        private val udpRequests = AtomicInteger()

        @JvmField
        @RegisterExtension
        val httpServer = HttpServer.new()

        @JvmField
        @RegisterExtension
        val tcpServer = TcpServer.new(port = ServerUtils.availableTcpPort()) {
            tcpRequests += it.toString(StandardCharsets.UTF_8)
            it
        }

        @JvmField
        @RegisterExtension
        val udpServer = UdpServer.new(port = ServerUtils.availableUdpPort()) {
            udpRequests.incrementAndGet()
            it
        }
    }
}
