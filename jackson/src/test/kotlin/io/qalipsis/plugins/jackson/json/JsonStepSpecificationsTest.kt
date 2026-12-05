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
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import com.fasterxml.jackson.databind.json.JsonMapper
import io.qalipsis.api.steps.DummyStepSpecification
import io.qalipsis.plugins.jackson.jackson
import assertk.assertions.prop
import org.junit.jupiter.api.Test

internal class JsonStepSpecificationsTest {

    private var mapperConfigured = false

    private val configuration: JsonMapper.Builder.() -> Unit = { mapperConfigured = true }

    @Test
    fun `given a configuration when jsonizing then the step is added with the mapper configuration`() {
        val previousStep = DummyStepSpecification()

        previousStep.jackson().jsonize {
            name = "my-step"
            mapper(configuration)
        }

        assertThat(previousStep.nextSteps.single()).isInstanceOf(JsonizeStepSpecification::class).all {
            prop(JsonizeStepSpecification<*>::name).isEqualTo("my-step")
            prop(JsonizeStepSpecification<*>::mapperConfiguration).transform { it(JsonMapper.builder()) }
        }
        assertThat(mapperConfigured).isTrue()
    }

    @Test
    fun `given a class when dejsonizing then the step targets the class`() {
        val previousStep = DummyStepSpecification()

        previousStep.jackson().dejsonize(MyPojo::class) {
            mapper(configuration)
        }

        assertThat(previousStep.nextSteps.single()).isInstanceOf(DejsonizeStepSpecification::class).all {
            prop(DejsonizeStepSpecification<*, *>::targetClass).isEqualTo(MyPojo::class)
            prop(DejsonizeStepSpecification<*, *>::mapperConfiguration).transform { it(JsonMapper.builder()) }
        }
        assertThat(mapperConfigured).isTrue()
    }

    @Test
    fun `given no class when dejsonizing then the step targets a map`() {
        val previousStep = DummyStepSpecification()

        previousStep.jackson().dejsonize()

        assertThat(previousStep.nextSteps.single()).isInstanceOf(DejsonizeStepSpecification::class)
            .prop(DejsonizeStepSpecification<*, *>::targetClass).isEqualTo(Map::class)
    }

    data class MyPojo(val value: String)
}
