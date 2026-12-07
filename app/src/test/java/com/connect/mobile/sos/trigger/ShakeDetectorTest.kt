package com.connect.mobile.sos.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * OSP-90 (`FR-V-07`): `dt`-duyarlı `0.35–5.5 Hz` bant geçiren + yönelimden bağımsız 3x3 PCA
 * [ShakeDetector] doğrulama ve karşıt (adversarial) yanlış-alarm testleri.
 */
class ShakeDetectorTest {

    @Test
    fun highRiseOneHzEarthquakeTriggersUprightAndTilted() {
        val uprightTriggers = simulate { sec ->
            Triple(
                (0.25 * GRAVITY * sin(2.0 * PI * 1.0 * sec)).toFloat(),
                (0.22 * GRAVITY * cos(2.0 * PI * 1.0 * sec)).toFloat(),
                (GRAVITY + 0.08 * GRAVITY * sin(2.0 * PI * 1.0 * sec)).toFloat(),
            )
        }
        assertEquals("1 Hz 0.25g yüksek bina salınımı (düz) tetiklemeli: $uprightTriggers", 1, uprightTriggers.size)
        assertTrue(uprightTriggers.first() >= 3_000L)

        val tiltedTriggers = simulate { sec ->
            rotatePhone(
                0.25 * GRAVITY * sin(2.0 * PI * 1.0 * sec),
                0.22 * GRAVITY * cos(2.0 * PI * 1.0 * sec),
                GRAVITY + 0.08 * GRAVITY * sin(2.0 * PI * 1.0 * sec),
            )
        }
        assertEquals("1 Hz 0.25g yüksek bina salınımı (eğik telefon) tetiklemeli: $tiltedTriggers", 1, tiltedTriggers.size)
    }

    @Test
    fun moderateToStrongEarthquakesAcrossSeismicBandTrigger() {
        val mmi7TwoHz = simulate { sec ->
            Triple(
                (0.25 * GRAVITY * sin(2.0 * PI * 2.0 * sec)).toFloat(),
                (0.22 * GRAVITY * sin(2.0 * PI * 2.0 * sec + 1.3)).toFloat(),
                (GRAVITY + 0.12 * GRAVITY * sin(2.0 * PI * 2.0 * sec + 2.0)).toFloat(),
            )
        }
        assertEquals("2.0 Hz 0.25g MMI-VII deprem tetiklemeli: $mmi7TwoHz", 1, mmi7TwoHz.size)

        val mmi8MidFreq = simulate { sec ->
            Triple(
                (0.30 * GRAVITY * sin(2.0 * PI * 2.5 * sec)).toFloat(),
                (0.25 * GRAVITY * sin(2.0 * PI * 2.5 * sec + 1.2)).toFloat(),
                (GRAVITY + 0.15 * GRAVITY * sin(2.0 * PI * 2.5 * sec + 2.1)).toFloat(),
            )
        }
        assertEquals("2.5 Hz 0.30g MMI-VII/VIII deprem tetiklemeli: $mmi8MidFreq", 1, mmi8MidFreq.size)

        val stiffSoilFiveHz = simulate { sec ->
            Triple(
                (0.35 * GRAVITY * sin(2.0 * PI * 5.0 * sec)).toFloat(),
                (0.30 * GRAVITY * cos(2.0 * PI * 5.0 * sec)).toFloat(),
                (GRAVITY + 0.20 * GRAVITY * sin(2.0 * PI * 5.0 * sec + 0.7)).toFloat(),
            )
        }
        assertEquals("5.0 Hz 0.35g sert zemin depremi tetiklemeli: $stiffSoilFiveHz", 1, stiffSoilFiveHz.size)
    }

    @Test
    fun variableSamplingRatesProduceConsistentDetection() {
        for (dtMs in listOf(40L, 20L, 10L)) {
            val triggers = simulate(dtMs = dtMs, durationMs = 4_500L) { sec ->
                Triple(
                    (0.30 * GRAVITY * sin(2.0 * PI * 2.5 * sec)).toFloat(),
                    (0.25 * GRAVITY * sin(2.0 * PI * 2.5 * sec + 1.2)).toFloat(),
                    (GRAVITY + 0.15 * GRAVITY * sin(2.0 * PI * 2.5 * sec + 2.1)).toFloat(),
                )
            }
            assertEquals("dt=${dtMs}ms örnekleme hızında tetiklenmeliydi: $triggers", 1, triggers.size)
            assertTrue("dt=${dtMs}ms için >= 3 sn eşiği korunmalı: $triggers", triggers.first() >= 3_000L)
        }
    }

    @Test
    fun minorLowIntensityTremorDoesNotTrigger() {
        val triggers = simulate { sec ->
            Triple(
                (0.10 * GRAVITY * sin(2.0 * PI * 3.0 * sec)).toFloat(),
                (0.08 * GRAVITY * cos(2.0 * PI * 3.0 * sec)).toFloat(),
                (GRAVITY + 0.05 * GRAVITY * sin(2.0 * PI * 3.0 * sec)).toFloat(),
            )
        }
        assertTrue("Hafif ~0.10g sarsıntı SOS tetiklememeli: $triggers", triggers.isEmpty())
    }

    @Test
    fun phoneDropAndSingleImpactDoesNotTrigger() {
        val detector = ShakeDetector()
        val triggers = mutableListOf<Long>()

        for (t in 0L..400L step 20L) {
            if (detector.onSample(0f, 0f, GRAVITY, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }
        for (t in 420L..700L step 20L) {
            if (detector.onSample(0.1f, -0.1f, 0.2f, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }
        for (t in 720L..820L step 20L) {
            if (detector.onSample(28f, -22f, 30f, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }
        for (t in 840L..4_000L step 20L) {
            if (detector.onSample(0.05f, -0.05f, GRAVITY, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }

        assertTrue("Telefon düşmesi / tek darbe tetiklememeli: $triggers", triggers.isEmpty())
    }

    @Test
    fun walkingAndPocketRunningEvenWhenTiltedDoNotTrigger() {
        val tiltedWalk = simulate { sec ->
            rotatePhone(
                0.5 * sin(2.0 * PI * 1.8 * sec),
                0.4 * cos(2.0 * PI * 1.8 * sec),
                GRAVITY + 2.2 * sin(2.0 * PI * 1.8 * sec),
            )
        }
        assertTrue("Eğik cepte yürüyüş tetiklememeli: $tiltedWalk", tiltedWalk.isEmpty())

        // Cepte 45° eğik telefonda güçlü 1B dikey koşu zıplaması (PCA ile elenmeli)
        val tiltedOneDimRun = simulate { sec ->
            rotatePhone(
                0.6 * sin(2.0 * PI * 2.8 * sec),
                0.5 * cos(2.0 * PI * 2.8 * sec),
                GRAVITY + 6.5 * sin(2.0 * PI * 2.8 * sec),
            )
        }
        assertTrue("Cepte eğik telefonda 1B koşu zıplaması tetiklememeli: $tiltedOneDimRun", tiltedOneDimRun.isEmpty())

        // Cepte eğik telefonda yanal salınımlı + balistik uçuş fazlı koşu (serbest düşme vetosuyla elenmeli)
        val tiltedFlightRun = simulate { sec ->
            val inFlight = (sec % 0.35) < 0.09
            rotatePhone(
                1.8 * sin(2.0 * PI * 1.4 * sec),
                1.4 * cos(2.0 * PI * 2.8 * sec),
                if (inFlight) 2.5 else GRAVITY + 8.0 * sin(2.0 * PI * 2.8 * sec),
            )
        }
        assertTrue("Balistik uçuş fazlı koşu tetiklememeli: $tiltedFlightRun", tiltedFlightRun.isEmpty())
    }

    @Test
    fun vehicleRoughRoadVibrationDoesNotTrigger() {
        // Yüksek frekanslı stabilize/çakıl (10–13 Hz) + dikey süspansiyon sarsıntısı (4.5 Hz), eğik tutucuda
        val periodicRoughRoad = simulate { sec ->
            rotatePhone(
                1.2 * sin(2.0 * PI * 11.0 * sec) + 0.6 * sin(2.0 * PI * 3.5 * sec),
                1.0 * cos(2.0 * PI * 13.0 * sec) + 0.5 * cos(2.0 * PI * 4.0 * sec),
                GRAVITY + 3.8 * sin(2.0 * PI * 4.5 * sec) + 2.5 * sin(2.0 * PI * 12.0 * sec),
            )
        }
        assertTrue("Bozuk yol araç titreşimi tetiklememeli: $periodicRoughRoad", periodicRoughRoad.isEmpty())

        // Rastgele engebeli yol gürültüsü (sabit seed, deterministik)
        val rng = Random(42L)
        val samples = List(300) {
            Triple(rng.nextGaussian() * 1.1, rng.nextGaussian() * 0.9, rng.nextGaussian() * 3.2)
        }
        val randomBumpyRoad = simulate { sec ->
            val idx = ((sec * 50.0).toInt()).coerceIn(0, samples.lastIndex)
            val (nx, ny, nz) = samples[idx]
            rotatePhone(nx, ny, GRAVITY + nz)
        }
        assertTrue("Rastgele engebeli yol araç sarsıntısı tetiklememeli: $randomBumpyRoad", randomBumpyRoad.isEmpty())
    }

    @Test
    fun idleAndSlowOrientationRotationDoNotTrigger() {
        val idle = simulate { sec ->
            Triple((0.02 * sin(10.0 * sec)).toFloat(), (-0.02 * cos(13.0 * sec)).toFloat(), GRAVITY)
        }
        assertTrue("Hareketsiz telefon tetiklememeli: $idle", idle.isEmpty())

        val slowRotation = simulate { sec ->
            val angle = 0.5 * PI * (sec / 5.0)
            Triple(0f, (GRAVITY * sin(angle)).toFloat(), (GRAVITY * cos(angle)).toFloat())
        }
        assertTrue("Telefonu yavaşça çevirmek tetiklememeli: $slowRotation", slowRotation.isEmpty())
    }

    @Test
    fun sampleGapResetsWindowAndDoesNotStitchSeparateBursts() {
        val detector = ShakeDetector()
        val first = feedEarthquake(detector, startMs = 0L, endMs = 2_200L)
        assertTrue(first.isEmpty())

        // 1.5 sn örnek boşluğu (> 1_000 ms) -> önceki pencereler sıfırlanmalı
        val second = feedEarthquake(detector, startMs = 3_700L, endMs = 5_900L)
        assertTrue("Boşluk öncesi pencereler sonraki sarsıntıyla birleşmemeli: $second", second.isEmpty())
    }

    @Test
    fun phoneTumblingDownStairsDoesNotTrigger() {
        val detector = ShakeDetector()
        val triggers = mutableListOf<Long>()

        for (t in 0L..4_500L step 20L) {
            val phaseMs = t % 500L
            val (ax, ay, az) = if (phaseMs in 20L..160L) {
                Triple(0.3f, -0.2f, 0.4f)
            } else {
                val omega = 2.0 * PI * 4.0 * (t / 1000.0)
                Triple(
                    (16.0 * sin(omega)).toFloat(),
                    (14.0 * cos(omega)).toFloat(),
                    GRAVITY + (12.0 * sin(omega + 1.0)).toFloat(),
                )
            }
            if (detector.onSample(ax, ay, az, t) == ShakeDetectionResult.TRIGGERED) {
                triggers += t
            }
        }

        assertTrue("Merdivenden yuvarlanma serbest düşme vetosuyla elenmeli: $triggers", triggers.isEmpty())
    }

    @Test
    fun cooldownSuppressesImmediateRetriggerAndAllowsAfterExpiry() {
        val detector = ShakeDetector()
        val triggers = feedEarthquake(detector, startMs = 0L, endMs = 19_500L)

        assertEquals("Soğuma boyunca bastırılıp süre dolunca ikinci kez tetiklenmeli: $triggers", 2, triggers.size)
        assertTrue(
            "İki tetik arası en az 15 sn olmalı: $triggers",
            triggers[1] - triggers[0] >= 15_000L,
        )
    }

    @Test
    fun nonFiniteSamplesAreIgnoredSafely() {
        val detector = ShakeDetector()
        assertEquals(ShakeDetectionResult.NONE, detector.onSample(Float.NaN, 0f, GRAVITY, 20L))
        assertEquals(ShakeDetectionResult.NONE, detector.onSample(0f, Float.POSITIVE_INFINITY, GRAVITY, 40L))

        val triggers = feedEarthquake(detector, startMs = 100L, endMs = 3_700L)
        assertEquals(1, triggers.size)
    }

    @Test
    fun shakeMonitorConfigEnforcesSafeConfigurableBounds() {
        val custom = ShakeMonitorConfig(samplingPeriodUs = 40_000, maxReportLatencyUs = 250_000, wakeWindowMs = 10_000L)
        assertEquals(40_000, custom.samplingPeriodUs)
        assertEquals(250_000, custom.maxReportLatencyUs)
        assertEquals(10_000L, custom.wakeWindowMs)

        // > 200 Hz (`< 5_000 us`) Android 12+ HIGH_SAMPLING_RATE_SENSORS izni gerektirdiği için reddedilmeli
        assertThrows(IllegalArgumentException::class.java) {
            ShakeMonitorConfig(samplingPeriodUs = 4_999)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ShakeMonitorConfig(maxReportLatencyUs = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ShakeMonitorConfig(wakeWindowMs = 0L)
        }
    }

    private fun simulate(
        dtMs: Long = 20L,
        durationMs: Long = 5_500L,
        detector: ShakeDetector = ShakeDetector(),
        generator: (Double) -> Triple<Float, Float, Float>,
    ): List<Long> {
        val triggers = mutableListOf<Long>()
        var t = 0L
        while (t <= durationMs) {
            val (x, y, z) = generator(t / 1000.0)
            if (detector.onSample(x, y, z, t) == ShakeDetectionResult.TRIGGERED) {
                triggers += t
            }
            t += dtMs
        }
        return triggers
    }

    private fun rotatePhone(x: Double, y: Double, z: Double): Triple<Float, Float, Float> {
        // Telefonu X ekseninde ~40°, Y ekseninde ~26° eğik tutan 3B döndürme matrisi
        val ax = 0.70
        val ay = 0.45
        val cx = cos(ax)
        val sx = sin(ax)
        val cy = cos(ay)
        val sy = sin(ay)
        val y1 = y * cx - z * sx
        val z1 = y * sx + z * cx
        val x2 = x * cy + z1 * sy
        val z2 = -x * sy + z1 * cy
        return Triple(x2.toFloat(), y1.toFloat(), z2.toFloat())
    }

    private fun feedEarthquake(
        detector: ShakeDetector,
        startMs: Long,
        endMs: Long,
    ): List<Long> {
        val triggers = mutableListOf<Long>()
        for (t in startMs..endMs step 20L) {
            val sec = t / 1000.0
            val omega = 2.0 * PI * 2.5
            val ax = (0.35 * GRAVITY * sin(omega * sec)).toFloat()
            val ay = (0.30 * GRAVITY * sin(omega * sec + 1.1)).toFloat()
            val az = (GRAVITY + 0.18 * GRAVITY * sin(omega * sec + 2.2)).toFloat()
            if (detector.onSample(ax, ay, az, t) == ShakeDetectionResult.TRIGGERED) {
                triggers += t
            }
        }
        return triggers
    }

    private companion object {
        const val GRAVITY = 9.81f
    }
}
