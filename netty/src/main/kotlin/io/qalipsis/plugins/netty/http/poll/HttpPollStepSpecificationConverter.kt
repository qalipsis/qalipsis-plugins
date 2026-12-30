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

import io.qalipsis.api.Executors
import io.qalipsis.api.annotations.StepConverter
import io.qalipsis.api.context.StepOutput
import io.qalipsis.api.events.EventsLogger
import io.qalipsis.api.meters.CampaignMeterRegistry
import io.qalipsis.api.steps.StepCreationContext
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.api.steps.StepSpecificationConverter
import io.qalipsis.api.steps.datasource.DatasourceObjectConverter
import io.qalipsis.api.steps.datasource.IterativeDatasourceStep
import io.qalipsis.api.steps.datasource.processors.NoopDatasourceObjectProcessor
import io.qalipsis.plugins.netty.EventLoopGroupSupplier
import io.qalipsis.plugins.netty.http.response.HttpBodyDeserializer
import io.qalipsis.plugins.netty.http.response.ResponseConverter
import jakarta.inject.Named
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope

/**
 * [StepSpecificationConverter] from [HttpPollStepSpecificationImpl] to an [IterativeDatasourceStep] reading with
 * a [HttpPollIterativeReader].
 *
 * @author Eric Jessé
 */
@StepConverter
internal class HttpPollStepSpecificationConverter(
    deserializers: Collection<HttpBodyDeserializer>,
    private val eventLoopGroupSupplier: EventLoopGroupSupplier,
    private val eventsLogger: EventsLogger,
    private val meterRegistry: CampaignMeterRegistry,
    @Named(Executors.IO_EXECUTOR_NAME) private val coroutineScope: CoroutineScope
) : StepSpecificationConverter<HttpPollStepSpecificationImpl<*>> {

    private val sortedDeserializers = deserializers.sortedBy(HttpBodyDeserializer::order)

    override fun support(stepSpecification: StepSpecification<*, *, *>): Boolean =
        stepSpecification is HttpPollStepSpecificationImpl<*>

    override suspend fun <I, O> convert(creationContext: StepCreationContext<HttpPollStepSpecificationImpl<*>>) {
        val spec = creationContext.stepSpecification
        val requestFactory = requireNotNull(spec.requestFactory) { "The request of the step ${spec.name} is not set" }
        spec.connectionConfiguration.keepConnectionAlive = true
        val reader = HttpPollIterativeReader<Any?>(
            coroutineScope = coroutineScope,
            clientConfiguration = spec.connectionConfiguration,
            eventLoopGroupSupplier = eventLoopGroupSupplier,
            requestFactory = requestFactory,
            responseConverter = ResponseConverter(spec.bodyType, sortedDeserializers),
            recordsExtractor = spec.recordsExtractor,
            acceptedStatus = spec.acceptedStatus,
            pollDelay = spec.pollPeriod,
            eventsLogger = eventsLogger.takeIf { spec.monitoringConfiguration.events },
            meterRegistry = meterRegistry.takeIf { spec.monitoringConfiguration.meters }
        )
        val converter: DatasourceObjectConverter<HttpPollResults<Any?>, out Any> =
            if (spec.flattenOutput) HttpPollSingleConverter() else HttpPollBatchConverter()

        creationContext.createdStep(
            IterativeDatasourceStep(spec.name, reader, NoopDatasourceObjectProcessor(), converter)
        )
    }
}

/**
 * Provides the records of a poll as a single [HttpPollResults].
 */
internal class HttpPollBatchConverter<R> : DatasourceObjectConverter<HttpPollResults<R>, HttpPollResults<R>> {

    override suspend fun supply(offset: AtomicLong, value: HttpPollResults<R>, output: StepOutput<HttpPollResults<R>>) {
        offset.incrementAndGet()
        output.send(value)
    }
}

/**
 * Provides the records of a poll one by one.
 */
internal class HttpPollSingleConverter<R> : DatasourceObjectConverter<HttpPollResults<R>, HttpPollRecord<R>> {

    override suspend fun supply(offset: AtomicLong, value: HttpPollResults<R>, output: StepOutput<HttpPollRecord<R>>) {
        value.records.forEach { record ->
            offset.incrementAndGet()
            output.send(record)
        }
    }
}
