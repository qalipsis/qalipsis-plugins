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

import com.influxdb.client.domain.WritePrecision
import com.influxdb.client.write.Point
import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.RecordsDeclaration
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.positiveDuration
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.records
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.influxdb.InfluxDbStepConnection
import io.qalipsis.plugins.influxdb.InfluxDbStepConnectionImpl
import io.qalipsis.plugins.influxdb.configuration.defaults
import io.qalipsis.plugins.influxdb.influxdb
import io.qalipsis.plugins.influxdb.poll.poll
import io.qalipsis.plugins.influxdb.save.InfluxDbSaveStepSpecificationImpl
import io.qalipsis.plugins.influxdb.save.save
import io.qalipsis.plugins.influxdb.search.search
import java.time.Duration
import java.time.Instant
import java.time.temporal.TemporalAccessor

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
private const val PRECISION = "precision"
private const val MEASUREMENT = "measurement"
private const val TAGS = "tags"
private const val FIELDS = "fields"
private const val TIME = "time"

/**
 * Variables that the templates of the saved points and of the queries can use.
 */
private val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

/**
 * Format of a point saved by `influxdb.save`.
 */
private val POINT = RecordsDeclaration {
    template(MEASUREMENT, "Name of the measurement", required = true)
    template(TAGS, "Tags of the point, as a map of texts by name")
    template(FIELDS, "Fields of the point, as a map of texts, numbers or booleans by name", required = true)
    template(TIME, "Time of the point: an instant, epoch milliseconds or an ISO-8601 text, defaults to the reception time")
}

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
 * Binder of the step `influxdb.save`, which saves points for each received input, see [save].
 *
 * ```yaml
 * - influxdb.save:
 *     connect: { url: http://localhost:8086, bucket: my-bucket, org: my-org, user: me, password: "{{ secret('pwd') }}" }
 *     bucket: "{{ input.bucket }}"
 *     precision: ms
 *     forEach: input.measures
 *     as: measure
 *     record:
 *       measurement: temperature
 *       tags: { room: "{{ measure.room }}" }
 *       fields: { value: "{{ measure.value }}" }
 *       time: "{{ measure.timestamp }}"
 * ```
 *
 * The points are either listed under `records`, or created for each item of `forEach`. The output contains the `input`,
 * the saved `points` and the `meters` (`savedPoints` and `timeToResult`).
 */
@PluginComponent
internal class InfluxDbSaveBinder : StepBinder {

    override val type = "$NAMESPACE.save"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectionProperty()
        template(BUCKET, "Bucket where the points are saved, defaults to the bucket of the connection")
        template(ORG, "Organization of the bucket, defaults to the organization of the connection")
        value(PRECISION, WritePrecision::class, "Precision of the time of the points, defaults to NS")
        records(POINT, "Points to save")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val points = context.records(node, POINT, VARIABLES)!!
        val bucket = node[BUCKET]?.let { context.template(it, VARIABLES) }
        val org = node[ORG]?.let { context.template(it, VARIABLES) }
        val precision = context.value<WritePrecision>(node, PRECISION) ?: WritePrecision.NS
        return ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).influxdb().save {
            // The connection is always configured, because it creates the client of the step.
            connect { node[CONNECT]?.asObject()?.let { connection -> context.bindConnection(this, connection) } }
            val connection = (this as InfluxDbSaveStepSpecificationImpl<*>).connectionConfig
            query {
                this.bucket = { ctx, input -> bucket?.evaluate(ctx.scope(input))?.toString() ?: connection.bucket }
                this.organization = { ctx, input -> org?.evaluate(ctx.scope(input))?.toString() ?: connection.org }
                this.points = { ctx, input -> points.evaluate(ctx.scope(input)).map { it.toPoint(precision) } }
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    private fun Map<String, Any?>.toPoint(precision: WritePrecision): Point {
        val point = Point.measurement("${this[MEASUREMENT]}")
        (this[TAGS] as Map<*, *>?)?.forEach { (name, value) -> value?.let { point.addTag("$name", "$it") } }
        (this[FIELDS] as Map<*, *>?)?.forEach { (name, value) -> point.addValue("$name", value) }
        this[TIME]?.let { point.time(it.toInstant(), precision) }
        return point
    }

    private fun Point.addValue(name: String, value: Any?) {
        when (value) {
            null -> Unit
            is Boolean -> addField(name, value)
            is Number -> addField(name, value)
            else -> addField(name, "$value")
        }
    }

    private fun Any.toInstant(): Instant = when (this) {
        is TemporalAccessor -> Instant.from(this)
        is Number -> Instant.ofEpochMilli(toLong())
        else -> Instant.parse("$this")
    }
}

/**
 * Binder of the step `influxdb.search`, which executes a Flux query for each received input, see [search].
 *
 * ```yaml
 * - influxdb.search:
 *     connect: { url: http://localhost:8086, bucket: my-bucket, org: my-org, user: me, password: "{{ secret('pwd') }}" }
 *     query: 'from(bucket: "my-bucket") |> range(start: 0) |> filter(fn: (r) => r.user == "{{ input.user }}")'
 * ```
 *
 * The output contains the `input`, the list of `FluxRecord`s under `results` and the meters of the query under
 * `meters`. Use the step `flatten` to process the records one by one.
 */
@PluginComponent
internal class InfluxDbSearchBinder : StepBinder {

    override val type = "$NAMESPACE.search"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectionProperty()
        template(QUERY, "Flux query to execute for each input, whose placeholders can use `input` and `context`", required = true)
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val query = context.template(node.required(QUERY), VARIABLES)
        return ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).influxdb().search {
            node[CONNECT]?.asObject()?.let { connection -> connect { context.bindConnection(this, connection) } }
            query { ctx, input -> "${query.evaluate(ctx.scope(input))}" }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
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

/**
 * Creates the values of the variables `input` and `context` of the templates.
 */
private fun StepContext<*, *>.scope(input: Any?) =
    EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))
