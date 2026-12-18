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

package io.qalipsis.plugins.influxdb.descriptor

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.positiveDuration
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.influxdb.InfluxDbStepConnection
import io.qalipsis.plugins.influxdb.InfluxDbStepConnectionImpl
import io.qalipsis.plugins.influxdb.configuration.defaults
import io.qalipsis.plugins.influxdb.influxdb
import io.qalipsis.plugins.influxdb.poll.poll
import java.time.Duration

private const val NAMESPACE = "influxdb"
private const val CONNECT = "connect"
private const val URL = "url"
private const val BUCKET = "bucket"
private const val ORG = "org"
private const val USER = "user"
private const val PASSWORD = "password"
private const val GZIP = "gzip"
private const val QUERY = "query"
private const val POLL_DELAY = "pollDelay"
private const val FLATTEN = "flatten"

/**
 * Binder of the step `influxdb.poll`, which periodically executes a Flux query, see [poll].
 *
 * ```yaml
 * - influxdb.poll:
 *     connect: { url: http://localhost:8086, bucket: my-bucket, org: my-org, user: me, password: "{{ secret('pwd') }}" }
 *     query: 'from(bucket: "my-bucket") |> range(start: 0)'
 *     pollDelay: 1s
 *     flatten: true
 * ```
 *
 * The output contains the list of `FluxRecord`s under `results` and the meters of the query under `meters`, or each
 * `FluxRecord` individually when `flatten` is `true`. A `FluxRecord` exposes `values`, `value`, `field`, `measurement`,
 * `time`, `start` and `stop`.
 */
@PluginComponent
internal class InfluxDbPollBinder : StepBinder {

    override val type = "$NAMESPACE.poll"

    override val placement = Placement.ROOT

    override val properties = properties {
        connectionProperty()
        value(QUERY, String::class, "Flux query to execute at each poll", required = true)
        value(POLL_DELAY, Duration::class, "Delay between the end of a poll and the start of the next one, defaults to 10s")
        value(FLATTEN, Boolean::class, "Returns the records one by one instead of a list, defaults to false")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val step = (anchor as StepAnchor.Root).scenario.influxdb().poll {
            node[CONNECT]?.asObject()?.let { connection -> connect { context.bindConnection(this, connection) } }
            query(context.value<String>(node.required(QUERY)))
            context.positiveDuration(node, POLL_DELAY)?.let { pollDelay(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return if (context.value<Boolean>(node, FLATTEN) == true) step.flatten() else step
    }
}

/**
 * Binder of the default configuration of the InfluxDB steps, see [defaults].
 *
 * ```yaml
 * scenario:
 *   defaults:
 *     influxdb:
 *       connect: { url: http://localhost:8086, bucket: my-bucket, org: my-org, user: me, password: secret }
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class InfluxDbDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = NAMESPACE

    override val properties = properties {
        connectionProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        scenario.influxdb().defaults {
            node[CONNECT]?.asObject()?.let { connection -> connect { context.bindConnection(this, connection) } }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}

private fun PropertiesBuilder.connectionProperty() = obj(CONNECT, "Connection to the InfluxDB server") {
    value(URL, String::class, "URL of the server, defaults to http://127.0.0.1:8086")
    value(BUCKET, String::class, "Name of the bucket")
    value(ORG, String::class, "Name of the organization")
    value(USER, String::class, "Name of the user for the basic authentication")
    value(PASSWORD, String::class, "Password of the user for the basic authentication")
    value(GZIP, Boolean::class, "Enables the GZIP compression, defaults to false")
}

/**
 * Applies the connection options, keeping the values already set, for example by the defaults, for the missing ones.
 */
private fun BindingContext.bindConnection(connection: InfluxDbStepConnection, node: ObjectNode) {
    val current = connection as InfluxDbStepConnectionImpl
    if (URL in node.fields || BUCKET in node.fields || ORG in node.fields) {
        connection.server(
            value<String>(node, URL) ?: current.url,
            value<String>(node, BUCKET) ?: current.bucket,
            value<String>(node, ORG) ?: current.org
        )
    }
    val user = value<String>(node, USER)
    val password = value<String>(node, PASSWORD)
    if ((user == null) != (password == null)) {
        throw node.error("The user and the password are expected together")
    }
    user?.let { connection.basic(it, password!!) }
    if (value<Boolean>(node, GZIP) == true) connection.enableGzip()
}
