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

import assertk.all
import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import assertk.assertions.prop
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator
import io.qalipsis.api.query.QueryDescription
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class GraphiteMeterQueryGeneratorTest {

    private val generator = GraphiteMeterQueryGenerator("qalipsis.")

    private val scopeArguments = "'name=~^qalipsis\\.','measurement!='"

    @Test
    internal fun `given a field when preparing the query then the raw points of the measurement are selected`() {
        val query = generator.prepareQuery(
            "tenant", QueryDescription(
                filters = listOf(QueryClause("name", QueryClauseOperator.IS, "my-timer")),
                fieldName = "sum",
                aggregationOperation = QueryAggregationOperator.AVERAGE
            )
        )

        assertThat(query).all {
            prop(GraphitePreparedQuery::dataType).isEqualTo(GraphiteDataType.METER)
            prop(GraphitePreparedQuery::aggregationTargets).containsOnly(
                AggregationComponent.RAW to "seriesByTag($scopeArguments,'name=qalipsis.my-timer','measurement=~^(total|total_time)\$'%context%)"
            )
            prop(GraphitePreparedQuery::retrievalTarget).isEqualTo("seriesByTag($scopeArguments,'name=qalipsis.my-timer'%context%)")
        }
    }

    @Test
    internal fun `given a percentile field when preparing the query then the percentile series is selected`() {
        val query = generator.prepareQuery(null, QueryDescription(fieldName = "percentile_99.9"))

        assertThat(query.aggregationTargets).containsOnly(
            AggregationComponent.RAW to "seriesByTag($scopeArguments,'measurement=percentile','percentile=99.9'%context%)"
        )
    }

    @Test
    internal fun `given each simple field when preparing the query then the related measurement is selected`() {
        mapOf("count" to "count", "value" to "value", "mean" to "mean", "max" to "max").forEach { (field, measurement) ->
            val query = generator.prepareQuery(null, QueryDescription(fieldName = field))
            assertThat(query.aggregationTargets).containsOnly(
                AggregationComponent.RAW to "seriesByTag($scopeArguments,'measurement=~^($measurement)\$'%context%)"
            )
        }
    }

    @Test
    internal fun `given no field when preparing the query then it fails`() {
        assertThrows<IllegalArgumentException> { generator.prepareQuery(null, QueryDescription()) }
    }

    @Test
    internal fun `given an unknown field when preparing the query then it fails`() {
        assertThrows<IllegalArgumentException> { generator.prepareQuery(null, QueryDescription(fieldName = "percentile_abc")) }
        assertThrows<IllegalArgumentException> { generator.prepareQuery(null, QueryDescription(fieldName = "other")) }
    }

    @Test
    internal fun `given a filter on a field when preparing the query then it fails`() {
        assertThrows<IllegalArgumentException> {
            generator.prepareQuery(
                null,
                QueryDescription("count", QueryClause("count", QueryClauseOperator.IS_GREATER_THAN, "1"))
            )
        }
    }

    @Test
    internal fun `given a meter field when converting it into measurement and back then the field is restored`() {
        assertThat(GraphiteMeterQueryGenerator.FIELDS_BY_MEASUREMENT).isEqualTo(
            mapOf(
                "count" to "count", "value" to "value", "total" to "sum", "total_time" to "sum", "mean" to "mean",
                "max" to "max"
            )
        )
        assertThat(GraphiteMeterQueryGenerator.percentileOf("percentile_75.0")).isEqualTo("75.0")
        assertThat(GraphiteMeterQueryGenerator.percentileField("75.0")).isEqualTo("percentile_75.0")
    }
}
