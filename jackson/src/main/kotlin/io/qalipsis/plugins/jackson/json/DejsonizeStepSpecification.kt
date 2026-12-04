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
import kotlin.reflect.KClass

/**
 * Specification of a step deserializing a JSON input, provided as a [CharSequence] or a [ByteArray],
 * into an instance of [targetClass].
 *
 * @author Eric Jessé
 */
@Spec
class DejsonizeStepSpecification<I, O : Any> internal constructor(internal val targetClass: KClass<O>) :
    AbstractStepSpecification<I, O, DejsonizeStepSpecification<I, O>>(),
    JacksonStepSpecification<I, O, DejsonizeStepSpecification<I, O>> {

    internal var mapperConfiguration: JsonMapper.Builder.() -> Unit = {}

    /**
     * Tweaks the builder of the [JsonMapper] used to deserialize the input.
     * Modules for Kotlin, Java time, JDK8 and Micronaut bean introspection are registered before this block is applied.
     */
    fun mapper(mapperConfiguration: JsonMapper.Builder.() -> Unit): DejsonizeStepSpecification<I, O> {
        this.mapperConfiguration = mapperConfiguration
        return this
    }
}

/**
 * Deserializes each JSON input, provided as a [CharSequence] or a [ByteArray], into an instance of [targetClass].
 *
 * @author Eric Jessé
 */
fun <I, O : Any> JacksonStepSpecification<*, I, *>.dejsonize(
    targetClass: KClass<O>,
    configurationBlock: DejsonizeStepSpecification<I, O>.() -> Unit = {}
): DejsonizeStepSpecification<I, O> {
    val step = DejsonizeStepSpecification<I, O>(targetClass)
    step.configurationBlock()
    this.add(step)
    return step
}

/**
 * Deserializes each JSON input, provided as a [CharSequence] or a [ByteArray], into a [Map].
 *
 * @author Eric Jessé
 */
fun <I> JacksonStepSpecification<*, I, *>.dejsonize(
    configurationBlock: DejsonizeStepSpecification<I, Map<String, Any?>>.() -> Unit = {}
): DejsonizeStepSpecification<I, Map<String, Any?>> {
    @Suppress("UNCHECKED_CAST")
    return dejsonize(Map::class as KClass<Map<String, Any?>>, configurationBlock)
}
