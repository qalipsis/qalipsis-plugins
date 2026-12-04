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

package io.qalipsis.plugins.graphite.client.codecs

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import org.junit.jupiter.api.Test

internal class GraphiteOriginalValuesTest {

    @Test
    internal fun `given scenario and step names altered by the sanitization when building the original values then they are encoded unchanged by the sanitization`() {
        val tags = mapOf("scenario" to "Scenario-A", "step" to " ~Step One;é+%", "zone" to "EU")

        val originals = GraphiteOriginalValues.of(tags)

        assertThat(originals).isEqualTo(
            mapOf("scenario-original" to "%53cenario-%41", "step-original" to "%20%7e%53tep%20%4fne%3b%c3%a9%2b%25")
        )
        assertThat(GraphiteSanitizer.tags(originals)).isEqualTo(originals)
    }

    @Test
    internal fun `given names unchanged or emptied by the sanitization when building the original values then there is none`() {
        assertThat(GraphiteOriginalValues.of(mapOf("scenario" to "scenario-a", "step" to "  ", "zone" to "EU"))).isEmpty()
    }

    @Test
    internal fun `given encoded original values when restoring the tags then the original values replace the stored ones`() {
        val tags = mapOf("scenario" to "Scenario-A", "step" to " ~Step One;é+%", "zone" to "eu")
        val stored = GraphiteSanitizer.tags(tags + GraphiteOriginalValues.of(tags))

        assertThat(GraphiteOriginalValues.restore(stored)).isEqualTo(tags)
    }

    @Test
    internal fun `given tags without original values when restoring them then they are unchanged`() {
        val tags = mapOf("scenario" to "scenario-a", "step" to "step-one")

        assertThat(GraphiteOriginalValues.restore(tags)).isSameInstanceAs(tags)
    }

    @Test
    internal fun `given a malformed original value when restoring the tags then the stored value is kept`() {
        assertThat(GraphiteOriginalValues.restore(mapOf("step" to "step-one", "step-original" to "%zz")))
            .isEqualTo(mapOf("step" to "step-one"))
    }
}
