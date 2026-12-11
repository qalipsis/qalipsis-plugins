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

package io.qalipsis.plugins.elasticsearch.monitoring

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import org.apache.commons.text.StringEscapeUtils
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

internal class JsonEscapingTest {

    @ParameterizedTest
    @ValueSource(strings = ["", "step-1_minion.0123 ABC:~", "http-burst"])
    internal fun `given a string without characters to escape when escaping then the same string is returned`(value: String) {
        assertThat(value.escapeJson()).isSameInstanceAs(value)
    }

    @ParameterizedTest
    @ValueSource(strings = ["a \"quoted\" value", "C:\\path", "a/b", "tab\tand\nline", "Grüße ✓", "\u0001", "\u007f"])
    internal fun `given a string with characters to escape when escaping then it is escaped as by StringEscapeUtils`(value: String) {
        assertThat(value.escapeJson()).isEqualTo(StringEscapeUtils.escapeJson(value))
    }
}
