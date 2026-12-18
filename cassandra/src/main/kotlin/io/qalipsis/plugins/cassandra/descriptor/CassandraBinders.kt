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

package io.qalipsis.plugins.cassandra.descriptor

import com.datastax.oss.driver.api.core.type.reflect.GenericType
import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.AliasCategory
import io.qalipsis.api.scenario.descriptor.AliasProvider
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
import io.qalipsis.plugins.cassandra.cassandra
import io.qalipsis.plugins.cassandra.configuration.CassandraServerConfiguration
import io.qalipsis.plugins.cassandra.configuration.DriverProfile
import io.qalipsis.plugins.cassandra.configuration.defaults
import io.qalipsis.plugins.cassandra.poll.poll
import java.time.Duration

internal const val NAMESPACE = "cassandra"
internal const val CONNECT = "connect"
internal const val QUERY = "query"
internal const val PARAMETERS = "parameters"
private const val TIE_BREAKER = "tieBreaker"
private const val POLL_DELAY = "pollDelay"
private const val FLATTEN = "flatten"
private const val SERVERS = "servers"
private const val KEYSPACE = "keyspace"
private const val DATACENTER_PROFILE = "datacenterProfile"
private const val DATACENTER_NAME = "datacenterName"
private const val NAME = "name"
private const val TYPE = "type"

/**
 * Types of the CQL columns usable as tie-breaker, by their name in CQL.
 */
internal val CQL_TYPE = AliasCategory("CQL type", GenericType::class)

/**
 * Binder of the step `cassandra.poll`, which periodically executes a query and provides the new rows, see [poll].
 *
 * ```yaml
 * - cassandra.poll:
 *     connect: { servers: [ "localhost:9042" ], keyspace: tracking, datacenterName: datacenter1 }
 *     query: SELECT * FROM tracker WHERE dummy_node_id = ? ORDER BY event_timestamp ASC
 *     parameters: [ 42 ]
 *     tieBreaker: { name: event_timestamp, type: timestamp }
 *     pollDelay: 1s
 * - verify: input.meters.recordsCount > 0
 * ```
 *
 * The output is a batch of records, with `records` and `meters`, or each record apart with `flatten`: its `value` is
 * a map of the columns by identifier.
 */
@PluginComponent
internal class CassandraPollBinder : StepBinder {

    override val type = "$NAMESPACE.poll"

    override val placement = Placement.ROOT

    override val properties = properties {
        connectProperty()
        value(QUERY, String::class, "CQL query to execute, whose first sorting column is the tie-breaker", required = true)
        values(PARAMETERS, Any::class, "Values of the parameters (?) of the query, in their order", required = true)
        obj(TIE_BREAKER, "Column used to select the records of the next poll, first sorting column of the query", required = true) {
            value(NAME, String::class, "Name of the column", required = true)
            value(TYPE, String::class, "CQL type of the column, such as timestamp, bigint or text", required = true)
        }
        value(POLL_DELAY, Duration::class, "Delay between the end of a poll and the start of the next one, defaults to 10 seconds")
        value(FLATTEN, Boolean::class, "Provides the records one by one instead of a batch per poll, defaults to false")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val step = (anchor as StepAnchor.Root).scenario.cassandra().poll {
            node[CONNECT]?.let { connect -> connect { context.bindConnection(this, connect.asObject()) } }
            query(context.value(node.required(QUERY)))
            parameters(node.required(PARAMETERS).asList().items.map { context.value<Any>(it) })
            node.required(TIE_BREAKER).asObject().let { tieBreaker ->
                tieBreaker {
                    name = context.value(tieBreaker.required(NAME))
                    type = context.alias(CQL_TYPE, tieBreaker.required(TYPE))
                }
            }
            context.positiveDuration(node, POLL_DELAY)?.let { pollDelay(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return if (context.value<Boolean>(node, FLATTEN) == true) step.flatten() else step
    }
}

/**
 * Binder of the defaults of the Cassandra steps, see [defaults].
 *
 * ```yaml
 * scenario:
 *   defaults:
 *     cassandra:
 *       connect: { servers: [ "localhost:9042" ], keyspace: tracking, datacenterName: datacenter1 }
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class CassandraDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = NAMESPACE

    override val properties = properties {
        connectProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        scenario.cassandra().defaults {
            node[CONNECT]?.let { connect -> connect { context.bindConnection(this, connect.asObject()) } }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}

/**
 * Aliases of the [GenericType]s of the driver, by the names of the CQL types they read.
 */
@PluginComponent
internal class CqlTypeAliasProvider : AliasProvider<GenericType<*>> {

    override val category = CQL_TYPE

    override val aliases = mapOf<String, GenericType<*>>(
        "ascii" to GenericType.STRING,
        "bigint" to GenericType.LONG,
        "blob" to GenericType.BYTE_BUFFER,
        "boolean" to GenericType.BOOLEAN,
        "counter" to GenericType.LONG,
        "date" to GenericType.LOCAL_DATE,
        "decimal" to GenericType.BIG_DECIMAL,
        "double" to GenericType.DOUBLE,
        "duration" to GenericType.CQL_DURATION,
        "float" to GenericType.FLOAT,
        "inet" to GenericType.INET_ADDRESS,
        "int" to GenericType.INTEGER,
        "smallint" to GenericType.SHORT,
        "text" to GenericType.STRING,
        "time" to GenericType.LOCAL_TIME,
        "timestamp" to GenericType.INSTANT,
        "timeuuid" to GenericType.UUID,
        "tinyint" to GenericType.BYTE,
        "uuid" to GenericType.UUID,
        "varchar" to GenericType.STRING,
        "varint" to GenericType.BIG_INTEGER
    )
}

internal fun PropertiesBuilder.connectProperty() = obj(CONNECT, "Connection to the Cassandra cluster") {
    values(SERVERS, String::class, "Servers as host:port, defaults to localhost:9042")
    value(KEYSPACE, String::class, "Keyspace of the tables, required when not set in the defaults")
    value(DATACENTER_PROFILE, DriverProfile::class, "Execution profile of the driver, defaults to DEFAULT")
    value(DATACENTER_NAME, String::class, "Name of the local datacenter, required when not set in the defaults")
}

/**
 * Sets the fields of the [configuration] present in the [node], keeping the other ones, as set by the defaults.
 */
internal fun BindingContext.bindConnection(configuration: CassandraServerConfiguration, node: ObjectNode) {
    node[SERVERS]?.let { servers -> configuration.servers = servers.asList().items.map { value<String>(it) } }
    value<String>(node, KEYSPACE)?.let { configuration.keyspace = it }
    value<DriverProfile>(node, DATACENTER_PROFILE)?.let { configuration.datacenterProfile = it }
    value<String>(node, DATACENTER_NAME)?.let { configuration.datacenterName = it }
}
