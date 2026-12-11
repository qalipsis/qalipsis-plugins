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
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MockKExtension::class)
internal class GraphiteDataProvidersTest {

    @MockK
    private lateinit var client: GraphiteHttpApiClient

    @MockK
    private lateinit var eventsConfiguration: GraphiteEventDataProviderConfiguration

    @MockK
    private lateinit var metersConfiguration: GraphiteMeterDataProviderConfiguration

    private val eventScope = listOf("name=~^qalipsis\\.", "level!=", "tenant=my-tenant")

    private val meterScope = listOf("name=~^qalipsis\\.", "measurement!=", "tenant=my-tenant", "campaign!=")

    @BeforeEach
    internal fun setUp() {
        clearMocks(client, eventsConfiguration, metersConfiguration)
        every { eventsConfiguration.prefix } returns "qalipsis."
        every { metersConfiguration.prefix } returns "qalipsis."
    }

    @Test
    internal fun `given filters and a campaign when searching names then the prefix is removed from the names of the tenant`() = runTest {
        val provider = GraphiteEventDataProvider(client, eventsConfiguration)
        coEvery { client.autoCompleteValues(any(), any(), any()) } returns listOf("qalipsis.my-event", "qalipsis.other")

        val names = provider.searchNames("My Tenant", "Camp-1", listOf("my-*", "other"), 20)

        assertThat(names.toList()).containsExactly("my-event", "other")
        coVerify {
            client.autoCompleteValues(
                "name", eventScope + listOf("campaign=camp-1", "name=~^qalipsis\\.(my-.*|other)\$"), 20
            )
        }
    }

    @Test
    internal fun `given no filter when searching names then all the names of the campaigns are searched`() = runTest {
        val provider = GraphiteEventDataProvider(client, eventsConfiguration)
        coEvery { client.autoCompleteValues(any(), any(), any()) } returns emptyList()

        provider.searchNames("my-tenant", null, emptyList(), 20)

        coVerify { client.autoCompleteValues("name", eventScope + "campaign!=", 20) }
    }

    @Test
    internal fun `given filters when searching tags then the hidden tags are excluded and the values filtered`() = runTest {
        val provider = GraphiteEventDataProvider(client, eventsConfiguration)
        val expressions = eventScope + listOf("campaign!=", "name=qalipsis.my-event")
        coEvery { client.autoCompleteTags(expressions, any()) } returns listOf(
            "minion", "iteration", "level", "scenario", "step", "zone", "status", "http-status"
        )
        coEvery { client.autoCompleteValues("http-status", expressions + "http-status=~^(st.*)\$", 10) } returns listOf("started")
        coEvery { client.autoCompleteValues("step", expressions, 10) } returns listOf("step-1", "step-2")
        coEvery { client.autoCompleteValues("zone", expressions + "zone=~^(st.*)\$", 10) } returns emptyList()
        coEvery { client.autoCompleteValues("status", expressions, 10) } returns listOf("done", "started")

        val tags = provider.searchTagsAndValues("my-tenant", "my-event", listOf("st*"), 10)

        assertThat(tags).isEqualTo(mapOf("step" to listOf("step-1", "step-2"), "status" to listOf("done", "started"), "http-status" to listOf("started")))
    }

    @Test
    internal fun `given meters when searching tags then the technical tags and the original values are excluded`() = runTest {
        val provider = GraphiteMeterDataProvider(client, metersConfiguration)
        coEvery { client.autoCompleteTags(meterScope, any()) } returns listOf(
            "measurement", "percentile", "type", "scenario", "scenario-original", "step", "step-original"
        )
        coEvery { client.autoCompleteValues("step", meterScope, 10) } returns listOf("step-one")

        val tags = provider.searchTagsAndValues("my-tenant", null, emptyList(), 10)

        assertThat(tags).isEqualTo(mapOf("step" to listOf("step-one")))
    }

    @Test
    internal fun `given a large size when searching tags then at most 100 values are searched per tag`() = runTest {
        val provider = GraphiteMeterDataProvider(client, metersConfiguration)
        coEvery { client.autoCompleteTags(meterScope, any()) } returns listOf("step")
        coEvery { client.autoCompleteValues("step", meterScope, 100) } returns listOf("step-one")

        val tags = provider.searchTagsAndValues("my-tenant", null, emptyList(), 500)

        assertThat(tags).isEqualTo(mapOf("step" to listOf("step-one")))
    }

    @Test
    internal fun `given a query description when creating the query then the serialized query is returned`() = runTest {
        val provider = GraphiteEventDataProvider(client, eventsConfiguration)

        val serialized = provider.createQuery("tenant", QueryDescription(QueryClause("name", value = "my-event")))

        assertThat(GraphitePreparedQuery.deserialize(serialized)).isEqualTo(
            GraphiteEventQueryGenerator("qalipsis.").prepareQuery("tenant", QueryDescription(QueryClause("name", value = "my-event")))
        )
        assertThat(provider.listFields("tenant", null).toList()).containsExactly(DataField("number", DataFieldType.NUMBER))
    }

    @Test
    internal fun `given a timer when listing the fields of meters then the discovered fields have the timer unit`() = runTest {
        val provider = GraphiteMeterDataProvider(client, metersConfiguration)
        val expressions = meterScope + "name=qalipsis.my-timer"
        coEvery { client.autoCompleteValues("measurement", expressions, any()) } returns listOf(
            "count", "max", "percentile", "total_time"
        )
        coEvery { client.autoCompleteValues("percentile", expressions + "measurement=percentile", any()) } returns listOf(
            "99.9", "50.0", "75.0"
        )
        coEvery { client.autoCompleteValues("type", expressions, any()) } returns listOf("timer")

        val fields = provider.listFields("my-tenant", "my-timer")

        assertThat(fields.toList()).containsExactly(
            DataField("count", DataFieldType.NUMBER),
            DataField("max", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("sum", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("percentile_50.0", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("percentile_75.0", DataFieldType.NUMBER, "MICROSECONDS"),
            DataField("percentile_99.9", DataFieldType.NUMBER, "MICROSECONDS")
        )
    }

    @Test
    internal fun `given a failure of Graphite when listing the fields of meters then all the fields are returned`() = runTest {
        val provider = GraphiteMeterDataProvider(client, metersConfiguration)
        coEvery { client.autoCompleteValues(any(), any(), any()) } throws RuntimeException("Graphite is down")

        val fields = provider.listFields("my-tenant", null)

        assertThat(fields).isEqualTo(GraphiteMeterQueryGenerator.FIELDS)
    }

    @Test
    internal fun `given no meter found when listing the fields of meters then all the fields are returned`() = runTest {
        val provider = GraphiteMeterDataProvider(client, metersConfiguration)
        coEvery { client.autoCompleteValues(any(), any(), any()) } returns emptyList()

        val fields = provider.listFields("my-tenant", null)

        assertThat(fields).isEqualTo(GraphiteMeterQueryGenerator.FIELDS)
    }
}
