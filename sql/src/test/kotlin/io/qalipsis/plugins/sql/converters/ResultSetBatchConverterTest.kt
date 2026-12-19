/*
 * QALIPSIS
 * Copyright (C) 2025 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.sql.converters

import assertk.all
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.key
import assertk.assertions.prop
import io.mockk.coEvery
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.impl.annotations.RelaxedMockK
import io.mockk.mockk
import io.qalipsis.api.context.MonitoringTags
import io.qalipsis.api.context.StepStartStopContext
import io.qalipsis.api.events.EventsLogger
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.api.meters.Counter
import io.qalipsis.api.meters.Meter
import io.qalipsis.api.steps.datasource.DatasourceRecord
import io.qalipsis.plugins.sql.SqlResultSet
import io.qalipsis.plugins.sql.SqlRow
import io.qalipsis.plugins.sql.poll.ResultSetBatchConverter
import io.qalipsis.plugins.sql.poll.SqlPollMeters
import io.qalipsis.plugins.sql.poll.SqlPollResults
import io.qalipsis.test.coroutines.TestDispatcherProvider
import io.qalipsis.test.mockk.WithMockk
import io.qalipsis.test.mockk.relaxedMockk
import io.qalipsis.test.mockk.verifyOnce
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.RegisterExtension

@WithMockk
internal class ResultSetBatchConverterTest {

    @JvmField
    @RegisterExtension
    val testDispatcherProvider = TestDispatcherProvider()

    @RelaxedMockK
    lateinit var resultValuesConverter: ResultValuesConverter

    private val counter = relaxedMockk<Counter>()

    private val successCounter = relaxedMockk<Counter>()

    private val failureCounter = relaxedMockk<Counter>()

    private val eventsLogger = relaxedMockk<EventsLogger>()

    @Test
    @Timeout(20)
    @ExperimentalCoroutinesApi
    internal fun `should convert without monitoring`() = testDispatcherProvider.runTest {
        // given
        every { resultValuesConverter.process(any()) } answers { "converted_${firstArg<String>()}" }
        val columnNames = listOf("col-1", "col-2")
        val resultSet = SqlResultSet(
            columnNames = columnNames,
            rows = listOf(
                SqlRow(columnNames, listOf("1_1", "1_2")),
                SqlRow(columnNames, listOf("2_1", "2_2"))
            )
        )
        val channel = Channel<SqlPollResults<*>>(1)
        val tags: Map<String, String> = emptyMap()
        val startStopContext = relaxedMockk<StepStartStopContext> {
            every { toEventTags() } returns tags
        }
        val converter = ResultSetBatchConverter(
            resultValuesConverter, null, null
        )

        converter.start(startStopContext)
        // when
        converter.supply(
            AtomicLong(123),
            resultSet,
            relaxedMockk { coEvery { send(any()) } coAnswers { channel.send(firstArg()) } })
        val converted = channel.receive()

        // then
        assertThat(converted).all {
            prop(SqlPollResults<*>::records).all {
                hasSize(2)
                index(0).isNotNull().isInstanceOf<DatasourceRecord<Map<String, Any?>>>().all {
                    prop(DatasourceRecord<Map<String, Any?>>::ordinal).isEqualTo(123L)
                    prop(DatasourceRecord<Map<String, Any?>>::value).all {
                        key("col-1").isEqualTo("converted_1_1")
                        key("col-2").isEqualTo("converted_1_2")
                    }
                }
                index(1).isNotNull().isInstanceOf<DatasourceRecord<Map<String, Any?>>>().all {
                    prop(DatasourceRecord<Map<String, Any?>>::ordinal).isEqualTo(124L)
                    prop(DatasourceRecord<Map<String, Any?>>::value).all {
                        key("col-1").isEqualTo("converted_2_1")
                        key("col-2").isEqualTo("converted_2_2")
                    }
                }
            }
            prop(SqlPollResults<*>::meters).all {
                prop(SqlPollMeters::recordsCount).isEqualTo(2)
            }
        }
        confirmVerified(counter, eventsLogger)
    }

    @Test
    @ExperimentalCoroutinesApi
    internal fun `should deserialize and count the records`() = testDispatcherProvider.runTest {
        // given
        every { resultValuesConverter.process(any()) } answers { "converted_${firstArg<String>()}" }
        val columnNames = listOf("col-1", "col-2")
        val resultSet = SqlResultSet(
            columnNames = columnNames,
            rows = listOf(
                SqlRow(columnNames, listOf("1_1", "1_2")),
                SqlRow(columnNames, listOf("2_1", "2_2"))
            )
        )
        val channel = Channel<SqlPollResults<*>>(1)
        val metersTags: Map<String, String> = mockk()

        val meterRegistry = relaxedMockk<CampaignMeterRegistry> {
            every {
                counter(
                    "scenario-test",
                    "step-test",
                    "sql-poll-records",
                    refEq(metersTags)
                )
            } returns counter
            every { counter.report(any()) } returns counter
            every {
                counter(
                    "scenario-test",
                    "step-test",
                    "sql-poll-successes",
                    refEq(metersTags)
                )
            } returns successCounter
            every {
                counter(
                    "scenario-test",
                    "step-test",
                    "sql-poll-failures",
                    refEq(metersTags)
                )
            } returns failureCounter
            every { successCounter.report(any()) } returns successCounter
            every { failureCounter.report(any()) } returns failureCounter
        }

        val startStopContext = relaxedMockk<StepStartStopContext> {
            every { toMetersTags() } returns metersTags
            every { scenarioName } returns "scenario-test"
            every { stepName } returns "step-test"
        }
        val converter = ResultSetBatchConverter(
            resultValuesConverter, meterRegistry, eventsLogger
        )
        converter.start(startStopContext)
        val eventsTags: Map<String, String> = mockk()

        // when
        converter.supply(
            AtomicLong(123),
            resultSet,
            relaxedMockk(moreInterfaces = *arrayOf(MonitoringTags::class)) {
                coEvery { send(any()) } coAnswers { channel.send(firstArg()) }
                every { (this@relaxedMockk as MonitoringTags).toEventTags() } returns eventsTags
            })
        val converted = channel.receive()

        // then
        assertThat(converted).all {
            prop(SqlPollResults<*>::records).all {
                hasSize(2)
                index(0).isNotNull().isInstanceOf<DatasourceRecord<Map<String, Any?>>>().all {
                    prop(DatasourceRecord<Map<String, Any?>>::ordinal).isEqualTo(123L)
                    prop(DatasourceRecord<Map<String, Any?>>::value).all {
                        key("col-1").isEqualTo("converted_1_1")
                        key("col-2").isEqualTo("converted_1_2")
                    }
                }
                index(1).isNotNull().isInstanceOf<DatasourceRecord<Map<String, Any?>>>().all {
                    prop(DatasourceRecord<Map<String, Any?>>::ordinal).isEqualTo(124L)
                    prop(DatasourceRecord<Map<String, Any?>>::value).all {
                        key("col-1").isEqualTo("converted_2_1")
                        key("col-2").isEqualTo("converted_2_2")
                    }
                }
            }
            prop(SqlPollResults<*>::meters).all {
                prop(SqlPollMeters::recordsCount).isEqualTo(2)
            }
        }
        verifyOnce {
            counter.increment(2.0)
            counter.report(any<Meter.ReportingConfiguration<Counter>.() -> Unit>())
            eventsLogger.info("sql.poll.records", 2, any(), tags = refEq(eventsTags))
        }
        confirmVerified(counter, eventsLogger)
    }

}
