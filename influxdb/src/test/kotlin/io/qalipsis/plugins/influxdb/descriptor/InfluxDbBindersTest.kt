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

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import assertk.assertions.prop
import com.influxdb.client.domain.WritePrecision
import com.influxdb.client.write.Point
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.influxdb.InfluxDbStepConnectionImpl
import io.qalipsis.plugins.influxdb.poll.InfluxDbPollStepSpecificationImpl
import io.qalipsis.plugins.influxdb.save.InfluxDbSaveStepSpecificationImpl
import io.qalipsis.plugins.influxdb.search.InfluxDbSearchStepSpecificationImpl
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.time.Instant

/**
 * Verifies the binding of the InfluxDB steps written in declarative scenarios.
 */
internal class InfluxDbBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true)

    @Test
    fun `should bind a poll step with all its options`() {
        val step = bind(
            """
            - influxdb.poll:
                name: my-poll
                connect: { url: http://influx:8086, bucket: the-bucket, org: the-org, user: me, password: pwd, gzip: true }
                query: 'from(bucket: "the-bucket") |> range(start: 0)'
                pollDelay: 2s
                flatten: true
                monitoring: { events: false, meters: true }
            """
        )

        assertThat(step).all {
            prop(InfluxDbPollStepSpecificationImpl::name).isEqualTo("my-poll")
            prop(InfluxDbPollStepSpecificationImpl::connectionConfiguration).all {
                prop(InfluxDbStepConnectionImpl::url).isEqualTo("http://influx:8086")
                prop(InfluxDbStepConnectionImpl::bucket).isEqualTo("the-bucket")
                prop(InfluxDbStepConnectionImpl::org).isEqualTo("the-org")
                prop(InfluxDbStepConnectionImpl::user).isEqualTo("me")
                prop(InfluxDbStepConnectionImpl::password).isEqualTo("pwd")
                prop(InfluxDbStepConnectionImpl::gzipEnabled).isTrue()
            }
            prop(InfluxDbPollStepSpecificationImpl::query).isEqualTo("""from(bucket: "the-bucket") |> range(start: 0)""")
            prop(InfluxDbPollStepSpecificationImpl::pollPeriod).isEqualTo(Duration.ofSeconds(2))
            prop(InfluxDbPollStepSpecificationImpl::flattenOutput).isTrue()
            prop(InfluxDbPollStepSpecificationImpl::monitoringConfiguration)
                .isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
    }

    @Test
    fun `should apply the defaults of the scenario and override them in the step`() {
        val scenario = assembler.assemble(
            scenario = "defaults: { influxdb: { connect: { url: http://influx:8086, bucket: default-bucket, org: the-org, " +
                    "user: me, password: pwd }, monitoring: { events: false, meters: false } } }",
            load = """
            - influxdb.poll:
                connect: { bucket: the-bucket }
                query: the-query
            """.trimIndent()
        )

        assertThat(scenario.rootSteps.single() as InfluxDbPollStepSpecificationImpl).all {
            prop(InfluxDbPollStepSpecificationImpl::connectionConfiguration).all {
                prop(InfluxDbStepConnectionImpl::url).isEqualTo("http://influx:8086")
                prop(InfluxDbStepConnectionImpl::bucket).isEqualTo("the-bucket")
                prop(InfluxDbStepConnectionImpl::org).isEqualTo("the-org")
                prop(InfluxDbStepConnectionImpl::user).isEqualTo("me")
                prop(InfluxDbStepConnectionImpl::password).isEqualTo("pwd")
                prop(InfluxDbStepConnectionImpl::gzipEnabled).isFalse()
            }
            prop(InfluxDbPollStepSpecificationImpl::pollPeriod).isEqualTo(Duration.ofSeconds(10))
            prop(InfluxDbPollStepSpecificationImpl::flattenOutput).isFalse()
            prop(InfluxDbPollStepSpecificationImpl::monitoringConfiguration).isEqualTo(StepMonitoringConfiguration())
        }
    }

    @Test
    fun `should bind a save step with listed points and all its options`() = runTest {
        val step = bindNext<InfluxDbSaveStepSpecificationImpl<Any?>>(
            """
            - influxdb.save:
                name: my-save
                connect: { url: http://influx:8086, bucket: the-bucket, org: the-org, user: me, password: pwd }
                bucket: "bucket-{{ input.id }}"
                org: "org-{{ input.id }}"
                precision: ms
                records:
                  - measurement: temperature
                    tags: { room: "{{ input.room }}", floor: 2 }
                    fields: { value: "{{ input.value }}", unit: celsius, valid: true }
                    time: "{{ input.time }}"
                  - { measurement: humidity, fields: { value: 0.5 }, time: 2026-01-01T00:00:00Z }
                monitoring: { events: false, meters: true }
            """
        )
        val input = mapOf("id" to 7, "room" to "kitchen", "value" to 21, "time" to 1_000)

        assertThat(step).all {
            prop(InfluxDbSaveStepSpecificationImpl<*>::name).isEqualTo("my-save")
            prop(InfluxDbSaveStepSpecificationImpl<*>::connectionConfig).all {
                prop(InfluxDbStepConnectionImpl::url).isEqualTo("http://influx:8086")
                prop(InfluxDbStepConnectionImpl::user).isEqualTo("me")
                prop(InfluxDbStepConnectionImpl::password).isEqualTo("pwd")
            }
            prop(InfluxDbSaveStepSpecificationImpl<*>::monitoringConfig)
                .isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
        assertThat(step.queryConfiguration.bucket(context, input)).isEqualTo("bucket-7")
        assertThat(step.queryConfiguration.organization(context, input)).isEqualTo("org-7")
        assertThat(step.queryConfiguration.points(context, input).map(Point::toLineProtocol)).containsExactly(
            Point.measurement("temperature").addTag("room", "kitchen").addTag("floor", "2")
                .addField("value", 21L).addField("unit", "celsius").addField("valid", true)
                .time(Instant.ofEpochMilli(1_000), WritePrecision.MS).toLineProtocol(),
            Point.measurement("humidity").addField("value", 0.5)
                .time(Instant.parse("2026-01-01T00:00:00Z"), WritePrecision.MS).toLineProtocol()
        )
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `should bind a save step with a point for each item and the bucket of the default connection`() = runTest {
        val step = assembler.assemble(
            scenario = "defaults: { influxdb: { connect: { url: http://influx:8086, bucket: default-bucket, org: the-org, " +
                    "user: me, password: pwd } } }",
            load = """
            - pipe:
            - influxdb.save:
                forEach: input.moves
                as: move
                record: { measurement: moves, tags: { action: "{{ move.action }}" }, fields: { username: "{{ input.user }}" } }
            """.trimIndent()
        ).rootSteps.single().nextSteps.single() as InfluxDbSaveStepSpecificationImpl<Any?>
        val input = mapOf("user" to "alice", "moves" to listOf(mapOf("action" to "IN"), mapOf("action" to "OUT")))

        assertThat(step.connectionConfig.url).isEqualTo("http://influx:8086")
        assertThat(step.queryConfiguration.bucket(context, input)).isEqualTo("default-bucket")
        assertThat(step.queryConfiguration.organization(context, input)).isEqualTo("the-org")
        assertThat(step.queryConfiguration.points(context, input).map(Point::toLineProtocol)).containsExactly(
            "moves,action=IN username=\"alice\"",
            "moves,action=OUT username=\"alice\""
        )
    }

    @Test
    fun `should bind a search step with a query using the input`() = runTest {
        val step = bindNext<InfluxDbSearchStepSpecificationImpl<Any?>>(
            """
            - influxdb.search:
                name: my-search
                connect: { url: http://influx:8086, bucket: the-bucket, org: the-org, user: me, password: pwd, gzip: true }
                query: 'from(bucket: "the-bucket") |> range(start: 0) |> filter(fn: (r) => r.user == "{{ input }}")'
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            prop(InfluxDbSearchStepSpecificationImpl<*>::name).isEqualTo("my-search")
            prop(InfluxDbSearchStepSpecificationImpl<*>::connectionConfig).all {
                prop(InfluxDbStepConnectionImpl::url).isEqualTo("http://influx:8086")
                prop(InfluxDbStepConnectionImpl::bucket).isEqualTo("the-bucket")
                prop(InfluxDbStepConnectionImpl::org).isEqualTo("the-org")
                prop(InfluxDbStepConnectionImpl::gzipEnabled).isTrue()
            }
            prop(InfluxDbSearchStepSpecificationImpl<*>::monitoringConfig)
                .isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.queryFactory(context, "alice"))
            .isEqualTo("""from(bucket: "the-bucket") |> range(start: 0) |> filter(fn: (r) => r.user == "alice")""")
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> bindNext(load: String) =
        assembler.assemble(load = "- pipe:\n${load.trimIndent()}").rootSteps.single().nextSteps.single() as T

    private fun bind(load: String) =
        assembler.assemble(load = load.trimIndent()).rootSteps.single() as InfluxDbPollStepSpecificationImpl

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

        @JvmStatic
        fun errors() = listOf(
            Arguments.of("- influxdb.poll:\n    pollDelay: 1s", "6:5: The property 'query' is missing"),
            Arguments.of(
                "- influxdb.poll:\n    query: q\n    connect: { user: me }",
                "7:14: The user and the password are expected together"
            ),
            Arguments.of("- influxdb.poll:\n    query: q\n    pollDelay: 0s", "7:16: The duration 'pollDelay' should be positive"),
            Arguments.of(
                "- influxdb.poll:\n    query: q\n    connect: { host: localhost }",
                "7:16: The property 'host' is unknown, expected: url, bucket, org, user, password, gzip"
            ),
            Arguments.of("- pipe:\n- influxdb.save:\n    bucket: b", "7:5: One of the properties records, forEach is expected"),
            Arguments.of(
                "- pipe:\n- influxdb.save:\n    records: [ { fields: { value: 1 } } ]",
                "7:16: The property 'measurement' is missing"
            ),
            Arguments.of(
                "- pipe:\n- influxdb.save:\n    precision: days\n    records: [ { measurement: m, fields: { v: 1 } } ]",
                "7:16: The value 'days' is not a valid WritePrecision"
            ),
            Arguments.of("- pipe:\n- influxdb.search:\n    monitoring: { events: true }", "7:5: The property 'query' is missing")
        )
    }
}
