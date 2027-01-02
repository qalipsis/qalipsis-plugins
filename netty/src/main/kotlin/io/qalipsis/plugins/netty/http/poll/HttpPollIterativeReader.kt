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

import io.netty.channel.EventLoopGroup
import io.netty.handler.codec.http.HttpResponseStatus
import io.qalipsis.api.context.StepStartStopContext
import io.qalipsis.api.events.EventsLogger
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.api.meters.Counter
import io.qalipsis.api.meters.Timer
import io.qalipsis.api.report.ReportMessageSeverity
import io.qalipsis.api.steps.datasource.DatasourceIterativeReader
import io.qalipsis.plugins.netty.EventLoopGroupSupplier
import io.qalipsis.plugins.netty.http.HttpRequestBuilder
import io.qalipsis.plugins.netty.http.HttpRequestBuilderImpl
import io.qalipsis.plugins.netty.http.client.MultiSocketHttpClient
import io.qalipsis.plugins.netty.http.client.monitoring.HttpStepContextBasedSocketMonitoringCollector
import io.qalipsis.plugins.netty.http.request.HttpRequest
import io.qalipsis.plugins.netty.http.response.HttpResponse
import io.qalipsis.plugins.netty.http.response.ResponseConverter
import io.qalipsis.plugins.netty.http.spec.HttpClientConfiguration
import io.qalipsis.plugins.netty.monitoring.StepMetersCache
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Reader calling an HTTP endpoint in the background with a delay between the calls, and providing the records
 * extracted from each successful response.
 *
 * The connection is opened at the first poll and kept open until the step stops: building the step never reaches
 * the server.
 *
 * @property coroutineScope scope of the polling job
 * @property clientConfiguration configuration of the connection
 * @property eventLoopGroupSupplier supplier of the Netty event loops
 * @property requestFactory factory of the request, receiving the last record of a former poll
 * @property responseConverter converter of the body of the responses
 * @property recordsExtractor extractor of the records from a converted response
 * @property acceptedStatus predicate on the statuses of the successful responses
 * @property pollDelay duration between the end of a poll and the start of the next one
 *
 * @author Eric Jessé
 */
internal class HttpPollIterativeReader<R>(
    private val coroutineScope: CoroutineScope,
    private val clientConfiguration: HttpClientConfiguration,
    private val eventLoopGroupSupplier: EventLoopGroupSupplier,
    private val requestFactory: suspend HttpRequestBuilder.(HttpPollRecord<*>?) -> HttpRequest<*>,
    private val responseConverter: ResponseConverter<Any?>,
    private val recordsExtractor: (HttpResponse<*>) -> Iterable<*>?,
    private val acceptedStatus: (HttpResponseStatus) -> Boolean,
    private val pollDelay: Duration,
    private val eventsLogger: EventsLogger?,
    private val meterRegistry: CampaignMeterRegistry?,
    private val resultsChannelFactory: () -> Channel<HttpPollResults<R>> = { Channel(Channel.UNLIMITED) }
) : DatasourceIterativeReader<HttpPollResults<R>> {

    @Volatile
    private var running = false

    private lateinit var context: StepStartStopContext

    private lateinit var workerGroup: EventLoopGroup

    private lateinit var resultsChannel: Channel<HttpPollResults<R>>

    private lateinit var pollingJob: Job

    private var client: MultiSocketHttpClient? = null

    private var lastRecord: HttpPollRecord<R>? = null

    private val metersCache = StepMetersCache()

    private var meters: PollMeters? = null

    override fun start(context: StepStartStopContext) {
        log.debug { "Starting the HTTP poll step with the context $context" }
        this.context = context
        meters = meterRegistry?.let { PollMeters(it, context) }
        workerGroup = eventLoopGroupSupplier.getGroup()
        resultsChannel = resultsChannelFactory()
        running = true
        pollingJob = coroutineScope.launch {
            try {
                while (running) {
                    poll()
                    if (running) {
                        delay(pollDelay.toMillis())
                    }
                }
            } finally {
                resultsChannel.cancel()
            }
        }
    }

    override fun stop(context: StepStartStopContext) {
        log.debug { "Stopping the HTTP poll step" }
        running = false
        runBlocking {
            runCatching { pollingJob.cancelAndJoin() }
            runCatching { client?.close() }
        }
        client = null
        workerGroup.shutdownGracefully()
        resultsChannel.cancel()
        lastRecord = null
        meters = null
        metersCache.clear()
    }

    override suspend fun hasNext(): Boolean = running

    override suspend fun next(): HttpPollResults<R> = resultsChannel.receive()

    private suspend fun poll() {
        val monitoringCollector = HttpStepContextBasedSocketMonitoringCollector(
            context, context.scenarioName, context.stepName, eventsLogger, meterRegistry, metersCache
        )
        eventsLogger?.trace("$EVENT_PREFIX.polling", tags = context.toEventTags())
        val start = System.nanoTime()
        try {
            val request = HttpRequestBuilderImpl.requestFactory(lastRecord)
            val nettyResponse = connectedClient(monitoringCollector).execute(context, request, monitoringCollector)
            val response = responseConverter.convert(nettyResponse)
            processResponse(response, Duration.ofNanos(System.nanoTime() - start))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordFailure(Duration.ofNanos(System.nanoTime() - start), e)
        }
    }

    private suspend fun connectedClient(monitoringCollector: HttpStepContextBasedSocketMonitoringCollector) =
        client ?: MultiSocketHttpClient(Long.MAX_VALUE).also {
            it.open(clientConfiguration, workerGroup, monitoringCollector)
            client = it
        }

    private suspend fun processResponse(response: HttpResponse<Any?>, duration: Duration) {
        meters?.timeToResponse?.record(duration)
        val receivedAt = Instant.now()
        if (!acceptedStatus(response.status)) {
            recordFailure(duration, response.status)
            return
        }
        val records = (recordsExtractor(response) ?: emptyList<Any?>()).filterNotNull().mapIndexed { index, value ->
            @Suppress("UNCHECKED_CAST")
            HttpPollRecord(value as R, index, receivedAt, response.statusCode, response.headers)
        }
        eventsLogger?.info("$EVENT_PREFIX.success", arrayOf<Any?>(duration, records.size), tags = context.toEventTags())
        meters?.apply {
            successes.increment()
            receivedRecords.increment(records.size.toDouble())
        }
        if (records.isNotEmpty()) {
            lastRecord = records.last()
            resultsChannel.send(
                HttpPollResults(records, HttpPollMeters(records.size, duration, response.bodyBytes?.size ?: 0))
            )
        } else {
            log.debug { "No record was received" }
        }
    }

    private fun recordFailure(duration: Duration, cause: Any) {
        log.debug { "The poll failed: $cause" }
        eventsLogger?.warn("$EVENT_PREFIX.failure", arrayOf(cause, duration), tags = context.toEventTags())
        meters?.failures?.increment()
    }

    /**
     * Meters of the polls, in addition to the ones of the HTTP exchanges.
     */
    private class PollMeters(meterRegistry: CampaignMeterRegistry, context: StepStartStopContext) {

        private val tags = context.toMetersTags()

        val receivedRecords: Counter =
            meterRegistry.counter(context.scenarioName, context.stepName, "$METER_PREFIX-received-records", tags)
                .report {
                    display("records: %,.0f", ReportMessageSeverity.INFO, row = 0, column = 0, Counter::count)
                }

        val timeToResponse: Timer =
            meterRegistry.timer(context.scenarioName, context.stepName, "$METER_PREFIX-time-to-response", tags)

        val successes: Counter =
            meterRegistry.counter(context.scenarioName, context.stepName, "$METER_PREFIX-successes", tags).report {
                display("\u2713 %,.0f polls", ReportMessageSeverity.INFO, row = 1, column = 0, Counter::count)
            }

        val failures: Counter =
            meterRegistry.counter(context.scenarioName, context.stepName, "$METER_PREFIX-failures", tags).report {
                display("\u2716 %,.0f failures", ReportMessageSeverity.ERROR, row = 0, column = 1, Counter::count)
            }
    }

    private companion object {

        const val EVENT_PREFIX = "netty.http-poll"

        const val METER_PREFIX = "netty-http-poll"

        val log = logger()
    }
}
