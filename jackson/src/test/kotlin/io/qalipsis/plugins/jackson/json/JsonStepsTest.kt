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

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import io.qalipsis.test.steps.StepTestHelper
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant

internal class JsonStepsTest {

    private val mapper = createJsonMapper {}

    @Test
    fun `given an object when jsonizing then the JSON string is sent`() = runBlocking {
        val step = JsonizeStep<Event>("", mapper.writer())
        val ctx = StepTestHelper.createStepContext<Event, String>(Event("start", Instant.ofEpochSecond(12)))

        step.execute(ctx)

        assertThat(ctx.consumeOutputValue()).isEqualTo("""{"name":"start","timestamp":12.000000000}""")
    }

    @Test
    fun `given a JSON string when dejsonizing then the object is sent`() = runBlocking {
        val step = DejsonizeStep<String, Event>("", mapper.readerFor(Event::class.java))
        val ctx = StepTestHelper.createStepContext<String, Event>("""{"name":"start","timestamp":12.0}""")

        step.execute(ctx)

        assertThat(ctx.consumeOutputValue()).isEqualTo(Event("start", Instant.ofEpochSecond(12)))
    }

    @Test
    fun `given JSON bytes when dejsonizing to a map then the map is sent`() = runBlocking {
        val step = DejsonizeStep<ByteArray, Map<String, Any?>>("", mapper.readerFor(Map::class.java))
        val ctx = StepTestHelper.createStepContext<ByteArray, Map<String, Any?>>(
            """{"name":"start","values":[1,2]}""".toByteArray()
        )

        step.execute(ctx)

        assertThat(ctx.consumeOutputValue()).isEqualTo(mapOf("name" to "start", "values" to listOf(1, 2)))
    }

    @Test
    fun `given an input neither text nor bytes when dejsonizing then an error is thrown`() = runBlocking<Unit> {
        val step = DejsonizeStep<Int, Map<String, Any?>>("", mapper.readerFor(Map::class.java))
        val ctx = StepTestHelper.createStepContext<Int, Map<String, Any?>>(123)

        assertThrows<IllegalArgumentException> { step.execute(ctx) }
    }

    @Test
    fun `given the JSON null literal when dejsonizing then an error is thrown and nothing is sent`() = runBlocking {
        val step = DejsonizeStep<String, Event>("", mapper.readerFor(Event::class.java))
        val ctx = StepTestHelper.createStepContext<String, Event>("null")

        assertThrows<IllegalArgumentException> { step.execute(ctx) }
        assertThat((ctx.output as Channel).tryReceive().isFailure).isTrue()
    }

    data class Event(val name: String, val timestamp: Instant)
}
