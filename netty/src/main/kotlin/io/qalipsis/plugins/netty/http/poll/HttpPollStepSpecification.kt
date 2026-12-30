/*
 * QALIPSIS
 * Copyright (C) 2026 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.netty.http.poll

import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpStatusClass
import io.qalipsis.api.annotations.Spec
import io.qalipsis.api.scenario.StepSpecificationRegistry
import io.qalipsis.api.steps.AbstractStepSpecification
import io.qalipsis.api.steps.BroadcastSpecification
import io.qalipsis.api.steps.ConfigurableStepSpecification
import io.qalipsis.api.steps.LoopableSpecification
import io.qalipsis.api.steps.SingletonConfiguration
import io.qalipsis.api.steps.SingletonType
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.api.steps.UnicastSpecification
import io.qalipsis.plugins.netty.NettyPluginSpecification
import io.qalipsis.plugins.netty.NettyScenarioSpecification
import io.qalipsis.plugins.netty.configuration.findNettyDefaults
import io.qalipsis.plugins.netty.http.HttpRequestBuilder
import io.qalipsis.plugins.netty.http.request.HttpRequest
import io.qalipsis.plugins.netty.http.response.HttpResponse
import io.qalipsis.plugins.netty.http.spec.HttpClientConfiguration
import java.time.Duration
import kotlin.reflect.KClass

/**
 * Specification of a step calling an HTTP endpoint repeatedly in the background, and providing the records extracted
 * from the responses to the next steps.
 *
 * The type of the records is set by [deserialize]: call it before [request] (or chain [request] after it), so that
 * the last record given to the request factory has the right type.
 *
 * @param R type of the records
 *
 * @author Eric Jessé
 */
interface HttpPollStepSpecification<R> :
    NettyPluginSpecification<Unit, HttpPollResults<R>, HttpPollStepSpecification<R>>,
    ConfigurableStepSpecification<Unit, HttpPollResults<R>, HttpPollStepSpecification<R>>,
    LoopableSpecification, UnicastSpecification, BroadcastSpecification {

    /**
     * Configures the connection to the HTTP server, as for the `http` step.
     */
    fun connect(configurationBlock: HttpClientConfiguration.() -> Unit)

    /**
     * Configures the request sent at each poll. The factory receives the last record received by a former poll,
     * `null` before the first record, so that the request can only select the records not received yet, for example
     * with a query parameter carrying the last seen identifier or timestamp.
     */
    fun request(requestFactory: suspend HttpRequestBuilder.(lastRecord: HttpPollRecord<R>?) -> HttpRequest<*>)

    /**
     * Duration between the end of a poll and the start of the next one. Default value is 10 seconds.
     */
    fun pollDelay(duration: Duration)

    /**
     * Duration in milliseconds between the end of a poll and the start of the next one. Default value is 10 seconds.
     */
    fun pollDelay(delayMillis: Long)

    /**
     * Sets the statuses of the responses considered successful, defaults to the 2xx statuses. The other responses
     * are recorded as failures and provide no record, the polling goes on.
     */
    fun acceptStatus(predicate: (HttpResponseStatus) -> Boolean)

    /**
     * Configures the monitoring of the step.
     */
    fun monitoring(configurationBlock: StepMonitoringConfiguration.() -> Unit)

    /**
     * Deserializes the body of each successful response into [type], using the first
     * [io.qalipsis.plugins.netty.http.response.HttpBodyDeserializer] matching its content type, and provides it as a
     * single record. By default, the body is provided as a [String].
     */
    fun <B : Any> deserialize(type: KClass<B>): HttpPollStepSpecification<B>

    /**
     * Deserializes the body of each successful response into [type] and extracts the records from the response,
     * for example when they are nested in a field of the body. Records extracted as `null` provide no record.
     */
    fun <B : Any, T> deserialize(type: KClass<B>, records: (HttpResponse<B>) -> Iterable<T>?): HttpPollStepSpecification<T>

    /**
     * Provides the records one by one instead of a batch per poll.
     */
    fun flatten(): StepSpecification<Unit, HttpPollRecord<R>, *>
}

/**
 * Implementation of [HttpPollStepSpecification].
 *
 * @author Eric Jessé
 */
@Spec
internal class HttpPollStepSpecificationImpl<R> :
    AbstractStepSpecification<Unit, HttpPollResults<R>, HttpPollStepSpecification<R>>(),
    HttpPollStepSpecification<R> {

    override val singletonConfiguration: SingletonConfiguration = SingletonConfiguration(SingletonType.UNICAST)

    val connectionConfiguration = HttpClientConfiguration()

    var requestFactory: (suspend HttpRequestBuilder.(HttpPollRecord<*>?) -> HttpRequest<*>)? = null

    var pollPeriod: Duration = DEFAULT_POLL_DELAY

    var acceptedStatus: (HttpResponseStatus) -> Boolean = { it.codeClass() == HttpStatusClass.SUCCESS }

    var bodyType: KClass<*> = String::class

    var recordsExtractor: (HttpResponse<*>) -> Iterable<*>? = { listOfNotNull(it.body) }

    var flattenOutput = false

    var monitoringConfiguration = StepMonitoringConfiguration().all()

    override fun connect(configurationBlock: HttpClientConfiguration.() -> Unit) {
        connectionConfiguration.configurationBlock()
    }

    @Suppress("UNCHECKED_CAST")
    override fun request(requestFactory: suspend HttpRequestBuilder.(lastRecord: HttpPollRecord<R>?) -> HttpRequest<*>) {
        this.requestFactory = requestFactory as suspend HttpRequestBuilder.(HttpPollRecord<*>?) -> HttpRequest<*>
    }

    override fun pollDelay(duration: Duration) {
        pollPeriod = duration
    }

    override fun pollDelay(delayMillis: Long) {
        pollPeriod = Duration.ofMillis(delayMillis)
    }

    override fun acceptStatus(predicate: (HttpResponseStatus) -> Boolean) {
        acceptedStatus = predicate
    }

    override fun monitoring(configurationBlock: StepMonitoringConfiguration.() -> Unit) {
        monitoringConfiguration.configurationBlock()
    }

    override fun <B : Any> deserialize(type: KClass<B>): HttpPollStepSpecification<B> =
        deserialize(type) { response -> listOfNotNull(response.body) }

    @Suppress("UNCHECKED_CAST")
    override fun <B : Any, T> deserialize(
        type: KClass<B>,
        records: (HttpResponse<B>) -> Iterable<T>?
    ): HttpPollStepSpecification<T> {
        bodyType = type
        recordsExtractor = records as (HttpResponse<*>) -> Iterable<*>?
        return this as HttpPollStepSpecification<T>
    }

    @Suppress("UNCHECKED_CAST")
    override fun flatten(): StepSpecification<Unit, HttpPollRecord<R>, *> {
        flattenOutput = true
        return this as StepSpecification<Unit, HttpPollRecord<R>, *>
    }

    private companion object {

        val DEFAULT_POLL_DELAY: Duration = Duration.ofSeconds(10)
    }
}

/**
 * Creates a step calling an HTTP endpoint repeatedly in the background, and providing the records extracted from
 * the responses to the next steps, as the poll steps of the databases do for a table or a collection.
 *
 * ```kotlin
 * netty().httpPoll {
 *     connect { url("https://shop.example.com") }
 *     pollDelay(Duration.ofSeconds(1))
 * }.deserialize(Array<Order>::class) { it.body?.asIterable() }
 *     .request { last -> simple(HttpMethod.GET, "/orders").addParameter("after", "${last?.value?.id ?: 0}") }
 * ```
 *
 * @author Eric Jessé
 */
fun NettyScenarioSpecification.httpPoll(
    configurationBlock: HttpPollStepSpecification<String>.() -> Unit
): HttpPollStepSpecification<String> {
    val step = HttpPollStepSpecificationImpl<String>()
    findNettyDefaults(this as StepSpecificationRegistry)?.applyTo(step)
    step.configurationBlock()
    (this as StepSpecificationRegistry).add(step)
    return step
}
