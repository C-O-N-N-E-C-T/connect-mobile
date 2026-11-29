package com.connect.mobile.ui.sos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** OSP-106/107: yalnızca debug derlemesi. Geri sayımı başlatır ve nöbeti kapatır (test için). */
@Composable
fun DebugSosTriggerButton(onTrigger: () -> Unit, onStopStandby: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(onClick = onTrigger, modifier = Modifier.fillMaxWidth()) {
            Text("DEBUG: geri sayımı başlat")
        }
        OutlinedButton(onClick = onStopStandby, modifier = Modifier.fillMaxWidth()) {
            Text("DEBUG: nöbeti kapat")
        }
    }
}
