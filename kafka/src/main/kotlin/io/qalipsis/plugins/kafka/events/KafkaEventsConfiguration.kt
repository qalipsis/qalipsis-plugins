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

import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.Requires
import io.qalipsis.api.constraints.PositiveOrZeroDuration
import io.qalipsis.api.events.AbstractBufferedEventsPublisher.Companion.DEFAULT_MAX_PENDING_EVENTS
import io.qalipsis.api.events.EventLevel
import org.apache.kafka.clients.producer.ProducerConfig
import java.time.Duration
import java.util.Properties
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull

/**
 * Configuration for [KafkaEventsPublisher].
 *
 * @property minLevel minimal accepted level of events defaults to INFO.
 * @property bootstrap bootstraps of the Kafka broker, defaults to localhost:9092.
 * @property topic name of the topic to write the events to, default to qalipsis-events.
 * @property serializer name of the serializer to use to serialize events. Should be explicitly set to "protobuf" to use the protobuf serializer, defaults to "json".
 * @property durationAsNano converts the duration as nanoseconds defaults to false to convert them as milliseconds.
 * @property lingerPeriod maximal period between two batches sending to the brokers, defaults to 1 second.
 * @property batchSize maximal number of events buffered between two publications of events to Kafka defaults to 2000.
 * @property maxPendingEvents maximal number of events waiting for their export, above which the execution of the steps is slowed down, defaults to 100000.
 * @property configuration properties of the Kafka producer, `batch.size` (in bytes) defaults to 65536.
 * @property format format of the exported data, defaults to JSON.
 *
 * @author Eric Jessé
 */
@Requires(property = "events.export.kafka.enabled", value = "true")
@ConfigurationProperties("events.export.kafka")
internal class KafkaEventsConfiguration {

    @field:NotNull
    var minLevel: EventLevel = EventLevel.INFO

    @field:NotBlank
    var bootstrap: String = "localhost:9092"

    @field:NotBlank
    var topic: String = "qalipsis-events"

    @field:NotBlank
    var serializer: String = "json"

    var durationAsNano: Boolean = false

    @field:PositiveOrZeroDuration
    var lingerPeriod: Duration = Duration.ofSeconds(1)

    @field:Min(1)
    var batchSize: Int = 2000

    @field:Min(1)
    var maxPendingEvents: Int = DEFAULT_MAX_PENDING_EVENTS

    var configuration: Properties = Properties()

    var format: Format = Format.JSON

    /**
     * Creates the properties of the Kafka producer.
     */
    fun producerProperties() = Properties().also { properties ->
        // In bytes and per partition, unlike [batchSize], which is a count of events. Small batches bound the export
        // by the latency to the brokers, because of the limited number of requests in flight.
        properties[ProducerConfig.BATCH_SIZE_CONFIG] = DEFAULT_PRODUCER_BATCH_BYTES.toString()
        properties.putAll(configuration)
        properties[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = bootstrap
        properties[ProducerConfig.LINGER_MS_CONFIG] = lingerPeriod.toMillis().toString()
    }

    enum class Format {
        JSON
    }

    private companion object {

        const val DEFAULT_PRODUCER_BATCH_BYTES = 64 * 1024
    }
}
