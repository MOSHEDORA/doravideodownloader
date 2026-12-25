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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cliptube.mobile.ClipTubeApp
import com.cliptube.mobile.engine.TelegramBotEngine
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

    var token by remember { mutableStateOf(settings.telegramToken) }
    var showToken by remember { mutableStateOf(false) }
    var chatIds by remember { mutableStateOf(settings.allowedChatIdsRaw) }
    var testingToken by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    var pairingEnabled by remember { mutableStateOf(settings.pairingPinEnabled) }
    var pairingPin by remember { mutableStateOf(settings.pairingPin) }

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
        // Telegram Bot Credentials
        item {
            SettingsCard("Telegram Bot Connection") {
                Text(
                    "Enter your @BotFather token and allowed Chat IDs. Credentials are stored privately on this device only.",
                    fontSize = 12.sp,
                    color = CtColors.Muted
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    singleLine = true,
                    label = { Text("Bot Token") },
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle token visibility",
                                tint = CtColors.Muted
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = settingsFieldColors()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = chatIds,
                    onValueChange = { chatIds = it },
                    singleLine = true,
                    label = { Text("Authorized Chat IDs (comma-separated)") },
                    placeholder = { Text("e.g. 660352791, 123456789") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = settingsFieldColors()
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            testingToken = true
                            testResult = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    TelegramBotEngine(context, settings, ClipTubeApp.instance.downloadEngine).verifyToken(token)
                                }
                                testingToken = false
                                testResult = res.fold(
                                    onSuccess = { "✅ Connected: $it" },
                                    onFailure = { "❌ ${it.message}" }
                                )
                            }
                        },
                        enabled = !testingToken,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CtColors.Border)
                    ) {
                        if (testingToken) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Test Token")
                        }
                    }
                    Button(
                        onClick = {
                            settings.telegramToken = token
                            settings.allowedChatIdsRaw = chatIds
                            ClipTubeHostService.restartBot(context)
                            Toast.makeText(context, "Saved Telegram settings", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CtColors.BrandRed)
                    ) {
                        Icon(Icons.Rounded.Save, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save & Apply", fontWeight = FontWeight.Bold)
                    }
                }
                testResult?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, fontSize = 12.sp, color = if (it.startsWith("✅")) CtColors.Green else CtColors.Error)
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                TelegramBotEngine(context, settings, ClipTubeApp.instance.downloadEngine).deleteWebhook(token)
                            }
                            res.onSuccess {
                                Toast.makeText(context, "Cloud webhook cleared — mobile polling ready!", Toast.LENGTH_SHORT).show()
                                ClipTubeHostService.restartBot(context)
                            }.onFailure {
                                Toast.makeText(context, "Error: ${it.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CtColors.Border)
                ) {
                    Text("Switch from Webhook → Mobile Polling", fontSize = 12.5.sp)
                }
            }
        }

        // Multi-device Pairing PIN
        item {
            SettingsCard("Multi-Device Telegram Pairing") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Allow /pair <PIN>", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CtColors.Text)
                        Text(
                            "Let other Telegram accounts authorize themselves using this 6-digit PIN.",
                            fontSize = 12.sp,
                            color = CtColors.Muted
                        )
                    }
                    Switch(
                        checked = pairingEnabled,
                        onCheckedChange = {
                            pairingEnabled = it
                            settings.pairingPinEnabled = it
                        },
                        colors = switchColors()
                    )
                }
                if (pairingEnabled) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "PIN: $pairingPin",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            color = CtColors.BrandCoral
                        )
                        OutlinedButton(
                            onClick = { pairingPin = settings.regeneratePairingPin() },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, CtColors.Border)
                        ) {
                            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New PIN")
                        }
                    }
                }
            }
        }

        // LAN Web Dashboard
        item {
            SettingsCard("Wi-Fi / LAN Web Dashboard") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Enable LAN Server", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CtColors.Text)
                        Text("Serve browser dashboard & QR code on local Wi-Fi.", fontSize = 12.sp, color = CtColors.Muted)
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
                        label = { Text("Optional Access PIN") },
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
                        Toast.makeText(context, "LAN server updated", Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CtColors.CardAlt),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Apply LAN Settings", color = CtColors.Text)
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
                        Text("Resume Telegram bot automatically after phone restarts.", fontSize = 12.sp, color = CtColors.Muted)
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
                    Text("Disable Battery Optimization (Keep Bot Alive)")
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
