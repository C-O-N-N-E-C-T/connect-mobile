package com.connect.mobile.sos.trigger

/**
 * OSP-90 (`FR-V-07`): İvmeölçer örnekleme ve uyandırma yapılandırması (`android.*` bağımsız).
 *
 * - [samplingPeriodUs] en az `5_000` µs (<= 200 Hz) olarak kısıtlanır; böylece Android 12+'da
 *   `HIGH_SAMPLING_RATE_SENSORS` iznine asla gerek kalmaz.
 * - [maxReportLatencyUs] non-wake-up donanım FIFO toplu raporlama gecikmesidir (varsayılan 1.0 sn).
 *   Non-wake-up ivmeölçer CPU uykudayken işlemciyi uyandırmadan dairesel sensör-hub tamponuna
 *   yazar; `TYPE_SIGNIFICANT_MOTION` uyandırmasında `flush` ile biriken örnekler okunur.
 * - [wakeWindowMs] ekran kapalıyken `TYPE_SIGNIFICANT_MOTION` tetiklendiğinde sınırlı süreli
 *   `PARTIAL_WAKE_LOCK` tutma süresidir (varsayılan 15 sn).
 */
data class ShakeMonitorConfig(
    val samplingPeriodUs: Int = DEFAULT_SAMPLING_PERIOD_US,
    val maxReportLatencyUs: Int = DEFAULT_MAX_REPORT_LATENCY_US,
    val wakeWindowMs: Long = DEFAULT_WAKE_WINDOW_MS,
) {
    init {
        require(samplingPeriodUs >= MIN_SAMPLING_PERIOD_US) {
            "samplingPeriodUs >= $MIN_SAMPLING_PERIOD_US µs (<= 200 Hz) olmalı: $samplingPeriodUs"
        }
        require(maxReportLatencyUs >= 0) {
            "maxReportLatencyUs >= 0 olmalı: $maxReportLatencyUs"
        }
        require(wakeWindowMs > 0L) {
            "wakeWindowMs > 0 olmalı: $wakeWindowMs"
        }
    }

    companion object {
        const val MIN_SAMPLING_PERIOD_US = 5_000
        const val DEFAULT_SAMPLING_PERIOD_US = 20_000
        const val DEFAULT_MAX_REPORT_LATENCY_US = 1_000_000
        const val DEFAULT_WAKE_WINDOW_MS = 15_000L
    }
}

/**
 * OSP-90 (`FR-V-07`): Yalnızca `Standby` durumunda ivmeölçer dinleyicisini çalıştıran port
 * (`android.*` import'u yoktur; saf katmandan test edilebilir).
 */
interface ShakeMonitorPort {
    fun start()
    fun stop()

    companion object {
        val NO_OP: ShakeMonitorPort = object : ShakeMonitorPort {
            override fun start() = Unit
            override fun stop() = Unit
        }
    }
}
