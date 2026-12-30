package com.rx8.dash.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rx8.dash.ui.components.focusRing
import com.rx8.dash.ui.theme.LocalDashColors
import com.rx8.dash.ui.vm.AdapterDevice

/** Lists paired Bluetooth Classic devices and nearby, unpaired BLE devices. */
@Composable
fun DevicePickerDialog(
    devices: List<AdapterDevice>,
    scanning: Boolean,
    bluetoothEnabled: Boolean,
    selectedAddress: String?,
    onRefresh: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onPick: (AdapterDevice) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalDashColors.current
    LaunchedEffect(Unit) { onRefresh() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose OBD adapter") },
        text = {
            Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (devices.isEmpty()) {
                    Text(
                        when {
                            !bluetoothEnabled -> "Bluetooth is off. Enable it to scan for OBD adapters."
                            scanning -> {
                            "Scanning nearby Bluetooth devices. Keep the OBD adapter powered on."
                            }
                            else -> {
                                "No adapters found yet. Turn the OBD adapter on and scan again. BLE adapters connect " +
                                    "through this app and do not need pairing in Android settings."
                            }
                        },
                        color = c.textDim,
                    )
                }
                for (d in devices) {
                    val selected = d.address == selectedAddress
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .focusRing(RoundedCornerShape(10.dp))
                            .clickable { onPick(d) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                d.name,
                                color = if (selected) c.accent else c.text,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                fontSize = 18.sp,
                            )
                            Text(
                                (if (d.isBle) "Bluetooth LE" else "Bluetooth Classic · paired") + " · " + d.address,
                                color = c.textDim,
                                fontSize = 14.sp,
                            )
                        }
                        if (selected) Text("SELECTED", color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
        confirmButton = {
            if (bluetoothEnabled) {
                TextButton(
                    onClick = onRefresh,
                    enabled = !scanning,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(if (scanning) "Scanning..." else "Scan") }
            } else {
                TextButton(onClick = onEnableBluetooth, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Enable Bluetooth")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") }
        },
    )
}
