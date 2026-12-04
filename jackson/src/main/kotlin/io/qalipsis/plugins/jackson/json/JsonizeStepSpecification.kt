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

import com.fasterxml.jackson.databind.json.JsonMapper
import io.qalipsis.api.annotations.Spec
import io.qalipsis.api.steps.AbstractStepSpecification
import io.qalipsis.plugins.jackson.JacksonStepSpecification

/**
 * Specification of a step serializing its input as a JSON [String].
 *
 * @author Eric Jessé
 */
@Spec
class JsonizeStepSpecification<I> internal constructor() :
    AbstractStepSpecification<I, String, JsonizeStepSpecification<I>>(),
    JacksonStepSpecification<I, String, JsonizeStepSpecification<I>> {

    internal var mapperConfiguration: JsonMapper.Builder.() -> Unit = {}

    /**
     * Tweaks the builder of the [JsonMapper] used to serialize the input.
     * Modules for Kotlin, Java time, JDK8 and Micronaut bean introspection are registered before this block is applied.
     */
    fun mapper(mapperConfiguration: JsonMapper.Builder.() -> Unit): JsonizeStepSpecification<I> {
        this.mapperConfiguration = mapperConfiguration
        return this
    }
}

/**
 * Serializes each input as a JSON [String].
 *
 * @author Eric Jessé
 */
fun <I> JacksonStepSpecification<*, I, *>.jsonize(
    configurationBlock: JsonizeStepSpecification<I>.() -> Unit = {}
): JsonizeStepSpecification<I> {
    val step = JsonizeStepSpecification<I>()
    step.configurationBlock()
    this.add(step)
    return step
}
