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

import assertk.all
import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.multipart.FileUpload
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.netty.ByteArrayRequestBuilderImpl
import io.qalipsis.plugins.netty.http.HttpRequestBuilderImpl
import io.qalipsis.plugins.netty.http.poll.HttpPollRecord
import io.qalipsis.plugins.netty.http.poll.HttpPollStepSpecificationImpl
import io.qalipsis.plugins.netty.http.request.FormOrMultipartHttpRequest
import io.qalipsis.plugins.netty.http.request.SimpleHttpRequest
import io.qalipsis.plugins.netty.http.response.DefaultHttpResponse
import io.qalipsis.plugins.netty.http.response.HttpResponse
import io.qalipsis.plugins.netty.http.spec.CloseHttpClientStepSpecification
import io.qalipsis.plugins.netty.http.spec.HttpClientStepSpecificationImpl
import io.qalipsis.plugins.netty.http.spec.HttpProxyType
import io.qalipsis.plugins.netty.http.spec.HttpVersion
import io.qalipsis.plugins.netty.http.spec.QueryHttpClientStepSpecification
import io.qalipsis.plugins.netty.socket.ConnectionStrategyConfiguration
import io.qalipsis.plugins.netty.socket.ConnectionStrategyType
import io.qalipsis.plugins.netty.tcp.spec.CloseTcpClientStepSpecification
import io.qalipsis.plugins.netty.tcp.spec.QueryTcpClientStepSpecification
import io.qalipsis.plugins.netty.tcp.spec.TcpClientStepSpecificationImpl
import io.qalipsis.plugins.netty.tcp.spec.TcpProxyType
import io.qalipsis.plugins.netty.udp.spec.UdpClientStepSpecification
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant

/**
 * Verifies the binding of the netty steps written in declarative scenarios.
 */
internal class NettyBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @Test
    fun `should bind an HTTP step with all its connection options`() {
        val step = bind<HttpClientStepSpecificationImpl<*, *>>(
            """
            - netty.http:
                connect:
                  url: https://example.com/api
                  version: HTTP_2_0
                  connectTimeout: 3s
                  noDelay: false
                  keepConnectionAlive: false
                  readTimeout: 4s
                  charset: ISO-8859-1
                  maxContentLength: 2097152
                  inflate: true
                  maxRedirections: 3
                  tls: { disableCertificateVerification: true }
                  pool: { size: 4 }
                  proxy: { type: SOCKS5, host: proxy, port: 1080, username: user, password: pass }
                request: /hello
                deserialize: json
            """
        )

        assertThat(step.connectionConfiguration).all {
            transform { it.version }.isEqualTo(HttpVersion.HTTP_2_0)
            transform { it.scheme to it.contextPath }.isEqualTo("https" to "/api")
            transform { it.connectTimeout }.isEqualTo(Duration.ofSeconds(3))
            transform { it.noDelay to it.keepConnectionAlive }.isEqualTo(false to false)
            transform { it.readTimeout }.isEqualTo(Duration.ofSeconds(4))
            transform { it.charset }.isEqualTo(Charsets.ISO_8859_1)
            transform { it.maxContentLength }.isEqualTo(2097152)
            transform { it.inflate }.isTrue()
            transform { it.followRedirections to it.maxRedirections }.isEqualTo(true to 3)
            transform { it.tlsConfiguration?.disableCertificateVerification }.isEqualTo(true)
            transform { it.poolConfiguration?.size }.isEqualTo(4)
            transform { it.proxyConfiguration }.isNotNull().all {
                transform { it.type }.isEqualTo(HttpProxyType.SOCKS5)
                transform { it.host to it.port }.isEqualTo("proxy" to 1080)
                transform { it.username to it.password }.isEqualTo("user" to "pass")
            }
        }
        assertThat(step.bodyType).isEqualTo(Any::class)
    }

    @Test
    fun `should create a simple HTTP request from templates with a JSON body`() = runTest {
        val step = bind<HttpClientStepSpecificationImpl<Any?, *>>(
            """
            - netty.http:
                connect: { url: http://localhost:8080 }
                request:
                  method: put
                  uri: "/orders/{{ input.id }}"
                  headers: { X-Minion: "{{ context.minionId }}" }
                  parameters: { tags: [ a, "{{ input.id }}" ], page: 2 }
                  body: { id: "{{ input.id }}", quantity: 2 }
            """
        )

        val request = step.requestFactory(HttpRequestBuilderImpl, context, mapOf("id" to 12)) as SimpleHttpRequest

        assertThat(request).all {
            transform { it.method }.isEqualTo(HttpMethod.PUT)
            transform { it.uri }.isEqualTo("/orders/12")
            transform { it.headers }.isEqualTo(mutableMapOf<CharSequence, Any>("X-Minion" to "minion-1"))
        }
        val nettyRequest = request.toNettyRequest(step.connectionConfiguration) as FullHttpRequest
        assertThat(nettyRequest.uri()).isEqualTo("http://localhost:8080/orders/12?tags=a&tags=12&page=2")
        assertThat(nettyRequest.content().toString(StandardCharsets.UTF_8)).isEqualTo("""{"id":12,"quantity":2}""")
        assertThat(nettyRequest.headers()["Content-Type"]).isEqualTo("application/json; charset=UTF-8")
    }

    @Test
    fun `should create a binary HTTP request`() = runTest {
        val step = bind<HttpClientStepSpecificationImpl<Any?, *>>(
            """
            - netty.http:
                connect: { url: http://localhost:8080 }
                request: { method: POST, uri: /, base64Body: AQID, contentType: application/octet-stream }
            """
        )

        val request = step.requestFactory(HttpRequestBuilderImpl, context, null) as SimpleHttpRequest

        val nettyRequest = request.toNettyRequest(step.connectionConfiguration) as FullHttpRequest
        val content = ByteArray(nettyRequest.content().readableBytes()).also { nettyRequest.content().readBytes(it) }
        assertThat(content.toList()).isEqualTo(listOf<Byte>(1, 2, 3))
        assertThat(nettyRequest.headers()["Content-Type"]).isEqualTo("application/octet-stream; charset=UTF-8")
    }

    @Test
    fun `should create a multipart request with text and binary files`() = runTest {
        val step = bind<HttpClientStepSpecificationImpl<Any?, *>>(
            """
            - netty.http:
                connect: { url: http://localhost:8080 }
                request:
                  kind: multipart
                  method: POST
                  uri: /upload
                  fields: { owner: "{{ input }}" }
                  parts:
                    - { name: text, filename: a.txt, content: "Hello {{ input }}" }
                    - { name: binary, filename: b.bin, base64: AQID }
            """
        )

        val request = step.requestFactory(HttpRequestBuilderImpl, context, "you") as FormOrMultipartHttpRequest

        val encoder = request.toNettyRequest(step.connectionConfiguration)
        assertThat(encoder.isMultipart).isTrue()
        assertThat(encoder.bodyListAttributes.map { it.name }).isEqualTo(listOf("owner", "text", "binary"))
        val files = encoder.bodyListAttributes.filterIsInstance<FileUpload>()
        assertThat(files.map { it.filename to it.contentType }).isEqualTo(
            listOf("a.txt" to "text/plain", "b.bin" to "application/octet-stream")
        )
        assertThat(files.first().getString(StandardCharsets.UTF_8)).isEqualTo("Hello you")
        assertThat(files.last().get().toList()).isEqualTo(listOf<Byte>(1, 2, 3))
    }

    @Test
    fun `should create a form request after a previous HTTP step and close its connection`() = runTest {
        val steps = assembler.assemble(
            load = """
            - netty.http: { name: my-http, connect: { url: http://localhost:8080 }, request: { uri: / } }
            - netty.httpWith:
                step: my-http
                request: { kind: FORM, method: POST, uri: /form, fields: { color: "{{ input }}" } }
                deserialize: bytes
            - netty.closeHttp: my-http
            """.trimIndent()
        ).rootSteps.single().let { generateSequence(it) { step -> step.nextSteps.firstOrNull() }.toList() }

        val query = steps[1] as QueryHttpClientStepSpecification<Any?, *>
        assertThat(query.stepName).isEqualTo("my-http")
        assertThat(query.bodyType).isEqualTo(ByteArray::class)
        assertThat(query.requestFactory(HttpRequestBuilderImpl, context, "blue")).isInstanceOf<FormOrMultipartHttpRequest>()
            .transform { it.uri to it.method }.isEqualTo("/form" to HttpMethod.POST)
        assertThat(steps[2]).isInstanceOf<CloseHttpClientStepSpecification<*>>()
            .transform { it.stepName }.isEqualTo("my-http")
    }

    @Test
    fun `should bind an HTTP poll step whose requests use the last record`() = runTest {
        val step = bind<HttpPollStepSpecificationImpl<*>>(
            """
            - netty.httpPoll:
                connect: { url: http://localhost:8080/api }
                request:
                  uri: /orders
                  headers: { X-Status: "{{ last == null ? 'none' : string(last.status) }}" }
                  parameters: { after: "{{ last == null ? 0 : last.value.id }}" }
                pollDelay: 2s
                deserialize: json
                records: response.body.orders
                acceptedStatuses: [ 200, 304 ]
                flatten: true
                monitoring: { events: false }
            """
        )

        assertThat(step).all {
            transform { it.connectionConfiguration.contextPath }.isEqualTo("/api")
            transform { it.pollPeriod }.isEqualTo(Duration.ofSeconds(2))
            transform { it.bodyType }.isEqualTo(Any::class)
            transform { it.flattenOutput }.isTrue()
            transform { it.monitoringConfiguration.events }.isFalse()
            transform { it.acceptedStatus(HttpResponseStatus.NOT_MODIFIED) }.isTrue()
            transform { it.acceptedStatus(HttpResponseStatus.CREATED) }.isFalse()
            transform { it.recordsExtractor(responseWith(mapOf("orders" to listOf(1, 2)))) }.isEqualTo(listOf(1L, 2L))
        }
        val request = step.requestFactory!!(HttpRequestBuilderImpl, null) as SimpleHttpRequest
        assertThat(request.toNettyRequest(step.connectionConfiguration).uri())
            .isEqualTo("http://localhost:8080/api/orders?after=0")
        assertThat(request.headers["X-Status"]).isEqualTo("none")
        val lastRecord = HttpPollRecord(mapOf("id" to 12), 3, Instant.now(), 200, emptyMap())
        val nextRequest = step.requestFactory!!(HttpRequestBuilderImpl, lastRecord) as SimpleHttpRequest
        assertThat(nextRequest.toNettyRequest(step.connectionConfiguration).uri())
            .isEqualTo("http://localhost:8080/api/orders?after=12")
        assertThat(nextRequest.headers["X-Status"]).isEqualTo("200")
    }

    @Test
    fun `should extract the records of an HTTP poll step from the body by default`() {
        val json = bind<HttpPollStepSpecificationImpl<*>>(
            "- netty.httpPoll:\n    connect: { url: http://localhost }\n    request: /events\n    deserialize: json"
        )
        val text = bind<HttpPollStepSpecificationImpl<*>>(
            "- netty.httpPoll:\n    connect: { url: http://localhost }\n    request: /events"
        )

        assertThat(json).all {
            transform { it.recordsExtractor(responseWith(listOf(1, 2))) }.isEqualTo(listOf(1, 2))
            transform { it.recordsExtractor(responseWith(mapOf("a" to 1))) }.isEqualTo(listOf(mapOf("a" to 1)))
            transform { it.recordsExtractor(responseWith(null)) }.isNull()
            transform { it.flattenOutput }.isFalse()
            transform { it.pollPeriod }.isEqualTo(Duration.ofSeconds(10))
        }
        assertThat(text).all {
            transform { it.bodyType }.isEqualTo(String::class)
            transform { it.recordsExtractor(responseWith("text")) }.isEqualTo(listOf("text"))
            transform { it.acceptedStatus(HttpResponseStatus.NO_CONTENT) }.isTrue()
        }
    }

    @Test
    fun `should bind TCP steps sending text, base64 and hexadecimal bytes`() = runTest {
        val steps = assembler.assemble(
            load = """
            - netty.tcp:
                name: my-tcp
                connect:
                  host: localhost
                  port: 9000
                  keepConnectionAlive: true
                  pool: { size: 2, checkHealthBeforeUse: true }
                  proxy: { type: SOCKS4, host: proxy, port: 1080 }
                request: { text: "Hello {{ input }}" }
            - netty.tcpWith: { step: my-tcp, request: { base64: AQID } }
            - netty.tcpWith: { step: my-tcp, request: { hex: 0a0B } }
            - netty.closeTcp: my-tcp
            """.trimIndent()
        ).rootSteps.single().let { generateSequence(it) { step -> step.nextSteps.firstOrNull() }.toList() }

        val tcp = steps[0] as TcpClientStepSpecificationImpl<Any?>
        assertThat(tcp.connectionConfiguration).all {
            transform { it.host to it.port }.isEqualTo("localhost" to 9000)
            transform { it.keepConnectionAlive }.isTrue()
            transform { it.poolConfiguration?.size to it.poolConfiguration?.checkHealthBeforeUse }.isEqualTo(2 to true)
            transform { it.proxyConfiguration?.type }.isEqualTo(TcpProxyType.SOCKS4)
        }
        assertThat(tcp.requestFactory(ByteArrayRequestBuilderImpl, context, "you").toString(StandardCharsets.UTF_8))
            .isEqualTo("Hello you")
        assertThat((steps[1] as QueryTcpClientStepSpecification<Any?>).requestFactory(ByteArrayRequestBuilderImpl, context, null).toList())
            .isEqualTo(listOf<Byte>(1, 2, 3))
        assertThat((steps[2] as QueryTcpClientStepSpecification<Any?>).requestFactory(ByteArrayRequestBuilderImpl, context, null).toList())
            .isEqualTo(listOf<Byte>(10, 11))
        assertThat(steps[3]).isInstanceOf<CloseTcpClientStepSpecification<*>>()
            .transform { it.stepName }.isEqualTo("my-tcp")
    }

    @Test
    fun `should bind a UDP step with its connection options`() = runTest {
        val step = bind<UdpClientStepSpecification<Any?>>(
            """
            - netty.udp:
                connect: { host: localhost, port: 9001, readTimeout: 2s, sendBufferSize: 1024, channelOptions: { SO_BROADCAST: true } }
                request: { text: "{{ input }}" }
            """
        )

        assertThat(step.connectionConfiguration).all {
            transform { it.host to it.port }.isEqualTo("localhost" to 9001)
            transform { it.readTimeout }.isEqualTo(Duration.ofSeconds(2))
            transform { it.sendBufferSize }.isEqualTo(1024)
            transform { it.nettyChannelOptions.map { (option, value) -> option.name() to value } }
                .containsOnly("SO_BROADCAST" to true)
        }
        assertThat(step.requestFactory(context, "ping").toString(StandardCharsets.UTF_8)).isEqualTo("ping")
    }

    @Test
    fun `should bind the connection strategies of the HTTP and TCP steps`() {
        val tcp = bind<TcpClientStepSpecificationImpl<*>>(
            """
            - netty.tcp:
                connect:
                  host: localhost
                  port: 9000
                  connectionStrategy: { strategyType: WARMUP, shared: true }
                request: { text: a }
            """
        )
        val http = bind<HttpClientStepSpecificationImpl<*, *>>(
            """
            - netty.http:
                connect:
                  url: http://localhost
                  connectionStrategy: { strategyType: POOL }
                request: /
            """
        )

        assertThat(tcp.connectionConfiguration.connectionStrategyConfiguration)
            .isEqualTo(ConnectionStrategyConfiguration(shared = true, strategyType = ConnectionStrategyType.WARMUP))
        assertThat(http.connectionConfiguration.connectionStrategyConfiguration)
            .isEqualTo(ConnectionStrategyConfiguration(shared = false, strategyType = ConnectionStrategyType.POOL))
    }

    @Test
    fun `should apply the connections of the defaults to the steps, overridden by the step`() {
        val steps = assembler.assemble(
            load = """
            - netty.http: { request: / }
            - netty.http: { connect: { url: "https://127.0.0.1:8443/", readTimeout: 2s }, request: / }
            - netty.tcp: { request: { text: a } }
            - netty.udp: { connect: { port: 9003 } }
            """.trimIndent(),
            scenario = "defaults: { netty: { " +
                    "httpConnection: { url: \"http://localhost:8080/api\", connectTimeout: 3s }, " +
                    "tcpConnection: { host: 127.0.0.1, port: 9000, keepConnectionAlive: true }, " +
                    "udpConnection: { host: localhost, port: 9001 }, monitoring: { events: true } } }"
        ).rootSteps.single().let { generateSequence(it) { step -> step.nextSteps.firstOrNull() }.toList() }

        assertThat((steps[0] as HttpClientStepSpecificationImpl<*, *>)).all {
            transform { it.connectionConfiguration.host to it.connectionConfiguration.contextPath }.isEqualTo("localhost" to "/api")
            transform { it.connectionConfiguration.connectTimeout }.isEqualTo(Duration.ofSeconds(3))
            transform { it.monitoringConfiguration.events }.isTrue()
        }
        assertThat((steps[1] as HttpClientStepSpecificationImpl<*, *>).connectionConfiguration).all {
            transform { it.scheme to it.host }.isEqualTo("https" to "127.0.0.1")
            transform { it.connectTimeout to it.readTimeout }.isEqualTo(Duration.ofSeconds(3) to Duration.ofSeconds(2))
        }
        assertThat((steps[2] as TcpClientStepSpecificationImpl<*>).connectionConfiguration).all {
            transform { it.host to it.port }.isEqualTo("127.0.0.1" to 9000)
            transform { it.keepConnectionAlive }.isTrue()
        }
        assertThat((steps[3] as UdpClientStepSpecification<*>).connectionConfiguration)
            .transform { it.host to it.port }.isEqualTo("localhost" to 9003)
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun responseWith(body: Any?): HttpResponse<*> =
        DefaultHttpResponse(HttpResponseStatus.OK, null, emptyMap(), emptyMap(), null, body)

    @Suppress("UNCHECKED_CAST")
    private fun <S : StepSpecification<*, *, *>> bind(load: String): S =
        assembler.assemble(load = load.trimIndent()).rootSteps.single() as S

    companion object {

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler()
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        private const val HTTP = "- netty.http:\n    connect: { url: http://localhost }\n"

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(
                "$HTTP    request: { uri: /, fields: { a: 1 } }",
                "7:24: The property 'fields' is not supported by a request of kind simple"
            ),
            Arguments.of(
                "$HTTP    request: { kind: form, uri: /, body: text }",
                "7:36: The property 'body' is not supported by a request of kind form"
            ),
            Arguments.of(
                "$HTTP    request: { uri: /, body: text, base64Body: AQID }",
                "7:36: The properties 'body' and 'base64Body' cannot be used together"
            ),
            Arguments.of(
                "$HTTP    request: { method: FETCH, uri: / }",
                "7:24: The HTTP method 'FETCH' is unknown, expected: GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS, TRACE, CONNECT"
            ),
            Arguments.of(
                "$HTTP    request: { uri: / }\n    deserialize: xml",
                "8:18: The type 'xml' is unknown, expected: string, json, bytes"
            ),
            Arguments.of(
                "- netty.httpPoll:\n    connect: { url: http://localhost }\n    request: /\n    pollDelay: 0s",
                "8:16: The duration 'pollDelay' should be positive"
            ),
            Arguments.of(
                "- netty.httpPoll:\n    connect: { url: http://localhost }\n    request: \"/{{ input.id }}\"",
                "7:14: undeclared reference to 'input' (in container '') (line 1, column 1 of the expression)"
            ),
            Arguments.of(
                "- netty.tcp:\n    connect: { host: localhost, port: 9000 }\n    request: { text: a, hex: 0a }",
                "7:14: Exactly one of text, base64, hex is expected"
            ),
            Arguments.of(
                "- netty.tcp:\n    connect: { host: localhost, port: 9000, connectionStrategy: { shared: true } }\n    request: { text: a }",
                "6:67: The property 'shared' is only used with the strategy type WARMUP"
            ),
            Arguments.of(
                "- netty.http:\n    connect:\n      url: http://localhost\n      pool: { size: 2 }\n      connectionStrategy: { strategyType: WARMUP }\n    request: /",
                "8:7: The property 'pool' is not used with the strategy type WARMUP"
            ),
            Arguments.of(
                "- netty.tcp:\n    connect: { noDelay: false }",
                "6:14: The property 'port' is expected in 'connect' or in the defaults 'tcpConnection' of netty"
            ),
            Arguments.of(
                "- netty.udp:\n    connect: { host: localhost }",
                "6:14: The property 'port' is expected in 'connect' or in the defaults 'udpConnection' of netty"
            ),
            Arguments.of(
                "- netty.udp:\n    connect: { host: localhost, port: 0 }",
                "6:39: The value of 'port' should be at least 1"
            )
        )
    }
}
