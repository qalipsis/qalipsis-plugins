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

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.ScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.Expression
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.netty.configuration.ConnectionConfiguration
import io.qalipsis.plugins.netty.netty
import io.qalipsis.plugins.netty.tcp.spec.TcpClientConfiguration
import io.qalipsis.plugins.netty.tcp.spec.TcpClientStepSpecification
import io.qalipsis.plugins.netty.tcp.spec.TcpClientStepSpecificationImpl
import io.qalipsis.plugins.netty.tcp.spec.TcpProxyType
import io.qalipsis.plugins.netty.tcp.spec.closeTcp
import io.qalipsis.plugins.netty.tcp.spec.tcp
import io.qalipsis.plugins.netty.tcp.spec.tcpWith
import io.qalipsis.plugins.netty.udp.spec.UdpClientStepSpecification
import io.qalipsis.plugins.netty.udp.spec.udp
import java.util.Base64

/**
 * Declares the options of a TCP connection, used by the steps and by the defaults.
 */
internal fun PropertiesBuilder.tcpConnectionProperties() {
    addressProperties()
    socketProperties()
    proxyProperty(TcpProxyType.SOCKS4)
}

internal fun BindingContext.bindTcpConnection(configuration: TcpClientConfiguration, node: ObjectNode) {
    bindAddress(configuration, node)
    bindSocket(configuration, node)
    node[PROXY]?.asObject()?.let { proxy ->
        configuration.proxy {
            value<TcpProxyType>(proxy, "type")?.let { type = it }
            address(value<String>(proxy.required(HOST)), port(proxy))
            credentials(proxy)?.let { (username, password) -> authenticate(username, password) }
        }
    }
}

/**
 * Declares the options of a UDP connection, used by the steps and by the defaults.
 */
internal fun PropertiesBuilder.udpConnectionProperties() {
    addressProperties()
    connectionProperties()
}

internal fun BindingContext.bindUdpConnection(configuration: ConnectionConfiguration, node: ObjectNode) {
    bindAddress(configuration, node)
    bindConnection(configuration, node)
}

/**
 * Binder of the step `netty.tcp`, which connects to a TCP server and sends bytes, see [tcp].
 *
 * ```yaml
 * - netty.tcp:
 *     name: my-tcp
 *     connect: { host: localhost, port: 9000, keepConnectionAlive: true }
 *     request: { text: "Hello {{ input }}" }
 * ```
 *
 * The output is the result of the request, with the received bytes under `response`.
 */
@PluginComponent
internal class TcpBinder : StepBinder {

    override val type = "netty.tcp"

    override val placement = Placement.BOTH

    override val properties = properties {
        obj(CONNECT, "Connection to the TCP server, required unless declared in the defaults 'tcpConnection'") {
            tcpConnectionProperties()
        }
        bytesRequestProperty()
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val request = context.bytesRequest(node)
        val configuration: TcpClientStepSpecification<Any?>.() -> Unit = {
            node[CONNECT]?.let { connection -> connect { context.bindTcpConnection(this, connection.asObject()) } }
            request?.let { request { stepContext, input -> it.create(stepContext.scope(input)) } }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        val step = when (anchor) {
            is StepAnchor.Root -> (anchor.scenario as ScenarioSpecification).netty()
                .tcp(configuration as TcpClientStepSpecification<Unit>.() -> Unit)
            is StepAnchor.Next -> (anchor.previous as StepSpecification<*, Any?, *>).netty().tcp(configuration)
        }
        requireAddress((step as TcpClientStepSpecificationImpl<*>).connectionConfiguration, node, TCP_CONNECTION)
        return step
    }
}

/**
 * Binder of the step `netty.tcpWith`, which sends bytes with the connection of a previous `netty.tcp` step,
 * see [tcpWith].
 *
 * ```yaml
 * - netty.tcpWith: { step: my-tcp, request: { hex: 0A0B0C } }
 * ```
 */
@PluginComponent
internal class TcpWithBinder : StepBinder {

    override val type = "netty.tcpWith"

    override val placement = Placement.NEXT

    override val properties = properties {
        value(STEP, String::class, "Name of the netty.tcp step whose connection is used", required = true)
        bytesRequestProperty()
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val request = context.bytesRequest(node)
        return ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).netty()
            .tcpWith(context.stepReference(node.required(STEP))) {
                request?.let { request { stepContext, input -> it.create(stepContext.scope(input)) } }
                node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
            }
    }
}

/**
 * Binder of the step `netty.closeTcp`, which closes the connection of a previous `netty.tcp` step once the minion
 * is done, see [closeTcp].
 *
 * ```yaml
 * - netty.closeTcp: my-tcp
 * ```
 */
@PluginComponent
internal class CloseTcpBinder : StepBinder {

    override val type = "netty.closeTcp"

    override val placement = Placement.NEXT

    override val properties = properties {
        value(STEP, String::class, "Name of the netty.tcp step whose connection is closed", required = true, shorthand = true)
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> =
        ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).netty()
            .closeTcp(context.stepReference(node.required(STEP)))
}

/**
 * Binder of the step `netty.udp`, which sends a datagram and receives the response, see [udp].
 *
 * ```yaml
 * - netty.udp:
 *     connect: { host: localhost, port: 9001 }
 *     request: { base64: "{{ input.payload }}" }
 * ```
 */
@PluginComponent
internal class UdpBinder : StepBinder {

    override val type = "netty.udp"

    override val placement = Placement.BOTH

    override val properties = properties {
        obj(CONNECT, "Address of the UDP server, required unless declared in the defaults 'udpConnection'") {
            udpConnectionProperties()
        }
        bytesRequestProperty()
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val request = context.bytesRequest(node)
        val configuration: UdpClientStepSpecification<Any?>.() -> Unit = {
            node[CONNECT]?.let { connection -> connect { context.bindUdpConnection(this, connection.asObject()) } }
            request?.let { request { stepContext, input -> it.create(stepContext.scope(input)) } }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        val step = when (anchor) {
            is StepAnchor.Root -> (anchor.scenario as ScenarioSpecification).netty()
                .udp(configuration as UdpClientStepSpecification<Unit>.() -> Unit)
            is StepAnchor.Next -> (anchor.previous as StepSpecification<*, Any?, *>).netty().udp(configuration)
        }
        requireAddress((step as UdpClientStepSpecification<*>).connectionConfiguration, node, UDP_CONNECTION)
        return step
    }
}

/**
 * Encoding of the bytes to send.
 */
private enum class BytesFormat(val key: String, val decode: (String) -> ByteArray) {
    TEXT("text", { it.toByteArray(Charsets.UTF_8) }),
    BASE64("base64", { Base64.getDecoder().decode(it) }),
    HEX("hex", { text ->
        require(text.length % 2 == 0) { "The hexadecimal value '$text' should have an even number of digits" }
        text.chunked(2).map { it.toInt(HEX_RADIX).toByte() }.toByteArray()
    })
}

private const val HEX_RADIX = 16

/**
 * Bytes to send, evaluated for each execution of the step.
 */
private class DeclaredBytes(private val format: BytesFormat, private val content: Expression<Any?>) {

    fun create(scope: EvaluationScope): ByteArray = format.decode(content.evaluate(scope)?.toString().orEmpty())
}

private fun PropertiesBuilder.bytesRequestProperty() = obj(REQUEST, "Bytes to send, defaults to none") {
    template(BytesFormat.TEXT.key, "Text to send, encoded in UTF-8")
    template(BytesFormat.BASE64.key, "Bytes to send, in base64")
    template(BytesFormat.HEX.key, "Bytes to send, in hexadecimal")
}

/**
 * Reads the bytes to send, written in exactly one of the [BytesFormat]s, or returns `null` when there is no request.
 */
private fun BindingContext.bytesRequest(node: ObjectNode): DeclaredBytes? = node[REQUEST]?.asObject()?.let { request ->
    val formats = BytesFormat.values().filter { it.key in request.fields }
    if (formats.size != 1) {
        throw request.error("Exactly one of ${BytesFormat.values().joinToString { it.key }} is expected")
    }
    DeclaredBytes(formats.single(), template(request.required(formats.single().key), VARIABLES))
}
