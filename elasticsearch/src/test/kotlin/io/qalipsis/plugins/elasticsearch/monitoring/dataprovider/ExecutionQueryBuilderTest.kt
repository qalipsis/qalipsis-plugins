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
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test

internal class ExecutionQueryBuilderTest {

    private val from = Instant.parse("2026-01-01T10:15:27.432Z")

    private val until = Instant.parse("2026-01-01T12:45:51.003Z")

    @Test
    fun `given an events query when building the execution query then the context is added`() {
        // given
        val preparedQuery = ElasticsearchPreparedQuery(
            dataType = ElasticsearchDataType.EVENTS,
            tenant = "the-stored-tenant",
            filter = json("""{"bool":{}}""")
        )
        val scope = ExecutionScope(
            "my-tenant", setOf("Campaign-1"), setOf("scenario-1"), setOf("fr"), from, until, Duration.ofSeconds(5)
        )

        // when
        val query = ExecutionQueryBuilder.build(preparedQuery, scope)

        // then
        assertThat(query).isJsonEqualTo(
            """{"bool":{"filter":[
                {"bool":{}},
                {"term":{"tags.tenant":"my-tenant"}},
                {"terms":{"tags.campaign":["Campaign-1"]}},
                {"range":{"@timestamp":{"gte":${Instant.parse("2026-01-01T10:15:27Z").toEpochMilli()},"lte":${Instant.parse("2026-01-01T12:45:52Z").toEpochMilli()},"format":"epoch_millis"}}},
                {"terms":{"tags.scenario":["scenario-1"]}},
                {"terms":{"tags.zone":["fr"]}}
            ]}}"""
        )
    }

    @Test
    fun `given a meters query without scenario nor zone when building the execution query then they should be absent`() {
        // given
        val preparedQuery = ElasticsearchPreparedQuery(dataType = ElasticsearchDataType.METERS, filter = json("""{"bool":{}}"""))
        val scope = ExecutionScope("my-tenant", setOf("c1", "c2"), emptySet(), emptySet(), from, until, Duration.ofMinutes(1))

        // when
        val query = ExecutionQueryBuilder.build(preparedQuery, scope)

        // then
        assertThat(query).isJsonEqualTo(
            """{"bool":{"filter":[
                {"bool":{}},
                {"term":{"tags.tenant":"my-tenant"}},
                {"terms":{"tags.campaign":["c1","c2"]}},
                {"range":{"@timestamp":{"gte":${Instant.parse("2026-01-01T10:15:00Z").toEpochMilli()},"lte":${Instant.parse("2026-01-01T12:46:00Z").toEpochMilli()},"format":"epoch_millis"}}},
                {"terms":{"tags.scope":["period","campaign"]}}
            ],"must_not":[{"exists":{"field":"tags.scenario"}},{"exists":{"field":"tags.zone"}}]}}"""
        )
    }

    @Test
    fun `given a large timeframe when rounding the time range then hours are used`() {
        // when
        val (start, end) = ExecutionQueryBuilder.roundStartAndEnd(Duration.ofMinutes(30), from, until)

        // then
        assertThat(start).isEqualTo(Instant.parse("2026-01-01T10:00:00Z"))
        assertThat(end).isEqualTo(Instant.parse("2026-01-01T13:00:00Z"))
    }

    @Test
    fun `given lowercase campaign keys when resolving the original key then the one of the context is returned`() {
        // given
        val scope = ExecutionScope("t", setOf("My-Campaign"), emptySet(), emptySet(), from, until, Duration.ofSeconds(1))

        // then
        assertThat(scope.originalCampaignKey("my-campaign")).isEqualTo("My-Campaign")
        assertThat(scope.originalCampaignKey("other")).isEqualTo("other")
    }
}
