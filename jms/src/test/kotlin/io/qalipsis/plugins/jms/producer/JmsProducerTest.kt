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

package io.qalipsis.plugins.jms.producer

import assertk.assertFailure
import assertk.assertions.isSameInstanceAs
import io.mockk.every
import io.mockk.impl.annotations.RelaxedMockK
import io.mockk.verify
import io.mockk.verifyOrder
import io.qalipsis.api.context.StepStartStopContext
import io.qalipsis.api.events.EventsLogger
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.api.meters.Counter
import io.qalipsis.test.mockk.WithMockk
import io.qalipsis.test.mockk.relaxedMockk
import javax.jms.Connection
import javax.jms.JMSException
import javax.jms.MessageProducer
import javax.jms.Queue
import javax.jms.Session
import javax.jms.TextMessage
import org.junit.jupiter.api.Test

@WithMockk
internal class JmsProducerTest {

    @RelaxedMockK
    private lateinit var connection: Connection

    @RelaxedMockK
    private lateinit var session: Session

    @RelaxedMockK
    private lateinit var messageProducer: MessageProducer

    @RelaxedMockK
    private lateinit var errorsCounter: Counter

    @RelaxedMockK
    private lateinit var otherCounter: Counter

    @RelaxedMockK
    private lateinit var eventsLogger: EventsLogger

    private val tags = mapOf("key" to "value")

    private val context = relaxedMockk<StepStartStopContext> {
        every { scenarioName } returns "scenario-name"
        every { stepName } returns "step-name"
        every { toMetersTags() } returns tags
    }

    @Test
    fun `given a failing send when executing then the error is reported and thrown`() {
        // given
        val error = JMSException("send failed")
        val destination = relaxedMockk<Queue>()
        val converter = relaxedMockk<JmsProducerConverter> {
            every { convert(any(), any()) } returns relaxedMockk<TextMessage>()
        }
        every { connection.createSession(false, Session.AUTO_ACKNOWLEDGE) } returns session
        every { session.createProducer(destination) } returns messageProducer
        every { messageProducer.send(any()) } throws error andThen Unit
        every { otherCounter.report(any()) } returns otherCounter
        val meterRegistry = relaxedMockk<CampaignMeterRegistry> {
            every { counter(any<String>(), any<String>(), any<String>(), any<Map<String, String>>()) } answers {
                if (thirdArg<String>() == "jms-produce-produced-errors") errorsCounter else otherCounter
            }
        }
        val producer = JmsProducer({ connection }, converter, eventsLogger, meterRegistry)
        producer.start(context)
        val record = JmsProducerRecord(destination = destination, messageType = JmsMessageType.TEXT, value = "hello")

        // when + then
        assertFailure { producer.execute(listOf(record, record), tags) }.isSameInstanceAs(error)
        verify {
            messageProducer.send(any())
            messageProducer.send(any())
            errorsCounter.increment()
            eventsLogger.error("jms.produce.produced.error", refEq(error), any(), tags = refEq(tags))
            eventsLogger.info("jms.produce.produced.records", 1, any(), tags = refEq(tags))
        }
    }

    @Test
    fun `given a started producer when stopping then the producers, the session and the connection are closed`() {
        // given
        val destination = relaxedMockk<Queue>()
        every { connection.createSession(false, Session.AUTO_ACKNOWLEDGE) } returns session
        every { session.createProducer(destination) } returns messageProducer
        val producer = JmsProducer({ connection }, relaxedMockk(), null, null)
        producer.start(context)
        producer.execute(listOf(JmsProducerRecord(destination, JmsMessageType.TEXT, "hello")), tags)

        // when
        producer.stop()

        // then
        verifyOrder {
            messageProducer.close()
            session.close()
            connection.stop()
            connection.close()
        }
    }
}
