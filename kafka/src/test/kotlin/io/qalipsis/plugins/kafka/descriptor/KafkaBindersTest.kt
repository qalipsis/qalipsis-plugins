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

package io.qalipsis.plugins.kafka.descriptor

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.kafka.consumer.KafkaConsumerStepSpecification
import io.qalipsis.plugins.kafka.producer.KafkaProducerStepSpecificationImpl
import io.qalipsis.plugins.kafka.serdes.JsonSerdes
import org.apache.kafka.clients.consumer.OffsetResetStrategy
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.IntegerDeserializer
import org.apache.kafka.common.serialization.LongDeserializer
import org.apache.kafka.common.serialization.Serdes
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.UUIDDeserializer
import org.apache.kafka.common.serialization.UUIDSerializer
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

/**
 * Verifies the binding of the Kafka steps and defaults written in declarative scenarios.
 */
internal class KafkaBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @Test
    fun `should bind a flattened consumer with all its options`() {
        val step = bind(
            """
            - kafka.consume:
                bootstrap: "host-1:9092,host-2:9092"
                topics: [ orders, payments ]
                groupId: my-group
                offsetReset: EARLIEST
                pollTimeout: 100ms
                maxPolledRecords: 50
                concurrency: 3
                properties: { max.partition.fetch.bytes: 1024, client.id: my-client }
                keyDeserializer: int
                valueDeserializer: string
                flatten: true
                monitoring: { events: false }
            """
        )

        assertThat(step.configuration).all {
            transform { it.bootstrap }.isEqualTo("host-1:9092,host-2:9092")
            transform { it.topics }.containsExactly("orders", "payments")
            transform { it.topicsPattern }.isNull()
            transform { it.groupId }.isEqualTo("my-group")
            transform { it.offsetReset }.isEqualTo(OffsetResetStrategy.EARLIEST)
            transform { it.pollTimeout }.isEqualTo(Duration.ofMillis(100))
            transform { it.maxPolledRecords }.isEqualTo(50)
            transform { it.concurrency }.isEqualTo(3)
            transform { it.properties }
                .isEqualTo(mutableMapOf<String, Any>("max.partition.fetch.bytes" to "1024", "client.id" to "my-client"))
            transform { it.keyDeserializer }.isInstanceOf(IntegerDeserializer::class)
            transform { it.valueDeserializer }.isInstanceOf(StringDeserializer::class)
            transform { it.flattenOutput }.isTrue()
        }
        assertThat(step.monitoringConfig).isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
    }

    @Test
    fun `should bind a consumer of batches with a pattern of topics and the defaults of the DSL`() {
        val step = bind(
            """
            - kafka.consume:
                topicsPattern: "orders-.*"
                groupId: my-group
            """
        )

        assertThat(step.configuration).all {
            transform { it.bootstrap }.isEqualTo("localhost:9092")
            transform { it.topics }.isEmpty()
            transform { it.topicsPattern?.pattern() }.isEqualTo("orders-.*")
            transform { it.offsetReset }.isEqualTo(OffsetResetStrategy.LATEST)
            transform { it.pollTimeout }.isEqualTo(Duration.ofSeconds(1))
            transform { it.maxPolledRecords }.isEqualTo(500)
            transform { it.concurrency }.isEqualTo(1)
            transform { it.keyDeserializer }.isInstanceOf(ByteArrayDeserializer::class)
            transform { it.valueDeserializer }.isInstanceOf(ByteArrayDeserializer::class)
            transform { it.flattenOutput }.isFalse()
        }
        assertThat(step.monitoringConfig).isEqualTo(StepMonitoringConfiguration(events = true, meters = true))
    }

    @Test
    fun `should create the deserializers from their aliases or class names`() {
        val step = bind(
            """
            - kafka.consume:
                topics: [ orders ]
                groupId: my-group
                keyDeserializer: org.apache.kafka.common.serialization.UUIDDeserializer
                valueDeserializer: json
            """
        )

        assertThat(step.configuration).all {
            transform { it.keyDeserializer }.isInstanceOf(UUIDDeserializer::class)
            transform { it.valueDeserializer }.isInstanceOf(JsonSerdes::class).transform {
                it.deserialize("orders", """{"quantity":2}""".toByteArray())
            }.isEqualTo(mapOf("quantity" to 2))
        }
    }

    @Test
    fun `should apply the defaults of the scenario before the options of the consumer`() {
        val step = assembler.assemble(
            scenario = "defaults: { kafka: { bootstrap: 'kafka:9093', properties: { client.id: default }, " +
                    "monitoring: { meters: false } } }",
            load = """
            - kafka.consume:
                topics: [ orders ]
                groupId: my-group
                properties: { group.instance.id: instance }
                keyDeserializer: long
            """.trimIndent()
        ).rootSteps.single() as KafkaConsumerStepSpecification<*, *>

        assertThat(step).all {
            prop(KafkaConsumerStepSpecification<*, *>::configuration).all {
                transform { it.bootstrap }.isEqualTo("kafka:9093")
                transform { it.properties }
                    .isEqualTo(mutableMapOf<String, Any>("client.id" to "default", "group.instance.id" to "instance"))
                transform { it.keyDeserializer }.isNotNull().isInstanceOf(LongDeserializer::class)
            }
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
    }

    @Test
    fun `should bind a producer with all its options and a literal list of records`() = runTest {
        val step = bindProducer(
            """
            - kafka.produce:
                bootstrap: "host-1:9092"
                clientName: my-producer
                properties: { linger.ms: 50 }
                keySerializer: string
                valueSerializer: json
                records:
                  - topic: "orders-{{ input.region }}"
                    partition: "{{ input.partition }}"
                    key: "{{ input.id }}"
                    value: { id: "{{ input.id }}", minion: "{{ context.minionId }}" }
                    headers: { source: yaml, minion: "{{ context.minionId }}" }
                  - { topic: audit, value: "Order {{ input.id }}" }
                monitoring: { meters: false }
            """
        )

        assertThat(step.configuration).all {
            transform { it.bootstrap }.isEqualTo("host-1:9092")
            transform { it.clientName }.isEqualTo("my-producer")
            transform { it.properties }.isEqualTo(mutableMapOf<String, Any>("linger.ms" to "50"))
            transform { it.keySerializer.serialize("orders", 12L) }.isEqualTo("12".toByteArray())
            transform { it.valueSerializer.serialize("orders", mapOf("id" to 12L)) }.isEqualTo("""{"id":12}""".toByteArray())
        }
        assertThat(step.monitoringConfig).isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        val records = step.configuration.recordsFactory(context, mapOf("region" to "eu", "partition" to 1L, "id" to 12L))
        assertThat(records).hasSize(2)
        assertThat(records[0]).all {
            transform { it.topic }.isEqualTo("orders-eu")
            transform { it.partition }.isEqualTo(1)
            transform { it.key }.isEqualTo(12L)
            transform { it.value }.isEqualTo(mapOf("id" to 12L, "minion" to "minion-1"))
            transform { it.headers.mapValues { (_, value) -> String(value) } }
                .isEqualTo(mapOf("source" to "yaml", "minion" to "minion-1"))
        }
        assertThat(records[1]).all {
            transform { it.topic }.isEqualTo("audit")
            transform { it.partition }.isNull()
            transform { it.key }.isNull()
            transform { it.value }.isEqualTo("Order 12")
            transform { it.headers }.isEmpty()
        }
    }

    @Test
    fun `should bind a producer creating a record for each item with the defaults of the DSL`() = runTest {
        val step = bindProducer(
            """
            - kafka.produce:
                keySerializer: int
                forEach: input.orders
                as: order
                record: { topic: orders, key: "{{ order.id }}", value: "Order {{ order.id }}" }
            """
        )

        assertThat(step.configuration).all {
            transform { it.bootstrap }.isEqualTo("localhost:9092")
            transform { it.clientName }.isEqualTo("")
            transform { it.keySerializer.serialize("orders", 7L) }.isEqualTo(Serdes.Integer().serializer().serialize("orders", 7))
            transform { it.valueSerializer.serialize("orders", "Order 7") }.isEqualTo("Order 7".toByteArray())
            transform { it.valueSerializer.serialize("orders", null) }.isNull()
        }
        assertThat(step.monitoringConfig).isEqualTo(StepMonitoringConfiguration(events = true, meters = true))
        val records = step.configuration.recordsFactory(context, mapOf("orders" to listOf(mapOf("id" to 7L), mapOf("id" to 8L))))
        assertThat(records.map { Triple(it.topic, it.key, it.value) })
            .containsExactly(Triple("orders", 7L, "Order 7"), Triple("orders", 8L, "Order 8"))
    }

    @Test
    fun `should create the serializers from their aliases or class names`() {
        val step = bindProducer(
            """
            - kafka.produce:
                keySerializer: org.apache.kafka.common.serialization.UUIDSerializer
                valueSerializer: double
                records: [ { topic: orders, value: "1.5" } ]
            """
        )

        assertThat(step.configuration).all {
            transform { it.keySerializer }.isInstanceOf(UUIDSerializer::class)
            transform { it.valueSerializer.serialize("orders", "1.5") }
                .isEqualTo(Serdes.Double().serializer().serialize("orders", 1.5))
        }
    }

    @Test
    fun `should apply the defaults of the scenario before the options of the producer`() {
        val step = assembler.assemble(
            scenario = "defaults: { kafka: { bootstrap: 'kafka:9093', properties: { client.id: default }, " +
                    "monitoring: { events: false } } }",
            load = """
            $RETURNS
            - kafka.produce:
                properties: { acks: all }
                records: [ { topic: orders, value: "{{ input }}" } ]
            """.trimIndent()
        ).rootSteps.single().nextSteps.single() as KafkaProducerStepSpecificationImpl<*, *, *>

        assertThat(step.configuration).all {
            transform { it.bootstrap }.isEqualTo("kafka:9093")
            transform { it.properties }.isEqualTo(mutableMapOf<String, Any>("client.id" to "default", "acks" to "all"))
        }
        assertThat(step.monitoringConfig).isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    @Suppress("UNCHECKED_CAST")
    private fun bindProducer(load: String) = assembler.assemble(load = "$RETURNS\n${load.trimIndent()}")
        .rootSteps.single().nextSteps.single() as KafkaProducerStepSpecificationImpl<Any?, Any?, Any?>

    private fun bind(load: String) =
        assembler.assemble(load = load.trimIndent()).rootSteps.single() as KafkaConsumerStepSpecification<*, *>

    companion object {

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler()
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        private const val RETURNS = "- returns: \"1\""

        private const val PRODUCE = "$RETURNS\n- kafka.produce:\n"

        private const val CONSUME = "- kafka.consume:\n    groupId: my-group\n"

        private const val CONSUME_TOPICS = "$CONSUME    topics: [ orders ]\n"

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(
                "$CONSUME    topics: [ orders ]\n    topicsPattern: orders", "6:5: Exactly one of topics, topicsPattern is expected"
            ),
            Arguments.of(CONSUME, "6:5: Exactly one of topics, topicsPattern is expected"),
            Arguments.of("$CONSUME    topics: []", "7:13: At least one topic is expected"),
            Arguments.of("$CONSUME    topicsPattern: \"orders-(\"", "7:20: The pattern 'orders-(' is not a valid regular expression"),
            Arguments.of(
                "$CONSUME_TOPICS    keyDeserializer: avro",
                "8:22: The Kafka deserializer 'avro' is unknown, expected: bytes, string, int, long, short, float, double, uuid, json"
            ),
            Arguments.of(
                "$CONSUME_TOPICS    valueDeserializer: java.lang.String",
                "8:24: The class 'java.lang.String' does not implement org.apache.kafka.common.serialization.Deserializer"
            ),
            Arguments.of(
                "$CONSUME_TOPICS    valueDeserializer: com.acme.Unknown",
                "8:24: The class 'com.acme.Unknown' is not found"
            ),
            Arguments.of("$CONSUME_TOPICS    maxPolledRecords: 0", "8:23: The value of 'maxPolledRecords' should be at least 1"),
            Arguments.of("$CONSUME_TOPICS    concurrency: 0", "8:18: The value of 'concurrency' should be at least 1"),
            Arguments.of("$CONSUME_TOPICS    pollTimeout: -1s", "8:18: The duration 'pollTimeout' should not be negative"),
            Arguments.of("- kafka.consume:\n    topics: [ orders ]", "6:5: The property 'groupId' is missing"),
            Arguments.of(
                "$PRODUCE    keySerializer: avro\n    records: [ { topic: orders, value: v } ]",
                "7:20: The Kafka serializer 'avro' is unknown, expected: bytes, string, int, long, short, float, double, uuid, json"
            ),
            Arguments.of(
                "$PRODUCE    valueSerializer: java.lang.String\n    records: [ { topic: orders, value: v } ]",
                "7:22: The class 'java.lang.String' does not implement org.apache.kafka.common.serialization.Serializer"
            ),
            Arguments.of("$PRODUCE    clientName: producer", "7:5: One of the properties records, forEach is expected"),
            Arguments.of("$PRODUCE    records: [ { value: v } ]", "7:16: The property 'topic' is missing")
        )
    }
}
