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

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.prop
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.graphite.GraphiteConnectionSpecificationImpl
import io.qalipsis.plugins.graphite.GraphiteHttpConnectionSpecificationImpl
import io.qalipsis.plugins.graphite.GraphiteProtocol
import io.qalipsis.plugins.graphite.configuration.findGraphiteDefaults
import io.qalipsis.plugins.graphite.poll.GraphitePollStepSpecificationImpl
import io.qalipsis.plugins.graphite.search.GraphiteQuery
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

/**
 * Verifies the binding of the Graphite steps written in declarative scenarios.
 */
internal class GraphiteBindersTest {

    @Test
    fun `should bind a poll step with all its options`() {
        val step = assembler.assemble(
            load = """
            - graphite.poll:
                name: my-poll
                connect: { url: http://graphite/render, username: me, password: pwd }
                query:
                  targets: [ "app.requests.*", "app.errors.*|app.warnings.*" ]
                  seriesByTag: [ { tag: name, pattern: "~app.*" } ]
                  from: -10min
                  until: now
                  noNullPoints: false
                pollDelay: 2s
                monitoring: { events: false, meters: true }
            """.trimIndent()
        ).rootSteps.single() as GraphitePollStepSpecificationImpl

        assertThat(step).all {
            prop(GraphitePollStepSpecificationImpl::name).isEqualTo("my-poll")
            prop(GraphitePollStepSpecificationImpl::connectionConfiguration).all {
                prop(GraphiteHttpConnectionSpecificationImpl::url).isEqualTo("http://graphite/render")
                prop(GraphiteHttpConnectionSpecificationImpl::username).isEqualTo("me")
                prop(GraphiteHttpConnectionSpecificationImpl::password).isEqualTo("pwd")
            }
            prop("query") { GraphiteQuery().also(it.queryBuilder).build() }.isEqualTo(
                "?target=app.requests.*&target=app.errors.*&target=app.warnings.*&target=seriesByTag('name=~app.*')" +
                        "&format=json&from=-10min&until=now&noNullPoints=False"
            )
            prop(GraphitePollStepSpecificationImpl::pollPeriod).isEqualTo(Duration.ofSeconds(2))
            prop(GraphitePollStepSpecificationImpl::monitoringConfiguration)
                .isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
    }

    @Test
    fun `should apply the defaults of the scenario and override them in the step`() {
        val scenario = assembler.assemble(
            scenario = "defaults: { graphite: { pollConnection: { url: http://graphite/render, username: me, password: pwd }, " +
                    "saveConnection: { host: graphite, protocol: PICKLE }, monitoring: { events: false, meters: false } } }",
            load = """
            - graphite.poll:
                connect: { url: http://other/render }
                query: { targets: [ app.* ] }
            """.trimIndent()
        )

        val step = scenario.rootSteps.single() as GraphitePollStepSpecificationImpl
        assertThat(step).all {
            prop(GraphitePollStepSpecificationImpl::connectionConfiguration).all {
                prop(GraphiteHttpConnectionSpecificationImpl::url).isEqualTo("http://other/render")
                prop(GraphiteHttpConnectionSpecificationImpl::username).isEqualTo("me")
                prop(GraphiteHttpConnectionSpecificationImpl::password).isEqualTo("pwd")
            }
            prop("query") { GraphiteQuery().also(it.queryBuilder).build() }
                .isEqualTo("?target=app.*&format=json&noNullPoints=True")
            prop(GraphitePollStepSpecificationImpl::pollPeriod).isEqualTo(Duration.ofSeconds(10))
            prop(GraphitePollStepSpecificationImpl::monitoringConfiguration).isEqualTo(StepMonitoringConfiguration())
        }
        val saveConnection = findGraphiteDefaults(step)?.saveConnectionConfig
        assertThat(saveConnection).isNotNull()
        assertThat(GraphiteConnectionSpecificationImpl().also { saveConnection!!(it) }).all {
            prop(GraphiteConnectionSpecificationImpl::host).isEqualTo("graphite")
            prop(GraphiteConnectionSpecificationImpl::port).isEqualTo(2003)
            prop(GraphiteConnectionSpecificationImpl::protocol).isEqualTo(GraphiteProtocol.PICKLE)
        }
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    @Test
    fun `should refuse wrong defaults with their location`() {
        val exception = assertThrows<DescriptorException> {
            assembler.assemble(scenario = "defaults: { graphite: { saveConnection: { port: 0 } } }")
        }

        assertThat(exception.message).isEqualTo("test.yaml:3:65: The value of 'port' should be at least 1")
    }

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
            Arguments.of("- graphite.poll:\n    pollDelay: 1s", "6:5: The property 'query' is missing"),
            Arguments.of("- graphite.poll:\n    query: { from: -1h }", "6:12: At least one of targets or seriesByTag is expected"),
            Arguments.of(
                "- graphite.poll:\n    query: { targets: [ a ] }\n    connect: { username: me }",
                "7:14: The username and the password are expected together"
            ),
            Arguments.of(
                "- graphite.poll:\n    query: { seriesByTag: [ { tag: name } ] }",
                "6:29: The property 'pattern' is missing"
            )
        )
    }
}
