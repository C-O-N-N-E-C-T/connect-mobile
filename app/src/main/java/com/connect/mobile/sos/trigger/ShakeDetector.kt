package com.connect.mobile.sos.trigger

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * OSP-90 (`FR-V-07`): İvmeölçer örneğinin sarsıntı değerlendirme sonucu.
 */
enum class ShakeDetectionResult {
    NONE,
    TRIGGERED,
}

/**
 * OSP-90: MyShake / Google EEW yaklaşımına dayalı hareketsizlik ön koşullu, yatay sismik enerji
 * ve düzenli yürüyüş ritmi (otokorelasyon) süzgeçli algılayıcı eşikleri.
 *
 * - **Hareketsizlik ön koşulu (fail-closed):** Tetikleme için sarsıntıdan hemen önce gerçek
 *   örneklerle gözlemlenmiş [requiredStillWindows] ardışık `1 sn` hareketsiz pencere (varsayılan
 *   `10 sn`, `rms <= 0.12 m/s²`) şarttır. Masa/komodin sensör gürültüsünü (`~0.01–0.05 m/s²`)
 *   geçirirken elde tutulan telefonda oluşan el titremesi/mikro eğimi eler. Veri boşluğu veya uyku
 *   sonrası eksik tampon durumunda hareketsiz varsayımı **asla yapılmaz**.
 * - **Yönelim kararlılığı ([maxTiltDegrees] = 12°) ve saf dönme vetosu ([minRawMagnitudeStd]):**
 *   Otururken ayağa kalkma, masadan telefonu alma veya elde hafifçe çevirme sırasında yerçekimi
 *   vektörü `>12°` döndüğünde hazırlık durumu anında kapatılır. Ayrıca elde `±10°–20°` bilek
 *   salınımı yerçekimini yatay eksene sahte ivme gibi yansıtırken ham vektör uzunluğu `|a|` neredeyse
 *   sabit (`~9.81 m/s²`, `std(|a|) ≈ 0`) kalır; gerçek doğrusal deprem ötelemesinde `std(|a|) >= 0.08`
 *   şartı bu saf dönme yanlış alarmlarını eler.
 * - **Yatay S-dalgası baskınlığı & 1B yüksek bina desteği:** Hareketsizken kilitlenen yerçekimi
 *   vektörüne dik yatay bileşen (`minHorizontalRms`, `minHorizontalPeak`, `minHorizontalToVerticalRatio`)
 *   ölçülür; böylece telefon eğik dursa bile hem tek yönlü (`1B`) 1 Hz yüksek bina salınımı hem
 *   gerçek `0.25–0.40g` AFAD deprem kayıtları yakalanırken dikey baskın yürüyüş/araç zıplaması
 *   zayıflatılır.
 * - **Düzenli ritim vetosu ([maxGaitAutocorrelation]):** 3 saniyelik sarsıntı tamponunda
 *   `300–720 ms` (`1.39–3.33 Hz` insan adım/merdiven/koşu aralığı) gecikmelerinde, anlamlı dikey
 *   adım enerjisi (`rms_v > 0.50 m/s²`) varken dikey bileşen normalize otokorelasyonu `> 0.62`
 *   ise düzenli yürüyüş/merdiven ritmi sayılarak reddedilir; yatay `~2 Hz` 5 katlı bina
 *   rezonansları ve yatay masa salınımları bu filtreden etkilenmez.
 */
data class ShakeDetectorConfig(
    val highPassCutoffHz: Float = 0.35f,
    val lowPassCutoffHz: Float = 5.5f,
    val subWindowMs: Long = 1_000L,
    val requiredStillWindows: Int = 10,
    val maxStillRms: Float = 0.12f,
    val armedEvaluationWindows: Int = 90,
    val maxTiltDegrees: Float = 12f,
    val violentTiltOverridePeak: Float = 8.0f,
    val requiredConsecutiveWindows: Int = 3,
    val minSamplesPerWindow: Int = 10,
    val minHorizontalRms: Float = 0.90f,
    val minHorizontalPeak: Float = 1.50f,
    val minHorizontalToVerticalRatio: Float = 1.15f,
    val minRawMagnitudeStd: Float = 0.08f,
    val minZeroCrossingsPerWindow: Int = 2,
    val zeroCrossingDeadband: Float = 0.4f,
    val maxGaitAutocorrelation: Float = 0.62f,
    val gaitLagMinMs: Long = 300L,
    val gaitLagMaxMs: Long = 720L,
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
        require(requiredStillWindows > 0) { "requiredStillWindows > 0 olmalı" }
        require(maxStillRms > 0f) { "maxStillRms > 0 olmalı" }
        require(armedEvaluationWindows >= requiredConsecutiveWindows) {
            "armedEvaluationWindows >= requiredConsecutiveWindows olmalı"
        }
        require(maxTiltDegrees > 0f && maxTiltDegrees < 90f) {
            "maxTiltDegrees (0, 90) aralığında olmalı: $maxTiltDegrees"
        }
        require(requiredConsecutiveWindows > 0) { "requiredConsecutiveWindows > 0 olmalı" }
        require(minSamplesPerWindow > 0) { "minSamplesPerWindow > 0 olmalı" }
        require(minHorizontalRms > 0f) { "minHorizontalRms > 0 olmalı" }
        require(minHorizontalPeak >= minHorizontalRms) { "minHorizontalPeak >= minHorizontalRms olmalı" }
        require(minHorizontalToVerticalRatio >= 0f) { "minHorizontalToVerticalRatio >= 0 olmalı" }
        require(minRawMagnitudeStd >= 0f) { "minRawMagnitudeStd >= 0 olmalı" }
        require(minZeroCrossingsPerWindow >= 0) { "minZeroCrossingsPerWindow >= 0 olmalı" }
        require(zeroCrossingDeadband >= 0f) { "zeroCrossingDeadband >= 0 olmalı" }
        require(maxGaitAutocorrelation in 0f..1f) { "maxGaitAutocorrelation [0, 1] aralığında olmalı" }
        require(gaitLagMinMs > 0L && gaitLagMaxMs > gaitLagMinMs) { "gaitLag aralığı geçersiz" }
        require(freeFallMagnitudeThreshold >= 0f) { "freeFallMagnitudeThreshold >= 0 olmalı" }
        require(freeFallMinSamplesPerWindow > 0) { "freeFallMinSamplesPerWindow > 0 olmalı" }
        require(maxSampleGapMs > 0L) { "maxSampleGapMs > 0 olmalı" }
        require(cooldownMs >= 0L) { "cooldownMs >= 0 olmalı" }
    }
}

/**
 * OSP-90 (`FR-V-07`): Saf Kotlin (`android.*` bağımsız) 5 katmanlı sismik sarsıntı algılayıcısı.
 *
 * Katmanlar:
 * 1. Örnekleme hızına uyarlı (`dt`-duyarlı) `0.35–5.5 Hz` bant geçiren filtre; `>1 sn` boşlukta
 *    fail-closed sıfırlama (hareketsizlik sıfırlanır).
 * 2. Gerçek gözlemlenmiş yüzey hareketsizliği ön koşulu (`10 sn` boyunca `rms <= 0.12 m/s²`) +
 *    yerçekimi vektörü yönelim kararlılığı (`<= 12°` eğim değişimi) + saf dönme vetosu
 *    (`std(|a|) >= 0.08 m/s²`).
 * 3. Yerçekimine dik yatay S-dalgası enerjisi (`minHorizontalRms`, `minHorizontalPeak`, `H/V`
 *    oranı) ve ardışık `3 × 1000 ms` kesintisiz süre (1B yüksek bina salınımı dahil).
 * 4. Düzenli yürüyüş/merdiven/koşu ritmi vetosu (`300–720 ms` gecikmelerde dikey bileşen
 *    otokorelasyonu `<= 0.62`, yalnızca `rms_v > 0.50 m/s²` iken etkin).
 * 5. Serbest düşme vetosu + tetik sonrası `15 sn` soğuma.
 */
class ShakeDetector(
    private val config: ShakeDetectorConfig = ShakeDetectorConfig(),
) {
    private val lock = Any()
    private val tauHighPassSec = 1.0 / (2.0 * PI * config.highPassCutoffHz.toDouble())
    private val tauLowPassSec = 1.0 / (2.0 * PI * config.lowPassCutoffHz.toDouble())
    private val cosMaxTilt = cos(config.maxTiltDegrees.toDouble() * PI / 180.0)
    private val freeFallThresholdSq =
        (config.freeFallMagnitudeThreshold * config.freeFallMagnitudeThreshold).toDouble()
    private val ringSpanMs = config.subWindowMs * config.requiredConsecutiveWindows + 100L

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
    private var sumSqAll = 0.0
    private var sumSqHoriz = 0.0
    private var sumSqVert = 0.0
    private var peakAll = 0.0
    private var peakHoriz = 0.0
    private var rawMagMean = 0.0
    private var rawMagM2 = 0.0

    private var signX = 0
    private var signY = 0
    private var signZ = 0
    private var zeroCrossings = 0
    private var freeFallSamplesInWindow = 0

    private var consecutiveStillWindows = 0
    private var armedFromStillness = false
    private var armedWindowsRemaining = 0
    private var stillGravityUnitX = 0.0
    private var stillGravityUnitY = 0.0
    private var stillGravityUnitZ = 1.0
    private var consecutiveActiveWindows = 0

    private val ringBuffer = ArrayDeque<BandSample>(200)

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

        val magSq = bandX * bandX + bandY * bandY + bandZ * bandZ
        val mag = sqrt(magSq)
        sumSqAll += magSq
        if (mag > peakAll) peakAll = mag

        val vertProj = bandX * stillGravityUnitX + bandY * stillGravityUnitY + bandZ * stillGravityUnitZ
        val vertSq = vertProj * vertProj
        val horizSq = max(0.0, magSq - vertSq)
        val horiz = sqrt(horizSq)
        sumSqVert += vertSq
        sumSqHoriz += horizSq
        if (horiz > peakHoriz) peakHoriz = horiz
        sampleCount++

        val rawMagSq = x.toDouble() * x + y.toDouble() * y + z.toDouble() * z
        val rawMag = sqrt(rawMagSq)
        val rawDelta = rawMag - rawMagMean
        rawMagMean += rawDelta / sampleCount.toDouble()
        rawMagM2 += rawDelta * (rawMag - rawMagMean)
        if (rawMagSq < freeFallThresholdSq) {
            freeFallSamplesInWindow++
        }

        signX = updateAxisSign(bandX, signX)
        signY = updateAxisSign(bandY, signY)
        signZ = updateAxisSign(bandZ, signZ)

        ringBuffer.addLast(BandSample(timestampMs, vertProj.toFloat()))
        while (ringBuffer.size > MAX_RING_SAMPLES ||
            (ringBuffer.isNotEmpty() && (timestampMs - ringBuffer.first().timestampMs) > ringSpanMs)
        ) {
            ringBuffer.removeFirst()
        }

        lastTimestampMs = timestampMs
        if ((timestampMs - windowStartMs) < config.subWindowMs) {
            return@synchronized ShakeDetectionResult.NONE
        }

        val triggered = evaluateCompletedWindow(timestampMs)
        resetWindowAccumulators(timestampMs)
        if (triggered) ShakeDetectionResult.TRIGGERED else ShakeDetectionResult.NONE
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
            consecutiveStillWindows = 0
            armedFromStillness = false
            armedWindowsRemaining = 0
            stillGravityUnitX = 0.0
            stillGravityUnitY = 0.0
            stillGravityUnitZ = 1.0
            consecutiveActiveWindows = 0
            signX = 0
            signY = 0
            signZ = 0
            ringBuffer.clear()
            resetWindowAccumulators(0L)
            if (clearCooldown) {
                lastTriggerMs = NO_TRIGGER
            }
        }
    }

    private fun evaluateCompletedWindow(timestampMs: Long): Boolean {
        val n = sampleCount.toDouble()
        val rmsAll = if (sampleCount > 0) sqrt(sumSqAll / n) else 0.0
        val rmsHoriz = if (sampleCount > 0) sqrt(sumSqHoriz / n) else 0.0
        val rmsVert = if (sampleCount > 0) sqrt(sumSqVert / n) else 0.0
        val gravityNorm = sqrt(gravityX * gravityX + gravityY * gravityY + gravityZ * gravityZ)

        // 1. Hareketsiz pencere değerlendirmesi (fail-closed: yeterli örnek şart)
        if (sampleCount >= config.minSamplesPerWindow &&
            freeFallSamplesInWindow == 0 &&
            rmsAll <= config.maxStillRms
        ) {
            consecutiveStillWindows++
            if (consecutiveStillWindows >= config.requiredStillWindows) {
                armedFromStillness = true
                armedWindowsRemaining = config.armedEvaluationWindows
                if (gravityNorm > EPSILON) {
                    stillGravityUnitX = gravityX / gravityNorm
                    stillGravityUnitY = gravityY / gravityNorm
                    stillGravityUnitZ = gravityZ / gravityNorm
                }
            }
            consecutiveActiveWindows = 0
            return false
        }

        // Hareket başladı; hareketsizlik sayacı sıfırlanır.
        consecutiveStillWindows = 0
        if (!armedFromStillness) {
            consecutiveActiveWindows = 0
            return false
        }

        // 2. Yönelim değişimi kontrolü (oturup kalkma / masadan eline alma)
        val tiltCos = if (gravityNorm > EPSILON) {
            (gravityX * stillGravityUnitX + gravityY * stillGravityUnitY + gravityZ * stillGravityUnitZ) / gravityNorm
        } else {
            1.0
        }
        if (tiltCos < cosMaxTilt && peakAll < config.violentTiltOverridePeak) {
            disarmStillness()
            return false
        }

        armedWindowsRemaining--
        val rawMagStd = if (sampleCount > 1) sqrt(max(0.0, rawMagM2 / n)) else 0.0
        val hvRatioOk = rmsVert <= MIN_VERT_DENOM ||
            (rmsHoriz / rmsVert) >= config.minHorizontalToVerticalRatio
        val windowActive = sampleCount >= config.minSamplesPerWindow &&
            freeFallSamplesInWindow < config.freeFallMinSamplesPerWindow &&
            rmsHoriz >= config.minHorizontalRms &&
            peakHoriz >= config.minHorizontalPeak &&
            rawMagStd >= config.minRawMagnitudeStd &&
            hvRatioOk &&
            zeroCrossings >= config.minZeroCrossingsPerWindow

        var shouldTrigger = false
        if (windowActive) {
            consecutiveActiveWindows++
            if (consecutiveActiveWindows >= config.requiredConsecutiveWindows) {
                val gaitCorrelation = maxGaitAutocorrelation()
                consecutiveActiveWindows = 0
                if (gaitCorrelation <= config.maxGaitAutocorrelation) {
                    val cooldownElapsed = lastTriggerMs == NO_TRIGGER ||
                        timestampMs < lastTriggerMs ||
                        (timestampMs - lastTriggerMs) >= config.cooldownMs
                    if (cooldownElapsed) {
                        lastTriggerMs = timestampMs
                        disarmStillness()
                        shouldTrigger = true
                    }
                }
            }
        } else {
            consecutiveActiveWindows = 0
        }

        if (!shouldTrigger && armedWindowsRemaining <= 0) {
            disarmStillness()
        }
        return shouldTrigger
    }

    /**
     * 3 saniyelik sarsıntı tamponunda insan yürüyüşü / merdiven / koşu adım periyotları
     * (`gaitLagMinMs..gaitLagMaxMs`) için yerçekimi eksenindeki dikey bileşen normalize
     * otokorelasyonunun en büyüğünü hesaplar.
     *
     * Yalnızca dikey bileşene bakılması (ve yalnızca `rms_v > 0.50 m/s²` olduğunda devreye
     * girmesi) iki kritik sorunu birlikte çözer:
     * 1. Sol/sağ adım işaret iptali yaşayan elde sallama veya ceket cebi yürüyüşünde dikey
     *    adım zıplaması her adımda aynı fazda kalır (`R_v > 0.70`) ve güvenle reddedilir.
     * 2. Yatay düzlemde `~2 Hz` rezonans yapan 5 katlı binalar ve yatay masa salınımları
     *    anlamlı dikey yürüyüş enerjisi üretmediğinden yanlışlıkla yürüyüş sanılmaz.
     */
    private fun maxGaitAutocorrelation(): Double {
        val count = ringBuffer.size
        if (count < MIN_AUTOCORR_SAMPLES) return 0.0
        val totalDurationMs = (ringBuffer.last().timestampMs - ringBuffer.first().timestampMs).toDouble()
        if (totalDurationMs <= 0.0) return 0.0
        val dtAvgMs = totalDurationMs / (count - 1).toDouble()
        if (dtAvgMs <= 0.0) return 0.0

        val minLag = max(1, (config.gaitLagMinMs / dtAvgMs).roundToInt())
        val maxLag = minOf(count / 2, (config.gaitLagMaxMs / dtAvgMs).roundToInt())
        if (minLag > maxLag) return 0.0

        var best = 0.0
        for (lag in minLag..maxLag) {
            var dotV = 0.0
            var ev1 = 0.0
            var ev2 = 0.0
            for (i in lag until count) {
                val va = ringBuffer[i].vert.toDouble()
                val vb = ringBuffer[i - lag].vert.toDouble()
                dotV += va * vb
                ev1 += va * va
                ev2 += vb * vb
            }
            val denomV = sqrt(ev1 * ev2)
            val meanVertEnergy = ev1 / max(1, count - lag).toDouble()
            if (denomV > EPSILON && meanVertEnergy > MIN_VERT_AUTOCORR_ENERGY) {
                val rv = dotV / denomV
                if (rv > best) best = rv
            }
        }
        return best
    }

    private fun disarmStillness() {
        armedFromStillness = false
        armedWindowsRemaining = 0
        consecutiveActiveWindows = 0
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
        consecutiveStillWindows = 0
        disarmStillness()
        val norm = sqrt(x * x + y * y + z * z)
        if (norm > EPSILON) {
            stillGravityUnitX = x / norm
            stillGravityUnitY = y / norm
            stillGravityUnitZ = z / norm
        }
        signX = 0
        signY = 0
        signZ = 0
        ringBuffer.clear()
        resetWindowAccumulators(timestampMs)
    }

    private fun resetWindowAccumulators(newStartMs: Long) {
        windowStartMs = newStartMs
        sampleCount = 0
        sumSqAll = 0.0
        sumSqHoriz = 0.0
        sumSqVert = 0.0
        peakAll = 0.0
        peakHoriz = 0.0
        rawMagMean = 0.0
        rawMagM2 = 0.0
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

    private data class BandSample(
        val timestampMs: Long,
        val vert: Float,
    )

    private companion object {
        const val NO_TRIGGER = Long.MIN_VALUE
        const val EPSILON = 1e-9
        const val MIN_VERT_DENOM = 0.15
        const val MIN_VERT_AUTOCORR_ENERGY = 0.25
        const val MIN_AUTOCORR_SAMPLES = 40
        const val MAX_RING_SAMPLES = 700
    }
}
