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

import io.netty.channel.ChannelOption
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
import io.qalipsis.api.scenario.descriptor.positiveDuration
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.plugins.netty.configuration.ConnectionConfiguration
import io.qalipsis.plugins.netty.configuration.TlsConfiguration
import io.qalipsis.plugins.netty.socket.ConnectionStrategyType
import io.qalipsis.plugins.netty.socket.SocketClientConfiguration
import java.time.Duration

/*
 * Options of the connections shared by the HTTP, TCP and UDP steps of the declarative scenarios.
 */

internal const val CONNECT = "connect"
internal const val REQUEST = "request"
internal const val STEP = "step"
internal const val HOST = "host"
internal const val PORT = "port"
private const val READ_TIMEOUT = "readTimeout"
private const val SHUTDOWN_TIMEOUT = "shutdownTimeout"
private const val SEND_BUFFER_SIZE = "sendBufferSize"
private const val RECEIVE_BUFFER_SIZE = "receiveBufferSize"
private const val CHANNEL_OPTIONS = "channelOptions"
private const val CONNECT_TIMEOUT = "connectTimeout"
private const val NO_DELAY = "noDelay"
private const val KEEP_CONNECTION_ALIVE = "keepConnectionAlive"
private const val TLS = "tls"
private const val POOL = "pool"
internal const val HTTP_CONNECTION = "httpConnection"
internal const val TCP_CONNECTION = "tcpConnection"
internal const val UDP_CONNECTION = "udpConnection"
private const val CONNECTION_STRATEGY = "connectionStrategy"
private const val STRATEGY_TYPE = "strategyType"
private const val SHARED = "shared"
internal const val PROXY = "proxy"
private const val USERNAME = "username"
private const val PASSWORD = "password"

/**
 * Declares the options of any connection: timeouts, buffers and Netty channel options.
 */
internal fun PropertiesBuilder.connectionProperties() {
    value(READ_TIMEOUT, Duration::class, "Timeout to read a response, defaults to 10 seconds")
    value(SHUTDOWN_TIMEOUT, Duration::class, "Timeout to close the connection, defaults to 10 seconds")
    value(SEND_BUFFER_SIZE, Int::class, "Size of the buffer to send data, in bytes")
    value(RECEIVE_BUFFER_SIZE, Int::class, "Size of the buffer to receive data, in bytes")
    map(CHANNEL_OPTIONS, "Options of the Netty channel by name, such as SO_KEEPALIVE or SO_LINGER")
}

/**
 * Declares the options of a TCP connection, on top of [connectionProperties].
 */
internal fun PropertiesBuilder.socketProperties() {
    connectionProperties()
    value(CONNECT_TIMEOUT, Duration::class, "Timeout to establish the connection, defaults to 10 seconds")
    value(NO_DELAY, Boolean::class, "Disables the Nagle's algorithm, defaults to true")
    value(KEEP_CONNECTION_ALIVE, Boolean::class, "Keeps the connection open between the requests")
    obj(TLS, "Enables TLS on the connection") {
        value("disableCertificateVerification", Boolean::class, "Trusts all the certificates, defaults to false")
        values("protocols", String::class, "Enabled TLS protocols, such as TLSv1.3")
        values("ciphers", String::class, "Enabled cipher suites")
    }
    obj(POOL, "Pool of connections shared by all the minions, instead of one connection per minion") {
        value("size", Int::class, "Number of connections in the pool, defaults to 1")
        value("checkHealthBeforeUse", Boolean::class, "Verifies a connection before using it, defaults to false")
    }
    obj(CONNECTION_STRATEGY, "How the connections are created and assigned to the minions") {
        value(
            STRATEGY_TYPE, ConnectionStrategyType::class,
            "ON_DEMAND: one connection per minion, opened on its first request (default, or POOL when 'pool' is set); " +
                    "POOL: pool of connections shared by all the minions; " +
                    "WARMUP: all the connections are opened when the step starts, then assigned to the minions"
        )
        value(SHARED, Boolean::class, "With WARMUP, keeps the connection of a minion open after its last request, defaults to false")
    }
}

/**
 * Declares the options of a proxy, whose type is one of the constants of [default].
 */
internal fun <T : Enum<T>> PropertiesBuilder.proxyProperty(default: T) = obj(PROXY, "Proxy to reach the server") {
    value("type", default.declaringJavaClass.kotlin, "Type of the proxy, defaults to $default")
    value(HOST, String::class, "Host of the proxy", required = true)
    value(PORT, Int::class, "Port of the proxy", required = true)
    value(USERNAME, String::class, "Name of the user to authenticate on the proxy")
    value(PASSWORD, String::class, "Password of the user to authenticate on the proxy")
}

/**
 * Declares the address of the server, which is optional to let the defaults provide it.
 */
internal fun PropertiesBuilder.addressProperties() {
    value(HOST, String::class, "Host name or IP address of the server, defaults to the one of the defaults or localhost")
    value(PORT, Int::class, "Port of the server, required unless declared in the defaults")
}

internal fun BindingContext.bindConnection(configuration: ConnectionConfiguration, node: ObjectNode) {
    positiveDuration(node, READ_TIMEOUT)?.let { configuration.readTimeout = it }
    positiveDuration(node, SHUTDOWN_TIMEOUT)?.let { configuration.shutdownTimeout = it }
    atLeast(node, SEND_BUFFER_SIZE, 1)?.let { configuration.sendBufferSize = it }
    atLeast(node, RECEIVE_BUFFER_SIZE, 1)?.let { configuration.receiveBufferSize = it }
    node[CHANNEL_OPTIONS]?.asObject()?.let { options ->
        options.fields.forEach { (name, value) ->
            if (!ChannelOption.exists(name)) throw options.errorOn(name, "The channel option '$name' is unknown")
            configuration.nettyChannelOptions(ChannelOption.valueOf<Any>(name) to channelOptionValue(value))
        }
    }
}

/**
 * Converts the value of a channel option: a boolean, an integer or a text, since the type expected by an option is
 * only known by Netty.
 */
private fun BindingContext.channelOptionValue(node: DescriptorNode): Any = value<String>(node).let { text ->
    text.toBooleanStrictOrNull() ?: text.toIntOrNull() ?: text
}

internal fun BindingContext.bindAddress(configuration: ConnectionConfiguration, node: ObjectNode) {
    if (node[HOST] != null || node[PORT] != null) {
        configuration.address(value<String>(node, HOST) ?: configuration.host, atLeast(node, PORT, 1) ?: configuration.port)
    }
}

/**
 * Verifies that the step or the defaults declare the address of the server, the port remaining 0 otherwise.
 */
internal fun requireAddress(configuration: ConnectionConfiguration, node: ObjectNode, defaults: String) {
    if (configuration.port == 0) {
        throw (node[CONNECT] ?: node).error("The property '$PORT' is expected in '$CONNECT' or in the defaults '$defaults' of netty")
    }
}

internal fun BindingContext.port(node: ObjectNode): Int = atLeast(node, PORT, 1) ?: throw node.required(PORT).error("A port is expected")

internal fun BindingContext.bindSocket(configuration: SocketClientConfiguration, node: ObjectNode) {
    bindConnection(configuration, node)
    positiveDuration(node, CONNECT_TIMEOUT)?.let { configuration.connectTimeout = it }
    value<Boolean>(node, NO_DELAY)?.let { configuration.noDelay = it }
    value<Boolean>(node, KEEP_CONNECTION_ALIVE)?.let { configuration.keepConnectionAlive = it }
    node[TLS]?.asObject()?.let { tls -> configuration.tls { bindTls(this, tls) } }
    node[POOL]?.asObject()?.let { pool ->
        configuration.pool {
            atLeast(pool, "size", 1)?.let { size = it }
            value<Boolean>(pool, "checkHealthBeforeUse")?.let { checkHealthBeforeUse = it }
        }
    }
    node[CONNECTION_STRATEGY]?.asObject()?.let { strategy -> bindConnectionStrategy(configuration, node, strategy) }
}

private fun BindingContext.bindConnectionStrategy(configuration: SocketClientConfiguration, node: ObjectNode, strategy: ObjectNode) {
    val type = value<ConnectionStrategyType>(strategy, STRATEGY_TYPE)
    val shared = value<Boolean>(strategy, SHARED)
    if (shared != null && type != ConnectionStrategyType.WARMUP) {
        throw strategy.errorOn(SHARED, "The property '$SHARED' is only used with the strategy type WARMUP")
    }
    if (type == ConnectionStrategyType.WARMUP && node[POOL] != null) {
        throw node.errorOn(POOL, "The property '$POOL' is not used with the strategy type WARMUP")
    }
    configuration.connectionStrategy {
        type?.let { strategyType = it }
        shared?.let { this.shared = it }
    }
}

private fun BindingContext.bindTls(configuration: TlsConfiguration, node: ObjectNode) {
    value<Boolean>(node, "disableCertificateVerification")?.let { configuration.disableCertificateVerification = it }
    node["protocols"]?.let { configuration.protocols(*texts(it)) }
    node["ciphers"]?.let { configuration.ciphers(*texts(it)) }
}

private fun BindingContext.texts(node: DescriptorNode): Array<String> =
    node.asList().items.map { value<String>(it) }.toTypedArray()

/**
 * Reads the credentials of a proxy, both or none being expected.
 */
internal fun BindingContext.credentials(node: ObjectNode): Pair<String, String>? {
    val username = value<String>(node, USERNAME)
    val password = value<String>(node, PASSWORD)
    if ((username == null) != (password == null)) {
        throw node.error("The username and the password of the proxy are expected together")
    }
    return username?.let { it to password!! }
}

/**
 * Variables that the templates of the requests can use.
 */
internal val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

/**
 * Creates the values of the variables `input` and `context` of the expressions.
 */
internal fun StepContext<*, *>.scope(input: Any?) =
    EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))
