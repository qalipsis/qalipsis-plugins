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
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import assertk.assertions.prop
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.influxdb.InfluxDbStepConnectionImpl
import io.qalipsis.plugins.influxdb.poll.InfluxDbPollStepSpecificationImpl
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

/**
 * Verifies the binding of the InfluxDB steps written in declarative scenarios.
 */
internal class InfluxDbBindersTest {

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

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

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
            )
        )
    }
}
