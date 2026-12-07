package com.connect.mobile.ui.rescuer.victims

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.connect.mobile.R
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosPacket
import kotlinx.coroutines.launch

/**
 * DEBUG ONLY (src/debug). Gerçek BLE alıcısı olmadan listeyi ve detayı elle denemek için: üç örnek afetzede
 * (doğrudan, aktarılmış, sinyali kesilmiş) ve bir saha notu yazar. Release derlemesinde karşılığı boş bir stub'dır.
 */
@Composable
fun DebugVictimSeedButton(repository: VictimRepository) {
    val scope = rememberCoroutineScope()
    OutlinedButton(
        onClick = { scope.launch { seedSampleVictims(repository) } },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.victims_debug_seed))
    }
}

/** Örnek veriyi depoya yazar. Zaman damgaları şimdiye göre ayarlanır; sinyal kaybı için biri 10 dk geride. */
internal suspend fun seedSampleVictims(repository: VictimRepository, nowMs: Long = System.currentTimeMillis()) {
    val raw = ByteArray(18)
    repository.recordCapture(
        packet = SosPacket(
            sessionId = 0x1001L,
            seqNum = 1,
            batteryPct = 80,
            headcount = 2,
            sosDurationMin = 3,
            health = HealthInfo(bloodType = BloodType.A_POS, ageGroup = AgeGroup.AGE_18_64),
        ),
        rssi = -55,
        rawPayload = raw,
        observedAtMs = nowMs,
    )
    repository.recordCapture(
        packet = SosPacket(
            sessionId = 0x1002L,
            seqNum = 4,
            batteryPct = 35,
            headcount = 1,
            hopCount = 2,
            sosDurationMin = 1,
        ),
        rssi = -80,
        rawPayload = raw,
        observedAtMs = nowMs - 60_000L,
    )
    repository.recordCapture(
        packet = SosPacket(
            sessionId = 0x1003L,
            seqNum = 2,
            batteryPct = 60,
            headcount = 4,
            sosDurationMin = 8,
        ),
        rssi = -70,
        rawPayload = raw,
        observedAtMs = nowMs - 10 * 60_000L,
    )
    repository.addFieldNote(0x1001L, "Örnek saha notu (debug)")
}
