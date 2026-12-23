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

package io.qalipsis.plugins.graphite.monitoring.provider

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class GraphiteTagExpressionsTest {

    @Test
    internal fun `given a value with whitespaces and capitals when sanitizing then the value is transformed as the encoders do`() {
        assertThat(GraphiteTagExpressions.sanitize("  My Value\tWith  Spaces ")).isEqualTo("my-value-with-spaces")
    }

    @Test
    internal fun `given values with special characters when building a regex expression then they are escaped`() {
        assertThat(GraphiteTagExpressions.isIn("Campaign", listOf("camp.1", "Camp(2)")))
            .isEqualTo("campaign=~^(camp\\.1|camp\\(2\\))\$")
    }

    @Test
    internal fun `given a literal prefix when building a regex expression then the prefix is escaped and prepended`() {
        assertThat(GraphiteTagExpressions.isNotIn("name", listOf("a", "b"), "qalipsis."))
            .isEqualTo("name!=~^qalipsis\\.(a|b)\$")
    }

    @Test
    internal fun `given patterns with wildcards when building a like expression then the wildcards are converted`() {
        assertThat(GraphiteTagExpressions.isLike("name", listOf("my-*.ev?nt", "Other"), "q."))
            .isEqualTo("name=~^q\\.(my-.*\\.ev.nt|other)\$")
        assertThat(GraphiteTagExpressions.isNotLike("tag", listOf("v*")))
            .isEqualTo("tag!=~^(v.*)\$")
    }

    @Test
    internal fun `given tags when building the equality expressions then the values are sanitized`() {
        assertThat(GraphiteTagExpressions.isEqualTo("Key", "My Value")).isEqualTo("key=my-value")
        assertThat(GraphiteTagExpressions.isNotEqualTo("key", "value")).isEqualTo("key!=value")
        assertThat(GraphiteTagExpressions.isPresent("key")).isEqualTo("key!=")
        assertThat(GraphiteTagExpressions.isAbsent("key")).isEqualTo("key=")
        assertThat(GraphiteTagExpressions.startsWith("name", "qalipsis.")).isEqualTo("name=~^qalipsis\\.")
    }

    @Test
    internal fun `given expressions when building a seriesByTag call then the expressions are quoted and the placeholder appended`() {
        assertThat(GraphiteTagExpressions.seriesByTag(listOf("a=b", "c=it's"), "%context%"))
            .isEqualTo("seriesByTag('a=b',\"c=it's\"%context%)")
        assertThat(GraphiteTagExpressions.additionalArguments(listOf("a=b", "c!=")))
            .isEqualTo(",'a=b','c!='")
    }

    @Test
    internal fun `given an expression with both kinds of quotes when quoting then it fails`() {
        assertThrows<IllegalArgumentException> { GraphiteTagExpressions.quote("a='\"") }
    }

    @Test
    internal fun `given an expression ending with an unpaired backslash when quoting then it fails`() {
        assertThrows<IllegalArgumentException> {
            GraphiteTagExpressions.quote(GraphiteTagExpressions.isEqualTo("key", "value\\"))
        }
        assertThrows<IllegalArgumentException> { GraphiteTagExpressions.quote("key=value\\\\\\") }
    }

    @Test
    internal fun `given an expression with paired or regex-escaped backslashes when quoting then it is quoted`() {
        assertThat(GraphiteTagExpressions.quote("key=value\\\\")).isEqualTo("'key=value\\\\'")
        assertThat(GraphiteTagExpressions.quote(GraphiteTagExpressions.isIn("key", listOf("value\\"))))
            .isEqualTo("'key=~^(value\\\\)\$'")
    }

    @Test
    internal fun `given no value when building a regex expression then it fails`() {
        assertThrows<IllegalArgumentException> { GraphiteTagExpressions.isIn("tag", emptyList()) }
    }
}
