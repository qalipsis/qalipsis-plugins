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

package io.qalipsis.plugins.elasticsearch.monitoring.dataprovider

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.jupiter.api.Test

internal class WildcardPatternsTest {

    @Test
    fun `given a pattern with the SQL wildcard when converting to wildcard then the star is used`() {
        assertThat(WildcardPatterns.toWildcard(" my-%-?ame* ")).isEqualTo("my-*-?ame*")
    }

    @Test
    fun `given patterns when converting to a Lucene regex then the special characters are escaped`() {
        assertThat(WildcardPatterns.toLuceneRegex(listOf("My.Value*", "a?(b)"))).isEqualTo("""my\.value.*|a.\(b\)""")
    }

    @Test
    fun `given a pattern when converting to a Kotlin regex then the whole value is matched ignoring the case`() {
        val regex = WildcardPatterns.toRegex("my-*.na?e")

        assertThat(regex.matches("MY-any.NAME")).isTrue()
        assertThat(regex.matches("my-any-name")).isFalse()
        assertThat(regex.matches("prefix-my-any.name")).isFalse()
    }
}
