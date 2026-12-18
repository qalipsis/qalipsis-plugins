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

import com.amazon.sqs.javamessaging.ProviderConfiguration
import com.amazon.sqs.javamessaging.SQSConnectionFactory
import com.ibm.mq.jms.MQConnectionFactory
import com.ibm.msg.client.wmq.WMQConstants
import org.apache.qpid.jms.JmsConnectionFactory
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sqs.SqsClient
import java.net.URI
import java.net.URLEncoder
import javax.jms.ConnectionFactory
import org.apache.activemq.ActiveMQConnectionFactory as ActiveMqClassicConnectionFactory
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory as ArtemisConnectionFactory

/**
 * Settings of the connection to a broker, as declared in a scenario. Each provider only reads the ones it supports.
 *
 * @property options options specific to the client library of the provider
 */
internal data class JmsConnectionSettings(
    val url: String? = null,
    val username: String? = null,
    val password: String? = null,
    val host: String? = null,
    val port: Int? = null,
    val queueManager: String? = null,
    val channel: String? = null,
    val transportType: String? = null,
    val sslCipherSuite: String? = null,
    val region: String? = null,
    val endpoint: String? = null,
    val options: Map<String, String> = emptyMap()
) {

    /**
     * Returns [url], or [default] when absent, with the [options] appended as query parameters.
     */
    fun urlWithOptions(default: String): String {
        val base = url ?: default
        return if (options.isEmpty()) base else base + (if ('?' in base) "&" else "?") +
                options.entries.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, Charsets.UTF_8)}" }
    }

    /**
     * Hides the password and the values of the options, which can be secrets.
     */
    override fun toString() = "JmsConnectionSettings(url=$url, username=$username, password=${password?.let { "***" }}, " +
            "host=$host, port=$port, queueManager=$queueManager, channel=$channel, transportType=$transportType, " +
            "sslCipherSuite=$sslCipherSuite, region=$region, endpoint=$endpoint, options=${options.keys})"
}

/**
 * Creates the [ConnectionFactory] of a vendor. Each implementation is the only class referring to the client library
 * of its vendor, so that the absence of a library does not prevent the others from being used.
 */
internal fun interface JmsConnectionFactoryProvider {

    fun create(settings: JmsConnectionSettings): ConnectionFactory
}

/**
 * Broker family supported by the declarative scenarios, the [implementation] being only loaded when the client library
 * of the vendor is in the classpath.
 *
 * @property name value of the property `provider` of a connection
 * @property dependency coordinates of the client library to add to the classpath
 * @property markerClass class of the client library, whose presence proves that the library is available
 * @property properties properties of the connection supported by the provider, in addition to the common ones
 * @property supportsTopics whether the broker supports the topics, in addition to the queues
 */
internal class JmsProvider(
    val name: String,
    val dependency: String,
    private val markerClass: String,
    val properties: Set<String>,
    val supportsTopics: Boolean = true,
    private val implementation: () -> JmsConnectionFactoryProvider
) {

    val isAvailable: Boolean
        get() = runCatching { Class.forName(markerClass, false, JmsProvider::class.java.classLoader) }.isSuccess

    fun create(settings: JmsConnectionSettings): ConnectionFactory = implementation().create(settings)

    companion object {

        private val URL_PROPERTIES = setOf(URL)

        val ACTIVEMQ = JmsProvider(
            "activemq", "org.apache.activemq:activemq-client", "org.apache.activemq.ActiveMQConnectionFactory",
            URL_PROPERTIES
        ) { ActiveMqClassicProvider() }

        val ARTEMIS = JmsProvider(
            "artemis", "org.apache.activemq:artemis-jms-client",
            "org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory", URL_PROPERTIES
        ) { ArtemisProvider() }

        val IBM_MQ = JmsProvider(
            "ibmmq", "com.ibm.mq:com.ibm.mq.allclient", "com.ibm.mq.jms.MQConnectionFactory",
            setOf(HOST, PORT, QUEUE_MANAGER, CHANNEL, TRANSPORT_TYPE, SSL_CIPHER_SUITE)
        ) { IbmMqProvider() }

        val AMQP = JmsProvider(
            "amqp", "org.apache.qpid:qpid-jms-client", "org.apache.qpid.jms.JmsConnectionFactory", URL_PROPERTIES
        ) { AmqpProvider() }

        val SQS = JmsProvider(
            "sqs", "com.amazonaws:amazon-sqs-java-messaging-lib", "com.amazon.sqs.javamessaging.SQSConnectionFactory",
            setOf(REGION, ENDPOINT), supportsTopics = false
        ) { SqsProvider() }

        /**
         * All the providers, by name.
         */
        val ALL = listOf(ACTIVEMQ, ARTEMIS, IBM_MQ, AMQP, SQS).associateBy { it.name }
    }
}

/**
 * ActiveMQ Classic and Amazon MQ, with the OpenWire protocol.
 */
internal class ActiveMqClassicProvider : JmsConnectionFactoryProvider {

    override fun create(settings: JmsConnectionSettings): ConnectionFactory =
        ActiveMqClassicConnectionFactory(settings.urlWithOptions(DEFAULT_URL)).apply {
            settings.username?.let { userName = it }
            settings.password?.let { password = it }
        }

    private companion object {

        const val DEFAULT_URL = "tcp://localhost:61616"
    }
}

/**
 * ActiveMQ Artemis and Red Hat AMQ Broker, with the Core protocol.
 */
internal class ArtemisProvider : JmsConnectionFactoryProvider {

    override fun create(settings: JmsConnectionSettings): ConnectionFactory =
        ArtemisConnectionFactory(settings.urlWithOptions(DEFAULT_URL)).apply {
            settings.username?.let { user = it }
            settings.password?.let { password = it }
        }

    private companion object {

        const val DEFAULT_URL = "tcp://localhost:61616"
    }
}

/**
 * Any broker supporting AMQP 1.0, such as Azure Service Bus, Solace, RabbitMQ 4 or ActiveMQ Artemis, with Qpid JMS.
 */
internal class AmqpProvider : JmsConnectionFactoryProvider {

    override fun create(settings: JmsConnectionSettings): ConnectionFactory =
        JmsConnectionFactory(settings.urlWithOptions(DEFAULT_URL)).apply {
            settings.username?.let { username = it }
            settings.password?.let { password = it }
        }

    private companion object {

        const val DEFAULT_URL = "amqp://localhost:5672"
    }
}

/**
 * IBM MQ, with its client library for JMS. The options are properties of the connection factory, as defined in
 * [WMQConstants].
 */
internal class IbmMqProvider : JmsConnectionFactoryProvider {

    override fun create(settings: JmsConnectionSettings): ConnectionFactory = MQConnectionFactory().apply {
        hostName = settings.host ?: DEFAULT_HOST
        port = settings.port ?: DEFAULT_PORT
        settings.queueManager?.let { queueManager = it }
        settings.channel?.let { channel = it }
        transportType = transportType(settings.transportType ?: CLIENT)
        settings.sslCipherSuite?.let { sslCipherSuite = it }
        settings.username?.let {
            setStringProperty(WMQConstants.USERID, it)
            setBooleanProperty(WMQConstants.USER_AUTHENTICATION_MQCSP, true)
        }
        settings.password?.let { setStringProperty(WMQConstants.PASSWORD, it) }
        settings.options.forEach { (name, value) -> setStringProperty(name, value) }
    }

    private fun transportType(type: String) = when (type.lowercase()) {
        CLIENT -> WMQConstants.WMQ_CM_CLIENT
        BINDINGS -> WMQConstants.WMQ_CM_BINDINGS
        else -> throw IllegalArgumentException("The transport type '$type' is unknown, expected: $CLIENT, $BINDINGS")
    }

    private companion object {

        const val DEFAULT_HOST = "localhost"

        const val DEFAULT_PORT = 1414

        const val CLIENT = "client"

        const val BINDINGS = "bindings"
    }
}

/**
 * Amazon SQS, with the Amazon SQS Java Messaging Library. The [JmsConnectionSettings.username] is the access key ID
 * and the [JmsConnectionSettings.password] the secret access key; without them, the default credentials of the AWS SDK
 * are used.
 */
internal class SqsProvider : JmsConnectionFactoryProvider {

    override fun create(settings: JmsConnectionSettings): ConnectionFactory {
        settings.options.keys.firstOrNull { it != PREFETCH }?.let {
            throw IllegalArgumentException("The option '$it' is not supported, expected: $PREFETCH")
        }
        val configuration = ProviderConfiguration()
        settings.options[PREFETCH]?.let { configuration.numberOfMessagesToPrefetch = it.toInt() }
        val client = SqsClient.builder().apply {
            settings.region?.let { region(Region.of(it)) }
            settings.endpoint?.let { endpointOverride(URI.create(it)) }
            if (settings.username != null && settings.password != null) {
                credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(settings.username, settings.password)))
            }
        }
        return SQSConnectionFactory(configuration, client)
    }

    private companion object {

        const val PREFETCH = "numberOfMessagesToPrefetch"
    }
}
