package com.connect.mobile.sos.trigger

import kotlin.math.sqrt

/**
 * OSP-90 (`FR-V-07`): İvmeölçer örneğinin sarsıntı değerlendirme sonucu.
 */
enum class ShakeDetectionResult {
    NONE,
    TRIGGERED,
}

/**
 * OSP-90: 4 katmanlı yanlış-alarm süzgeci eşikleri.
 */
data class ShakeDetectorConfig(
    val gravityAlpha: Float = 0.85f,
    val subWindowMs: Long = 500L,
    val requiredConsecutiveWindows: Int = 6,
    val minSamplesPerWindow: Int = 8,
    val minMagnitudeRms: Float = 4.5f,
    val minAxisRms: Float = 1.5f,
    val minActiveAxes: Int = 2,
    val minZeroCrossingsPerWindow: Int = 4,
    val zeroCrossingDeadband: Float = 0.8f,
    val freeFallMagnitudeThreshold: Float = 2.5f,
    val freeFallMinSamplesPerWindow: Int = 3,
    val maxSampleGapMs: Long = 1_000L,
    val cooldownMs: Long = 15_000L,
) {
    init {
        require(gravityAlpha > 0f && gravityAlpha < 1f) { "gravityAlpha (0, 1) aralığında olmalı: $gravityAlpha" }
        require(subWindowMs > 0L) { "subWindowMs > 0 olmalı: $subWindowMs" }
        require(requiredConsecutiveWindows > 0) { "requiredConsecutiveWindows > 0 olmalı" }
        require(minSamplesPerWindow > 0) { "minSamplesPerWindow > 0 olmalı" }
        require(minMagnitudeRms > 0f) { "minMagnitudeRms > 0 olmalı" }
        require(minAxisRms > 0f) { "minAxisRms > 0 olmalı" }
        require(minActiveAxes in 1..3) { "minActiveAxes 1..3 aralığında olmalı" }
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
 * 1. Yüksek geçiren filtre (`gravityAlpha`) ile sabit yerçekiminin ayrıştırılması; uzun boşlukta sıfırlama.
 * 2. Ardışık alt-pencerelerde kesintisiz süre (`requiredConsecutiveWindows * subWindowMs` = 3.0 sn).
 * 3. Güçlü doğrusal ivme RMS eşiği (`minMagnitudeRms`).
 * 4. Çok eksenli (`minActiveAxes`) salınım ve zero-crossing doğrulaması + tetik sonrası soğuma (`cooldownMs`).
 * 5. Serbest düşme vetosu: merdiven yuvarlanması / fırlatma sırasında oluşan ~0g serbest düşme örneklerini eler.
 */
class ShakeDetector(
    private val config: ShakeDetectorConfig = ShakeDetectorConfig(),
) {
    private val lock = Any()
    private val freeFallThresholdSq =
        (config.freeFallMagnitudeThreshold * config.freeFallMagnitudeThreshold).toDouble()

    private var initialized = false
    private var lastTimestampMs = 0L
    private var windowStartMs = 0L
    private var lastTriggerMs = NO_TRIGGER

    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 0f

    private var sampleCount = 0
    private var sumSqX = 0.0
    private var sumSqY = 0.0
    private var sumSqZ = 0.0
    private var sumSqMag = 0.0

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
            seedFilter(x, y, z, timestampMs)
            return@synchronized ShakeDetectionResult.NONE
        }

        val alpha = config.gravityAlpha
        val oneMinusAlpha = 1f - alpha
        gravityX = alpha * gravityX + oneMinusAlpha * x
        gravityY = alpha * gravityY + oneMinusAlpha * y
        gravityZ = alpha * gravityZ + oneMinusAlpha * z

        val lx = x - gravityX
        val ly = y - gravityY
        val lz = z - gravityZ

        sumSqX += (lx * lx).toDouble()
        sumSqY += (ly * ly).toDouble()
        sumSqZ += (lz * lz).toDouble()
        sumSqMag += (lx * lx + ly * ly + lz * lz).toDouble()
        sampleCount++

        val rawMagSq = (x * x + y * y + z * z).toDouble()
        if (rawMagSq < freeFallThresholdSq) {
            freeFallSamplesInWindow++
        }

        signX = updateAxisSign(lx, signX)
        signY = updateAxisSign(ly, signY)
        signZ = updateAxisSign(lz, signZ)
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
            gravityX = 0f
            gravityY = 0f
            gravityZ = 0f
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

    private fun seedFilter(x: Float, y: Float, z: Float, timestampMs: Long) {
        initialized = true
        lastTimestampMs = timestampMs
        gravityX = x
        gravityY = y
        gravityZ = z
        consecutiveActiveWindows = 0
        signX = 0
        signY = 0
        signZ = 0
        resetWindowAccumulators(timestampMs)
    }

    private fun resetWindowAccumulators(newStartMs: Long) {
        windowStartMs = newStartMs
        sampleCount = 0
        sumSqX = 0.0
        sumSqY = 0.0
        sumSqZ = 0.0
        sumSqMag = 0.0
        zeroCrossings = 0
        freeFallSamplesInWindow = 0
    }

    private fun updateAxisSign(value: Float, previousSign: Int): Int {
        val dir = when {
            value > config.zeroCrossingDeadband -> 1
            value < -config.zeroCrossingDeadband -> -1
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
        val magRms = sqrt(sumSqMag / n)
        if (magRms < config.minMagnitudeRms) return false

        val minAxis = config.minAxisRms.toDouble()
        var activeAxes = 0
        if (sqrt(sumSqX / n) >= minAxis) activeAxes++
        if (sqrt(sumSqY / n) >= minAxis) activeAxes++
        if (sqrt(sumSqZ / n) >= minAxis) activeAxes++
        if (activeAxes < config.minActiveAxes) return false

        return zeroCrossings >= config.minZeroCrossingsPerWindow
    }

    private companion object {
        const val NO_TRIGGER = Long.MIN_VALUE
    }
}
