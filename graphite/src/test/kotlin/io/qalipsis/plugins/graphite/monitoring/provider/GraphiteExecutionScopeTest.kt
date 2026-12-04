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
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test

internal class GraphiteExecutionScopeTest {

    private val from = Instant.parse("2026-01-01T10:15:31.123Z")

    private val until = Instant.parse("2026-01-01T10:18:42.987Z")

    @Test
    internal fun `given events with scenarios and zones when completing a target then the context is injected`() {
        val scope = GraphiteExecutionScope(
            "My-Tenant", linkedSetOf("Camp-1", "camp.2"), setOf("Scenario 1"), setOf("fr"), GraphiteDataType.EVENT,
            from, until, Duration.ofSeconds(5)
        )

        assertThat(scope.complete("summarize(seriesByTag('a=b'%context%),'%timeframe%','count')")).isEqualTo(
            "summarize(seriesByTag('a=b','tenant=my-tenant','campaign=~^(camp-1|camp\\.2)\$'," +
                    "'scenario=~^(scenario-1)\$','zone=~^(fr)\$'),'5s','count')"
        )
    }

    @Test
    internal fun `given meters without scenarios nor zones when completing a target then the absence of the tags is required`() {
        val scope = GraphiteExecutionScope(
            "tenant", setOf("camp"), emptySet(), emptySet(), GraphiteDataType.METER, from, until, Duration.ofSeconds(5)
        )

        assertThat(scope.complete("seriesByTag('a=b'%context%)")).isEqualTo(
            "seriesByTag('a=b','tenant=tenant','campaign=~^(camp)\$','scenario=','zone=','scope=~^(period|campaign)\$')"
        )
    }

    @Test
    internal fun `given events without scenarios nor zones when completing a target then only tenant and campaigns are applied`() {
        val scope = GraphiteExecutionScope(
            "tenant", setOf("camp"), emptySet(), emptySet(), GraphiteDataType.EVENT, from, until, Duration.ofSeconds(5)
        )

        assertThat(scope.complete("seriesByTag('a=b'%context%)"))
            .isEqualTo("seriesByTag('a=b','tenant=tenant','campaign=~^(camp)\$')")
    }

    @Test
    internal fun `given timeframes of different sizes when building the scope then the range is rounded accordingly`() {
        fun scope(timeframe: Duration) = GraphiteExecutionScope(
            "t", setOf("c"), emptySet(), emptySet(), GraphiteDataType.EVENT, from, until, timeframe
        )

        scope(Duration.ofMillis(500)).let {
            assertThat(it.timeframeSeconds).isEqualTo(1L)
            assertThat(it.start).isEqualTo(Instant.parse("2026-01-01T10:15:31Z"))
            assertThat(it.end).isEqualTo(Instant.parse("2026-01-01T10:18:43Z"))
            assertThat(it.renderFrom).isEqualTo(Instant.parse("2026-01-01T10:15:30Z"))
        }
        scope(Duration.ofMinutes(1)).let {
            assertThat(it.start).isEqualTo(Instant.parse("2026-01-01T10:15:00Z"))
            assertThat(it.end).isEqualTo(Instant.parse("2026-01-01T10:19:00Z"))
        }
        scope(Duration.ofMinutes(30)).let {
            assertThat(it.start).isEqualTo(Instant.parse("2026-01-01T10:00:00Z"))
            assertThat(it.end).isEqualTo(Instant.parse("2026-01-01T11:00:00Z"))
        }
    }

    @Test
    internal fun `given a scope when checking instants and buckets then they are aligned on the timeframe`() {
        val scope = GraphiteExecutionScope(
            "t", setOf("c"), emptySet(), emptySet(), GraphiteDataType.EVENT, from, until, Duration.ofSeconds(10)
        )

        assertThat(scope.bucketOf(Instant.parse("2026-01-01T10:15:37Z"))).isEqualTo(Instant.parse("2026-01-01T10:15:30Z"))
        assertThat(Instant.parse("2026-01-01T10:15:31Z") in scope).isTrue()
        assertThat(Instant.parse("2026-01-01T10:15:30Z") in scope).isFalse()
        assertThat(Instant.parse("2026-01-01T10:18:43Z") in scope).isTrue()
        assertThat(Instant.parse("2026-01-01T10:18:44Z") in scope).isFalse()
    }

    @Test
    internal fun `given lower-cased tags when resolving them then the original values of the context are restored`() {
        val resolver = TagValuesResolver(setOf("Camp-1"), setOf("My Scenario"))

        assertThat(resolver.campaign("camp-1")).isEqualTo("Camp-1")
        assertThat(resolver.campaign("other")).isEqualTo("other")
        assertThat(resolver.scenario("my-scenario")).isEqualTo("My Scenario")
        assertThat(resolver.scenario(null)).isEqualTo(null)
    }
}
