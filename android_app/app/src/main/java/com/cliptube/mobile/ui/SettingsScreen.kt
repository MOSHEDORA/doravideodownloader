package com.cliptube.mobile.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cliptube.mobile.ClipTubeApp
import com.cliptube.mobile.service.ClipTubeHostService
import com.cliptube.mobile.state.HostState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { ClipTubeApp.instance.settings }
    val snap by HostState.snapshot.collectAsStateWithLifecycle()

    var tunnelEnabled by remember { mutableStateOf(settings.internetTunnelEnabled) }
    var lanEnabled by remember { mutableStateOf(settings.lanEnabled) }
    var lanPort by remember { mutableStateOf(settings.lanPort.toString()) }
    var lanPin by remember { mutableStateOf(settings.lanPin) }

    var autoBoot by remember { mutableStateOf(settings.autoStartOnBoot) }
    var updatingEngine by remember { mutableStateOf(false) }
    var cookiesText by remember { mutableStateOf("") }
    var hasCookies by remember { mutableStateOf(settings.hasCookiesTxt()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Remote Access (Internet HTTPS Tunnel + Local Wi-Fi)
        item {
            SettingsCard("Remote Access (Internet & Wi-Fi)") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Internet HTTPS Tunnel", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CtColors.Text)
                        Text(
                            "Expose the dashboard over a public HTTPS URL so devices anywhere on the internet can connect.",
                            fontSize = 12.sp,
                            color = CtColors.Muted
                        )
                    }
                    Switch(
                        checked = tunnelEnabled,
                        onCheckedChange = {
                            tunnelEnabled = it
                            settings.internetTunnelEnabled = it
                            ClipTubeHostService.refreshTunnel(context)
                        },
                        colors = switchColors()
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Local Wi-Fi Access", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CtColors.Text)
                        Text("Also allow direct connections from devices on the same Wi-Fi.", fontSize = 12.sp, color = CtColors.Muted)
                    }
                    Switch(
                        checked = lanEnabled,
                        onCheckedChange = {
                            lanEnabled = it
                            settings.lanEnabled = it
                            ClipTubeHostService.refreshLan(context)
                        },
                        colors = switchColors()
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = lanPort,
                        onValueChange = { lanPort = it.filter { c -> c.isDigit() } },
                        singleLine = true,
                        label = { Text("Port") },
                        modifier = Modifier.width(110.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = settingsFieldColors()
                    )
                    OutlinedTextField(
                        value = lanPin,
                        onValueChange = { lanPin = it },
                        singleLine = true,
                        label = { Text("Dashboard Access PIN (recommended)") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = settingsFieldColors()
                    )
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        settings.lanPort = lanPort.toIntOrNull() ?: 5050
                        settings.lanPin = lanPin
                        ClipTubeHostService.refreshLan(context)
                        Toast.makeText(context, "Remote access settings saved", Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CtColors.BrandRed),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Remote Access Settings", fontWeight = FontWeight.Bold)
                }
            }
        }

        // Background Reliability & Engine Updater
        item {
            SettingsCard("Background Reliability & Engine") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-start on Reboot", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CtColors.Text)
                        Text("Resume bot & internet tunnel automatically after phone restarts.", fontSize = 12.sp, color = CtColors.Muted)
                    }
                    Switch(
                        checked = autoBoot,
                        onCheckedChange = {
                            autoBoot = it
                            settings.autoStartOnBoot = it
                        },
                        colors = switchColors()
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            runCatching {
                                val intent = Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            }.onFailure {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CtColors.Border)
                ) {
                    Icon(Icons.Rounded.BatteryChargingFull, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Disable Battery Optimization (Keep Alive)")
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        updatingEngine = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { ClipTubeApp.instance.downloadEngine.updateYtDlp() }
                            }
                            updatingEngine = false
                            res.onSuccess {
                                Toast.makeText(context, "yt-dlp: $it", Toast.LENGTH_LONG).show()
                            }.onFailure {
                                Toast.makeText(context, "Update failed: ${it.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    enabled = !updatingEngine,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CtColors.CardAlt)
                ) {
                    if (updatingEngine) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("Updating yt-dlp…")
                    } else {
                        Text("Update yt-dlp Now (current: ${snap.ytDlpVersion})", color = CtColors.Text)
                    }
                }
            }
        }

        // Optional cookies.txt for age-restricted YouTube / Instagram / Facebook
        item {
            SettingsCard("Optional cookies.txt") {
                Text(
                    if (hasCookies) "Saved privately on device. Used automatically for YouTube/Instagram/Facebook."
                    else "Paste Netscape cookies.txt content if a site requires login.",
                    fontSize = 12.sp,
                    color = if (hasCookies) CtColors.Green else CtColors.Muted
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = cookiesText,
                    onValueChange = { cookiesText = it },
                    placeholder = { Text("# Netscape HTTP Cookie File…") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = settingsFieldColors()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            if (cookiesText.isNotBlank()) {
                                settings.saveCookiesTxt(cookiesText)
                                hasCookies = settings.hasCookiesTxt()
                                cookiesText = ""
                                Toast.makeText(context, "cookies.txt saved", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CtColors.CardAlt),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Save Cookies", color = CtColors.Text)
                    }
                    if (hasCookies) {
                        OutlinedButton(
                            onClick = {
                                settings.clearCookiesTxt()
                                hasCookies = false
                                Toast.makeText(context, "Cookies cleared", Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, CtColors.Border)
                        ) {
                            Text("Clear", color = CtColors.Error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Surface(
        color = CtColors.Card,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, CtColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CtColors.Text)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun settingsFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = CtColors.BrandRed,
    unfocusedBorderColor = CtColors.Border,
    focusedTextColor = CtColors.Text,
    unfocusedTextColor = CtColors.Text,
    focusedContainerColor = Color(0xFF0C0E12),
    unfocusedContainerColor = Color(0xFF0C0E12),
    cursorColor = CtColors.BrandCoral
)

@Composable
private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = CtColors.BrandRed,
    uncheckedThumbColor = CtColors.Muted,
    uncheckedTrackColor = CtColors.CardAlt
)
