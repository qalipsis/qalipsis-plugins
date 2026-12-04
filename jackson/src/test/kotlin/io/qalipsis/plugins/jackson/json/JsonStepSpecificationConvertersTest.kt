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

package io.qalipsis.plugins.jackson.json

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectReader
import com.fasterxml.jackson.databind.ObjectWriter
import com.fasterxml.jackson.databind.SerializationFeature
import io.qalipsis.api.steps.StepCreationContext
import io.qalipsis.api.steps.StepCreationContextImpl
import assertk.assertions.prop
import io.qalipsis.test.assertk.typedProp
import io.qalipsis.test.mockk.relaxedMockk
import io.qalipsis.test.steps.AbstractStepSpecificationConverterTest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

@Suppress("UNCHECKED_CAST")
internal class JsonizeStepSpecificationConverterTest :
    AbstractStepSpecificationConverterTest<JsonizeStepSpecificationConverter>() {

    @Test
    override fun `should support expected spec`() {
        assertThat(converter.support(relaxedMockk<JsonizeStepSpecification<*>>())).isTrue()
    }

    @Test
    override fun `should not support unexpected spec`() {
        assertThat(converter.support(relaxedMockk())).isFalse()
    }

    @Test
    fun `given a mapper configuration when converting then the writer applies it`() = runBlocking {
        val spec = JsonizeStepSpecification<Any>().apply {
            name = "my-step"
            mapper { enable(SerializationFeature.INDENT_OUTPUT) }
        }
        val creationContext = StepCreationContextImpl(scenarioSpecification, directedAcyclicGraph, spec)

        converter.convert<Any, String>(creationContext as StepCreationContext<JsonizeStepSpecification<*>>)

        assertThat(creationContext.createdStep!!).isInstanceOf(JsonizeStep::class).all {
            prop(JsonizeStep<*>::name).isEqualTo("my-step")
            typedProp<ObjectWriter>("writer").transform { it.isEnabled(SerializationFeature.INDENT_OUTPUT) }
                .isTrue()
        }
    }
}

@Suppress("UNCHECKED_CAST")
internal class DejsonizeStepSpecificationConverterTest :
    AbstractStepSpecificationConverterTest<DejsonizeStepSpecificationConverter>() {

    @Test
    override fun `should support expected spec`() {
        assertThat(converter.support(relaxedMockk<DejsonizeStepSpecification<*, *>>())).isTrue()
    }

    @Test
    override fun `should not support unexpected spec`() {
        assertThat(converter.support(relaxedMockk())).isFalse()
    }

    @Test
    fun `given a mapper configuration when converting then the reader targets the class and applies it`() =
        runBlocking {
            val spec = DejsonizeStepSpecification<Any, JsonStepSpecificationsTest.MyPojo>(
                JsonStepSpecificationsTest.MyPojo::class
            ).apply {
                name = "my-step"
                mapper { enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES) }
            }
            val creationContext = StepCreationContextImpl(scenarioSpecification, directedAcyclicGraph, spec)

            converter.convert<Any, Any>(creationContext as StepCreationContext<DejsonizeStepSpecification<*, *>>)

            assertThat(creationContext.createdStep!!).isInstanceOf(DejsonizeStep::class).all {
                prop(DejsonizeStep<*, *>::name).isEqualTo("my-step")
                typedProp<ObjectReader>("reader").all {
                    transform { it.isEnabled(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES) }.isTrue()
                    transform { it.valueType.rawClass }.isEqualTo(JsonStepSpecificationsTest.MyPojo::class.java)
                }
            }
        }
}
