package com.connect.mobile.sos.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * OSP-90 (`FR-V-07`): Sentetik ivmeölçer dalgalarıyla [ShakeDetector] 4 katmanlı süzgeç
 * ve yanlış-alarm testleri (deprem tetikler; düşme, darbe, yürüme/koşma, dönme, boşluk tetiklemez).
 */
class ShakeDetectorTest {

    @Test
    fun strongSustainedThreeAxisEarthquakeTriggers() {
        val detector = ShakeDetector()
        val triggers = feedEarthquake(detector, startMs = 0L, endMs = 3_600L)

        assertEquals(1, triggers.size)
        assertTrue("3 sn eşiğinden önce tetiklenmemeli: $triggers", triggers.first() >= 3_000L)
    }

    @Test
    fun phoneDropAndSingleImpactDoesNotTrigger() {
        val detector = ShakeDetector()
        val triggers = mutableListOf<Long>()

        // 0..400 ms sabit duruş (yerçekimi otursun)
        for (t in 0L..400L step 20L) {
            if (detector.onSample(0f, 0f, GRAVITY, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }
        // 420..700 ms serbest düşme (~0 g)
        for (t in 420L..700L step 20L) {
            if (detector.onSample(0.1f, -0.1f, 0.2f, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }
        // 720..820 ms tek sert çarpma darbesi
        for (t in 720L..820L step 20L) {
            if (detector.onSample(28f, -22f, 30f, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }
        // 840..3500 ms yerde hareketsiz kalış
        for (t in 840L..3_500L step 20L) {
            if (detector.onSample(0.05f, -0.05f, GRAVITY, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }

        assertTrue("Telefon düşmesi / tek darbe tetiklememeli: $triggers", triggers.isEmpty())
    }

    @Test
    fun walkingAndRunningDoNotTrigger() {
        val walkDetector = ShakeDetector()
        val walkTriggers = mutableListOf<Long>()
        // Yürüme: 1.8 Hz, ağırlıklı dikey 2.0 m/s², yanal 0.5 m/s²
        for (t in 0L..5_000L step 20L) {
            val phase = 2.0 * PI * 1.8 * (t / 1000.0)
            val ax = (0.5 * sin(phase)).toFloat()
            val ay = (0.4 * cos(phase)).toFloat()
            val az = GRAVITY + (2.0 * sin(phase)).toFloat()
            if (walkDetector.onSample(ax, ay, az, t) == ShakeDetectionResult.TRIGGERED) walkTriggers += t
        }
        assertTrue("Yürüme tetiklememeli: $walkTriggers", walkTriggers.isEmpty())

        val runDetector = ShakeDetector()
        val runTriggers = mutableListOf<Long>()
        // Koşma: 2.8 Hz, tek dikey eksen baskın (4.8 m/s²), yatay eksenler küçük (0.7 m/s²)
        for (t in 0L..5_000L step 20L) {
            val phase = 2.0 * PI * 2.8 * (t / 1000.0)
            val ax = (0.7 * sin(phase)).toFloat()
            val ay = (0.6 * cos(phase)).toFloat()
            val az = GRAVITY + (4.8 * sin(phase)).toFloat()
            if (runDetector.onSample(ax, ay, az, t) == ShakeDetectionResult.TRIGGERED) runTriggers += t
        }
        assertTrue("Tek eksenli koşu hareketi tetiklememeli: $runTriggers", runTriggers.isEmpty())
    }

    @Test
    fun idleAndSlowOrientationRotationDoNotTrigger() {
        val detector = ShakeDetector()
        val triggers = mutableListOf<Long>()

        // Yavaşça 90 derece çevirme (0.2 Hz -> düşük frekans, sarsıntı yok)
        for (t in 0L..5_000L step 20L) {
            val angle = 0.5 * PI * (t / 5000.0)
            val ay = (GRAVITY * sin(angle)).toFloat()
            val az = (GRAVITY * cos(angle)).toFloat()
            if (detector.onSample(0f, ay, az, t) == ShakeDetectionResult.TRIGGERED) triggers += t
        }

        assertTrue("Telefonu yavaşça çevirmek tetiklememeli: $triggers", triggers.isEmpty())
    }

    @Test
    fun sampleGapResetsWindowAndDoesNotStitchSeparateBursts() {
        val detector = ShakeDetector()
        // 2.1 sn güçlü sarsıntı (4 pencere < 6 pencere)
        val first = feedEarthquake(detector, startMs = 0L, endMs = 2_100L)
        assertTrue(first.isEmpty())

        // 1.5 sn örnek boşluğu (> 1_000 ms) -> önceki pencereler sıfırlanmalı
        val second = feedEarthquake(detector, startMs = 3_600L, endMs = 5_700L)
        assertTrue("Boşluk öncesi pencereler sonraki sarsıntıyla birleşmemeli: $second", second.isEmpty())
    }

    @Test
    fun phoneTumblingDownStairsDoesNotTrigger() {
        val detector = ShakeDetector()
        val triggers = mutableListOf<Long>()

        // Her 500 ms döngüde 160 ms havada serbest düşme (~0g) + 340 ms basamak çarpması (4 sn toplam)
        for (t in 0L..4_000L step 20L) {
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
        val triggers = feedEarthquake(detector, startMs = 0L, endMs = 19_000L)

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

    private fun feedEarthquake(
        detector: ShakeDetector,
        startMs: Long,
        endMs: Long,
    ): List<Long> {
        val triggers = mutableListOf<Long>()
        for (t in startMs..endMs step 20L) {
            val sec = t / 1000.0
            val omega = 2.0 * PI * 3.5
            val ax = (6.5 * sin(omega * sec)).toFloat()
            val ay = (5.5 * sin(omega * sec + 1.1)).toFloat()
            val az = GRAVITY + (4.0 * sin(omega * sec + 2.2)).toFloat()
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
