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

import com.fasterxml.jackson.databind.JsonNode
import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.ExtensibleScenarioSpecification
import io.qalipsis.api.scenario.descriptor.AliasCategory
import io.qalipsis.api.scenario.descriptor.AliasProvider
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.ScalarNode
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.plugins.jakarta.JakartaDeserializer
import io.qalipsis.plugins.jakarta.deserializer.JakartaJsonDeserializer
import io.qalipsis.plugins.jakarta.deserializer.JakartaStringDeserializer
import jakarta.jms.BytesMessage
import jakarta.jms.Connection
import jakarta.jms.ConnectionFactory
import jakarta.jms.Message
import jakarta.jms.QueueConnection
import jakarta.jms.QueueConnectionFactory
import jakarta.jms.Session
import jakarta.jms.TextMessage
import jakarta.jms.TopicConnection
import jakarta.jms.TopicConnectionFactory

internal const val CONNECTION = "connection"
internal const val PROVIDER = "provider"
internal const val URL = "url"
internal const val USERNAME = "username"
internal const val PASSWORD = "password"
internal const val CLIENT_ID = "clientId"
internal const val OPTIONS = "options"
internal const val QUEUE_MANAGER = "queueManager"
internal const val CHANNEL = "channel"
internal const val HOST = "host"
internal const val PORT = "port"
internal const val TRANSPORT_TYPE = "transportType"
internal const val SSL_CIPHER_SUITE = "sslCipherSuite"
internal const val REGION = "region"
internal const val ENDPOINT = "endpoint"
internal const val ACCESS_KEY_ID = "accessKeyId"
internal const val SECRET_ACCESS_KEY = "secretAccessKey"
internal const val SESSION = "session"
internal const val TRANSACTED = "transacted"
internal const val ACKNOWLEDGE_MODE = "acknowledgeMode"

/**
 * Properties of the connection that all the providers accept.
 */
private val COMMON_CONNECTION_PROPERTIES = setOf(PROVIDER, CLIENT_ID)

/**
 * Written form of the values only accepted from secrets or configuration properties.
 */
private val SECRET_REFERENCE = Regex("""\{\{\s*(secret|config)\(\s*(['"])[^'"]+\2\s*\)\s*}}""")

/**
 * Names of the options whose values are secret.
 */
private val SECRET_OPTION = Regex("password|secret|token|credential", RegexOption.IGNORE_CASE)

/**
 * Name of the extension of the scenario keeping the connection declared in its defaults.
 */
private const val DEFAULT_CONNECTION_EXTENSION = "jakarta.defaults.declared-connection"

/**
 * Connection declared in a scenario, creating the connections of the steps with the [factory] of its [provider].
 *
 * @property clientId identifier of the connections of the producers: the consumers set their own
 */
internal class DeclaredConnection(
    val provider: ConnectionFactoryProvider,
    val factory: ConnectionFactory,
    val username: String? = null,
    val password: String? = null,
    val clientId: String? = null
) {

    fun connection(): Connection = create().also { connection -> clientId?.let { connection.clientID = it } }

    /**
     * Creates a connection to consume queues. Some factories, such as the one of ActiveMQ Artemis, do not implement
     * [QueueConnectionFactory] but create connections implementing [QueueConnection].
     */
    fun queueConnection(): QueueConnection = (factory as? QueueConnectionFactory)?.let { queueFactory ->
        username?.let { queueFactory.createQueueConnection(it, password) } ?: queueFactory.createQueueConnection()
    } ?: create() as QueueConnection

    /**
     * Creates a connection to consume topics, see [queueConnection].
     */
    fun topicConnection(): TopicConnection = (factory as? TopicConnectionFactory)?.let { topicFactory ->
        username?.let { topicFactory.createTopicConnection(it, password) } ?: topicFactory.createTopicConnection()
    } ?: create() as TopicConnection

    private fun create(): Connection = username?.let { factory.createConnection(it, password) } ?: factory.createConnection()
}

/**
 * Modes of acknowledgement of the consumed messages by a non-transacted session.
 */
internal enum class AcknowledgeMode(val mode: Int) {
    AUTO_ACKNOWLEDGE(Session.AUTO_ACKNOWLEDGE),
    CLIENT_ACKNOWLEDGE(Session.CLIENT_ACKNOWLEDGE),
    DUPS_OK_ACKNOWLEDGE(Session.DUPS_OK_ACKNOWLEDGE)
}

internal fun PropertiesBuilder.connectionProperty() = obj(
    CONNECTION, "Connection to the broker, the client library of the provider being added to the scenario"
) {
    value(
        PROVIDER, String::class,
        "Client of the broker: ${CONNECTION_FACTORY_PROVIDERS.values.joinToString { "${it.name} (${it.dependency})" }}",
        required = true
    )
    value(URL, String::class, "URL of the broker for activemq, artemis and amqp, defaults to the local broker")
    value(USERNAME, String::class, "Name of the user, defaults to none")
    value(PASSWORD, String::class, "Password of the user, only as a secret or configuration property, defaults to none")
    value(CLIENT_ID, String::class, "Client identifier of the connections of the producers, defaults to the one of the provider")
    map(
        OPTIONS,
        "Options of the client: query parameters of the URL for activemq, artemis and amqp, properties of the factory " +
                "for ibmmq, numberOfMessagesToPrefetch for sqs. Secret options only as secrets or configuration properties"
    )
    value(QUEUE_MANAGER, String::class, "Queue manager of ibmmq")
    value(CHANNEL, String::class, "Channel of ibmmq")
    value(HOST, String::class, "Host of ibmmq, defaults to localhost")
    value(PORT, Int::class, "Port of ibmmq, defaults to 1414")
    value(
        TRANSPORT_TYPE, IbmMqTransportType::class,
        "Transport of ibmmq: CLIENT, BINDINGS or BINDINGS_THEN_CLIENT, defaults to the one of the client library"
    )
    value(SSL_CIPHER_SUITE, String::class, "TLS cipher suite of ibmmq, defaults to none")
    value(REGION, String::class, "AWS region of sqs, defaults to the region of the environment")
    value(ENDPOINT, String::class, "Endpoint of sqs, for example for LocalStack, defaults to the one of the region")
    value(ACCESS_KEY_ID, String::class, "AWS access key of sqs, defaults to the credentials of the environment")
    value(SECRET_ACCESS_KEY, String::class, "AWS secret key of sqs, only as a secret or configuration property")
}

internal fun PropertiesBuilder.sessionProperty() = obj(SESSION, "Session of the connection, defaults to a non-transacted session") {
    value(TRANSACTED, Boolean::class, "Whether the session is transacted, defaults to false")
    value(
        ACKNOWLEDGE_MODE, AcknowledgeMode::class,
        "Acknowledgement of a non-transacted session: AUTO_ACKNOWLEDGE, CLIENT_ACKNOWLEDGE or DUPS_OK_ACKNOWLEDGE, " +
                "defaults to AUTO_ACKNOWLEDGE"
    )
}

/**
 * Creates the connection declared in [node], verifying that its provider is available and that its secrets are not
 * written in the scenario.
 */
internal fun BindingContext.bindConnection(node: ObjectNode): DeclaredConnection {
    val provider = provider(node.required(PROVIDER))
    node.fields.keys.firstOrNull { it !in COMMON_CONNECTION_PROPERTIES && it !in provider.properties }?.let {
        throw node.errorOn(it, "The property '$it' is not used by the provider '${provider.name}'")
    }
    val settings = ConnectionSettings(
        url = value(node, URL),
        options = node[OPTIONS]?.let { options(it.asObject(), provider) }.orEmpty(),
        queueManager = value(node, QUEUE_MANAGER),
        channel = value(node, CHANNEL),
        host = value(node, HOST),
        port = atLeast(node, PORT, 1),
        transportType = value(node, TRANSPORT_TYPE),
        sslCipherSuite = value(node, SSL_CIPHER_SUITE),
        region = value(node, REGION),
        endpoint = value(node, ENDPOINT),
        accessKeyId = value(node, ACCESS_KEY_ID),
        secretAccessKey = node[SECRET_ACCESS_KEY]?.let { secret(it, SECRET_ACCESS_KEY) }
    )
    val factory = try {
        provider.create(settings)
    } catch (e: Exception) {
        throw node.error("The connection factory of the provider '${provider.name}' cannot be created: ${e.message}", e)
    }
    return DeclaredConnection(
        provider, factory, value(node, USERNAME), node[PASSWORD]?.let { secret(it, PASSWORD) }, value(node, CLIENT_ID)
    )
}

private fun BindingContext.provider(node: DescriptorNode): ConnectionFactoryProvider {
    val name = value<String>(node)
    val provider = CONNECTION_FACTORY_PROVIDERS.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        ?: throw node.error("The provider '$name' is unknown, expected: ${CONNECTION_FACTORY_PROVIDERS.keys.joinToString()}")
    provider.unavailability()?.let { throw node.error(it) }
    return provider
}

private fun BindingContext.options(node: ObjectNode, provider: ConnectionFactoryProvider): Map<String, String> {
    provider.supportedOptions?.let { supported ->
        node.fields.keys.firstOrNull { it !in supported }?.let {
            throw node.errorOn(
                it, "The option '$it' is not supported by the provider '${provider.name}', expected: ${supported.joinToString()}"
            )
        }
    }
    return node.fields.mapValues { (name, option) -> if (SECRET_OPTION.containsMatchIn(name)) secret(option, name) else value(option) }
}

/**
 * Reads a secret value, refusing it when it is not a reference to a secret or a configuration property.
 */
private fun BindingContext.secret(node: DescriptorNode, name: String): String {
    val written = ((node as? ScalarNode)?.value as? String)?.trim()
    if (written == null || !SECRET_REFERENCE.matches(written)) {
        throw node.error(
            "The value of '$name' should not be written in the scenario, use a secret or a configuration property, " +
                    "such as \"{{ secret('jakarta.$name') }}\""
        )
    }
    return value(node)
}

/**
 * Creates the factory of the sessions declared in [node].
 */
internal fun BindingContext.sessionFactory(node: ObjectNode): (Connection) -> Session {
    val transacted = value<Boolean>(node, TRANSACTED) ?: false
    val acknowledgeMode = (value<AcknowledgeMode>(node, ACKNOWLEDGE_MODE) ?: AcknowledgeMode.AUTO_ACKNOWLEDGE).mode
    return { connection -> connection.createSession(transacted, acknowledgeMode) }
}

/**
 * Keeps the connection of the defaults of [scenario], for the steps that do not declare their own.
 */
internal fun registerDefaultConnection(scenario: Any, connection: DeclaredConnection) =
    (scenario as ExtensibleScenarioSpecification).addExtension(DEFAULT_CONNECTION_EXTENSION, connection)

/**
 * Returns the connection of the defaults of [scenario], if any.
 */
internal fun defaultConnection(scenario: Any): DeclaredConnection? =
    (scenario as? ExtensibleScenarioSpecification)?.getExtension(DEFAULT_CONNECTION_EXTENSION)

/**
 * Deserializers of the messages consumed by the Jakarta steps.
 */
internal val DESERIALIZER = AliasCategory("Jakarta deserializer", JakartaDeserializer::class)

/**
 * Aliases of the [DESERIALIZER]s: `string` (UTF-8), `bytes` (unchanged), `json` (maps, lists and values)
 * and `jsonNode` (Jackson tree).
 */
@PluginComponent
internal class JakartaDeserializerAliasProvider : AliasProvider<JakartaDeserializer<*>> {

    override val category = DESERIALIZER

    override val aliases = mapOf<String, JakartaDeserializer<*>>(
        "string" to JakartaStringDeserializer(),
        "bytes" to JakartaBytesDeserializer,
        "json" to JakartaJsonDeserializer(Any::class),
        "jsonNode" to JakartaJsonDeserializer(JsonNode::class)
    )
}

/**
 * Deserializer returning the content of the messages as bytes, the texts being encoded in UTF-8.
 */
internal object JakartaBytesDeserializer : JakartaDeserializer<ByteArray> {

    override fun deserialize(message: Message): ByteArray = when (message) {
        is BytesMessage -> ByteArray(message.bodyLength.toInt()).also { message.readBytes(it) }
        is TextMessage -> message.text.toByteArray(Charsets.UTF_8)
        else -> throw IllegalArgumentException("The message of type ${message::class} is not supported")
    }
}
