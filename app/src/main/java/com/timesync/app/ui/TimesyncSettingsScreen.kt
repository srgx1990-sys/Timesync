package com.timesync.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.timesync.app.data.PresetConfig
import com.timesync.app.data.TargetAppPreset

private val SpaceNavy = Color(0xFF07111F)
private val PanelNavy = Color(0xFF101F32)
private val NeonCyan = Color(0xFF55DDF5)
private val WarmOrange = Color(0xFFFFA64D)

@Composable
fun TimesyncSettingsScreen(
    config: PresetConfig,
    syncInfo: String,
    onSync: () -> Unit,
    onSelectPreset: (TargetAppPreset) -> Unit,
    onSave: (PresetConfig) -> Unit,
    onOverlayPermission: () -> Unit,
    onAccessibilityPermission: () -> Unit,
    onShowHud: () -> Unit
) {
    var hour by remember(config) { mutableStateOf(config.targetHour.toString()) }
    var minute by remember(config) { mutableStateOf(config.targetMinute.toString()) }
    var second by remember(config) { mutableStateOf(config.targetSecond.toString()) }
    var correction by remember(config) { mutableStateOf(config.t1CorrectionMs.toString()) }
    var jitter by remember(config) { mutableStateOf(config.enableGotchaMicroJitter) }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = NeonCyan,
        secondary = WarmOrange,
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
                Text("Settings", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("Precision timing system • Jakarta (WIB)", color = Color.LightGray, fontSize = 13.sp)

                Card(colors = CardDefaults.cardColors(containerColor = PanelNavy), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("TIME LINK", color = NeonCyan, fontWeight = FontWeight.Bold)
                        Text(syncInfo, color = Color(0xFFD2E3F2), fontSize = 12.sp)
                        Button(onClick = onSync, modifier = Modifier.fillMaxWidth()) { Text("SYNC TIME.IS / JAKARTA") }
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = PanelNavy), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("TARGET PROFILE", color = NeonCyan, fontWeight = FontWeight.Bold)
                        TargetAppPreset.entries.forEach { preset ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = config.preset == preset, onClick = { onSelectPreset(preset) })
                                Column {
                                    Text(preset.label, color = Color.White)
                                    Text(preset.packageName, color = Color.LightGray, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = PanelNavy), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("MISSION SCHEDULE", color = NeonCyan, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(hour, { hour = it }, label = { Text("Jam") }, modifier = Modifier.weight(1f), singleLine = true)
                            OutlinedTextField(minute, { minute = it }, label = { Text("Menit") }, modifier = Modifier.weight(1f), singleLine = true)
                            OutlinedTextField(second, { second = it }, label = { Text("Detik") }, modifier = Modifier.weight(1f), singleLine = true)
                        }
                        OutlinedTextField(
                            value = correction, onValueChange = { correction = it },
                            label = { Text("T1 correction (ms)") }, modifier = Modifier.fillMaxWidth(), singleLine = true
                        )
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text("Micro-jitter", color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text("Variasi mikro T1 saat GOTCHA", color = Color.LightGray, fontSize = 11.sp)
                            }
                            Switch(checked = jitter, onCheckedChange = { jitter = it })
                        }
                        Button(
                            onClick = {
                                onSave(config.copy(
                                    targetHour = hour.toIntOrNull()?.coerceIn(0, 23) ?: config.targetHour,
                                    targetMinute = minute.toIntOrNull()?.coerceIn(0, 59) ?: config.targetMinute,
                                    targetSecond = second.toIntOrNull()?.coerceIn(0, 59) ?: config.targetSecond,
                                    t1CorrectionMs = correction.toLongOrNull() ?: config.t1CorrectionMs,
                                    enableGotchaMicroJitter = jitter
                                ))
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = NeonCyan)
                        ) { Text("SAVE PROFILE", color = SpaceNavy, fontWeight = FontWeight.Bold) }
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = PanelNavy), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("SYSTEM ACCESS", color = NeonCyan, fontWeight = FontWeight.Bold)
                        Button(onClick = onOverlayPermission, modifier = Modifier.fillMaxWidth()) { Text("1  •  OVERLAY PERMISSION") }
                        Button(onClick = onAccessibilityPermission, modifier = Modifier.fillMaxWidth()) { Text("2  •  ACCESSIBILITY SERVICE") }
                        Button(onClick = onShowHud, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = WarmOrange)) {
                            Text("3  •  LAUNCH FLOATING HUD", color = SpaceNavy, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("TIMESYNC • FLIGHT SYSTEMS", color = Color.Gray, fontSize = 10.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}
