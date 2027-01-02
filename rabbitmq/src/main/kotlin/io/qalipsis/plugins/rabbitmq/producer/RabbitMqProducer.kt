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

package io.qalipsis.plugins.rabbitmq.producer

import com.rabbitmq.client.Channel
import com.rabbitmq.client.Connection
import com.rabbitmq.client.ConnectionFactory
import io.qalipsis.api.lang.tryAndLogOrNull
import io.qalipsis.api.logging.LoggerHelper.logger
import java.time.Duration
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import jakarta.validation.constraints.Positive

/**
 * RabbitMQ producer client to produce messages to the RabbitMQ broker.
 *
 * This implementation supports multiple producers using the property [concurrency]
 *
 * @property concurrency quantity of concurrent producers.
 * @property connectionFactory supplier to create the connection with the RabbitMQ broker.
 * @property monitoring the metrics for the produce operation
 *
 * @author Alexander Sosnovsky
 */
internal class RabbitMqProducer(
    @Positive private val concurrency: Int,
    private val connectionFactory: ConnectionFactory
) {

    private lateinit var executorService: ExecutorService

    private val channels = ConcurrentHashMap<String, Channel>()

    private lateinit var connection: Connection

    private lateinit var publicationThread: Thread

    private lateinit var messageQueue: BlockingQueue<RabbitMqProducerRecord>

    /**
     * Prepares producers inside before execute.
     */
    fun start() {
        executorService = Executors.newFixedThreadPool(concurrency)
        connection = connectionFactory.newConnection(executorService)
        messageQueue = LinkedBlockingQueue()

        channels.clear()

        publicationThread = Thread({
            generateSequence { messageQueue.take().takeUnless { it === END_OF_PUBLICATION } }.forEach(::publish)
        }, "rabbitmq-publisher-${System.currentTimeMillis()}")
        publicationThread.start()
    }

    private fun publish(message: RabbitMqProducerRecord) {
        tryAndLogOrNull(log) {
            channels.computeIfAbsent(message.exchange) { connection.createChannel() }
                .basicPublish(message.exchange, message.routingKey, message.props, message.value)
        }
    }

    /**
     * Publishes records to the RabbitMQ platform.
     */
    fun execute(messages: List<RabbitMqProducerRecord>) {
        messageQueue.addAll(messages)
    }

    /**
     * Shutdown producers after execute, once the records that are still in the queue are published.
     */
    fun stop() {
        tryAndLogOrNull(log) {
            messageQueue.add(END_OF_PUBLICATION)
            publicationThread.join(CLOSE_TIMEOUT.toMillis())
            // Does nothing unless the broker no longer accepts the records.
            publicationThread.interrupt()
        }
        channels.forEach { tryAndLogOrNull(log) { it.value.close() } }
        channels.clear()

        tryAndLogOrNull(log) { connection.close(CLOSE_TIMEOUT.toMillis().toInt()) }

        executorService.shutdown()
        executorService.awaitTermination(2 * CLOSE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
    }

    companion object {

        /**
         * Timeout used to close the connection with RabbitMQ broker.
         */
        private val CLOSE_TIMEOUT = Duration.ofSeconds(10)

        /**
         * Record added last in the queue to stop the publication.
         */
        private val END_OF_PUBLICATION = RabbitMqProducerRecord("", "", null, ByteArray(0))

        @JvmStatic
        private val log = logger()
    }

}
