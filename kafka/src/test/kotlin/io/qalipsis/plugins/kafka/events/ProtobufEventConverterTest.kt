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

package io.qalipsis.plugins.kafka.events

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import io.qalipsis.api.events.Event
import io.qalipsis.api.events.EventLevel
import io.qalipsis.api.events.EventTag
import org.apache.commons.text.StringEscapeUtils
import org.junit.jupiter.api.Test

internal class ProtobufEventConverterTest {

    private val converter = ProtobufEventConverter()

    @Test
    internal fun `given tags without characters to escape when converting then the tags are kept as they are`() {
        // given
        val value = "step-1_minion.0123 ABC:~"
        val event = Event(
            name = "my-event", level = EventLevel.INFO, tags = listOf(
                EventTag("tenant", "my-tenant"),
                EventTag("campaign", "my-campaign"),
                EventTag("scenario", "my-scenario"),
                EventTag("Step", value)
            )
        )

        // when
        val result = converter.convert(event)

        // then
        assertThat(result.tenant).isEqualTo("my-tenant")
        assertThat(result.campaign).isEqualTo("my-campaign")
        assertThat(result.scenario).isEqualTo("my-scenario")
        assertThat(result.tag.tagsMap).isEqualTo(mapOf("step" to value))
        assertThat(result.tag.tagsMap.getValue("step")).isSameInstanceAs(value)
    }

    @Test
    internal fun `given tags with characters to escape when converting then the tags are escaped as JSON`() {
        // given
        val tags = listOf(
            "Quote\"" to "a \"quoted\" value",
            "back\\slash" to "C:\\path/to\tfile\n",
            "unicode" to "Grüße \u0001 ✓",
            "delete" to "\u007f"
        )
        val event = Event(name = "my-event", level = EventLevel.INFO, tags = tags.map { (k, v) -> EventTag(k, v) })

        // when
        val result = converter.convert(event)

        // then
        assertThat(result.tag.tagsMap).isEqualTo(
            tags.associate { (k, v) -> StringEscapeUtils.escapeJson(k).lowercase() to StringEscapeUtils.escapeJson(v) }
        )
    }
}
