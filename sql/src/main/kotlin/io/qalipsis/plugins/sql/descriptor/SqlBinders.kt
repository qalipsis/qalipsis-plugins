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

package io.qalipsis.plugins.sql.descriptor

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.ScalarNode
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.positiveDuration
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.sql.SqlConnection
import io.qalipsis.plugins.sql.configuration.defaults
import io.qalipsis.plugins.sql.dialect.Protocol
import io.qalipsis.plugins.sql.poll.poll
import io.qalipsis.plugins.sql.sql
import java.time.Duration

internal const val NAMESPACE = "sql"
internal const val CONNECTION = "connection"
internal const val PROTOCOL = "protocol"
internal const val QUERY = "query"
internal const val PARAMETERS = "parameters"
private const val POLL_DELAY = "pollDelay"
private const val FLATTEN = "flatten"
private const val HOST = "host"
private const val PORT = "port"
private const val DATABASE = "database"
private const val USERNAME = "username"
private const val PASSWORD = "password"
private const val MAX_SIZE = "maxSize"
private const val MAX_IDLE_TIME = "maxIdleTime"
private const val MAX_CREATE_CONNECTION_TIME = "maxCreateConnectionTime"
private const val APPLICATION_NAME = "applicationName"
private const val SSL = "ssl"
private const val OPTIONS = "options"

/**
 * Binder of the step `sql.poll`, which periodically executes a query and provides the new records, see [poll].
 *
 * ```yaml
 * - sql.poll:
 *     protocol: POSTGRESQL
 *     connection: { host: localhost, port: 5432, database: shop, username: shop, password: "{{ secret('db') }}" }
 *     query: select username, "timestamp" from buildingentries where action = ? order by "timestamp"
 *     parameters: [ IN ]
 *     pollDelay: 1s
 *     flatten: true
 * - verify: input.value.username != ''
 * ```
 *
 * The output is a batch of records, with `records` and `meters`, or each record apart with `flatten`: its `value` is
 * a map of the columns by name.
 */
@PluginComponent
internal class SqlPollBinder : StepBinder {

    override val type = "$NAMESPACE.poll"

    override val placement = Placement.ROOT

    override val properties = properties {
        value(PROTOCOL, Protocol::class, "Protocol of the database, required when not set in the defaults")
        connectionProperty()
        value(
            QUERY, String::class,
            "Query to execute, whose first sorting column is the tie-breaker; the parameters are written with ?",
            required = true
        )
        values(PARAMETERS, Any::class, "Values of the parameters of the query, in their order, defaults to none")
        value(POLL_DELAY, Duration::class, "Delay between the end of a poll and the start of the next one", required = true)
        value(FLATTEN, Boolean::class, "Provides the records one by one instead of a batch per poll, defaults to false")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val step = (anchor as StepAnchor.Root).scenario.sql().poll {
            context.value<Protocol>(node, PROTOCOL)?.let { protocol(it) }
            node[CONNECTION]?.let { connection -> connection { context.bindConnection(this, connection.asObject()) } }
            query(context.value(node.required(QUERY)))
            node[PARAMETERS]?.let { parameters(*context.parameters(it).toTypedArray()) }
            pollDelay(context.positiveDuration(node, POLL_DELAY)!!)
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return if (context.value<Boolean>(node, FLATTEN) == true) step.flatten() else step
    }
}

/**
 * Binder of the defaults of the SQL steps, see [defaults].
 *
 * ```yaml
 * scenario:
 *   defaults:
 *     sql:
 *       protocol: POSTGRESQL
 *       connection: { host: localhost, port: 5432, database: shop, username: shop }
 * ```
 */
@PluginComponent
internal class SqlDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = NAMESPACE

    override val properties = properties {
        value(PROTOCOL, Protocol::class, "Protocol of the database")
        connectionProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        scenario.sql().defaults {
            context.value<Protocol>(node, PROTOCOL)?.let { protocol(it) }
            node[CONNECTION]?.let { connection -> connection { context.bindConnection(this, connection.asObject()) } }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}

internal fun PropertiesBuilder.connectionProperty() = obj(CONNECTION, "Connection to the database") {
    value(HOST, String::class, "Host of the database, defaults to localhost")
    value(PORT, Int::class, "Port of the database, required when not set in the defaults")
    value(DATABASE, String::class, "Name of the database")
    value(USERNAME, String::class, "Name of the user")
    value(PASSWORD, String::class, "Password of the user, defaults to none")
    value(MAX_SIZE, Int::class, "Maximal number of connections in the pool, defaults to 1")
    value(MAX_IDLE_TIME, Duration::class, "Duration to keep an idle connection open, defaults to 1 minute")
    value(MAX_CREATE_CONNECTION_TIME, Duration::class, "Timeout to open a connection, defaults to 5 seconds")
    value(APPLICATION_NAME, String::class, "Name of the application given to the database, defaults to sql")
    value(SSL, Boolean::class, "Encrypts the connection with TLS, defaults to false")
    map(OPTIONS, "Additional options of the R2DBC driver by name, such as sslMode")
}

/**
 * Sets the fields of the [connection] present in the [node], keeping the other ones, as set by the defaults.
 */
internal fun BindingContext.bindConnection(connection: SqlConnection, node: ObjectNode) {
    value<String>(node, HOST)?.let { connection.host = it }
    atLeast(node, PORT, 1)?.let { connection.port = it }
    value<String>(node, DATABASE)?.let { connection.database = it }
    value<String>(node, USERNAME)?.let { connection.username = it }
    value<String>(node, PASSWORD)?.let { connection.password = it }
    atLeast(node, MAX_SIZE, 1)?.let { connection.maxSize = it }
    positiveDuration(node, MAX_IDLE_TIME)?.let { connection.maxIdleTime = it }
    positiveDuration(node, MAX_CREATE_CONNECTION_TIME)?.let { connection.maxCreateConnectionTime = it }
    value<String>(node, APPLICATION_NAME)?.let { connection.applicationName = it }
    value<Boolean>(node, SSL)?.let { connection.ssl = it }
    node[OPTIONS]?.asObject()?.let { options -> connection.options = options.fields.mapValues { value<String>(it.value) } }
}

/**
 * Reads the parameters of the query, an empty value being a SQL `NULL`.
 */
private fun BindingContext.parameters(node: DescriptorNode): List<Any?> =
    node.asList().items.map { if (it is ScalarNode && it.value == null) null else value<Any>(it) }
