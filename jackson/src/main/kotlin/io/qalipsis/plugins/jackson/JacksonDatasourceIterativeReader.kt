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

package io.qalipsis.plugins.jackson

import com.fasterxml.jackson.databind.ObjectReader
import io.qalipsis.api.context.StepStartStopContext
import io.qalipsis.api.steps.datasource.DatasourceIterativeReader
import java.io.InputStreamReader

/**
 * Implementation of a [DatasourceIterativeReader] for Jackson.
 *
 * The source is only opened when the step starts, so that a scenario can be built and validated where the source is
 * not available.
 *
 * @property open opens the source to read
 *
 * @author Eric Jessé
 */
internal class JacksonDatasourceIterativeReader<R>(
        private val open: () -> InputStreamReader,
        private val objectReader: ObjectReader
) : DatasourceIterativeReader<R> {

    lateinit var iterator: Iterator<R>

    private var inputStreamReader: InputStreamReader? = null

    override fun start(context: StepStartStopContext) {
        iterator = objectReader.readValues(open().also { inputStreamReader = it })
    }

    override fun stop(context: StepStartStopContext) {
        inputStreamReader?.close()
        inputStreamReader = null
    }

    override suspend fun hasNext() = iterator.hasNext()

    override suspend fun next() = iterator.next()

}
