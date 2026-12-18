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

package io.qalipsis.plugins.graphite.descriptor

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
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.positiveDuration
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.graphite.GraphiteConnectionSpecification
import io.qalipsis.plugins.graphite.GraphiteConnectionSpecificationImpl
import io.qalipsis.plugins.graphite.GraphiteProtocol
import io.qalipsis.plugins.graphite.configuration.defaults
import io.qalipsis.plugins.graphite.graphite
import io.qalipsis.plugins.graphite.poll.poll
import io.qalipsis.plugins.graphite.search.GraphiteHttpConnectionSpecification
import io.qalipsis.plugins.graphite.search.GraphiteQuery
import java.time.Duration

private const val NAMESPACE = "graphite"
private const val CONNECT = "connect"
private const val POLL_CONNECTION = "pollConnection"
private const val SAVE_CONNECTION = "saveConnection"
private const val URL = "url"
private const val USERNAME = "username"
private const val PASSWORD = "password"
private const val HOST = "host"
private const val PORT = "port"
private const val PROTOCOL = "protocol"
private const val QUERY = "query"
private const val TARGETS = "targets"
private const val SERIES_BY_TAG = "seriesByTag"
private const val TAG = "tag"
private const val PATTERN = "pattern"
private const val FROM = "from"
private const val UNTIL = "until"
private const val NO_NULL_POINTS = "noNullPoints"
private const val POLL_DELAY = "pollDelay"

/**
 * Binder of the step `graphite.poll`, which periodically fetches data points with the render API of Graphite,
 * see [poll].
 *
 * ```yaml
 * - graphite.poll:
 *     connect: { url: http://localhost:8080/render, username: me, password: "{{ secret('pwd') }}" }
 *     query:
 *       targets: [ "app.requests.*" ]
 *       seriesByTag: [ { tag: name, pattern: "~app.errors.*" } ]
 *       from: -10min
 *     pollDelay: 1s
 * ```
 *
 * The output contains the list of series under `results`, each with its `target`, `tags` and `dataPoints` (`value` and
 * `timestamp`), and the meters of the query under `meters`. Use the step `flatten` to process the series one by one.
 */
@PluginComponent
internal class GraphitePollBinder : StepBinder {

    override val type = "$NAMESPACE.poll"

    override val placement = Placement.ROOT

    override val properties = properties {
        httpConnectionProperty(CONNECT)
        obj(QUERY, "Series to fetch, at least one target or series by tag is expected", required = true) {
            values(TARGETS, String::class, "Paths of the series, with wildcards and functions of Graphite")
            objects(SERIES_BY_TAG, "Series selected by the value of a tag") {
                value(TAG, String::class, "Name of the tag", required = true)
                value(PATTERN, String::class, "Expected value of the tag, starting with ~ for a regular expression", required = true)
            }
            value(FROM, String::class, "Beginning of the period, in the format of the render API such as -10min or an epoch")
            value(UNTIL, String::class, "End of the period, in the format of the render API such as now or an epoch")
            value(NO_NULL_POINTS, Boolean::class, "Removes the data points without value, defaults to true")
        }
        value(POLL_DELAY, Duration::class, "Delay between the end of a poll and the start of the next one, defaults to 10s")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val query = context.query(node.required(QUERY).asObject())
        return (anchor as StepAnchor.Root).scenario.graphite().poll {
            node[CONNECT]?.asObject()?.let { connection -> connect { context.bindHttpConnection(this, connection) } }
            query(query)
            context.positiveDuration(node, POLL_DELAY)?.let { pollDelay(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    /**
     * Creates the builder of the query, verifying that at least one series is selected.
     */
    private fun BindingContext.query(node: ObjectNode): GraphiteQuery.() -> Unit {
        val targets = node[TARGETS]?.asList()?.items?.map { value<String>(it) }.orEmpty()
        val seriesByTag = node[SERIES_BY_TAG]?.asList()?.items?.map { it.asObject() }
            ?.map { value<String>(it.required(TAG)) to value<String>(it.required(PATTERN)) }.orEmpty()
        if (targets.isEmpty() && seriesByTag.isEmpty()) {
            throw node.error("At least one of $TARGETS or $SERIES_BY_TAG is expected")
        }
        val from = value<String>(node, FROM)
        val until = value<String>(node, UNTIL)
        val noNullPoints = value<Boolean>(node, NO_NULL_POINTS)
        return {
            targets.forEach { withTarget(it) }
            seriesByTag.forEach { (tag, pattern) -> withTargetFromSeriesByTag(tag, pattern) }
            from?.let { from(it) }
            until?.let { until(it) }
            noNullPoints?.let { noNullPoints(it) }
        }
    }
}

/**
 * Binder of the default configuration of the Graphite steps, see [defaults].
 *
 * ```yaml
 * scenario:
 *   defaults:
 *     graphite:
 *       pollConnection: { url: http://localhost:8080/render }
 *       saveConnection: { host: localhost, port: 2003, protocol: PICKLE }
 *       monitoring: { meters: true }
 * ```
 */
@PluginComponent
internal class GraphiteDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = NAMESPACE

    override val properties = properties {
        httpConnectionProperty(POLL_CONNECTION)
        obj(SAVE_CONNECTION, "Default connection of the steps saving data, with the plaintext or pickle protocol") {
            value(HOST, String::class, "Host of the server, defaults to localhost")
            value(PORT, Int::class, "Port of the server, defaults to 2003")
            value(PROTOCOL, GraphiteProtocol::class, "Protocol to send the data, defaults to PLAINTEXT")
        }
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        // The values are read before the creation of the defaults, to report the errors immediately.
        val saveConnection = node[SAVE_CONNECTION]?.asObject()?.let { context.saveConnection(it) }
        val pollConnection = node[POLL_CONNECTION]?.asObject()?.let { context.httpConnection(it) }
        scenario.graphite().defaults {
            pollConnection?.let { pollConnection(it) }
            saveConnection?.let { saveConnection(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    private fun BindingContext.saveConnection(node: ObjectNode): GraphiteConnectionSpecification.() -> Unit {
        val host = value<String>(node, HOST)
        val port = atLeast(node, PORT, 1)
        val protocol = value<GraphiteProtocol>(node, PROTOCOL)
        return {
            val current = this as GraphiteConnectionSpecificationImpl
            server(host ?: current.host, port ?: current.port)
            protocol?.let { protocol(it) }
        }
    }
}

private fun PropertiesBuilder.httpConnectionProperty(name: String) = obj(name, "Connection to the render API of Graphite") {
    value(URL, String::class, "URL of the render API, such as http://localhost:8080/render")
    value(USERNAME, String::class, "Name of the user for the basic authentication")
    value(PASSWORD, String::class, "Password of the user for the basic authentication")
}

private fun BindingContext.bindHttpConnection(connection: GraphiteHttpConnectionSpecification, node: ObjectNode) =
    httpConnection(node)(connection)

/**
 * Reads the options of the connection to the render API, the credentials being expected together.
 */
private fun BindingContext.httpConnection(node: ObjectNode): GraphiteHttpConnectionSpecification.() -> Unit {
    val url = value<String>(node, URL)
    val username = value<String>(node, USERNAME)
    val password = value<String>(node, PASSWORD)
    if ((username == null) != (password == null)) {
        throw node.error("The username and the password are expected together")
    }
    return {
        url?.let { server(it) }
        username?.let { basicAuthentication(it, password!!) }
    }
}
