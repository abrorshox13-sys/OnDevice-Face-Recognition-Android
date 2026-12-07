package com.ml.shubham0204.facenet_android.presentation.screens.detect_screen

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import com.ml.shubham0204.facenet_android.DoorConfig
import com.ml.shubham0204.facenet_android.R
import com.ml.shubham0204.facenet_android.presentation.components.AppAlertDialog
import com.ml.shubham0204.facenet_android.presentation.components.DelayedVisibility
import com.ml.shubham0204.facenet_android.presentation.components.FaceDetectionOverlay
import com.ml.shubham0204.facenet_android.presentation.components.createAlertDialog
import com.ml.shubham0204.facenet_android.presentation.theme.FaceNetAndroidTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.compose.koinViewModel

private val cameraPermissionStatus = mutableStateOf(false)
private lateinit var cameraPermissionLauncher: ManagedActivityResultLauncher<String, Boolean>

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetectScreen(onOpenFaceListClick: (() -> Unit)) {
    val viewModel: DetectScreenViewModel = koinViewModel()
    val context = LocalContext.current

    var showPinDialog by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf("") }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        DoorConfig.syncRuntimeFlags(context)
    }

    LaunchedEffect(showPinDialog, showSettingsDialog, showHistoryDialog) {
        DoorConfig.isSettingsOpen = showPinDialog || showSettingsDialog || showHistoryDialog
    }

    FaceNetAndroidTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(),
                    title = {
                        Text(
                            text = stringResource(id = R.string.app_name),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                pendingAction = "unlock"
                                showPinDialog = true
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Unlock Door with PIN",
                            )
                        }
                        IconButton(
                            onClick = {
                                pendingAction = "history"
                                showPinDialog = true
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = "Door History",
                            )
                        }
                        IconButton(
                            onClick = {
                                pendingAction = "faces"
                                showPinDialog = true
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Face,
                                contentDescription = "Open Face List",
                            )
                        }
                        IconButton(
                            onClick = {
                                pendingAction = "settings"
                                showPinDialog = true
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Settings",
                            )
                        }
                        IconButton(
                            onClick = {
                                viewModel.changeCameraFacing()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Cameraswitch,
                                contentDescription = "Switch Camera",
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(modifier = Modifier.padding(innerPadding)) { ScreenUI(viewModel) }
        }

        if (showPinDialog) {
            PinCheckDialog(
                title =
                    when (pendingAction) {
                        "unlock" -> "PIN bilan eshikni ochish"
                        "history" -> "Eshik jurnali (PIN)"
                        "settings" -> "Sozlamalar (PIN)"
                        else -> "Odamlar ro'yxati (PIN)"
                    },
                onDismiss = { showPinDialog = false },
                onConfirmed = {
                    showPinDialog = false
                    when (pendingAction) {
                        "faces" -> onOpenFaceListClick()
                        "history" -> showHistoryDialog = true
                        "settings" -> showSettingsDialog = true
                        "unlock" -> {
                            DoorConfig.addLog(context, "🔑 PIN-kod orqali ochildi")
                            Toast.makeText(context, "PIN to'g'ri! Eshik ochildi.", Toast.LENGTH_SHORT).show()
                            CoroutineScope(Dispatchers.IO).launch {
                                DoorConfig.triggerEsp32Open(context)
                                DoorConfig.sendTelegramMessage(context, "🔑 Eshik PIN-kod orqali ochildi.")
                            }
                        }
                    }
                },
            )
        }

        if (showSettingsDialog) {
            DoorSettingsDialog(onDismiss = { showSettingsDialog = false })
        }

        if (showHistoryDialog) {
            DoorHistoryDialog(onDismiss = { showHistoryDialog = false })
        }
    }
}

@Composable
private fun PinCheckDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirmed: () -> Unit,
) {
    val context = LocalContext.current
    var pinInput by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = {
            Column {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = {
                        pinInput = it
                        isError = false
                    },
                    label = { Text("PIN-kodni kiriting (boshida: 1234)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    isError = isError,
                )
                if (isError) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Noto'g'ri PIN-kod!",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (pinInput == DoorConfig.getAdminPin(context)) {
                        onConfirmed()
                    } else {
                        isError = true
                    }
                },
            ) {
                Text("Tasdiqlash")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Bekor qilish")
            }
        },
    )
}

@Composable
private fun DoorHistoryDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var logs by remember { mutableStateOf(DoorConfig.getLogs(context)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("📜 Eshik Jurnali (oxirgi 30 ta)") },
        text = {
            if (logs.isEmpty()) {
                Text("Hozircha hech qanday hodisa yo'q.")
            } else {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    logs.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Yopish")
            }
        },
        dismissButton = {
            if (logs.isNotEmpty()) {
                TextButton(
                    onClick = {
                        DoorConfig.clearLogs(context)
                        logs = emptyList()
                    },
                ) {
                    Text("Tozalash")
                }
            }
        },
    )
}

@Composable
private fun DoorSettingsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var espUrl by remember { mutableStateOf(DoorConfig.getEsp32Url(context)) }
    var tgToken by remember { mutableStateOf(DoorConfig.getTelegramToken(context)) }
    var tgChatId by remember { mutableStateOf(DoorConfig.getTelegramChatId(context)) }
    var adminPin by remember { mutableStateOf(DoorConfig.getAdminPin(context)) }
    var nightBright by remember { mutableStateOf(DoorConfig.isNightBrightnessEnabled(context)) }
    var antiSpoof by remember { mutableStateOf(DoorConfig.isAntiSpoofEnabled(context)) }
    var lockdownMode by remember { mutableStateOf(DoorConfig.isLockdownEnabled(context)) }
    var thresholdPct by remember { mutableFloatStateOf(DoorConfig.getThresholdPercent(context).toFloat()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Aqlli Eshik Sozlamalari") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = espUrl,
                    onValueChange = { espUrl = it },
                    label = { Text("ESP32 URL (eshik ochish)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = tgToken,
                    onValueChange = { tgToken = it },
                    label = { Text("Telegram Bot Token") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = tgChatId,
                    onValueChange = { tgChatId = it },
                    label = { Text("Telegram Chat ID") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = adminPin,
                    onValueChange = { adminPin = it },
                    label = { Text("Admin PIN-kod (kamida 4 ta)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text("Tanish aniqligi chegarasi: ${thresholdPct.toInt()}%")
                Slider(
                    value = thresholdPct,
                    onValueChange = { thresholdPct = it },
                    valueRange = 30f..80f,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Avto-yorug'lik (24/7 himoya)", modifier = Modifier.weight(1f))
                    Switch(checked = nightBright, onCheckedChange = { nightBright = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Soxta rasm himoyasi (Anti-Spoof)", modifier = Modifier.weight(1f))
                    Switch(checked = antiSpoof, onCheckedChange = { antiSpoof = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("🛑 Tungi Blok (yuz bilan ochmaslik)", modifier = Modifier.weight(1f))
                    Switch(checked = lockdownMode, onCheckedChange = { lockdownMode = it })
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        DoorConfig.setEsp32Url(context, espUrl)
                        DoorConfig.setTelegramToken(context, tgToken)
                        DoorConfig.setTelegramChatId(context, tgChatId)
                        CoroutineScope(Dispatchers.IO).launch {
                            val tgOk = DoorConfig.sendTelegramMessage(context, "🔔 Test: Aqlli eshik tizimi ulandi!")
                            val espOk = DoorConfig.triggerEsp32Open(context)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    context,
                                    "Telegram: ${if (tgOk) "OK" else "Yo'q"} | ESP32: ${if (espOk) "OK" else "Yo'q"}",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Test: Telegram va ESP32 tekshirish")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    DoorConfig.setEsp32Url(context, espUrl)
                    DoorConfig.setTelegramToken(context, tgToken)
                    DoorConfig.setTelegramChatId(context, tgChatId)
                    DoorConfig.setAdminPin(context, adminPin)
                    DoorConfig.setNightBrightnessEnabled(context, nightBright)
                    DoorConfig.setAntiSpoofEnabled(context, antiSpoof)
                    DoorConfig.setThresholdPercent(context, thresholdPct.toInt())
                    DoorConfig.setLockdownEnabled(context, lockdownMode)
                    Toast.makeText(context, "Sozlamalar saqlandi!", Toast.LENGTH_SHORT).show()
                    onDismiss()
                },
            ) {
                Text("Saqlash")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Yopish")
            }
        },
    )
}

@Composable
private fun ScreenUI(viewModel: DetectScreenViewModel) {
    val context = LocalContext.current
    var lastBellClick by remember { mutableLongStateOf(0L) }

    Box(modifier = Modifier.fillMaxSize()) {
        Camera(viewModel)
        DelayedVisibility(viewModel.getNumPeople() > 0) {
            val metrics by remember { viewModel.faceDetectionMetricsState }
            Column {
                Text(
                    text = "Bazadagi yuzlar: ${viewModel.getNumPeople()} ta",
                    color = Color.White,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.weight(1f))
                metrics?.let {
                    Text(
                        text = "detection: ${it.timeFaceDetection}ms | spoof: ${it.timeFaceSpoofDetection}ms",
                        color = Color.White,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 84.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        DelayedVisibility(viewModel.getNumPeople() == 0L) {
            Text(
                text = "Bazada rasm yo'q (👤 bosib qo'shing)",
                color = Color.White,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .background(Color.Blue, RoundedCornerShape(16.dp))
                        .padding(8.dp),
                textAlign = TextAlign.Center,
            )
        }

        Button(
            onClick = {
                val now = System.currentTimeMillis()
                if (now - lastBellClick > 5000L) {
                    lastBellClick = now
                    DoorConfig.doorbellRequested = true
                    Toast.makeText(context, "🔔 Qo'ng'iroq yuborildi!", Toast.LENGTH_SHORT).show()
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800)),
            shape = RoundedCornerShape(24.dp),
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp, start = 24.dp, end = 24.dp)
                    .fillMaxWidth()
                    .height(52.dp),
        ) {
            Text(text = "🔔 QO'NG'IROQ CHALISH", color = Color.White)
        }

        AppAlertDialog()
    }
}

@OptIn(ExperimentalGetImage::class)
@Composable
private fun Camera(viewModel: DetectScreenViewModel) {
    val context = LocalContext.current
    cameraPermissionStatus.value =
        ActivityCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    val cameraFacing by remember { viewModel.cameraFacing }
    val lifecycleOwner = LocalLifecycleOwner.current

    cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) {
                cameraPermissionStatus.value = true
            } else {
                camaraPermissionDialog()
            }
        }

    DelayedVisibility(cameraPermissionStatus.value) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { FaceDetectionOverlay(lifecycleOwner, context, viewModel) },
            update = { it.initializeCamera(cameraFacing) },
        )
    }
    DelayedVisibility(!cameraPermissionStatus.value) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "Kameraga ruxsat bering\nIlova kamerasiz ishlay olmaydi.",
                textAlign = TextAlign.Center,
            )
            Button(
                onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(text = "Ruxsat berish")
            }
        }
    }
}

private fun camaraPermissionDialog() {
    createAlertDialog(
        "Camera Permission",
        "The app couldn't function without the camera permission.",
        "ALLOW",
        "CLOSE",
        onPositiveButtonClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
        onNegativeButtonClick = {},
    )
}
