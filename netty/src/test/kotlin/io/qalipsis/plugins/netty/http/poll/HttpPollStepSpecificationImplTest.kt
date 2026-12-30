/*
 * QALIPSIS
 * Copyright (C) 2026 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.netty.http.poll

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import assertk.assertions.prop
import io.mockk.every
import io.mockk.mockk
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus
import io.qalipsis.api.scenario.StepSpecificationRegistry
import io.qalipsis.api.scenario.TestScenarioFactory
import io.qalipsis.api.steps.SingletonType
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.plugins.netty.http.request.SimpleHttpRequest
import io.qalipsis.plugins.netty.http.response.HttpResponse
import io.qalipsis.plugins.netty.http.spec.HttpClientConfiguration
import io.qalipsis.plugins.netty.netty
import java.time.Duration
import org.junit.jupiter.api.Test

internal class HttpPollStepSpecificationImplTest {

    @Test
    fun `given a minimal configuration when the poll step is added then the defaults are set`() {
        val scenario = TestScenarioFactory.scenario("my-scenario") as StepSpecificationRegistry

        scenario.netty().httpPoll {
            connect { url("http://localhost:12234") }
            request { SimpleHttpRequest(HttpMethod.GET, "/events") }
        }

        assertThat(scenario.rootSteps.single()).isInstanceOf(HttpPollStepSpecificationImpl::class).all {
            transform { it.singletonConfiguration.type }.isEqualTo(SingletonType.UNICAST)
            prop(HttpPollStepSpecificationImpl<*>::requestFactory).isNotNull()
            prop(HttpPollStepSpecificationImpl<*>::pollPeriod).isEqualTo(Duration.ofSeconds(10))
            prop(HttpPollStepSpecificationImpl<*>::bodyType).isEqualTo(String::class)
            prop(HttpPollStepSpecificationImpl<*>::flattenOutput).isFalse()
            transform { it.acceptedStatus(HttpResponseStatus.NO_CONTENT) }.isTrue()
            transform { it.acceptedStatus(HttpResponseStatus.NOT_MODIFIED) }.isFalse()
            transform { it.recordsExtractor(responseWith("the body")) }.isEqualTo(listOf("the body"))
            transform { it.recordsExtractor(responseWith(null)) }.isEqualTo(emptyList<Any?>())
            prop(HttpPollStepSpecificationImpl<*>::connectionConfiguration).all {
                prop(HttpClientConfiguration::host).isEqualTo("localhost")
                prop(HttpClientConfiguration::port).isEqualTo(12234)
            }
            prop(HttpPollStepSpecificationImpl<*>::monitoringConfiguration).all {
                prop(StepMonitoringConfiguration::events).isTrue()
                prop(StepMonitoringConfiguration::meters).isTrue()
            }
        }
    }

    @Test
    fun `given a complete configuration when the poll step is added then all the values are set`() {
        val scenario = TestScenarioFactory.scenario("my-scenario") as StepSpecificationRegistry
        val extractor: (HttpResponse<Array<Int>>) -> Iterable<Int>? = { it.body?.asIterable() }

        val step = scenario.netty().httpPoll {
            pollDelay(Duration.ofMillis(1500))
            acceptStatus { it == HttpResponseStatus.NOT_MODIFIED }
            monitoring { events = false }
        }.deserialize(Array<Int>::class, extractor)
        step.request { last -> SimpleHttpRequest(HttpMethod.GET, "/events?after=${last?.value ?: 0}") }
        step.flatten()

        assertThat(scenario.rootSteps.single()).isInstanceOf(HttpPollStepSpecificationImpl::class).all {
            prop(HttpPollStepSpecificationImpl<*>::pollPeriod).isEqualTo(Duration.ofMillis(1500))
            prop(HttpPollStepSpecificationImpl<*>::bodyType).isEqualTo(Array<Int>::class)
            prop(HttpPollStepSpecificationImpl<*>::recordsExtractor).isSameInstanceAs(extractor)
            prop(HttpPollStepSpecificationImpl<*>::flattenOutput).isTrue()
            transform { it.acceptedStatus(HttpResponseStatus.OK) }.isFalse()
            transform { it.acceptedStatus(HttpResponseStatus.NOT_MODIFIED) }.isTrue()
            prop(HttpPollStepSpecificationImpl<*>::monitoringConfiguration).all {
                prop(StepMonitoringConfiguration::events).isFalse()
                prop(StepMonitoringConfiguration::meters).isTrue()
            }
        }
    }

    @Test
    fun `given the delay in milliseconds when the poll step is added then the delay is set`() {
        val scenario = TestScenarioFactory.scenario("my-scenario") as StepSpecificationRegistry

        scenario.netty().httpPoll { pollDelay(250) }

        assertThat(scenario.rootSteps.single()).isInstanceOf(HttpPollStepSpecificationImpl::class)
            .prop(HttpPollStepSpecificationImpl<*>::pollPeriod).isEqualTo(Duration.ofMillis(250))
    }

    @Test
    fun `given a single body type when deserializing then the body is the only record`() {
        val scenario = TestScenarioFactory.scenario("my-scenario") as StepSpecificationRegistry

        scenario.netty().httpPoll { deserialize(Map::class) }

        assertThat(scenario.rootSteps.single()).isInstanceOf(HttpPollStepSpecificationImpl::class).all {
            prop(HttpPollStepSpecificationImpl<*>::bodyType).isEqualTo(Map::class)
            transform { it.recordsExtractor(responseWith(mapOf("a" to 1))) }.isEqualTo(listOf(mapOf("a" to 1)))
        }
    }

    private fun responseWith(body: Any?): HttpResponse<*> = mockk<HttpResponse<Any?>> { every { this@mockk.body } returns body }
}
