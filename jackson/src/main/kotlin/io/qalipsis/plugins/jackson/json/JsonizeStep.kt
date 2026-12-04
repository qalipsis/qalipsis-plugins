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

import com.fasterxml.jackson.databind.ObjectWriter
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.context.StepName
import io.qalipsis.api.steps.AbstractStep

/**
 * Step serializing its input as a JSON [String].
 *
 * @author Eric Jessé
 */
internal class JsonizeStep<I>(
    id: StepName,
    private val writer: ObjectWriter
) : AbstractStep<I, String>(id, null) {

    override suspend fun execute(context: StepContext<I, String>) {
        context.send(writer.writeValueAsString(context.receive()))
    }
}
