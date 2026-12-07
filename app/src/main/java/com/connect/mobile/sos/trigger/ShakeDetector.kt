package com.connect.mobile.sos.trigger

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * OSP-90 (`FR-V-07`): İvmeölçer örneğinin sarsıntı değerlendirme sonucu.
 */
enum class ShakeDetectionResult {
    NONE,
    TRIGGERED,
}

/**
 * OSP-90: Bant geçiren sismik filtre + yönelimden bağımsız 3x3 kovaryans (PCA) süzgeç eşikleri.
 *
 * - [highPassCutoffHz] (0.35 Hz): sabit yerçekimini ve yavaş telefon çevirme hareketlerini elerken
 *   yüksek binalardaki ~1 Hz yavaş salınımları geçirir; gerçek `dt` ile hesaplandığı için
 *   örnekleme hızı değiştiğinde (25/50/100 Hz) kesim frekansı bozulmaz.
 * - [lowPassCutoffHz] (5.5 Hz): bozuk yol / motor / telefon titreşimi gibi yüksek frekanslı
 *   gürültüyü bastırır.
 * - [subWindowMs] × [requiredConsecutiveWindows] = 3.0 sn kesintisiz sarsıntı gerektirir.
 * - [minMagnitudeRms] (2.0 m/s², ~0.20–0.25g MMI VII+): hasar verici depremleri yakalar, hafif
 *   sarsıntıları (~0.10g) eler.
 * - [minOrthogonalRms] (1.05 m/s²): telefon hangi açıyla eğik durursa dursun, tek eksenli (1B)
 *   koşma/araç zıplamasını 3x3 kovaryans matrisinin en büyük özdeğerini (`lambda1`) çıkararak
 *   eler; yalnızca gerçek çok-yönlü (2B/3B) salınımı kabul eder.
 */
data class ShakeDetectorConfig(
    val highPassCutoffHz: Float = 0.35f,
    val lowPassCutoffHz: Float = 5.5f,
    val subWindowMs: Long = 1_000L,
    val requiredConsecutiveWindows: Int = 3,
    val minSamplesPerWindow: Int = 10,
    val minMagnitudeRms: Float = 2.0f,
    val minOrthogonalRms: Float = 1.05f,
    val minZeroCrossingsPerWindow: Int = 3,
    val zeroCrossingDeadband: Float = 0.5f,
    val freeFallMagnitudeThreshold: Float = 3.5f,
    val freeFallMinSamplesPerWindow: Int = 2,
    val maxSampleGapMs: Long = 1_000L,
    val cooldownMs: Long = 15_000L,
) {
    init {
        require(highPassCutoffHz > 0f && highPassCutoffHz.isFinite()) {
            "highPassCutoffHz > 0 olmalı: $highPassCutoffHz"
        }
        require(lowPassCutoffHz > highPassCutoffHz && lowPassCutoffHz.isFinite()) {
            "lowPassCutoffHz > highPassCutoffHz olmalı: $lowPassCutoffHz <= $highPassCutoffHz"
        }
        require(subWindowMs > 0L) { "subWindowMs > 0 olmalı: $subWindowMs" }
        require(requiredConsecutiveWindows > 0) { "requiredConsecutiveWindows > 0 olmalı" }
        require(minSamplesPerWindow > 0) { "minSamplesPerWindow > 0 olmalı" }
        require(minMagnitudeRms > 0f) { "minMagnitudeRms > 0 olmalı" }
        require(minOrthogonalRms >= 0f && minOrthogonalRms <= minMagnitudeRms) {
            "minOrthogonalRms [0, minMagnitudeRms] aralığında olmalı: $minOrthogonalRms"
        }
        require(minZeroCrossingsPerWindow >= 0) { "minZeroCrossingsPerWindow >= 0 olmalı" }
        require(zeroCrossingDeadband >= 0f) { "zeroCrossingDeadband >= 0 olmalı" }
        require(freeFallMagnitudeThreshold >= 0f) { "freeFallMagnitudeThreshold >= 0 olmalı" }
        require(freeFallMinSamplesPerWindow > 0) { "freeFallMinSamplesPerWindow > 0 olmalı" }
        require(maxSampleGapMs > 0L) { "maxSampleGapMs > 0 olmalı" }
        require(cooldownMs >= 0L) { "cooldownMs >= 0 olmalı" }
    }
}

/**
 * OSP-90 (`FR-V-07`): Saf Kotlin (`android.*` bağımsız) 5 katmanlı ivmeölçer sarsıntı algılayıcısı.
 *
 * Katmanlar:
 * 1. Örnekleme hızına uyarlı (`dt`-duyarlı) `0.35–5.5 Hz` bant geçiren filtre; uzun boşlukta sıfırlama.
 * 2. Ardışık alt-pencerelerde kesintisiz süre (`3 × 1000 ms = 3.0 sn`).
 * 3. Toplam bant-içi RMS enerji eşiği (`minMagnitudeRms`).
 * 4. Yönelimden bağımsız çok-yönlü enerji (`minOrthogonalRms = sqrt(trace(C) - lambda1)`) ve
 *    çift yönlü salınım (`minZeroCrossingsPerWindow`) doğrulaması + tetik sonrası soğuma.
 * 5. Serbest düşme vetosu: fırlatma, merdiven yuvarlanması ve koşudaki balistik uçuş fazlarını eler.
 */
class ShakeDetector(
    private val config: ShakeDetectorConfig = ShakeDetectorConfig(),
) {
    private val lock = Any()
    private val tauHighPassSec = 1.0 / (2.0 * PI * config.highPassCutoffHz.toDouble())
    private val tauLowPassSec = 1.0 / (2.0 * PI * config.lowPassCutoffHz.toDouble())
    private val freeFallThresholdSq =
        (config.freeFallMagnitudeThreshold * config.freeFallMagnitudeThreshold).toDouble()

    private var initialized = false
    private var lastTimestampMs = 0L
    private var windowStartMs = 0L
    private var lastTriggerMs = NO_TRIGGER

    private var gravityX = 0.0
    private var gravityY = 0.0
    private var gravityZ = 0.0

    private var bandX = 0.0
    private var bandY = 0.0
    private var bandZ = 0.0

    private var sampleCount = 0
    private var covXX = 0.0
    private var covXY = 0.0
    private var covXZ = 0.0
    private var covYY = 0.0
    private var covYZ = 0.0
    private var covZZ = 0.0

    private var signX = 0
    private var signY = 0
    private var signZ = 0
    private var zeroCrossings = 0
    private var freeFallSamplesInWindow = 0
    private var consecutiveActiveWindows = 0

    fun onSample(x: Float, y: Float, z: Float, timestampMs: Long): ShakeDetectionResult = synchronized(lock) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) {
            return@synchronized ShakeDetectionResult.NONE
        }

        if (!initialized || timestampMs < lastTimestampMs || (timestampMs - lastTimestampMs) > config.maxSampleGapMs) {
            seedFilter(x.toDouble(), y.toDouble(), z.toDouble(), timestampMs)
            return@synchronized ShakeDetectionResult.NONE
        }

        val dtMs = max(1L, timestampMs - lastTimestampMs)
        val dtSec = dtMs / 1000.0

        val alphaHp = tauHighPassSec / (tauHighPassSec + dtSec)
        val oneMinusHp = 1.0 - alphaHp
        gravityX = alphaHp * gravityX + oneMinusHp * x
        gravityY = alphaHp * gravityY + oneMinusHp * y
        gravityZ = alphaHp * gravityZ + oneMinusHp * z

        val lx = x - gravityX
        val ly = y - gravityY
        val lz = z - gravityZ

        val alphaLp = dtSec / (tauLowPassSec + dtSec)
        bandX += alphaLp * (lx - bandX)
        bandY += alphaLp * (ly - bandY)
        bandZ += alphaLp * (lz - bandZ)

        covXX += bandX * bandX
        covXY += bandX * bandY
        covXZ += bandX * bandZ
        covYY += bandY * bandY
        covYZ += bandY * bandZ
        covZZ += bandZ * bandZ
        sampleCount++

        val rawMagSq = x.toDouble() * x + y.toDouble() * y + z.toDouble() * z
        if (rawMagSq < freeFallThresholdSq) {
            freeFallSamplesInWindow++
        }

        signX = updateAxisSign(bandX, signX)
        signY = updateAxisSign(bandY, signY)
        signZ = updateAxisSign(bandZ, signZ)
        lastTimestampMs = timestampMs

        if ((timestampMs - windowStartMs) < config.subWindowMs) {
            return@synchronized ShakeDetectionResult.NONE
        }

        val active = isCurrentWindowActive()
        resetWindowAccumulators(timestampMs)

        if (!active) {
            consecutiveActiveWindows = 0
            return@synchronized ShakeDetectionResult.NONE
        }

        consecutiveActiveWindows++
        if (consecutiveActiveWindows < config.requiredConsecutiveWindows) {
            return@synchronized ShakeDetectionResult.NONE
        }

        consecutiveActiveWindows = 0
        val cooldownElapsed = lastTriggerMs == NO_TRIGGER ||
            timestampMs < lastTriggerMs ||
            (timestampMs - lastTriggerMs) >= config.cooldownMs

        if (cooldownElapsed) {
            lastTriggerMs = timestampMs
            return@synchronized ShakeDetectionResult.TRIGGERED
        }
        ShakeDetectionResult.NONE
    }

    fun reset(clearCooldown: Boolean = false) {
        synchronized(lock) {
            initialized = false
            lastTimestampMs = 0L
            windowStartMs = 0L
            gravityX = 0.0
            gravityY = 0.0
            gravityZ = 0.0
            bandX = 0.0
            bandY = 0.0
            bandZ = 0.0
            consecutiveActiveWindows = 0
            signX = 0
            signY = 0
            signZ = 0
            resetWindowAccumulators(0L)
            if (clearCooldown) {
                lastTriggerMs = NO_TRIGGER
            }
        }
    }

    private fun seedFilter(x: Double, y: Double, z: Double, timestampMs: Long) {
        initialized = true
        lastTimestampMs = timestampMs
        gravityX = x
        gravityY = y
        gravityZ = z
        bandX = 0.0
        bandY = 0.0
        bandZ = 0.0
        consecutiveActiveWindows = 0
        signX = 0
        signY = 0
        signZ = 0
        resetWindowAccumulators(timestampMs)
    }

    private fun resetWindowAccumulators(newStartMs: Long) {
        windowStartMs = newStartMs
        sampleCount = 0
        covXX = 0.0
        covXY = 0.0
        covXZ = 0.0
        covYY = 0.0
        covYZ = 0.0
        covZZ = 0.0
        zeroCrossings = 0
        freeFallSamplesInWindow = 0
    }

    private fun updateAxisSign(value: Double, previousSign: Int): Int {
        val deadband = config.zeroCrossingDeadband.toDouble()
        val dir = when {
            value > deadband -> 1
            value < -deadband -> -1
            else -> return previousSign
        }
        if (previousSign != 0 && dir != previousSign) {
            zeroCrossings++
        }
        return dir
    }

    private fun isCurrentWindowActive(): Boolean {
        if (sampleCount < config.minSamplesPerWindow) return false
        if (freeFallSamplesInWindow >= config.freeFallMinSamplesPerWindow) return false

        val n = sampleCount.toDouble()
        val c00 = covXX / n
        val c01 = covXY / n
        val c02 = covXZ / n
        val c11 = covYY / n
        val c12 = covYZ / n
        val c22 = covZZ / n

        val trace = c00 + c11 + c22
        val magRms = sqrt(max(0.0, trace))
        if (magRms < config.minMagnitudeRms) return false

        val dominantEigenvalue = largestEigenvalue3x3(c00, c01, c02, c11, c12, c22, trace)
        val orthogonalRms = sqrt(max(0.0, trace - dominantEigenvalue))
        if (orthogonalRms < config.minOrthogonalRms) return false

        return zeroCrossings >= config.minZeroCrossingsPerWindow
    }

    /**
     * 3x3 simetrik pozitif yarı-belirli kovaryans matrisinin en büyük özdeğerini güç yinelemesi
     * (power iteration) ile hesaplar; telefonun fiziksel duruş açısından tamamen bağımsızdır.
     */
    private fun largestEigenvalue3x3(
        c00: Double,
        c01: Double,
        c02: Double,
        c11: Double,
        c12: Double,
        c22: Double,
        trace: Double,
    ): Double {
        if (trace <= EPSILON) return 0.0
        var vx: Double
        var vy: Double
        var vz: Double
        when {
            c00 >= c11 && c00 >= c22 -> {
                vx = 1.0
                vy = 0.1
                vz = 0.1
            }
            c11 >= c22 -> {
                vx = 0.1
                vy = 1.0
                vz = 0.1
            }
            else -> {
                vx = 0.1
                vy = 0.1
                vz = 1.0
            }
        }
        val initNorm = sqrt(vx * vx + vy * vy + vz * vz)
        vx /= initNorm
        vy /= initNorm
        vz /= initNorm

        repeat(POWER_ITERATIONS) {
            val nx = c00 * vx + c01 * vy + c02 * vz
            val ny = c01 * vx + c11 * vy + c12 * vz
            val nz = c02 * vx + c12 * vy + c22 * vz
            val norm = sqrt(nx * nx + ny * ny + nz * nz)
            if (norm <= EPSILON) return 0.0
            vx = nx / norm
            vy = ny / norm
            vz = nz / norm
        }

        val rayleigh =
            vx * (c00 * vx + c01 * vy + c02 * vz) +
                vy * (c01 * vx + c11 * vy + c12 * vz) +
                vz * (c02 * vx + c12 * vy + c22 * vz)
        return min(trace, max(0.0, rayleigh))
    }

    private companion object {
        const val NO_TRIGGER = Long.MIN_VALUE
        const val EPSILON = 1e-12
        const val POWER_ITERATIONS = 14
    }
}
