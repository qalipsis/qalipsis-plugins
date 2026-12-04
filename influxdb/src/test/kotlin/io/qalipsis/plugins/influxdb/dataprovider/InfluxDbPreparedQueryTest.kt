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
import assertk.assertions.isEqualTo
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class InfluxDbPreparedQueryTest {

    private val objectMapper = ObjectMapper()

    private val query = InfluxDbPreparedQuery(1, DataType.METER, "aggregation", "count", "retrieval")

    @Test
    fun `given a prepared query when serializing and deserializing then it is unchanged`() {
        val serialized = objectMapper.writeValueAsString(query)

        assertThat(serialized).isEqualTo(
            """{"version":1,"dataType":"METER","aggregationQuery":"aggregation","countQuery":"count","retrievalQuery":"retrieval"}"""
        )
        assertThat(InfluxDbPreparedQuery.deserialize(objectMapper, serialized)).isEqualTo(query)
    }

    @Test
    fun `given a prepared query with a page query when serializing and deserializing then it is unchanged`() {
        val queryWithPage = query.copy(pageQuery = "page")

        val serialized = objectMapper.writeValueAsString(queryWithPage)

        assertThat(serialized).isEqualTo(
            """{"version":1,"dataType":"METER","aggregationQuery":"aggregation","countQuery":"count","""
                    + """"retrievalQuery":"retrieval","pageQuery":"page"}"""
        )
        assertThat(InfluxDbPreparedQuery.deserialize(objectMapper, serialized)).isEqualTo(queryWithPage)
    }

    @Test
    fun `given additional unknown properties when deserializing then they are ignored`() {
        val serialized =
            """{"version":1,"dataType":"METER","aggregationQuery":"aggregation","countQuery":"count","retrievalQuery":"retrieval","new":true}"""

        assertThat(InfluxDbPreparedQuery.deserialize(objectMapper, serialized)).isEqualTo(query)
    }

    @Test
    fun `given a future version when deserializing then it fails explicitly`() {
        val serialized = objectMapper.writeValueAsString(query.copy(version = InfluxDbPreparedQuery.CURRENT_VERSION + 1))

        assertThrows<IllegalArgumentException> { InfluxDbPreparedQuery.deserialize(objectMapper, serialized) }
    }

    @Test
    fun `given placeholders when substituting then they are replaced in a single pass`() {
        val result = FluxPlaceholders.substitute(
            "%bucket% %start% %unknown% %limit%",
            mapOf(FluxPlaceholders.BUCKET to "\"%start%\"", FluxPlaceholders.START to "s")
        )

        assertThat(result).isEqualTo("\"%start%\" s %unknown% %limit%")
    }
}
