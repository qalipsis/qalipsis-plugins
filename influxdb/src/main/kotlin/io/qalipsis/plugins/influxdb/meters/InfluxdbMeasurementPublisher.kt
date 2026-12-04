/*
 * Copyright 2024 AERIS IT Solutions GmbH
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package io.qalipsis.plugins.influxdb.meters

import com.influxdb.client.InfluxDBClientOptions
import com.influxdb.client.domain.WritePrecision
import com.influxdb.client.kotlin.InfluxDBClientKotlinFactory
import com.influxdb.client.write.Point
import io.qalipsis.api.Executors
import io.qalipsis.api.lang.tryAndLogOrNull
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.meters.DistributionMeasurementMetric
import io.qalipsis.api.meters.MeasurementPublisher
import io.qalipsis.api.meters.MeterSnapshot
import io.qalipsis.plugins.influxdb.SessionRenewingClient
import jakarta.inject.Named
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Implementation of measurement publisher to export meters to influxdb.
 *
 * @author Francisca Eze
 */
class InfluxdbMeasurementPublisher(
    private val configuration: InfluxDbMeasurementConfiguration,
    @Named(Executors.BACKGROUND_EXECUTOR_NAME) private val coroutineScope: CoroutineScope,
) : MeasurementPublisher {

    private lateinit var client: SessionRenewingClient

    /**
     * Parent of the running publications, joined when stopping.
     * Tracking the jobs rather than counting them keeps the stop reliable, even when a job never starts or fails.
     */
    private lateinit var publicationJobs: CompletableJob

    private lateinit var publicationSemaphore: Semaphore

    override suspend fun init() {
        publicationJobs = SupervisorJob()
        publicationSemaphore = Semaphore(1)
        buildClient()
    }

    /**
     * Creates a brand-new client related to the configuration.
     *
     * @see InfluxDbMeasurementConfiguration
     */
    private fun buildClient() {
        client = SessionRenewingClient {
            InfluxDBClientKotlinFactory.create(
                InfluxDBClientOptions.builder()
                    .url(configuration.url)
                    .authenticate(
                        configuration.userName,
                        configuration.password.toCharArray()
                    )
                    .org(configuration.org)
                    .build()
            )
        }
    }

    override suspend fun publish(meters: Collection<MeterSnapshot>) {
        coroutineScope.launch(publicationJobs) {
            publicationSemaphore.withPermit {
                performPublish(meters)
            }
        }
    }

    private suspend fun performPublish(snapshots: Collection<MeterSnapshot>) {
        val records = snapshots.mapNotNull(this::createRecord)
        logger.debug { "Exporting ${records.size} meters to InfluxDb" }
        if (records.isEmpty()) return
        try {
            saveRecords(records)
        } catch (ex: Exception) {
            logger.error(ex) { ex.message }
        }
    }

    /**
     * Generates a line-protocol record from a meter snapshot, structured in a format ideal for export to influxdb.
     * The record carries the timestamp of the snapshot, in milliseconds as expected by [saveRecords], so that InfluxDB
     * does not stamp it with the time of reception.
     *
     * The escaping of the measurement name, tag keys, tag values and field keys is delegated to [Point].
     * Trailing backslashes are removed from the measurement name, tag keys and tag values, since InfluxDB reads them
     * as escaping the following separator, whatever their number.
     * Tags with a blank key or value are not written, since the line protocol does not accept them.
     * Non-finite measurements (NaN / Infinity) are dropped because the InfluxDB line protocol rejects them.
     * A snapshot with no finite measurements is skipped entirely.
     */
    private fun createRecord(snapshot: MeterSnapshot): String? {
        val meterId = snapshot.meterId
        val fields = snapshot.measurements
            .filter { it.value.isFinite() }
            .associate {
                if (it !is DistributionMeasurementMetric) {
                    it.statistic.value to it.value
                } else {
                    "${it.statistic.value}_${it.observationPoint}" to it.value
                }
            }
        if (fields.isEmpty()) return null
        val tags = meterId.tags.entries
            .associate { (key, value) -> key.trimEnd(BACKSLASH) to value.orEmpty().trimEnd(BACKSLASH) }
            .filterNot { (key, value) -> key.isBlank() || value.isBlank() }
        return Point.measurement("${configuration.prefix}${meterId.meterName.format()}".trimEnd(BACKSLASH))
            .addTags(tags)
            .addTag(METRIC_TYPE_TAG, meterId.type.value)
            .addFields(fields)
            .time(snapshot.timestamp.toEpochMilli(), WritePrecision.MS)
            .toLineProtocol()
    }

    private suspend fun saveRecords(records: Collection<String>) {
        try {
            client.execute {
                it.getWriteKotlinApi().writeRecords(records, WritePrecision.MS, configuration.bucket, configuration.org)
            }
            logger.debug { "Successfully sent ${records.size} metrics to InfluxDb" }
        } catch (ex: Exception) {
            logger.warn(ex) { "${records.size} could not be save: ${ex.message}" }
            throw ex
        }
    }

    override suspend fun stop() {
        logger.debug { "Stopping the meter publication of meters" }
        publicationJobs.complete()
        publicationJobs.join()
        logger.debug { "Closing the InfluxDbKotlin client" }
        tryAndLogOrNull(logger) {
            client.close()
        }
        logger.debug { "The meters publication logger was stopped" }
    }

    private fun String.format() = this.replace(" ", "-").lowercase()

    companion object {

        private const val METRIC_TYPE_TAG = "metric_type"

        private const val BACKSLASH = '\\'

        @JvmStatic
        private val logger = logger()
    }
}