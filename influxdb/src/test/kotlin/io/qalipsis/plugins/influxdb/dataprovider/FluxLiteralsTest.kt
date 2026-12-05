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

package io.qalipsis.plugins.influxdb.dataprovider

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class FluxLiteralsTest {

    @Test
    fun `given special characters when creating a string literal then they are escaped`() {
        assertThat(FluxLiterals.string("a\"b\\c\nd\te\rf\${g}%h%")).isEqualTo("\"a\\\"b\\\\c\\nd\\te\\rf\\x24{g}\\x25h\\x25\"")
    }

    @Test
    fun `given a pattern with wildcards when creating a regex then the wildcards are translated and the rest escaped`() {
        assertThat(FluxLiterals.wildcardRegex("my*req?_%/x.y z,é")).isEqualTo(
            "/(?i)^my.*req...*\\x2fx\\x2ey\\\\?\\x20z\\\\?\\x2cé$/"
        )
    }

    @Test
    fun `given a literal prefix when creating a regex then the prefix is escaped without wildcards`() {
        assertThat(FluxLiterals.wildcardRegex("a*", "q.*")).isEqualTo("/(?i)^q\\x2e\\x2aa.*$/")
    }

    @Test
    fun `given numeric values when creating float literals then they are plain decimals`() {
        assertThat(FluxLiterals.float("12")).isEqualTo("12.0")
        assertThat(FluxLiterals.float(" -1.5 ")).isEqualTo("-1.5")
        assertThat(FluxLiterals.float("1E+3")).isEqualTo("1000.0")
    }

    @Test
    fun `given a non numeric value when creating a float literal then it fails`() {
        assertThrows<IllegalArgumentException> { FluxLiterals.float("1 or true") }
    }

    @Test
    fun `given boolean values when creating boolean literals then only booleans are accepted`() {
        assertThat(FluxLiterals.boolean(" TRUE")).isEqualTo("true")
        assertThrows<IllegalArgumentException> { FluxLiterals.boolean("yes") }
    }

    @Test
    fun `given time values when creating literals then they are rendered in RFC3339 and milliseconds`() {
        assertThat(FluxLiterals.time(Instant.parse("2024-06-01T00:00:01.5Z"))).isEqualTo("time(v: \"2024-06-01T00:00:01.500Z\")")
        assertThat(FluxLiterals.duration(Duration.ofSeconds(10))).isEqualTo("10000ms")
    }

    @Test
    fun `given a tag value with spaces and commas when computing the variants then the escaped form is added`() {
        assertThat(FluxLiterals.tagValueVariants("a b,c").toList()).containsExactly("a b,c", "a\\ b\\,c")
        assertThat(FluxLiterals.tagValueVariants("abc").toList()).containsExactly("abc")
        assertThat(FluxLiterals.unescapeTagValue("a\\ b\\,c")).isEqualTo("a b,c")
    }
}
