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

import assertk.all
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.prop
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.plugins.elasticsearch.monitoring.events.EventDocumentSchema
import io.qalipsis.plugins.elasticsearch.monitoring.meters.MeterDocumentSchema
import java.time.Duration
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

internal class ElasticsearchQueryGeneratorTest {

    private val eventGenerator = ElasticsearchQueryGenerator(EventDocumentSchema)

    private val meterGenerator = ElasticsearchQueryGenerator(MeterDocumentSchema)

    @Test
    fun `given a count without field when preparing the query then only the filters are set`() {
        // when
        val query = eventGenerator.prepare("my-tenant", QueryDescription(QueryClause("name", value = "My-Event")))

        // then
        assertThat(query).all {
            prop(ElasticsearchPreparedQuery::version).isEqualTo(1)
            prop(ElasticsearchPreparedQuery::dataType).isEqualTo(ElasticsearchDataType.EVENTS)
            prop(ElasticsearchPreparedQuery::tenant).isEqualTo("my-tenant")
            prop(ElasticsearchPreparedQuery::fieldPath).isNull()
            prop(ElasticsearchPreparedQuery::metric).isNull()
            prop(ElasticsearchPreparedQuery::filter).isJsonEqualTo("""{"bool":{"filter":[{"term":{"name":"my-event"}}]}}""")
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("operators")
    fun `given an operator on a tag when preparing the query then it is translated`(
        operator: QueryClauseOperator,
        expected: String
    ) {
        // when
        val query = eventGenerator.prepare(null, QueryDescription(QueryClause("tag.Zone", operator, "Fr%,De")))

        // then
        assertThat(query.filter).isJsonEqualTo(expected)
    }

    @Test
    fun `given clauses on fields and tags when preparing the query then the paths and values are resolved`() {
        // when
        val query = eventGenerator.prepare(
            null, QueryDescription(
                QueryClause("number", QueryClauseOperator.IS_GREATER_THAN, "12.5"),
                QueryClause("boolean", QueryClauseOperator.IS, "TRUE"),
                QueryClause("value", QueryClauseOperator.IS, "Any Value"),
                QueryClause("stack-trace", QueryClauseOperator.IS_IN, "first,second"),
                QueryClause("tags.number", QueryClauseOperator.IS, "AB"),
                QueryClause("other", QueryClauseOperator.IS, "CD")
            )
        )

        // then
        assertThat(query.filter).isJsonEqualTo(
            """{"bool":{"filter":[
                {"range":{"number":{"gt":"12.5"}}},
                {"term":{"boolean":"true"}},
                {"term":{"value.keyword":"Any Value"}},
                {"bool":{"should":[{"match_phrase":{"stack-trace":"first"}},{"match_phrase":{"stack-trace":"second"}}],"minimum_should_match":1}},
                {"term":{"tags.number":"ab"}},
                {"term":{"tags.other":"cd"}}
            ]}}"""
        )
    }

    @Test
    fun `given invalid clauses when preparing the query then an error is thrown`() {
        assertThrows<IllegalArgumentException> {
            eventGenerator.prepare(null, QueryDescription(QueryClause("number", QueryClauseOperator.IS, "not a number")))
        }
        assertThrows<IllegalArgumentException> {
            eventGenerator.prepare(null, QueryDescription(QueryClause("boolean", QueryClauseOperator.IS, "maybe")))
        }
        assertThrows<IllegalArgumentException> {
            eventGenerator.prepare(null, QueryDescription(QueryClause("point", QueryClauseOperator.IS, "1,2")))
        }
        assertThrows<IllegalArgumentException> {
            eventGenerator.prepare(null, QueryDescription(QueryClause("stack-trace", QueryClauseOperator.IS_LOWER_THAN, "a")))
        }
        assertThrows<IllegalArgumentException> {
            eventGenerator.prepare(null, QueryDescription(QueryClause("number", QueryClauseOperator.IS_LIKE, "1*")))
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("aggregations")
    fun `given an aggregation on a numeric field when preparing the query then the metric is translated`(
        operator: QueryAggregationOperator,
        expectedMetric: String?
    ) {
        // when
        val query = eventGenerator.prepare(
            null,
            QueryDescription(fieldName = "duration", aggregationOperation = operator, timeframeUnit = Duration.ofSeconds(2))
        )

        // then
        assertThat(query).all {
            prop(ElasticsearchPreparedQuery::fieldName).isEqualTo("duration")
            prop(ElasticsearchPreparedQuery::fieldPath).isEqualTo("duration")
            prop(ElasticsearchPreparedQuery::aggregation).isEqualTo(operator)
            prop(ElasticsearchPreparedQuery::timeframeMillis).isEqualTo(2000L)
            prop(ElasticsearchPreparedQuery::filter).isJsonEqualTo("""{"bool":{"filter":[{"exists":{"field":"duration"}}]}}""")
            if (expectedMetric == null) {
                prop(ElasticsearchPreparedQuery::metric).isNull()
            } else {
                prop(ElasticsearchPreparedQuery::metric).isJsonEqualTo(expectedMetric)
            }
        }
    }

    @Test
    fun `given an unknown field when preparing the query then an error is thrown`() {
        val exception = assertThrows<IllegalArgumentException> {
            eventGenerator.prepare(null, QueryDescription(fieldName = "unknown"))
        }
        assertThat(exception).hasMessage("The field unknown is not valid for a data series of type EVENTS")
    }

    @Test
    fun `given a non-count aggregation on a non-numeric field when preparing the query then an error is thrown`() {
        val exception = assertThrows<IllegalArgumentException> {
            eventGenerator.prepare(
                null,
                QueryDescription(fieldName = "message", aggregationOperation = QueryAggregationOperator.AVERAGE)
            )
        }
        assertThat(exception).hasMessage("The field message is not numeric and cannot be aggregated")
        assertThrows<IllegalArgumentException> {
            eventGenerator.prepare(null, QueryDescription(aggregationOperation = QueryAggregationOperator.SUM))
        }
    }

    @Test
    fun `given a percentile field of a meter when preparing the query then the metric path is used`() {
        // when
        val query = meterGenerator.prepare(
            null,
            QueryDescription(
                "percentile_99_9",
                QueryClause("name", value = "my-timer"),
                QueryClause("percentile_75", QueryClauseOperator.IS_LOWER_OR_EQUAL_TO, "100")
            )
        )

        // then
        assertThat(query).all {
            prop(ElasticsearchPreparedQuery::dataType).isEqualTo(ElasticsearchDataType.METERS)
            prop(ElasticsearchPreparedQuery::fieldPath).isEqualTo("metrics.percentile_99_9")
            prop(ElasticsearchPreparedQuery::filter).isJsonEqualTo(
                """{"bool":{"filter":[
                    {"exists":{"field":"metrics.percentile_99_9"}},
                    {"term":{"name":"my-timer"}},
                    {"range":{"metrics.percentile_75":{"lte":"100"}}}
                ]}}"""
            )
        }
        assertThrows<IllegalArgumentException> { meterGenerator.prepare(null, QueryDescription(fieldName = "percentile_x")) }
    }

    @Test
    fun `given a prepared query when serializing and deserializing then it is unchanged`() {
        // given
        val query = eventGenerator.prepare(
            "tenant",
            QueryDescription(
                fieldName = "number",
                aggregationOperation = QueryAggregationOperator.PERCENTILE_99,
                filters = listOf(QueryClause("level", QueryClauseOperator.IS_NOT_IN, "info,debug"))
            )
        )

        // when
        val deserialized = ElasticsearchPreparedQuery.deserialize(query.serialize())

        // then
        assertThat(deserialized).isEqualTo(query)
    }

    @Test
    fun `given a serialized query with unknown properties when deserializing then they are ignored`() {
        // when
        val deserialized = ElasticsearchPreparedQuery.deserialize(
            """{"version":1,"dataType":"METERS","filter":{"match_all":{}},"future":"value"}"""
        )

        // then
        assertThat(deserialized).all {
            prop(ElasticsearchPreparedQuery::dataType).isEqualTo(ElasticsearchDataType.METERS)
            prop(ElasticsearchPreparedQuery::aggregation).isEqualTo(QueryAggregationOperator.COUNT)
            prop(ElasticsearchPreparedQuery::sortOrder).isEqualTo("desc")
        }
    }

    @Test
    fun `given a serialized query of a future version when deserializing then an error is thrown`() {
        val exception = assertThrows<Exception> {
            ElasticsearchPreparedQuery.deserialize("""{"version":2,"dataType":"METERS","filter":{}}""")
        }
        assertThat(exception).isInstanceOf(IllegalArgumentException::class)
    }

    companion object {

        @JvmStatic
        fun operators() = listOf(
            Arguments.of(QueryClauseOperator.IS, """{"bool":{"filter":[{"term":{"tags.Zone":"fr%,de"}}]}}"""),
            Arguments.of(QueryClauseOperator.IS_NOT, """{"bool":{"must_not":[{"term":{"tags.Zone":"fr%,de"}}]}}"""),
            Arguments.of(QueryClauseOperator.IS_IN, """{"bool":{"filter":[{"terms":{"tags.Zone":["fr%","de"]}}]}}"""),
            Arguments.of(QueryClauseOperator.IS_NOT_IN, """{"bool":{"must_not":[{"terms":{"tags.Zone":["fr%","de"]}}]}}"""),
            Arguments.of(
                QueryClauseOperator.IS_LIKE,
                """{"bool":{"filter":[{"bool":{"should":[{"wildcard":{"tags.Zone":{"value":"fr*"}}},{"wildcard":{"tags.Zone":{"value":"de"}}}],"minimum_should_match":1}}]}}"""
            ),
            Arguments.of(
                QueryClauseOperator.IS_NOT_LIKE,
                """{"bool":{"must_not":[{"bool":{"should":[{"wildcard":{"tags.Zone":{"value":"fr*"}}},{"wildcard":{"tags.Zone":{"value":"de"}}}],"minimum_should_match":1}}]}}"""
            ),
            Arguments.of(QueryClauseOperator.IS_GREATER_THAN, """{"bool":{"filter":[{"range":{"tags.Zone":{"gt":"fr%,de"}}}]}}"""),
            Arguments.of(QueryClauseOperator.IS_LOWER_THAN, """{"bool":{"filter":[{"range":{"tags.Zone":{"lt":"fr%,de"}}}]}}"""),
            Arguments.of(QueryClauseOperator.IS_GREATER_OR_EQUAL_TO, """{"bool":{"filter":[{"range":{"tags.Zone":{"gte":"fr%,de"}}}]}}"""),
            Arguments.of(QueryClauseOperator.IS_LOWER_OR_EQUAL_TO, """{"bool":{"filter":[{"range":{"tags.Zone":{"lte":"fr%,de"}}}]}}""")
        )

        @JvmStatic
        fun aggregations() = listOf(
            Arguments.of(QueryAggregationOperator.COUNT, null),
            Arguments.of(QueryAggregationOperator.AVERAGE, """{"avg":{"field":"duration"}}"""),
            Arguments.of(QueryAggregationOperator.MAX, """{"max":{"field":"duration"}}"""),
            Arguments.of(QueryAggregationOperator.MIN, """{"min":{"field":"duration"}}"""),
            Arguments.of(QueryAggregationOperator.SUM, """{"sum":{"field":"duration"}}"""),
            Arguments.of(QueryAggregationOperator.STANDARD_DEVIATION, """{"extended_stats":{"field":"duration"}}"""),
            Arguments.of(QueryAggregationOperator.PERCENTILE_99_9, """{"percentiles":{"field":"duration","percents":[99.9]}}"""),
            Arguments.of(QueryAggregationOperator.PERCENTILE_99, """{"percentiles":{"field":"duration","percents":[99.0]}}"""),
            Arguments.of(QueryAggregationOperator.PERCENTILE_75, """{"percentiles":{"field":"duration","percents":[75.0]}}""")
        )
    }
}
