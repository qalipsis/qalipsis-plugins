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

import com.fasterxml.jackson.databind.ObjectReader
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.context.StepName
import io.qalipsis.api.steps.AbstractStep

/**
 * Step deserializing a JSON input, provided as a [CharSequence] or a [ByteArray]. The JSON literal null fails the step.
 *
 * @author Eric Jessé
 */
internal class DejsonizeStep<I, O>(
    id: StepName,
    private val reader: ObjectReader
) : AbstractStep<I, O>(id, null) {

    override suspend fun execute(context: StepContext<I, O>) {
        context.send(deserialize(context.receive()))
    }

    private fun deserialize(input: I): O = when (input) {
        is ByteArray -> reader.readValue<O>(input)
        is CharSequence -> reader.readValue<O>(input.toString())
        else -> throw IllegalArgumentException(
            "The JSON input should be a CharSequence or a ByteArray but was ${input?.let { it::class.qualifiedName }}"
        )
    } ?: throw IllegalArgumentException("The JSON input is the literal null, which cannot be deserialized into a value")
}
