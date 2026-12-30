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
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import assertk.assertions.prop
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.impl.annotations.RelaxedMockK
import io.mockk.impl.annotations.SpyK
import io.mockk.mockk
import io.netty.handler.codec.http.HttpMethod
import io.qalipsis.api.context.StepOutput
import io.qalipsis.api.steps.StepCreationContext
import io.qalipsis.api.steps.StepCreationContextImpl
import io.qalipsis.api.steps.datasource.IterativeDatasourceStep
import io.qalipsis.plugins.netty.EventLoopGroupSupplier
import io.qalipsis.plugins.netty.http.request.SimpleHttpRequest
import io.qalipsis.plugins.netty.http.response.HttpBodyDeserializer
import io.qalipsis.plugins.netty.http.response.ResponseConverter
import io.qalipsis.test.assertk.prop
import io.qalipsis.test.assertk.typedProp
import io.qalipsis.test.coroutines.TestDispatcherProvider
import io.qalipsis.test.mockk.WithMockk
import io.qalipsis.test.mockk.relaxedMockk
import io.qalipsis.test.steps.AbstractStepSpecificationConverterTest
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.RegisterExtension

@WithMockk
@Suppress("UNCHECKED_CAST")
internal class HttpPollStepSpecificationConverterTest :
    AbstractStepSpecificationConverterTest<HttpPollStepSpecificationConverter>() {

    @JvmField
    @RegisterExtension
    val testDispatcherProvider = TestDispatcherProvider()

    @RelaxedMockK
    private lateinit var eventLoopGroupSupplier: EventLoopGroupSupplier

    @RelaxedMockK
    private lateinit var coroutineScope: CoroutineScope

    private val bodyDeserializer1: HttpBodyDeserializer = mockk { every { order } returns -1 }

    private val bodyDeserializer2: HttpBodyDeserializer = mockk { every { order } returns 1 }

    @SpyK
    // List of deserializers in the reverse order.
    private var deserializers = listOf(bodyDeserializer2, bodyDeserializer1)

    @Test
    override fun `should support expected spec`() {
        assertThat(converter.support(relaxedMockk<HttpPollStepSpecificationImpl<*>>())).isTrue()
    }

    @Test
    override fun `should not support unexpected spec`() {
        assertThat(converter.support(relaxedMockk())).isFalse()
    }

    @Test
    fun `given a batch poll when converting then a datasource step reads with the configured reader`() =
        testDispatcherProvider.runTest {
            val spec = HttpPollStepSpecificationImpl<String>().apply {
                name = "my-poll"
                pollDelay(Duration.ofSeconds(3))
                request { SimpleHttpRequest(HttpMethod.GET, "/events") }
                monitoring { meters = false }
            }
            spec.connectionConfiguration.keepConnectionAlive = false
            val creationContext = StepCreationContextImpl(scenarioSpecification, directedAcyclicGraph, spec)

            converter.convert<Unit, Any>(creationContext as StepCreationContext<HttpPollStepSpecificationImpl<*>>)

            assertThat(creationContext.createdStep).isNotNull().isInstanceOf(IterativeDatasourceStep::class).all {
                prop(IterativeDatasourceStep<*, *, *>::name).isEqualTo("my-poll")
                typedProp<Any>("converter").isInstanceOf(HttpPollBatchConverter::class)
                typedProp<HttpPollIterativeReader<*>>("reader").all {
                    prop("coroutineScope").isSameInstanceAs(coroutineScope)
                    prop("clientConfiguration").isSameInstanceAs(spec.connectionConfiguration)
                    prop("eventLoopGroupSupplier").isSameInstanceAs(eventLoopGroupSupplier)
                    prop("requestFactory").isSameInstanceAs(spec.requestFactory)
                    prop("recordsExtractor").isSameInstanceAs(spec.recordsExtractor)
                    prop("acceptedStatus").isSameInstanceAs(spec.acceptedStatus)
                    prop("pollDelay").isEqualTo(Duration.ofSeconds(3))
                    prop("eventsLogger").isSameInstanceAs(eventsLogger)
                    prop("meterRegistry").isNull()
                    typedProp<ResponseConverter<*>>("responseConverter").all {
                        prop("argumentType").isSameInstanceAs(String::class)
                        typedProp<List<HttpBodyDeserializer>>("deserializers")
                            .containsOnly(bodyDeserializer1, bodyDeserializer2)
                    }
                }
            }
            // The connection is kept open between the polls.
            assertThat(spec.connectionConfiguration.keepConnectionAlive).isTrue()
        }

    @Test
    fun `given a flattened poll when converting then the records are provided one by one`() =
        testDispatcherProvider.runTest {
            val spec = HttpPollStepSpecificationImpl<String>().apply {
                request { SimpleHttpRequest(HttpMethod.GET, "/events") }
                monitoring { events = false }
                flatten()
            }
            val creationContext = StepCreationContextImpl(scenarioSpecification, directedAcyclicGraph, spec)

            converter.convert<Unit, Any>(creationContext as StepCreationContext<HttpPollStepSpecificationImpl<*>>)

            assertThat(creationContext.createdStep).isNotNull().isInstanceOf(IterativeDatasourceStep::class).all {
                typedProp<Any>("converter").isInstanceOf(HttpPollSingleConverter::class)
                typedProp<HttpPollIterativeReader<*>>("reader").all {
                    prop("eventsLogger").isNull()
                    prop("meterRegistry").isSameInstanceAs(meterRegistry)
                }
            }
        }

    @Test
    fun `given no request when converting then the conversion fails`() = testDispatcherProvider.runTest {
        val spec = HttpPollStepSpecificationImpl<String>().apply { name = "my-poll" }
        val creationContext = StepCreationContextImpl(scenarioSpecification, directedAcyclicGraph, spec)

        val exception = assertThrows<IllegalArgumentException> {
            converter.convert<Unit, Any>(creationContext as StepCreationContext<HttpPollStepSpecificationImpl<*>>)
        }

        assertThat(exception.message).isEqualTo("The request of the step my-poll is not set")
    }

    @Test
    fun `given results of a poll when supplying one by one then each record is sent and counted`() =
        testDispatcherProvider.runTest {
            val records = listOf("a", "b").mapIndexed { index, value ->
                HttpPollRecord(value, index, Instant.now(), 200, emptyMap())
            }
            val output = relaxedMockk<StepOutput<HttpPollRecord<String>>>()
            val offset = AtomicLong()

            HttpPollSingleConverter<String>().supply(offset, HttpPollResults(records, HttpPollMeters(2, Duration.ZERO, 4)), output)

            coVerifyOrder {
                output.send(records[0])
                output.send(records[1])
            }
            assertThat(offset.get()).isEqualTo(2L)
        }
}
