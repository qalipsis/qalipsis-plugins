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

import assertk.all
import assertk.assertThat
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isSameAs
import assertk.assertions.isTrue
import com.ibm.mq.jms.MQConnectionFactory
import com.ibm.msg.client.wmq.WMQConstants
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.jms.consumer.JmsConsumerStepSpecification
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import javax.jms.Connection
import javax.jms.ConnectionFactory
import javax.jms.Session

/**
 * Verifies the creation of the connection factories of the vendors, in particular the ones without test container.
 */
internal class JmsConnectionProvidersTest {

    @Test
    fun `should create the connection factory of IBM MQ with all its settings`() {
        val step = assembler.assemble(
            load = """
            - jms.consume:
                connection:
                  provider: ibmmq
                  host: mq.local
                  port: 1415
                  queueManager: QM1
                  channel: DEV.APP.SVRCONN
                  transportType: client
                  sslCipherSuite: TLS_RSA_WITH_AES_128_CBC_SHA256
                  username: app
                  password: "{{ secret('mq.password') }}"
                  options: { XMSC_WMQ_APPNAME: qalipsis }
                queues: [ DEV.QUEUE.1 ]
            """.trimIndent()
        ).rootSteps.single() as JmsConsumerStepSpecification<*>

        assertThat(JmsBindersTest.connectorOf(step.configuration.queueConnectionFactory).factory)
            .isInstanceOf<MQConnectionFactory>().all {
                transform { it.hostName to it.port }.isEqualTo("mq.local" to 1415)
                transform { it.queueManager to it.channel }.isEqualTo("QM1" to "DEV.APP.SVRCONN")
                transform { it.transportType }.isEqualTo(WMQConstants.WMQ_CM_CLIENT)
                transform { it.sslCipherSuite }.isEqualTo("TLS_RSA_WITH_AES_128_CBC_SHA256")
                transform { it.getStringProperty(WMQConstants.USERID) }.isEqualTo("app")
                transform { it.getStringProperty(WMQConstants.PASSWORD) }.isEqualTo(SECRET)
                transform { it.getBooleanProperty(WMQConstants.USER_AUTHENTICATION_MQCSP) }.isTrue()
                transform { it.getStringProperty(WMQConstants.WMQ_APPLICATIONNAME) }.isEqualTo("qalipsis")
            }
    }

    @Test
    fun `should create the connection factory of IBM MQ in bindings mode with the defaults`() {
        val factory = IbmMqProvider().create(JmsConnectionSettings(transportType = "BINDINGS")) as MQConnectionFactory

        assertThat(factory).all {
            transform { it.hostName to it.port }.isEqualTo("localhost" to 1414)
            transform { it.transportType }.isEqualTo(WMQConstants.WMQ_CM_BINDINGS)
        }
    }

    @Test
    fun `should refuse a provider whose library is missing`() {
        mockkObject(JmsProvider.ARTEMIS)
        try {
            every { JmsProvider.ARTEMIS.isAvailable } returns false

            val exception = assertThrows<DescriptorException> {
                assembler.assemble(load = "- jms.consume:\n    queues: [ q ]\n    connection: { provider: artemis }")
            }

            assertThat(exception.message).isEqualTo(
                "test.yaml:7:29: The provider 'artemis' requires the library org.apache.activemq:artemis-jms-client in the classpath"
            )
        } finally {
            unmockkObject(JmsProvider.ARTEMIS)
        }
    }

    @Test
    fun `should detect the presence of the library of a provider`() {
        val missing = JmsProvider("missing", "org.missing:client", "org.missing.ConnectionFactory", emptySet()) {
            JmsConnectionFactoryProvider { mockk() }
        }

        assertThat(missing.isAvailable).isFalse()
        assertThat(JmsProvider.ALL.values.all { it.isAvailable }).isTrue()
    }

    @Test
    fun `should append the options to the URL and hide the secrets`() {
        val settings = JmsConnectionSettings(
            url = "failover:(tcp://a:61616,tcp://b:61616)?randomize=false", password = "pass",
            options = mapOf("jms.clientIDPrefix" to "qali psis", "token" to "abc")
        )

        assertThat(settings.urlWithOptions("tcp://localhost:61616"))
            .isEqualTo("failover:(tcp://a:61616,tcp://b:61616)?randomize=false&jms.clientIDPrefix=qali+psis&token=abc")
        assertThat(JmsConnectionSettings(options = mapOf("a" to "1")).urlWithOptions("amqp://localhost:5672"))
            .isEqualTo("amqp://localhost:5672?a=1")
        assertThat(settings.toString()).all {
            doesNotContain("pass,")
            doesNotContain("abc")
        }
    }

    @Test
    fun `should set the client ID on the connections of the steps and adapt the connections to the legacy interfaces`() {
        val connection = mockk<Connection>(relaxed = true)
        val session = mockk<Session>()
        every { connection.createSession(false, Session.AUTO_ACKNOWLEDGE) } returns session
        val factory = mockk<ConnectionFactory> { every { createConnection() } returns connection }
        val connector = JmsConnector(JmsProvider.IBM_MQ, factory, "client-1")

        val queueConnection = connector.queueConnection()
        val topicConnection = connector.topicConnection()

        assertThat(queueConnection.createSession(false, Session.AUTO_ACKNOWLEDGE)).isSameAs(session)
        assertThrows<UnsupportedOperationException> { queueConnection.createQueueSession(false, Session.AUTO_ACKNOWLEDGE) }
        topicConnection.start()
        verify(exactly = 2) { connection.clientID = "client-1" }
        verify { connection.start() }
        connector.anonymousConnection()
        verify(exactly = 2) { connection.clientID = any() }
    }

    companion object {

        private const val SECRET = "the-secret"

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler("qalipsis.secrets.mq.password" to SECRET)
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }
    }
}
