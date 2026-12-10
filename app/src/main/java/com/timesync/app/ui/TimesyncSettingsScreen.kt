package com.timesync.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SpaceNavy = Color(0xFF07111F)
private val PanelNavy = Color(0xFF101F32)
private val NeonCyan = Color(0xFF55DDF5)

@Composable
fun TimesyncSettingsScreen(
    syncInfo: String,
    onSync: () -> Unit,
    onOverlayPermission: () -> Unit,
    onShowClock: () -> Unit,
    onOpenEngineSettings: () -> Unit
) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = NeonCyan,
        background = SpaceNavy,
        surface = PanelNavy,
        onPrimary = SpaceNavy,
        onBackground = Color.White,
        onSurface = Color.White
    )) {
        Surface(modifier = Modifier.fillMaxSize(), color = SpaceNavy) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("TIMESYNC / MISSION CONTROL", color = NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Time Settings", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("Sinkronisasi waktu presisi • Jakarta (WIB)", color = Color.LightGray, fontSize = 13.sp)

                Card(colors = CardDefaults.cardColors(containerColor = PanelNavy), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("TIME LINK", color = NeonCyan, fontWeight = FontWeight.Bold)
                        Text(syncInfo, color = Color(0xFFD2E3F2), fontSize = 12.sp)
                        Button(onClick = onSync, modifier = Modifier.fillMaxWidth()) {
                            Text("SYNC TIME.IS / JAKARTA")
                        }
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = PanelNavy), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("AUTOMATION HUD", color = NeonCyan, fontWeight = FontWeight.Bold)
                        Text(
                            "Buka HUD mengambang dengan marker T1/T2, TEST, SPAM, dan Start/Stop WAR. Mesin klik tidak berjalan sampai tombol mode ditekan.",
                            color = Color(0xFFD2E3F2),
                            fontSize = 13.sp
                        )
                        Button(onClick = onOverlayPermission, modifier = Modifier.fillMaxWidth()) {
                            Text("OVERLAY PERMISSION")
                        }
                        Button(onClick = onShowClock, modifier = Modifier.fillMaxWidth()) {
                            Text("SHOW FLOATING HUD + TARGETS")
                        }
                        Button(onClick = onOpenEngineSettings, modifier = Modifier.fillMaxWidth()) {
                            Text("OPEN ENGINE SETTINGS")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("TIMESYNC • CREATED BY SKIPPER", color = Color.Gray, fontSize = 10.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}
