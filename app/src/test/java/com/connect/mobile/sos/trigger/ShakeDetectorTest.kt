package com.connect.mobile.sos.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * OSP-90 (`FR-V-07`): Gerçek AFAD 6 Şubat 2023 Mw 7.7 kuvvetli yer hareketi kayıtları
 * (`TK.4624` 0.365g Kahramanmaraş ve `TK.0120` 0.118g Adana), 1B yüksek bina salınımı ve
 * karşıt günlük hareket tuzakları (yürüme, merdiven, otur-kalk, kırmızı ışık → toprak yol,
 * hareketsizlik verisi olmadan uyanma) ile [ShakeDetector] doğrulaması.
 */
class ShakeDetectorTest {

    @Test
    fun realAfadKahramanmarasTk4624TriggersUprightTiltedAndAt25Hz() {
        val tk4624 = loadAfadCsv("/seismic/afad_tk_4624_20230206_mw77_50hz.csv")
        assertTrue("AFAD TK.4624 kaydı yüklü olmalı", tk4624.size >= 2_000)

        // 1. Düz masa/komodin (0.365g gerçek AFAD kaydı)
        val uprightTriggers = feedRecords(tk4624)
        assertEquals("Gerçek AFAD TK.4624 (0.365g) tetiklemeli: $uprightTriggers", 1, uprightTriggers.size)

        // 2. 40° eğik şarj standında telefon (gerçek AFAD kaydı döndürülmüş)
        val tiltedTriggers = feedRecords(tk4624, tiltPhone = true)
        assertEquals("Gerçek AFAD TK.4624 (40° eğik stand) tetiklemeli: $tiltedTriggers", 1, tiltedTriggers.size)

        // 3. Değişken örnekleme hızı (25 Hz alt-örnekleme)
        val downsampled25Hz = tk4624.filterIndexed { idx, _ -> idx % 2 == 0 }
        val triggers25Hz = feedRecords(downsampled25Hz)
        assertEquals("Gerçek AFAD TK.4624 @ 25Hz tetiklemeli: $triggers25Hz", 1, triggers25Hz.size)
    }

    @Test
    fun realAfadTk4624ScaledTo025gTriggersAndLowIntensityDoesNot() {
        val tk4624 = loadAfadCsv("/seismic/afad_tk_4624_20230206_mw77_50hz.csv")

        // 0.365g -> 0.25g ölçekli gerçek AFAD dalga formu tetiklemeli
        val scale025g = 0.25f / 0.365f
        val triggers025g = feedRecords(tk4624, scale = scale025g)
        assertEquals("0.25g ölçekli gerçek AFAD dalga formu tetiklemeli: $triggers025g", 1, triggers025g.size)

        // 0.365g -> 0.10g hafif sarsıntı tetiklememeli
        val scale010g = 0.10f / 0.365f
        val triggers010g = feedRecords(tk4624, scale = scale010g)
        assertTrue("0.10g hafif sarsıntı tetiklememeli: $triggers010g", triggers010g.isEmpty())
    }

    @Test
    fun realAfadAdanaTk0120LowIntensityRecordDoesNotTriggerAndLateMainShockAt040gTriggers() {
        val tk0120 = loadAfadCsv("/seismic/afad_tk_0120_20230206_mw77_50hz.csv")
        assertTrue("AFAD TK.0120 kaydı yüklü olmalı", tk0120.size >= 3_000)

        val uprightTriggers = feedRecords(tk0120)
        assertTrue("Gerçek AFAD TK.0120 (0.114g uzak istasyon) tetiklememeli: $uprightTriggers", uprightTriggers.isEmpty())

        val tiltedTriggers = feedRecords(tk0120, tiltPhone = true)
        assertTrue("Gerçek AFAD TK.0120 (eğik) tetiklememeli: $tiltedTriggers", tiltedTriggers.isEmpty())

        // Uzun kırılmalı depremde 30 sn'den uzun hafif ön titreşim ardından gelen 0.40g ana S-dalgası
        // (t=56..61s) 90 sn değerlendirme bütçesi sayesinde kaçırılmadan tetiklemeli.
        val scale040g = 0.40f / 0.114f
        val lateMainShockUpright = feedRecords(tk0120, scale = scale040g)
        assertEquals(
            "Geç gelen 0.40g ana şok (TK.0120 ölçekli, düz) tetiklemeli: $lateMainShockUpright",
            1,
            lateMainShockUpright.size,
        )
        val lateMainShockTilted = feedRecords(tk0120, scale = scale040g, tiltPhone = true)
        assertEquals(
            "Geç gelen 0.40g ana şok (TK.0120 ölçekli, 40° eğik) tetiklemeli: $lateMainShockTilted",
            1,
            lateMainShockTilted.size,
        )
    }

    @Test
    fun oneDimensionalHighRiseOneHzSwayTriggersAfterStillness() {
        val upright = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                Triple(0f, 0f, GRAVITY)
            } else {
                Triple((0.25 * GRAVITY * sin(2.0 * PI * 1.0 * sec)).toFloat(), 0f, GRAVITY)
            }
        }
        assertEquals("Tek yönlü 1 Hz 0.25g yüksek bina salınımı (düz) tetiklemeli: $upright", 1, upright.size)

        val tilted = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                rotatePhone(0.0, 0.0, GRAVITY.toDouble())
            } else {
                rotatePhone(0.25 * GRAVITY * sin(2.0 * PI * 1.0 * sec), 0.0, GRAVITY.toDouble())
            }
        }
        assertEquals("Tek yönlü 1 Hz 0.25g yüksek bina salınımı (eğik stand) tetiklemeli: $tilted", 1, tilted.size)
    }

    @Test
    fun midRiseTwoHzResonantBuildingAndTableHorizontalShakeTriggerAfterStillness() {
        // 5 katlı bina rezonansı (~2.0 Hz yatay, 0.30g) — yürüyüş frekans bandında olmasına rağmen
        // dikey yürüyüş zıplaması olmadığı için reddedilmemeli.
        val resonantBuildingUpright = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                Triple(0f, 0f, GRAVITY)
            } else {
                Triple(
                    (0.30 * GRAVITY * sin(2.0 * PI * 2.0 * sec)).toFloat(),
                    (0.05 * GRAVITY * cos(2.0 * PI * 2.0 * sec)).toFloat(),
                    (GRAVITY + 0.015 * GRAVITY * sin(2.0 * PI * 4.0 * sec)).toFloat(),
                )
            }
        }
        assertEquals(
            "5 katlı bina 2.0 Hz yatay rezonansı (düz) tetiklemeli: $resonantBuildingUpright",
            1,
            resonantBuildingUpright.size,
        )

        val resonantBuildingTilted = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                rotatePhone(0.0, 0.0, GRAVITY.toDouble())
            } else {
                rotatePhone(
                    0.30 * GRAVITY * sin(2.0 * PI * 2.0 * sec),
                    0.05 * GRAVITY * cos(2.0 * PI * 2.0 * sec),
                    GRAVITY + 0.015 * GRAVITY * sin(2.0 * PI * 4.0 * sec),
                )
            }
        }
        assertEquals(
            "5 katlı bina 2.0 Hz yatay rezonansı (eğik stand) tetiklemeli: $resonantBuildingTilted",
            1,
            resonantBuildingTilted.size,
        )

        // Masada duran telefonun yalnızca yatay olarak 2.2 Hz ritmik sallanması
        val horizontalTableShake = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                Triple(0f, 0f, GRAVITY)
            } else {
                Triple(
                    (0.35 * GRAVITY * sin(2.0 * PI * 2.2 * sec)).toFloat(),
                    0f,
                    (GRAVITY + 0.015 * GRAVITY * sin(2.0 * PI * 2.2 * sec)).toFloat(),
                )
            }
        }
        assertEquals(
            "2.2 Hz yatay masa salınımı tetiklemeli: $horizontalTableShake",
            1,
            horizontalTableShake.size,
        )
    }

    @Test
    fun alreadyMovingWalkingStairsAndRunningDoNotTrigger() {
        val walking = simulate(durationMs = 20_000L) { sec ->
            Triple(
                (1.2 * sin(2.0 * PI * 1.9 * sec)).toFloat(),
                (0.9 * cos(2.0 * PI * 1.9 * sec)).toFloat(),
                (GRAVITY + 3.2 * sin(2.0 * PI * 1.9 * sec)).toFloat(),
            )
        }
        assertTrue("Cepte normal yürüyüş tetiklememeli: $walking", walking.isEmpty())

        val stairs = simulate(durationMs = 20_000L) { sec ->
            Triple(
                (1.6 * sin(2.0 * PI * 2.1 * sec)).toFloat(),
                (1.3 * cos(2.0 * PI * 2.1 * sec)).toFloat(),
                (GRAVITY + 4.5 * sin(2.0 * PI * 2.1 * sec)).toFloat(),
            )
        }
        assertTrue("Merdiven çıkma tetiklememeli: $stairs", stairs.isEmpty())

        val running = simulate(durationMs = 20_000L) { sec ->
            rotatePhone(
                1.8 * sin(2.0 * PI * 1.4 * sec),
                1.4 * cos(2.0 * PI * 2.8 * sec),
                if ((sec % 0.35) < 0.09) 2.5 else GRAVITY + 8.0 * sin(2.0 * PI * 2.8 * sec),
            )
        }
        assertTrue("Cepte koşu tetiklememeli: $running", running.isEmpty())
    }

    @Test
    fun sittingStillThenStandingUpToWalkOrStairsDoesNotTrigger() {
        // Tuzak A: 12 sn otururken hareketsiz -> ayağa kalkıp (55° yönelim değişimi) yürümeye başlama
        val sitStandWalk = simulate(durationMs = 22_000L) { sec ->
            if (sec < 12.0) {
                Triple(0f, (GRAVITY * sin(0.95)).toFloat(), (GRAVITY * cos(0.95)).toFloat())
            } else {
                Triple(
                    (1.4 * sin(2.0 * PI * 2.0 * sec)).toFloat(),
                    (1.0 * cos(2.0 * PI * 2.0 * sec)).toFloat(),
                    (GRAVITY + 3.8 * sin(2.0 * PI * 2.0 * sec)).toFloat(),
                )
            }
        }
        assertTrue("Oturup kalkarak yürümeye başlama tetiklememeli: $sitStandWalk", sitStandWalk.isEmpty())

        // Tuzak B: 12 sn hareketsiz (yönelim değişmeden!) -> düzenli 2 Hz yürüyüş / merdiven ritmi
        val stillNoTiltToWalk = simulate(durationMs = 22_000L) { sec ->
            if (sec < 12.0) {
                Triple(0f, 0f, GRAVITY)
            } else {
                val ph = 2.0 * PI * 2.0 * sec
                Triple(
                    (1.3 * sin(ph) + 0.5 * sin(2.0 * ph)).toFloat(),
                    (0.9 * cos(ph)).toFloat(),
                    (GRAVITY + 3.5 * sin(ph) + 1.2 * cos(2.0 * ph)).toFloat(),
                )
            }
        }
        assertTrue(
            "Hareketsizlikten yönelim değişmeden düzenli yürüyüş/merdivene geçiş tetiklememeli: $stillNoTiltToWalk",
            stillNoTiltToWalk.isEmpty(),
        )

        // Tuzak C: Yaya geçidinde 12 sn bekleyip el sallayarak yürümeye veya ceket cebinde yürümeye başlama
        // (adım frekansı 1.9 Hz dikey + yarı-frekans 0.95 Hz sol/sağ kol/kalça salınımı + %6 ritim sapması)
        val rng = Random(123L)
        val jitterValues = DoubleArray(1_400) { rng.nextGaussian() * 0.06 }
        val noiseX = DoubleArray(1_400) { rng.nextGaussian() * 0.5 }
        val noiseY = DoubleArray(1_400) { rng.nextGaussian() * 0.5 }
        val noiseZ = DoubleArray(1_400) { rng.nextGaussian() * 0.5 }
        var phase = 0.0
        val handSwingWalk = simulate(durationMs = 26_000L) { sec ->
            val idx = ((sec * 50.0).toInt()).coerceIn(0, jitterValues.lastIndex)
            if (sec < 12.0) {
                rotatePhone(0.05 * sin(sec), 0.05 * cos(sec), GRAVITY.toDouble())
            } else {
                phase += 2.0 * PI * 1.9 * (1.0 + jitterValues[idx]) * 0.02
                val av = 2.5 * sin(phase) + 0.85 * sin(2.0 * phase + 0.4)
                val ap = 2.8 * sin(phase * 0.5 + 0.3) + 1.4 * sin(phase)
                val ml = 1.5 * sin(phase * 0.5)
                rotatePhone(ml + noiseX[idx], ap + noiseY[idx], GRAVITY + av + noiseZ[idx])
            }
        }
        assertTrue(
            "Yaya geçidinde bekleyip elde sallayarak yürümeye başlama tetiklememeli: $handSwingWalk",
            handSwingWalk.isEmpty(),
        )
    }

    @Test
    fun redLightStillnessFollowedByDirtRoadVehicleDrivingDoesNotTrigger() {
        val rng = Random(7L)
        val bumps = List(1_200) {
            Triple(rng.nextGaussian() * 0.8, rng.nextGaussian() * 0.7, rng.nextGaussian() * 2.2)
        }

        val uprightRedLightDirt = simulate(durationMs = 22_000L) { sec ->
            if (sec < 12.0) {
                Triple(
                    (0.03 * sin(40.0 * sec)).toFloat(),
                    (0.03 * cos(40.0 * sec)).toFloat(),
                    (GRAVITY + 0.05 * sin(30.0 * sec)).toFloat(),
                )
            } else {
                val (nx, ny, nz) = bumps[(sec * 50.0).toInt() % bumps.size]
                Triple(
                    nx.toFloat(),
                    ny.toFloat(),
                    (GRAVITY + nz + 2.5 * sin(2.0 * PI * 4.5 * sec)).toFloat(),
                )
            }
        }
        assertTrue("Kırmızı ışıkta 12 sn bekleyip toprak yola girme (düz) tetiklememeli: $uprightRedLightDirt", uprightRedLightDirt.isEmpty())

        val tiltedRedLightDirt = simulate(durationMs = 22_000L) { sec ->
            if (sec < 12.0) {
                rotatePhone(0.03 * sin(40.0 * sec), 0.03 * cos(40.0 * sec), GRAVITY + 0.05 * sin(30.0 * sec))
            } else {
                val (nx, ny, nz) = bumps[(sec * 50.0).toInt() % bumps.size]
                rotatePhone(nx, ny, GRAVITY + nz + 2.5 * sin(2.0 * PI * 4.5 * sec))
            }
        }
        assertTrue("Kırmızı ışıkta 12 sn bekleyip toprak yola girme (eğik tutucu) tetiklememeli: $tiltedRedLightDirt", tiltedRedLightDirt.isEmpty())
    }

    @Test
    fun wakeWithoutPriorObservedStillnessFailsClosedAndDoesNotTrigger() {
        // Tuzak E: Uyku sonrası FIFO'da hareketsizlik verisi yok -> doğrudan güçlü sarsıntı gelse bile tetiklenmez
        val noStillness = simulate(durationMs = 8_000L) { sec ->
            Triple(
                (0.35 * GRAVITY * sin(2.0 * PI * 2.5 * sec)).toFloat(),
                (0.30 * GRAVITY * cos(2.0 * PI * 2.5 * sec)).toFloat(),
                GRAVITY,
            )
        }
        assertTrue("Öncesinde gözlemlenmiş hareketsizlik olmadan tetiklenmemeli: $noStillness", noStillness.isEmpty())
    }

    @Test
    fun stillnessFollowedByPickupShakeDropOrStairsTumbleDoesNotTrigger() {
        // Masadan eline alıp sallama (yönelim ~45° değişir)
        val pickupShake = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                Triple(0f, 0f, GRAVITY)
            } else {
                Triple(
                    (4.0 * sin(2.0 * PI * 3.0 * sec)).toFloat(),
                    (GRAVITY * sin(0.8) + 3.0 * cos(2.0 * PI * 3.0 * sec)).toFloat(),
                    (GRAVITY * cos(0.8)).toFloat(),
                )
            }
        }
        assertTrue("Masadan eline alıp sallama tetiklememeli: $pickupShake", pickupShake.isEmpty())

        // Masadan tek düşme + çarpma
        val dropImpact = simulate(durationMs = 20_000L) { sec ->
            when {
                sec < 12.0 -> Triple(0f, 0f, GRAVITY)
                sec < 12.35 -> Triple(0.1f, -0.1f, 0.2f)
                sec < 12.45 -> Triple(28f, -22f, 30f)
                else -> Triple(0.05f, -0.05f, GRAVITY)
            }
        }
        assertTrue("Masadan tek düşme ve çarpma tetiklememeli: $dropImpact", dropImpact.isEmpty())
    }

    @Test
    fun handHoldMicroTremorAndGentleWristRockingDoNotTrigger() {
        // 1. Elde tutarken oluşan mikro-titreme (~0.16 m/s² RMS) hareketsizlik ön koşulunu (0.12)
        //    geçmemeli; ardından elde sallansa bile tetiklememeli.
        val handHeldThenShake = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                Triple((0.22 * sin(2.0 * PI * 0.9 * sec)).toFloat(), 0f, GRAVITY)
            } else {
                Triple((2.5 * sin(2.0 * PI * 1.6 * sec)).toFloat(), 0f, GRAVITY)
            }
        }
        assertTrue("Elde bekleyip sallama tetiklememeli: $handHeldThenShake", handHeldThenShake.isEmpty())

        // 2. Masada 12 sn hareketsiz kaldıktan sonra bilekle ±15° ileri-geri çevirme (saf dönme:
        //    yerçekimini yataya 2.5 m/s² gibi yansıtır ama |a| ≈ 9.81 sabit kalır) -> reddedilmeli.
        val wristRock15Deg = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                Triple(0f, 0f, GRAVITY)
            } else {
                val theta = Math.toRadians(15.0 * sin(2.0 * PI * 1.5 * sec))
                Triple((GRAVITY * sin(theta)).toFloat(), 0f, (GRAVITY * cos(theta)).toFloat())
            }
        }
        assertTrue("Elde ±15° bilek çevirme/salınımı tetiklememeli: $wristRock15Deg", wristRock15Deg.isEmpty())

        // 3. Masada 12 sn hareketsiz kaldıktan sonra telefonu 18° çevirme -> 12° eğim eşiğiyle iptal
        val gentleTurn18Deg = simulate(durationMs = 20_000L) { sec ->
            if (sec < 12.0) {
                Triple(0f, 0f, GRAVITY)
            } else {
                val theta = Math.toRadians(18.0 + 4.0 * sin(2.0 * PI * 1.2 * sec))
                Triple((GRAVITY * sin(theta)).toFloat(), 0f, (GRAVITY * cos(theta)).toFloat())
            }
        }
        assertTrue("Telefonu hafifçe 18° çevirme tetiklememeli: $gentleTurn18Deg", gentleTurn18Deg.isEmpty())
    }

    @Test
    fun sampleGapDisarmsStillnessAndNonFiniteSamplesAreIgnoredSafely() {
        val detector = ShakeDetector()
        // 12 sn hareketsizlik -> hazırlanır
        for (t in 0L..12_000L step 20L) {
            detector.onSample(0f, 0f, GRAVITY, t)
        }
        // NaN/Infinity yok sayılır, durumu bozmaz
        assertEquals(ShakeDetectionResult.NONE, detector.onSample(Float.NaN, 0f, GRAVITY, 12_020L))
        assertEquals(ShakeDetectionResult.NONE, detector.onSample(0f, Float.POSITIVE_INFINITY, GRAVITY, 12_040L))

        // 1.5 sn örnek boşluğu (> 1_000 ms) -> hareketsizlik hazırlığı sıfırlanmalı (fail-closed)
        val triggersAfterGap = mutableListOf<Long>()
        for (t in 13_600L..18_000L step 20L) {
            val sec = t / 1000.0
            val res = detector.onSample(
                (0.30 * GRAVITY * sin(2.0 * PI * 1.0 * sec)).toFloat(),
                0f,
                GRAVITY,
                t,
            )
            if (res == ShakeDetectionResult.TRIGGERED) triggersAfterGap += t
        }
        assertTrue("Boşluk sonrası hareketsizlik sıfırlanmalıydı: $triggersAfterGap", triggersAfterGap.isEmpty())
    }

    @Test
    fun cooldownAndReArmRequireBothCooldownExpiryAndFreshStillness() {
        val tk4624 = loadAfadCsv("/seismic/afad_tk_4624_20230206_mw77_50hz.csv")
        val detector = ShakeDetector(ShakeDetectorConfig(cooldownMs = 15_000L))
        val triggers = mutableListOf<Long>()

        // İlk gerçek AFAD depremi
        for (r in tk4624) {
            if (detector.onSample(r.east, r.north, GRAVITY + r.up, r.tMs) == ShakeDetectionResult.TRIGGERED) {
                triggers += r.tMs
            }
        }
        assertEquals(1, triggers.size)

        // 16 sn hareketsizlik + 2. gerçek AFAD depremi (soğuma doldu + taze hareketsizlik gözlendi)
        val offsetMs = tk4624.last().tMs + 20L
        for (r in tk4624) {
            val t = offsetMs + r.tMs
            if (detector.onSample(r.east, r.north, GRAVITY + r.up, t) == ShakeDetectionResult.TRIGGERED) {
                triggers += t
            }
        }
        assertEquals("Soğuma + taze hareketsizlik sonrası 2. deprem tetiklemeli: $triggers", 2, triggers.size)
        assertTrue(triggers[1] - triggers[0] >= 15_000L)
    }

    @Test
    fun shakeMonitorConfigEnforcesSafeConfigurableBounds() {
        val custom = ShakeMonitorConfig(samplingPeriodUs = 40_000, maxReportLatencyUs = 250_000, wakeWindowMs = 10_000L)
        assertEquals(40_000, custom.samplingPeriodUs)
        assertEquals(250_000, custom.maxReportLatencyUs)
        assertEquals(10_000L, custom.wakeWindowMs)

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

    private data class AccelRecord(
        val tMs: Long,
        val east: Float,
        val north: Float,
        val up: Float,
    )

    private fun loadAfadCsv(resourcePath: String): List<AccelRecord> {
        val stream = javaClass.getResourceAsStream(resourcePath)
        assertNotNull("AFAD test kaynağı bulunamadı: $resourcePath", stream)
        return stream!!.bufferedReader().useLines { lines ->
            lines
                .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("t_ms") }
                .map { line ->
                    val cols = line.split(",")
                    AccelRecord(
                        tMs = cols[0].toLong(),
                        east = cols[1].toFloat(),
                        north = cols[2].toFloat(),
                        up = cols[3].toFloat(),
                    )
                }
                .toList()
        }
    }

    private fun feedRecords(
        records: List<AccelRecord>,
        scale: Float = 1f,
        tiltPhone: Boolean = false,
        detector: ShakeDetector = ShakeDetector(),
    ): List<Long> {
        val triggers = mutableListOf<Long>()
        for (r in records) {
            val e = r.east * scale
            val n = r.north * scale
            val z = GRAVITY + r.up * scale
            val (x, y, zOut) = if (tiltPhone) {
                rotatePhone(e.toDouble(), n.toDouble(), z.toDouble())
            } else {
                Triple(e, n, z)
            }
            if (detector.onSample(x, y, zOut, r.tMs) == ShakeDetectionResult.TRIGGERED) {
                triggers += r.tMs
            }
        }
        return triggers
    }

    private fun simulate(
        dtMs: Long = 20L,
        durationMs: Long = 20_000L,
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
        val ax = 0.65
        val ay = 0.40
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

    private companion object {
        const val GRAVITY = 9.81f
    }
}
