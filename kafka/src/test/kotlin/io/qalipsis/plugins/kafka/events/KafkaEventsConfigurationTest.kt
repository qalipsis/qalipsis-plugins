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

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.key
import org.apache.kafka.clients.producer.ProducerConfig
import org.junit.jupiter.api.Test
import java.time.Duration

internal class KafkaEventsConfigurationTest {

    @Test
    internal fun `given a count of events per batch when creating the producer properties then the size in bytes is independent`() {
        // given
        val configuration = KafkaEventsConfiguration().apply {
            bootstrap = "broker:9092"
            lingerPeriod = Duration.ofSeconds(3)
            batchSize = 100
        }

        // when
        val properties = configuration.producerProperties().toMap()

        // then
        assertThat(properties).all {
            key(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG).isEqualTo("broker:9092")
            key(ProducerConfig.LINGER_MS_CONFIG).isEqualTo("3000")
            key(ProducerConfig.BATCH_SIZE_CONFIG).isEqualTo("65536")
        }
    }

    @Test
    internal fun `given a Kafka batch size when creating the producer properties then it is used`() {
        // given
        val configuration = KafkaEventsConfiguration().apply {
            configuration[ProducerConfig.BATCH_SIZE_CONFIG] = "131072"
            configuration[ProducerConfig.COMPRESSION_TYPE_CONFIG] = "lz4"
        }

        // when
        val properties = configuration.producerProperties().toMap()

        // then
        assertThat(properties).all {
            key(ProducerConfig.BATCH_SIZE_CONFIG).isEqualTo("131072")
            key(ProducerConfig.COMPRESSION_TYPE_CONFIG).isEqualTo("lz4")
        }
    }
}
