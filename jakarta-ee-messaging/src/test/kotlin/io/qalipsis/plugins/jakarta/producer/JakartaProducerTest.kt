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

package io.qalipsis.plugins.jakarta.producer

import assertk.assertThat
import assertk.assertions.isEqualTo
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.impl.annotations.RelaxedMockK
import io.mockk.just
import io.mockk.runs
import io.mockk.verify
import io.qalipsis.api.events.EventsLogger
import io.qalipsis.plugins.jakarta.destination.Queue
import io.qalipsis.plugins.jakarta.exception.BulkProducerException
import io.qalipsis.test.coroutines.TestDispatcherProvider
import io.qalipsis.test.mockk.WithMockk
import io.qalipsis.test.mockk.relaxedMockk
import jakarta.jms.CompletionListener
import jakarta.jms.Connection
import jakarta.jms.JMSException
import jakarta.jms.Message
import jakarta.jms.MessageProducer
import jakarta.jms.Session
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

@WithMockk
@Timeout(10)
internal class JakartaProducerTest {

    @RelaxedMockK
    private lateinit var connection: Connection

    @RelaxedMockK
    private lateinit var session: Session

    @MockK
    private lateinit var messageProducer: MessageProducer

    @MockK
    private lateinit var converter: JakartaProducerConverter

    @RelaxedMockK
    private lateinit var eventsLogger: EventsLogger

    @RelaxedMockK
    private lateinit var message: Message

    private lateinit var producer: JakartaProducer

    @BeforeEach
    fun setUp() {
        every { session.createProducer(any()) } returns messageProducer
        every { messageProducer.close() } just runs
        every { converter.convert(any(), session) } returns message
        producer = JakartaProducer(
            stepName = "the-step",
            connectionFactory = { connection },
            sessionFactory = { session },
            converter = converter,
            producersCount = 1,
            eventsLogger = eventsLogger,
            meterRegistry = null
        )
        producer.start(relaxedMockk())
    }

    @AfterEach
    fun tearDown() {
        producer.stop()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("asynchronousSendingRefusals")
    fun `given a client refusing the asynchronous sending when producing twice then the messages are sent synchronously`(
        client: String,
        refusal: Exception
    ): Unit = testDispatcherProvider.run {
        every { messageProducer.send(message, any<CompletionListener>()) } throws refusal
        every { messageProducer.send(message) } just runs

        val firstMeters = producer.execute(listOf(RECORD), emptyMap())
        val secondMeters = producer.execute(listOf(RECORD), emptyMap())

        assertThat(firstMeters).isEqualTo(JakartaProducerMeters(1, RECORD_BYTES, 1))
        assertThat(secondMeters).isEqualTo(JakartaProducerMeters(1, RECORD_BYTES, 1))
        verify(exactly = 1) { messageProducer.send(message, any<CompletionListener>()) }
        verify(exactly = 2) { messageProducer.send(message) }
    }

    @Test
    fun `given a client supporting the asynchronous sending when producing then the messages are sent asynchronously`(): Unit =
        testDispatcherProvider.run {
            every { messageProducer.send(message, any<CompletionListener>()) } answers {
                secondArg<CompletionListener>().onCompletion(firstArg())
            }

            val meters = producer.execute(listOf(RECORD, RECORD), emptyMap())

            assertThat(meters).isEqualTo(JakartaProducerMeters(2, 2 * RECORD_BYTES, 2))
            verify(exactly = 2) { messageProducer.send(message, any<CompletionListener>()) }
            verify(exactly = 0) { messageProducer.send(message) }
        }

    @Test
    fun `given a failing synchronous sending when producing then the failure is reported as an asynchronous one`(): Unit =
        testDispatcherProvider.run {
            val failure = JMSException("The broker is gone")
            every { messageProducer.send(message, any<CompletionListener>()) } throws UnsupportedOperationException()
            every { messageProducer.send(message) } throws failure

            assertThrows<BulkProducerException> { producer.execute(listOf(RECORD), emptyMap()) }

            verify { eventsLogger.error("jakarta.produce.produced.error", failure, any(), tags = emptyMap<String, String>()) }
        }

    @Test
    fun `given a failing asynchronous sending when producing twice then it is reported without fallback`(): Unit =
        testDispatcherProvider.run {
            val failure = JMSException("The broker is gone")
            every { messageProducer.send(message, any<CompletionListener>()) } throws failure andThenAnswer {
                secondArg<CompletionListener>().onCompletion(firstArg())
            }

            assertThrows<BulkProducerException> { producer.execute(listOf(RECORD), emptyMap()) }
            val meters = producer.execute(listOf(RECORD), emptyMap())

            assertThat(meters).isEqualTo(JakartaProducerMeters(1, RECORD_BYTES, 1))
            verify { eventsLogger.error("jakarta.produce.produced.error", failure, any(), tags = emptyMap<String, String>()) }
            verify(exactly = 2) { messageProducer.send(message, any<CompletionListener>()) }
            verify(exactly = 0) { messageProducer.send(message) }
        }

    companion object {

        private val RECORD = JakartaProducerRecord(Queue("the-queue"), JakartaMessageType.TEXT, "the-message")

        private val RECORD_BYTES = "the-message".length

        @JvmStatic
        fun asynchronousSendingRefusals() = listOf(
            Arguments.of("ActiveMQ Classic", UnsupportedOperationException("send(Message, CompletionListener) is not supported")),
            Arguments.of("Amazon SQS", JMSException("Unsupported Method"))
        )

        @JvmField
        @RegisterExtension
        val testDispatcherProvider = TestDispatcherProvider()
    }
}
