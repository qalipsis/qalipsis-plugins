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

import io.qalipsis.api.context.StepName
import io.qalipsis.api.context.StepStartStopContext
import io.qalipsis.api.events.EventsLogger
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.api.meters.Counter
import io.qalipsis.api.report.ReportMessageSeverity
import io.qalipsis.api.sync.Slot
import io.qalipsis.api.sync.SuspendedCountLatch
import io.qalipsis.plugins.jakarta.destination.Destination
import io.qalipsis.plugins.jakarta.destination.Queue
import io.qalipsis.plugins.jakarta.destination.Topic
import io.qalipsis.plugins.jakarta.exception.BulkProducerException
import jakarta.jms.CompletionListener
import jakarta.jms.Connection
import jakarta.jms.JMSException
import jakarta.jms.Message
import jakarta.jms.MessageProducer
import jakarta.jms.Session
import java.util.concurrent.BlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * Jakarta producer client to produce native Jakarta [jakarta.jms.Message]s to a Jakarta server.
 *
 * @property connectionFactory supplier for the JMS [jakarta.jms.Connection]
 * @property sessionFactory supplier for the JMS [jakarta.jms.Session]
 * @property meterRegistry the metrics for the produce operation
 * @property converter from a [JakartaProducerRecord] to a native JMS [jakarta.jms.Message]
 *
 * @author Krawist Ngoben
 */
internal open class JakartaProducer(
    private val stepName: StepName,
    private val connectionFactory: () -> Connection,
    private val sessionFactory: (connection: Connection) -> Session,
    private val converter: JakartaProducerConverter,
    private val producersCount: Int,
    private val eventsLogger: EventsLogger?,
    private val meterRegistry: CampaignMeterRegistry?
) {

    private lateinit var connection: Connection

    private var running = false

    private val eventPrefix = "jakarta.produce"

    private val meterPrefix = "jakarta-produce"

    private var recordsToProduce: Counter? = null

    private var producedBytesCounter: Counter? = null

    private var producedRecordsCounter: Counter? = null

    private var errorsCounter: Counter? = null

    private var threads = mutableListOf<Thread>()

    private lateinit var recordsToSend: BlockingQueue<SendingContext>

    /**
     * Whether the client library supports the asynchronous sending with a [CompletionListener]. It is disabled at the
     * first refusal by the client, such as the ones of ActiveMQ Classic and Amazon SQS.
     */
    @Volatile
    private var asynchronousSending = true

    /**
     * Prepares producer inside before execute.
     */
    fun start(context: StepStartStopContext) {
        val scenarioName = context.scenarioName
        val stepName = context.stepName
        meterRegistry?.apply {
            val metersTags = context.toMetersTags()
            recordsToProduce =
                counter(scenarioName, stepName, "$meterPrefix-producing-records", metersTags).report {
                    display(
                        format = "attempted rec: %,.0f",
                        severity = ReportMessageSeverity.INFO,
                        row = 0,
                        column = 0,
                        Counter::count
                    )
                }
            producedBytesCounter =
                counter(scenarioName, stepName, "$meterPrefix-produced-value-bytes", metersTags).report {
                    display(
                        format = "produced: %,.0f bytes",
                        severity = ReportMessageSeverity.INFO,
                        row = 0,
                        column = 3,
                        Counter::count
                    )
                }
            producedRecordsCounter =
                counter(scenarioName, stepName, "$meterPrefix-produced-records", metersTags).report {
                    display(
                        format = "produced rec: %,.0f",
                        severity = ReportMessageSeverity.INFO,
                        row = 0,
                        column = 2,
                        Counter::count
                    )
                }
            errorsCounter = counter(scenarioName, stepName, "$meterPrefix-produced-errors", metersTags)
        }
        connection = connectionFactory()
        connection.start()
        running = true
        asynchronousSending = true

        recordsToSend = LinkedBlockingQueue()

        threads.forEach {
            kotlin.runCatching {
                it.interrupt()
            }
        }
        threads.clear()

        // Several threads are created to ensure the scalability for sending.
        threads += (1..producersCount).map { producerIndex ->
            createProducer(producerIndex)
        }
    }

    /**
     * According to the [documentation](https://jakarta.ee/specifications/messaging/3.0/jakarta-messaging-spec-3.0.html#classic-api-interfaces),
     * the [Session] should be kept and used in a single thread.
     *
     * Therefore, the producers threads are kept as single-threaded operations with an internal [Session].
     * Since these threads are not the ones of the coroutines, they can block on a synchronous sending.
     */
    private fun createProducer(producerIndex: Int) = thread(
        start = true,
        isDaemon = true,
        name = "${stepName}-jakarta-ee-producer-$producerIndex"
    ) {
        val session = sessionFactory(connection)
        val messageProducers = mutableMapOf<Destination, MessageProducer>()
        try {
            while (running) {
                send(session, messageProducers, recordsToSend.take())
            }
        } catch (e: InterruptedException) {
            // Do nothing.
        } finally {
            messageProducers.forEach { runCatching { it.value.close() } }
            messageProducers.clear()
            session.close()
        }
    }

    /**
     * Sends the record of [sendingContext], reporting any failure as a failed sending rather than stopping the
     * producer thread.
     */
    private fun send(session: Session, messageProducers: MutableMap<Destination, MessageProducer>, sendingContext: SendingContext) {
        val completion = SendingCompletion(sendingContext)
        try {
            val destination = sendingContext.record.destination
            val messageProducer = messageProducers.computeIfAbsent(destination) { createMessageProducer(session, it) }
            val message = converter.convert(sendingContext.record, session)
            when {
                session.transacted -> sendInTransaction(session, messageProducer, message, completion)
                asynchronousSending -> sendAsynchronously(messageProducer, message, completion)
                else -> sendSynchronously(messageProducer, message, completion)
            }
        } catch (e: Exception) {
            completion.fail(e)
        }
    }

    private fun createMessageProducer(session: Session, destination: Destination): MessageProducer = when (destination) {
        is Queue -> session.createProducer(session.createQueue(destination.name))
        is Topic -> session.createProducer(session.createTopic(destination.name))
        else -> throw IllegalArgumentException("Unsupported destination $destination")
    }

    /**
     * Sends the [message] with a [CompletionListener], or synchronously when the client library refuses it, in which
     * case all the later messages are directly sent synchronously.
     */
    private fun sendAsynchronously(messageProducer: MessageProducer, message: Message, completion: SendingCompletion) {
        try {
            messageProducer.send(message, completion)
        } catch (e: Exception) {
            if (!e.isUnsupportedAsynchronousSending()) throw e
            if (asynchronousSending) {
                asynchronousSending = false
                log.info { "The client library does not support the asynchronous sending, the messages are sent synchronously" }
            }
            sendSynchronously(messageProducer, message, completion)
        }
    }

    private fun sendSynchronously(messageProducer: MessageProducer, message: Message, completion: SendingCompletion) {
        messageProducer.send(message)
        completion.onCompletion(message)
    }

    /**
     * A message sent in a transacted session is only delivered once the transaction is committed, the sending is
     * therefore only complete after the commit.
     */
    private fun sendInTransaction(session: Session, messageProducer: MessageProducer, message: Message, completion: SendingCompletion) {
        messageProducer.send(message)
        session.commit()
        completion.onCompletion(message)
    }

    /**
     * Whether the exception is the refusal of the asynchronous sending by the client library: ActiveMQ Classic throws
     * an [UnsupportedOperationException], Amazon SQS a [JMSException].
     */
    private fun Exception.isUnsupportedAsynchronousSending() =
        this is UnsupportedOperationException || (this is JMSException && message == UNSUPPORTED_METHOD_MESSAGE)

    /**
     * Completion of the sending of a record, either asynchronous or synchronous, that updates the meters, logs the
     * failures and releases the record.
     */
    private inner class SendingCompletion(private val sendingContext: SendingContext) : CompletionListener {

        override fun onCompletion(message: Message) {
            val record = sendingContext.record
            val bytes = when (record.messageType) {
                JakartaMessageType.TEXT -> "${record.value}".toByteArray().size
                JakartaMessageType.BYTES -> (record.value as? ByteArray)?.size ?: 0
                else -> 0
            }
            // The records of a single execution might be completed concurrently by several producers.
            synchronized(sendingContext.meters) {
                sendingContext.meters.producedRecords++
                sendingContext.meters.producedBytes += bytes
            }
            release(Result.success(Unit))
        }

        override fun onException(message: Message, exception: Exception) = fail(exception)

        fun fail(exception: Exception) {
            eventsLogger?.error("${eventPrefix}.produced.error", exception, tags = sendingContext.contextEventTags)
            errorsCounter?.increment()
            log.debug(exception) { exception.message }
            release(Result.failure(exception))
        }

        private fun release(result: Result<Unit>) {
            sendingContext.result.offer(result)
            sendingContext.countDown.blockingDecrement()
        }
    }


    /**
     * Executes producing [jakarta.jms.Message]s to Jakarta server.
     */
    suspend fun execute(
        messages: List<JakartaProducerRecord>,
        contextEventTags: Map<String, String>
    ): JakartaProducerMeters {
        val metersForCall = JakartaProducerMeters(messages.size)
        val countDownLatch = SuspendedCountLatch(messages.size.toLong())
        recordsToProduce?.increment(messages.size.toDouble())
        eventsLogger?.debug("${eventPrefix}.producing.records", messages.size, tags = contextEventTags)

        // Push the messages to the producers.
        val resultSlots = mutableListOf<Slot<Result<Unit>>>()
        recordsToSend.addAll(messages.map {
            SendingContext(
                it,
                metersForCall,
                contextEventTags,
                Slot<Result<Unit>>().also(resultSlots::add),
                countDownLatch
            )
        })

        // Wait for all the messages to be completed.
        countDownLatch.await()

        eventsLogger?.info("${eventPrefix}.produced.records", metersForCall.producedRecords, tags = contextEventTags)
        eventsLogger?.info("${eventPrefix}.produced.bytes", metersForCall.producedBytes, tags = contextEventTags)

        producedBytesCounter?.increment(metersForCall.producedBytes.toDouble())
        producedRecordsCounter?.increment(metersForCall.producedRecords.toDouble())

        val errors = resultSlots.mapNotNull { it.get().exceptionOrNull() }
        if (errors.isNotEmpty()) {
            throw BulkProducerException(errors)
        }
        return metersForCall
    }

    /**
     * Shutdown producer after execute.
     */
    fun stop() {
        //Stopping the thread.
        running = false
        threads.forEach {
            kotlin.runCatching {
                it.interrupt()
            }
        }
        threads.clear()
        meterRegistry?.apply {
            recordsToProduce = null
            producedBytesCounter = null
            producedRecordsCounter = null
            errorsCounter = null
        }
        running = false
        recordsToSend.clear()

        connection.stop()
        connection.close()
    }

    private data class SendingContext(
        val record: JakartaProducerRecord,
        val meters: JakartaProducerMeters,
        val contextEventTags: Map<String, String>,
        val result: Slot<Result<Unit>>,
        val countDown: SuspendedCountLatch
    )

    companion object {

        /**
         * Message of the [JMSException] thrown by the client of Amazon SQS on the methods it does not support.
         */
        private const val UNSUPPORTED_METHOD_MESSAGE = "Unsupported Method"

        val log = logger()
    }

}
