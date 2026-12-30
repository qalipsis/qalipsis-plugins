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

package io.qalipsis.plugins.kafka.events

import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import assertk.assertions.isFalse
import assertk.assertions.isEqualTo
import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasSameSizeAs
import assertk.assertions.isLessThan
import assertk.assertions.isTrue
import io.mockk.every
import io.qalipsis.api.events.Event
import io.qalipsis.api.events.EventGeoPoint
import io.qalipsis.api.events.EventJsonConverter
import io.qalipsis.api.events.EventLevel
import io.qalipsis.api.events.EventRange
import io.qalipsis.api.events.EventTag
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.plugins.kafka.Constants
import io.qalipsis.test.mockk.relaxedMockk
import java.io.PrintWriter
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.Properties
import kotlin.math.pow
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.consumer.OffsetResetStrategy
import org.apache.kafka.common.serialization.Serdes
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.KafkaContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

@Testcontainers
internal class KafkaEventsPublisherIntegrationTest {

    private lateinit var bootstrapServers: String

    private lateinit var consumer: KafkaConsumer<ByteArray, String>

    private lateinit var configuration: KafkaEventsConfiguration

    private val meterRegistry: CampaignMeterRegistry = relaxedMockk()

    private val eventsConverter = EventJsonConverter()

    @BeforeAll
    internal fun setUp() {
        bootstrapServers = container.bootstrapServers.substring("PLAINTEXT://".length)
        val properties = Properties().also {
            it[ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG] = bootstrapServers
            it[ConsumerConfig.GROUP_ID_CONFIG] = "test-group"
            it[ConsumerConfig.CLIENT_ID_CONFIG] = "test-client"
            it[ConsumerConfig.AUTO_OFFSET_RESET_CONFIG] = "${OffsetResetStrategy.EARLIEST}".lowercase()
            it[ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG] = false
        }
        configuration = KafkaEventsConfiguration().apply {
            this.bootstrap = bootstrapServers
            this.minLevel = EventLevel.TRACE
        }
        consumer = KafkaConsumer(properties, Serdes.ByteArray().deserializer(), Serdes.String().deserializer())
    }

    @AfterAll
    internal fun tearDown() {
        consumer.close()
    }

    @Test
    @Timeout(30)
    internal fun `should export data`() {
        // given
        val publisher = KafkaEventsPublisher(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            configuration,
            meterRegistry,
            JsonEventSerializer(eventsConverter)
        )
        publisher.start()

        val events = mutableListOf<Event>()
        events.add(Event(name = "my-event", EventLevel.WARN))
        events.add(
            Event(
                name = "my-event",
                EventLevel.DEBUG,
                tags = listOf(EventTag("key-1", "value-1"), EventTag("key-2", "value-2"))
            )
        )

        val values = createTestData()
        values.forEachIndexed { index, value ->
            events.add(Event(name = "my-event-$index", EventLevel.INFO, value = value))
        }

        // when
        events.forEach(publisher::publish)

        // then
        val published = mutableListOf<String>()
        consumer.subscribe(listOf(configuration.topic))
        while (published.size < values.size) {
            published.addAll(
                consumer.poll(Duration.ofSeconds(10))
                    .map(ConsumerRecord<ByteArray, String>::value)
            )
        }
        consumer.unsubscribe()

        // Verification of the overall values.
        val serializer = JsonEventSerializer(eventsConverter)
        assertThat(published).all {
            hasSameSizeAs(events)
            containsExactly(*events.map { serializer.serialize("", it).toString(StandardCharsets.UTF_8) }
                .toTypedArray())
        }
    }

    @Test
    @Timeout(30)
    internal fun `given an unreachable broker when publishing then the caller is not blocked`() {
        // given
        val unreachableConfiguration = KafkaEventsConfiguration().apply {
            bootstrap = "localhost:1"
            configuration[ProducerConfig.MAX_BLOCK_MS_CONFIG] = BLOCKING_DURATION_MS.toString()
        }
        val publisher = KafkaEventsPublisher(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            unreachableConfiguration,
            meterRegistry,
            JsonEventSerializer(eventsConverter)
        )
        publisher.start()

        // when
        val publicationDuration = measureTime {
            repeat(10) { publisher.publish(Event(name = "my-event", EventLevel.INFO)) }
        }

        // then
        assertThat(publicationDuration).isLessThan(1.seconds)
        publisher.stop()
    }

    @Test
    @Timeout(30)
    internal fun `given an unreachable broker when the limit of pending events is reached then all the events are lost and the capacity is released`() {
        // given
        val unreachableConfiguration = KafkaEventsConfiguration().apply {
            bootstrap = "localhost:1"
            batchSize = 10
            maxPendingEvents = 20
            configuration[ProducerConfig.MAX_BLOCK_MS_CONFIG] = BLOCKING_DURATION_MS.toString()
        }
        val publisher = KafkaEventsPublisher(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            unreachableConfiguration,
            meterRegistry,
            JsonEventSerializer(eventsConverter)
        )
        val lostEvents = AtomicInteger()
        publisher.onEventsLost(lostEvents::addAndGet)
        publisher.start()

        // when
        repeat(20) { publisher.publish(Event(name = "my-event", EventLevel.INFO)) }

        // then
        assertThat(publisher.hasCapacity).isFalse()
        runBlocking { publisher.awaitCapacity() }
        publisher.stop()
        assertThat(lostEvents.get()).isEqualTo(20)
    }

    @Test
    @Timeout(60)
    internal fun `given more events than the limit when the producers wait for the capacity then all the events are exported`() {
        // given
        val limitedConfiguration = KafkaEventsConfiguration().apply {
            bootstrap = bootstrapServers
            topic = "limited-events"
            lingerPeriod = Duration.ofMillis(50)
            batchSize = 10
            maxPendingEvents = 50
        }
        val publisher = KafkaEventsPublisher(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            limitedConfiguration,
            meterRegistry,
            JsonEventSerializer(eventsConverter)
        )
        val lostEvents = AtomicInteger()
        publisher.onEventsLost(lostEvents::addAndGet)
        publisher.start()

        // when
        runBlocking {
            repeat(1000) {
                publisher.awaitCapacity()
                publisher.publish(Event(name = "my-event", EventLevel.INFO))
            }
        }
        publisher.stop()

        // then
        var published = 0
        consumer.subscribe(listOf(limitedConfiguration.topic))
        while (published < 1000) {
            published += consumer.poll(Duration.ofSeconds(10)).count()
        }
        consumer.unsubscribe()
        assertThat(published).isEqualTo(1000)
        assertThat(lostEvents.get()).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    internal fun `given more batches than the allowed concurrent sends when publishing then only the allowed number is sent at once`() {
        // given
        val concurrentConfiguration = KafkaEventsConfiguration().apply {
            bootstrap = bootstrapServers
            topic = "concurrent-events"
            batchSize = 1
        }
        val startedSends = Semaphore(0)
        val release = CountDownLatch(1)
        val jsonSerializer = JsonEventSerializer(eventsConverter)
        val publisher = KafkaEventsPublisher(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            concurrentConfiguration,
            meterRegistry,
            object : EventKafkaSerializer {
                override fun serialize(topic: String, data: Event): ByteArray {
                    startedSends.release()
                    release.await()
                    return jsonSerializer.serialize(topic, data)
                }
            }
        )
        val lostEvents = AtomicInteger()
        publisher.onEventsLost(lostEvents::addAndGet)
        publisher.start()

        // when
        repeat(10) { publisher.publish(Event(name = "my-event", EventLevel.INFO)) }

        // then
        try {
            assertThat(startedSends.tryAcquire(4, 10, TimeUnit.SECONDS)).isTrue()
            assertThat(startedSends.tryAcquire(500, TimeUnit.MILLISECONDS)).isFalse()
        } finally {
            release.countDown()
            publisher.stop()
        }
        assertThat(startedSends.availablePermits()).isEqualTo(6)
        assertThat(lostEvents.get()).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    internal fun `given a minimal level when publishing then only the events from that level are exported`() {
        // given
        val filteringConfiguration = KafkaEventsConfiguration().apply {
            bootstrap = bootstrapServers
            topic = "filtered-events"
            minLevel = EventLevel.INFO
        }
        val publisher = KafkaEventsPublisher(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            filteringConfiguration,
            meterRegistry,
            JsonEventSerializer(eventsConverter)
        )
        publisher.start()
        val events = EventLevel.values().filterNot { it == EventLevel.OFF }.map { Event(name = "event-$it", level = it) }

        // when
        events.forEach(publisher::publish)

        // then
        val published = mutableListOf<String>()
        consumer.subscribe(listOf(filteringConfiguration.topic))
        while (published.none { it.contains("event-${EventLevel.ERROR}") }) {
            published.addAll(consumer.poll(Duration.ofSeconds(10)).map(ConsumerRecord<ByteArray, String>::value))
        }
        consumer.unsubscribe()
        publisher.stop()

        val serializer = JsonEventSerializer(eventsConverter)
        assertThat(published).containsExactly(
            *events.filter { it.level >= EventLevel.INFO }
                .map { serializer.serialize("", it).toString(StandardCharsets.UTF_8) }
                .toTypedArray()
        )
    }

    /**
     * Create the test data set with the value to log as key and the condition to match when asserting the data as value.
     */
    private fun createTestData() = listOf(
        "my-message",
        true,
        123.65,
        Double.POSITIVE_INFINITY,
        Double.NEGATIVE_INFINITY,
        Double.NaN,
        123.65.toFloat(),
        123.65.toBigDecimal(),
        123,
        123.toBigInteger(),
        123.toLong(),
        Instant.now().minusSeconds(12),
        ZonedDateTime.now(),
        LocalDateTime.now().plusDays(1),
        relaxedMockk<Throwable> {
            every { message } returns "my-error"
            every { printStackTrace(any<PrintWriter>()) } answers {
                (firstArg() as PrintWriter).write("this is the stack")
            }
        },
        Duration.ofSeconds(12),
        EventGeoPoint(12.34, 34.76),
        EventRange(12.34, 34.76, includeUpper = false),
        arrayOf<Any>(12.34, "here is the test"),
        listOf(12.34, "here is the test"),
        MyTestObject()
    )

    data class MyTestObject(val property1: Double = 1243.65, val property2: String = "here is the test")

    companion object {

        private const val BLOCKING_DURATION_MS = 3000L

        @Container
        @JvmStatic
        private val container = KafkaContainer(DockerImageName.parse(Constants.DOCKER_IMAGE)).apply {
            withCreateContainerCmdModifier { cmd ->
                cmd.hostConfig!!.withMemory(512 * 1024.0.pow(2).toLong()).withCpuCount(2)
            }
            withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m")
        }

        @JvmStatic
        private val log = logger()
    }

}
