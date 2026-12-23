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
import assertk.assertions.contains
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import assertk.assertions.key
import assertk.assertions.prop
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator
import io.qalipsis.api.query.QueryDescription
import java.time.Duration
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

internal class GraphiteEventQueryGeneratorTest {

    private val generator = GraphiteEventQueryGenerator("qalipsis.")

    private val scopeArguments = "'name=~^qalipsis\\.','level!='"

    @Test
    internal fun `given a count without filter when preparing the query then the count is summarized by campaign`() {
        val query = generator.prepareQuery("my-tenant", QueryDescription(timeframeUnit = Duration.ofMillis(2500)))

        val series = "setXFilesFactor(seriesByTag($scopeArguments%context%),0)"
        assertThat(query).all {
            prop(GraphitePreparedQuery::version).isEqualTo(1)
            prop(GraphitePreparedQuery::dataType).isEqualTo(GraphiteDataType.EVENT)
            prop(GraphitePreparedQuery::tenant).isEqualTo("my-tenant")
            prop(GraphitePreparedQuery::timeframeSeconds).isEqualTo(3L)
            prop(GraphitePreparedQuery::aggregationTargets).containsOnly(
                AggregationComponent.COUNT to "groupByTags(setXFilesFactor(summarize($series,'%timeframe%','count',false),0),'sum','campaign')"
            )
            prop(GraphitePreparedQuery::retrievalTarget).isEqualTo("seriesByTag($scopeArguments%context%)")
        }
    }

    @Test
    internal fun `given filters on the tags and the name when preparing the query then all the operators are translated`() {
        val query = generator.prepareQuery(
            null, QueryDescription(
                QueryClause("name", QueryClauseOperator.IS, "My Event"),
                QueryClause("tag.t1", QueryClauseOperator.IS_NOT, "v1"),
                QueryClause("tags.t2", QueryClauseOperator.IS_IN, "v2, v3"),
                QueryClause("t3", QueryClauseOperator.IS_NOT_IN, "v4"),
                QueryClause("t4", QueryClauseOperator.IS_LIKE, "v*,w?"),
                QueryClause("t5", QueryClauseOperator.IS_NOT_LIKE, "x*"),
                QueryClause("name", QueryClauseOperator.IS_LIKE, "my-*")
            )
        )

        assertThat(query.retrievalTarget).isEqualTo(
            "seriesByTag($scopeArguments,'name=qalipsis.my-event','t1!=v1','t1!=','t2=~^(v2|v3)\$','t3!=~^(v4)\$','t3!='," +
                    "'t4=~^(v.*|w.)\$','t5!=~^(x.*)\$','t5!=','name=~^qalipsis\\.(my-.*)\$'%context%)"
        )
    }

    @ParameterizedTest
    @EnumSource(QueryClauseOperator::class, names = ["IS_NOT", "IS_NOT_IN", "IS_NOT_LIKE"])
    internal fun `given a negated filter on a tag when preparing the query then the series without the tag are excluded`(
        operator: QueryClauseOperator
    ) {
        val query = generator.prepareQuery(null, QueryDescription(QueryClause("tag.My Tag", operator, "v")))

        // Graphite considers that a negated expression matches the series without the tag, unlike the reference.
        assertThat(query.retrievalTarget).contains("'my-tag!='%context%)")
        assertThat(query.aggregationTargets.getValue(AggregationComponent.COUNT)).contains("'my-tag!='%context%)")
    }

    @Test
    internal fun `given comparisons on the numeric field when preparing the query then the points are filtered`() {
        val query = generator.prepareQuery(
            null, QueryDescription(
                QueryClause("number", QueryClauseOperator.IS_GREATER_OR_EQUAL_TO, "1"),
                QueryClause("number", QueryClauseOperator.IS_LOWER_OR_EQUAL_TO, "10.5"),
                QueryClause("number", QueryClauseOperator.IS_GREATER_THAN, "0.5"),
                QueryClause("number", QueryClauseOperator.IS_LOWER_THAN, "100"),
                QueryClause("number", QueryClauseOperator.IS, "7")
            )
        )

        val series = "seriesByTag($scopeArguments%context%)"
        val expected = listOf(
            "removeBelowValue(%series%,1)",
            "removeAboveValue(%series%,10.5)",
            "removeBelowValue(%series%,${java.math.BigDecimal(Math.nextUp(0.5)).toPlainString()})",
            "removeAboveValue(%series%,${java.math.BigDecimal(Math.nextDown(100.0)).toPlainString()})",
            "removeBelowValue(removeAboveValue(%series%,7),7)"
        ).fold(series) { filtered, filter -> filter.replace("%series%", filtered) }
        assertThat(query.retrievalTarget).isEqualTo(expected)
    }

    @ParameterizedTest
    @EnumSource(QueryClauseOperator::class, names = ["IS_GREATER_THAN", "IS_LOWER_THAN", "IS_GREATER_OR_EQUAL_TO", "IS_LOWER_OR_EQUAL_TO"])
    internal fun `given a comparison on a tag when preparing the query then it fails`(operator: QueryClauseOperator) {
        assertThrows<IllegalArgumentException> {
            generator.prepareQuery(null, QueryDescription(QueryClause("tag", operator, "1")))
        }
    }

    @ParameterizedTest
    @EnumSource(QueryClauseOperator::class, names = ["IS_NOT", "IS_IN", "IS_NOT_IN", "IS_LIKE", "IS_NOT_LIKE"])
    internal fun `given an unsupported operator on the numeric field when preparing the query then it fails`(operator: QueryClauseOperator) {
        assertThrows<IllegalArgumentException> {
            generator.prepareQuery(null, QueryDescription(QueryClause("number", operator, "1")))
        }
    }

    @Test
    internal fun `given a value ending with a backslash when preparing the query then it fails instead of escaping the tenant`() {
        // Before the fix, this filter closed seriesByTag before the expressions of the tenant and campaigns.
        assertThrows<IllegalArgumentException> {
            generator.prepareQuery("my-tenant", QueryDescription(QueryClause(")", QueryClauseOperator.IS_NOT, "a\\")))
        }
    }

    @Test
    internal fun `given a non numeric value for the numeric field when preparing the query then it fails`() {
        assertThrows<IllegalArgumentException> {
            generator.prepareQuery(null, QueryDescription(QueryClause("number", QueryClauseOperator.IS, "abc")))
        }
    }

    @Test
    internal fun `given an unknown field when preparing the query then it fails`() {
        assertThrows<IllegalArgumentException> {
            generator.prepareQuery(null, QueryDescription(fieldName = "message"))
        }
    }

    @ParameterizedTest
    @EnumSource(QueryAggregationOperator::class, names = ["COUNT"], mode = EnumSource.Mode.EXCLUDE)
    internal fun `given a numeric aggregation without field when preparing the query then it fails`(aggregation: QueryAggregationOperator) {
        assertThrows<IllegalArgumentException> {
            generator.prepareQuery(null, QueryDescription(aggregationOperation = aggregation))
        }
    }

    @Test
    internal fun `given each aggregation when preparing the query then the expected components are rendered`() {
        val series = "setXFilesFactor(seriesByTag($scopeArguments%context%),0)"
        fun component(source: String, bucket: String, merge: String) =
            "groupByTags(setXFilesFactor(summarize($source,'%timeframe%','$bucket',false),0),'$merge','campaign')"

        val expectedComponents = mapOf(
            QueryAggregationOperator.SUM to mapOf(AggregationComponent.SUM to component(series, "sum", "sum")),
            QueryAggregationOperator.MIN to mapOf(AggregationComponent.MIN to component(series, "min", "min")),
            QueryAggregationOperator.MAX to mapOf(AggregationComponent.MAX to component(series, "max", "max")),
            QueryAggregationOperator.AVERAGE to mapOf(
                AggregationComponent.SUM to component(series, "sum", "sum"),
                AggregationComponent.COUNT to component(series, "count", "sum")
            ),
            QueryAggregationOperator.STANDARD_DEVIATION to mapOf(
                AggregationComponent.SUM to component(series, "sum", "sum"),
                AggregationComponent.COUNT to component(series, "count", "sum"),
                AggregationComponent.SUM_OF_SQUARES to component("pow($series,2)", "sum", "sum")
            ),
            QueryAggregationOperator.PERCENTILE_75 to mapOf(AggregationComponent.RAW to series),
            QueryAggregationOperator.PERCENTILE_99 to mapOf(AggregationComponent.RAW to series),
            QueryAggregationOperator.PERCENTILE_99_9 to mapOf(AggregationComponent.RAW to series)
        )

        expectedComponents.forEach { (aggregation, components) ->
            val query = generator.prepareQuery(null, QueryDescription(fieldName = "number", aggregationOperation = aggregation))
            assertThat(query.aggregationTargets).isEqualTo(components)
        }
    }

    @Test
    internal fun `given a prepared query when serializing and deserializing it then it is identical`() {
        val query = generator.prepareQuery(
            "tenant", QueryDescription("number", QueryClause("name", QueryClauseOperator.IS, "my-event"))
        )

        assertThat(GraphitePreparedQuery.deserialize(query.serialize())).isEqualTo(query)
    }

    @Test
    internal fun `given a serialized query of version 1 with unknown properties when deserializing then it succeeds`() {
        val serialized = """{"version":1,"dataType":"EVENT","retrievalTarget":"seriesByTag('a=b'%context%)","unknown":true,
            |"aggregationTargets":{"COUNT":"x"}}""".trimMargin()

        assertThat(GraphitePreparedQuery.deserialize(serialized)).all {
            prop(GraphitePreparedQuery::aggregation).isEqualTo(QueryAggregationOperator.COUNT)
            prop(GraphitePreparedQuery::timeframeSeconds).isEqualTo(10L)
            prop(GraphitePreparedQuery::aggregationTargets).key(AggregationComponent.COUNT).isEqualTo("x")
        }
    }

    @Test
    internal fun `given a serialized query of a future version when deserializing then it fails`() {
        assertThrows<IllegalArgumentException> {
            GraphitePreparedQuery.deserialize("""{"version":2,"dataType":"EVENT","retrievalTarget":"x"}""")
        }
    }
}
