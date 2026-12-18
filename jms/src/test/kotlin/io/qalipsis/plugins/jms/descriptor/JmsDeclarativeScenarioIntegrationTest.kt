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

package io.qalipsis.plugins.jms.descriptor

import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import com.fasterxml.jackson.databind.ObjectMapper
import io.qalipsis.plugins.jms.Constants
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sqs.SqsClient
import java.net.URI
import java.time.Duration
import javax.jms.BytesMessage
import javax.jms.ConnectionFactory
import javax.jms.Message
import javax.jms.Session
import javax.jms.TextMessage
import kotlin.math.pow
import org.apache.activemq.ActiveMQConnectionFactory as ActiveMqClassicConnectionFactory
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory as ArtemisConnectionFactory

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of the plugin and to the
 * integration test of the producer, with each provider having a test container: ActiveMQ Classic, ActiveMQ Artemis
 * (with its Core protocol and with AMQP 1.0) and Amazon SQS (LocalStack).
 */
@Testcontainers
internal class JmsDeclarativeScenarioIntegrationTest {

    private val activeMqFactory get() = ActiveMqClassicConnectionFactory(activeMqUrl())

    /**
     * Factory of the connections to Artemis with its Core protocol, also used to verify the scenarios using AMQP 1.0.
     */
    private val artemisFactory get() = ArtemisConnectionFactory(artemisUrl(), USER, PASSWORD)

    @Test
    @Timeout(60)
    fun `should run the activemq consumer scenario joining two queues`() {
        send(activeMqFactory, "queue-1", user("10", "alex"), user("20", "bob"))
        send(activeMqFactory, "queue-2", user("10", "charly"), user("20", "david"))

        assertThat(run("yaml-consumer-jms")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the activemq consumer scenario with the string deserializer`() {
        send(activeMqFactory, "queue-3", "jms", "jms2")

        assertThat(run("yaml-consumer-jms-string-deserializer")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should fail when the verification of the messages consumed from activemq fails`() {
        send(activeMqFactory, "queue-3", "jms", "unexpected")

        assertThat(run("yaml-consumer-jms-string-deserializer")).isNotEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the activemq producer scenario with a literal list of records`() {
        assertThat(run("yaml-producer-jms")).isEqualTo(0)

        assertThat(receive(activeMqFactory, "queue-producer", 2)).containsOnly("text-2", "bytes-2")
    }

    @Test
    @Timeout(60)
    fun `should run the activemq producer scenario creating a record for each item, with the defaults`() {
        assertThat(run("yaml-producer-jms-for-each")).isEqualTo(0)

        assertThat(receive(activeMqFactory, "queue-for-each", 3).map { JSON.readTree(it)["id"].asLong() }).containsOnly(1L, 2L, 3L)
    }

    @Test
    @Timeout(60)
    fun `should fail when the verification of the records produced to activemq fails`() {
        assertThat(run("yaml-producer-jms-for-each", "jms.expected.count=4")).isNotEqualTo(0)

        receive(activeMqFactory, "queue-for-each", 3)
    }
    @Test
    @Timeout(60)
    fun `should run the artemis consumer scenario with the defaults of the scenario`() {
        send(artemisFactory, "artemis-queue", user("10", "alex"), user("20", "bob"))

        assertThat(run("yaml-consumer-jms-artemis")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the artemis producer scenario sending to a topic`() {
        artemisFactory.createConnection().use { connection ->
            val session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE)
            val subscriber = session.createConsumer(session.createTopic("artemis-topic"))
            connection.start()

            assertThat(run("yaml-producer-jms-artemis")).isEqualTo(0)

            assertThat(List(2) { text(subscriber.receive(RECEPTION_TIMEOUT)) }).containsOnly("text-1", "text-2")
        }
    }
    @Test
    @Timeout(60)
    fun `should run the amqp consumer scenario`() {
        send(artemisFactory, "amqp-queue", "amqp-1", "amqp-2")

        assertThat(run("yaml-consumer-jms-amqp")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the amqp producer scenario`() {
        assertThat(run("yaml-producer-jms-amqp")).isEqualTo(0)

        assertThat(receive(artemisFactory, "amqp-producer", 3)).containsOnly("amqp-1", "amqp-2", "amqp-3")
    }
    @Test
    @Timeout(60)
    fun `should run the sqs consumer scenario`() {
        sqs { client ->
            val queueUrl = client.createQueue { it.queueName("sqs-queue") }.queueUrl()
            listOf("sqs-1", "sqs-2").forEach { body -> client.sendMessage { it.queueUrl(queueUrl).messageBody(body) } }
        }

        assertThat(run("yaml-consumer-jms-sqs")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the sqs producer scenario`() {
        val queueUrl = sqs { client -> client.createQueue { it.queueName("sqs-producer") }.queueUrl() }

        assertThat(run("yaml-producer-jms-sqs")).isEqualTo(0)

        val bodies = sqs { client ->
            generateSequence {
                client.receiveMessage { it.queueUrl(queueUrl).maxNumberOfMessages(10).waitTimeSeconds(1) }.messages()
                    .takeIf { it.isNotEmpty() }
            }.flatten().map { it.body() }.toList()
        }
        assertThat(bodies).containsOnly("sqs-1", "sqs-2", "sqs-3")
    }

    private fun <T> sqs(block: (SqsClient) -> T): T = SqsClient.builder()
        .region(Region.US_EAST_1)
        .endpointOverride(URI.create(sqsEndpoint()))
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(SQS_KEY, SQS_KEY)))
        .build().use(block)

    private fun user(id: String, name: String) = JSON.writeValueAsString(mapOf("id" to id, "name" to name))

    /**
     * Sends the [messages] as bytes messages, as JmsScenarioIntegrationTest does.
     */
    private fun send(factory: ConnectionFactory, queue: String, vararg messages: String) {
        factory.createConnection().use { connection ->
            val session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE)
            val producer = session.createProducer(session.createQueue(queue))
            messages.forEach { producer.send(session.createBytesMessage().apply { writeBytes(it.toByteArray()) }) }
        }
    }

    /**
     * Receives [count] messages of the [queue], as texts.
     */
    private fun receive(factory: ConnectionFactory, queue: String, count: Int): List<String> =
        factory.createConnection().use { connection ->
            val session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE)
            val consumer = session.createConsumer(session.createQueue(queue))
            connection.start()
            List(count) { text(consumer.receive(RECEPTION_TIMEOUT)) }
        }

    private fun text(message: Message?): String = when (message) {
        is TextMessage -> message.text
        is BytesMessage -> ByteArray(message.bodyLength.toInt()).also { message.readBytes(it) }.decodeToString()
        else -> throw IllegalStateException("Unexpected message $message")
    }

    /**
     * Runs the [scenario], with the configuration of all the scenarios of the folder, which is verified even when they are
     * not executed.
     */
    private fun run(scenario: String, vararg configuration: String) = QalipsisTestRunner.withScenarios(scenario)
        .withEnvironments("scenario")
        .withConfiguration(
            "activemq.url=${activeMqUrl()}",
            "artemis.url=${artemisUrl()}",
            "qalipsis.secrets.artemis.password=$PASSWORD",
            "amqp.url=amqp://${artemis.host}:${artemis.getMappedPort(AMQP_PORT)}",
            "amqp.password=$PASSWORD",
            "sqs.endpoint=${sqsEndpoint()}",
            "qalipsis.secrets.sqs.secret-key=$SQS_KEY",
            *configuration
        )
        .execute()

    companion object {

        private const val OPENWIRE_PORT = 61616

        private const val CORE_PORT = 61616

        private const val AMQP_PORT = 5672

        private const val SQS_PORT = 4566

        private const val USER = "the-user"

        private const val PASSWORD = "the-password"

        private const val SQS_KEY = "test"

        private const val RECEPTION_TIMEOUT = 10_000L

        private val JSON = ObjectMapper()

        private fun activeMqUrl() = "tcp://${activeMq.host}:${activeMq.getMappedPort(OPENWIRE_PORT)}"

        private fun artemisUrl() = "tcp://${artemis.host}:${artemis.getMappedPort(CORE_PORT)}"

        private fun sqsEndpoint() = "http://${localStack.host}:${localStack.getMappedPort(SQS_PORT)}"

        @Container
        @JvmStatic
        private val activeMq = GenericContainer<Nothing>(Constants.DOCKER_IMAGE).apply {
            withExposedPorts(OPENWIRE_PORT)
            withCreateContainerCmdModifier { it.hostConfig!!.withMemory(256 * 1024.0.pow(2).toLong()).withCpuCount(1) }
        }

        @Container
        @JvmStatic
        private val artemis = GenericContainer<Nothing>(Constants.ARTEMIS_DOCKER_IMAGE).apply {
            withExposedPorts(CORE_PORT, AMQP_PORT)
            withEnv("ARTEMIS_USER", USER)
            withEnv("ARTEMIS_PASSWORD", PASSWORD)
            waitingFor(Wait.forLogMessage(".*AMQ221007.*", 1).withStartupTimeout(Duration.ofMinutes(2)))
            withCreateContainerCmdModifier { it.hostConfig!!.withMemory(512 * 1024.0.pow(2).toLong()).withCpuCount(1) }
        }

        @Container
        @JvmStatic
        private val localStack = GenericContainer<Nothing>(Constants.LOCALSTACK_DOCKER_IMAGE).apply {
            withExposedPorts(SQS_PORT)
            withEnv("SERVICES", "sqs")
            waitingFor(Wait.forLogMessage(".*Ready\\..*", 1).withStartupTimeout(Duration.ofMinutes(2)))
        }
    }
}
