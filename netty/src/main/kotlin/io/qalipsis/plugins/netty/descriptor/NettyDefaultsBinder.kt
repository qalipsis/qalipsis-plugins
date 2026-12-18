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
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.plugins.netty.configuration.ConnectionConfiguration
import io.qalipsis.plugins.netty.configuration.defaults
import io.qalipsis.plugins.netty.http.spec.HttpClientConfiguration
import io.qalipsis.plugins.netty.netty
import io.qalipsis.plugins.netty.tcp.spec.TcpClientConfiguration

/**
 * Binder of the defaults of the netty steps of a scenario, see [defaults].
 *
 * The connections of the defaults are applied to each step of their kind, whose own `connect` then overrides them.
 *
 * ```yaml
 * scenario:
 *   name: my-scenario
 *   defaults:
 *     netty:
 *       httpConnection: { url: "{{ config('target.url') }}", version: HTTP_2_0 }
 *       tcpConnection: { host: tcp.local, port: 9000, keepConnectionAlive: true }
 *       udpConnection: { host: udp.local, port: 9001 }
 *       mqttConnection: { host: mqtt.local, port: 1883 }
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class NettyDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = "netty"

    override val properties = properties {
        obj(HTTP_CONNECTION, "Default connection of the HTTP steps") { httpConnectionProperties() }
        obj(TCP_CONNECTION, "Default connection of the TCP steps") { tcpConnectionProperties() }
        obj(UDP_CONNECTION, "Default connection of the UDP steps") { udpConnectionProperties() }
        mqttConnectionProperty(MQTT_CONNECTION)
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        val http = node[HTTP_CONNECTION]?.asObject()?.also { context.bindHttpConnection(HttpClientConfiguration(), it) }
        val tcp = node[TCP_CONNECTION]?.asObject()?.also { context.bindTcpConnection(TcpClientConfiguration(), it) }
        val udp = node[UDP_CONNECTION]?.asObject()?.also { context.bindUdpConnection(ConnectionConfiguration(), it) }
        scenario.netty().defaults {
            http?.let { connection -> httpConnection { context.bindHttpConnection(this, connection) } }
            tcp?.let { connection -> tcpConnection { context.bindTcpConnection(this, connection) } }
            udp?.let { connection -> udpConnection { context.bindUdpConnection(this, connection) } }
            node[MQTT_CONNECTION]?.let { connection -> mqttConnection { context.bindMqttConnection(this, connection.asObject()) } }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}
