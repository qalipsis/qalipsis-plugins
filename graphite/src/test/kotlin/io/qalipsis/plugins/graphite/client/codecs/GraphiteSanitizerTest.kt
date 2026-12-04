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
import assertk.assertions.isEqualTo
import org.junit.jupiter.api.Test

internal class GraphiteSanitizerTest {

    @Test
    internal fun `given values with whitespaces, capitals and characters refused by Graphite when sanitizing then they are replaced`() {
        assertThat(GraphiteSanitizer.value("  My Value\tWith  Spaces ")).isEqualTo("my-value-with-spaces")
        assertThat(GraphiteSanitizer.value("a;b=c,d.e")).isEqualTo("a_b=c,d.e")
        assertThat(GraphiteSanitizer.value("~tilde~")).isEqualTo("_tilde~")
    }

    @Test
    internal fun `given tag names with characters refused by Graphite when sanitizing then they are replaced`() {
        assertThat(GraphiteSanitizer.tagName("My Tag;!^=x~")).isEqualTo("my-tag____x~")
    }

    @Test
    internal fun `given tags with empty names or values when sanitizing then they are ignored`() {
        assertThat(GraphiteSanitizer.tags(mapOf("step" to "", "  " to "value", "Kind" to "~A;B", "other" to " ")))
            .isEqualTo(mapOf("kind" to "_a_b"))
    }
}
