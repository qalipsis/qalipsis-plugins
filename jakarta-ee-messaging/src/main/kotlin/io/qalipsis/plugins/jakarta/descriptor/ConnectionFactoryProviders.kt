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

package io.qalipsis.plugins.jakarta.descriptor

import com.ibm.mq.jakarta.jms.MQConnectionFactory
import com.ibm.msg.client.jakarta.wmq.common.CommonConstants
import jakarta.jms.ConnectionFactory
import org.apache.qpid.jms.JmsConnectionFactory
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sqs.SqsClient
import java.net.URI
import java.net.URLEncoder
import org.apache.activemq.ActiveMQConnectionFactory as ActiveMqClassicConnectionFactory
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory as ArtemisConnectionFactory

/**
 * Settings of a connection declared in a scenario, that the [ConnectionFactoryProvider]s use to create the
 * [ConnectionFactory] of their broker. Each provider only reads the settings it declares in
 * [ConnectionFactoryProvider.properties].
 *
 * @property url URL of the broker, completed with the [options] as query parameters
 * @property options options of the client of the broker, by name
 */
internal data class ConnectionSettings(
    val url: String? = null,
    val options: Map<String, String> = emptyMap(),
    val queueManager: String? = null,
    val channel: String? = null,
    val host: String? = null,
    val port: Int? = null,
    val transportType: IbmMqTransportType? = null,
    val sslCipherSuite: String? = null,
    val region: String? = null,
    val endpoint: String? = null,
    val accessKeyId: String? = null,
    val secretAccessKey: String? = null
) {

    /**
     * Returns the [url], or [default] when absent, with the [options] appended as query parameters.
     */
    fun urlWithOptions(default: String): String {
        val base = url ?: default
        return if (options.isEmpty()) {
            base
        } else {
            base + (if ('?' in base) "&" else "?") + options.entries.joinToString("&") { (name, value) ->
                "${URLEncoder.encode(name, Charsets.UTF_8)}=${URLEncoder.encode(value, Charsets.UTF_8)}"
            }
        }
    }

    override fun toString() = "ConnectionSettings(url=$url, options=${options.keys}, queueManager=$queueManager, " +
            "channel=$channel, host=$host, port=$port, transportType=$transportType, region=$region, endpoint=$endpoint)"
}

/**
 * Modes of connection to IBM MQ.
 */
internal enum class IbmMqTransportType {
    CLIENT,
    BINDINGS,
    BINDINGS_THEN_CLIENT
}

/**
 * Creator of the [ConnectionFactory] of a broker, from its optional client library.
 *
 * The client library is not a dependency of the plugin: the classes of the library are only used inside the
 * implementations, in a nested object loaded when the factory is created, so that a missing library only affects
 * its own provider.
 */
internal interface ConnectionFactoryProvider {

    /**
     * Value of the property `provider` of the connection.
     */
    val name: String

    /**
     * Maven coordinates (`group:artifact`) of the client library.
     */
    val dependency: String

    /**
     * Qualified name of a class of the client library, to verify whether the library can be loaded.
     */
    val probe: String

    /**
     * Properties of the connection that the provider uses, in addition to `provider` and `clientId`.
     */
    val properties: Set<String>

    /**
     * Names of the options accepted by the provider, or `null` when any option is accepted.
     */
    val supportedOptions: Set<String>? get() = null

    /**
     * Whether the broker supports topics, or only queues.
     */
    val supportsTopics: Boolean get() = true

    fun create(settings: ConnectionSettings): ConnectionFactory
}

/**
 * Returns why the client library of the provider cannot be used, or `null` when it can.
 */
internal fun ConnectionFactoryProvider.unavailability(): String? = try {
    Class.forName(probe, false, ConnectionFactoryProvider::class.java.classLoader)
    null
} catch (e: ClassNotFoundException) {
    "The provider '$name' requires the library $dependency, add it to the dependencies of the scenario"
} catch (e: LinkageError) {
    "The library $dependency of the provider '$name' cannot be loaded by this Java runtime: ${e.message}"
}

private val URL_BASED_PROPERTIES = setOf(URL, USERNAME, PASSWORD, OPTIONS)

/**
 * ActiveMQ Classic and Amazon MQ for ActiveMQ, with the OpenWire protocol. The client not supporting the asynchronous
 * sending, the messages are sent synchronously.
 */
internal object ActiveMqProvider : ConnectionFactoryProvider {

    const val DEFAULT_URL = "tcp://localhost:61616"

    override val name = "activemq"

    override val dependency = "org.apache.activemq:activemq-client-jakarta"

    override val probe = "org.apache.activemq.ActiveMQConnectionFactory"

    override val properties = URL_BASED_PROPERTIES

    override fun create(settings: ConnectionSettings) = Vendor.create(settings)

    private object Vendor {

        fun create(settings: ConnectionSettings): ConnectionFactory =
            ActiveMqClassicConnectionFactory(settings.urlWithOptions(DEFAULT_URL))
    }
}

/**
 * ActiveMQ Artemis and Red Hat AMQ Broker, with the Core protocol.
 */
internal object ArtemisProvider : ConnectionFactoryProvider {

    const val DEFAULT_URL = "tcp://localhost:61616"

    override val name = "artemis"

    override val dependency = "org.apache.activemq:artemis-jakarta-client"

    override val probe = "org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory"

    override val properties = URL_BASED_PROPERTIES

    override fun create(settings: ConnectionSettings) = Vendor.create(settings)

    private object Vendor {

        fun create(settings: ConnectionSettings): ConnectionFactory = ArtemisConnectionFactory(settings.urlWithOptions(DEFAULT_URL))
    }
}

/**
 * Brokers supporting AMQP 1.0, such as Azure Service Bus, Solace, RabbitMQ 4 or ActiveMQ Artemis, with Apache Qpid JMS.
 */
internal object AmqpProvider : ConnectionFactoryProvider {

    const val DEFAULT_URL = "amqp://localhost:5672"

    override val name = "amqp"

    override val dependency = "org.apache.qpid:qpid-jms-client"

    override val probe = "org.apache.qpid.jms.JmsConnectionFactory"

    override val properties = URL_BASED_PROPERTIES

    override fun create(settings: ConnectionSettings) = Vendor.create(settings)

    private object Vendor {

        fun create(settings: ConnectionSettings): ConnectionFactory = JmsConnectionFactory(settings.urlWithOptions(DEFAULT_URL))
    }
}

/**
 * IBM MQ, the options being set as properties of the connection factory, such as `XMSC_WMQ_CCDTURL`.
 */
internal object IbmMqProvider : ConnectionFactoryProvider {

    override val name = "ibmmq"

    override val dependency = "com.ibm.mq:com.ibm.mq.jakarta.client"

    override val probe = "com.ibm.mq.jakarta.jms.MQConnectionFactory"

    override val properties = setOf(USERNAME, PASSWORD, OPTIONS, QUEUE_MANAGER, CHANNEL, HOST, PORT, TRANSPORT_TYPE, SSL_CIPHER_SUITE)

    override fun create(settings: ConnectionSettings) = Vendor.create(settings)

    private object Vendor {

        fun create(settings: ConnectionSettings): ConnectionFactory = MQConnectionFactory().apply {
            settings.host?.let { hostName = it }
            settings.port?.let { port = it }
            settings.queueManager?.let { queueManager = it }
            settings.channel?.let { channel = it }
            settings.transportType?.let { transportType = mode(it) }
            settings.sslCipherSuite?.let { sslCipherSuite = it }
            settings.options.forEach { (name, value) -> setObjectProperty(name, value) }
        }

        private fun mode(type: IbmMqTransportType) = when (type) {
            IbmMqTransportType.CLIENT -> CommonConstants.WMQ_CM_CLIENT
            IbmMqTransportType.BINDINGS -> CommonConstants.WMQ_CM_BINDINGS
            IbmMqTransportType.BINDINGS_THEN_CLIENT -> CommonConstants.WMQ_CM_BINDINGS_THEN_CLIENT
        }
    }
}

/**
 * Amazon SQS, which only supports queues. Without `accessKeyId`, the default credentials of the AWS SDK are used.
 * The client not supporting the asynchronous sending, the messages are sent synchronously.
 */
internal object SqsProvider : ConnectionFactoryProvider {

    const val PREFETCH_OPTION = "numberOfMessagesToPrefetch"

    override val name = "sqs"

    override val dependency = "com.amazonaws:amazon-sqs-java-messaging-lib"

    override val probe = "com.amazon.sqs.javamessaging.SQSConnectionFactory"

    override val properties = setOf(OPTIONS, REGION, ENDPOINT, ACCESS_KEY_ID, SECRET_ACCESS_KEY)

    override val supportedOptions = setOf(PREFETCH_OPTION)

    override val supportsTopics = false

    override fun create(settings: ConnectionSettings) = Vendor.create(settings)

    /**
     * The classes of the library are not imported, because the Java stubs of the annotation processing would import
     * them, and the library is compiled for Java 17.
     */
    private object Vendor {

        fun create(settings: ConnectionSettings): ConnectionFactory {
            val client = SqsClient.builder().apply {
                settings.region?.let { region(Region.of(it)) }
                settings.endpoint?.let { endpointOverride(URI.create(it)) }
                settings.accessKeyId?.let {
                    credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(it, settings.secretAccessKey)))
                }
            }
            val configuration = com.amazon.sqs.javamessaging.ProviderConfiguration().apply {
                settings.options[PREFETCH_OPTION]?.let { numberOfMessagesToPrefetch = it.toInt() }
            }
            return com.amazon.sqs.javamessaging.SQSConnectionFactory(configuration, client)
        }
    }
}

/**
 * Providers of [ConnectionFactory] by name.
 */
internal val CONNECTION_FACTORY_PROVIDERS: Map<String, ConnectionFactoryProvider> =
    listOf(ActiveMqProvider, ArtemisProvider, IbmMqProvider, AmqpProvider, SqsProvider).associateBy { it.name }
