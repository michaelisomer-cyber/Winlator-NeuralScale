package com.winlator.cmod.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.winlator.cmod.core.RootThermalManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RootPerfSettingsCard(
    fuseBypass: Boolean,
    fuseReadOnly: Boolean,
    onFuseBypassChanged: (Boolean) -> Unit,
    onFuseReadOnlyChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showRootConfirm by remember { mutableStateOf(false) }
    var probingRoot by remember { mutableStateOf(false) }
    var rootError by remember { mutableStateOf<String?>(null) }

    SettingsCard {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                "Root FUSE Storage Bypass (Fast Loading)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "Bypasses Android's FUSE storage daemon for /sdcard games to speed up loading and reduce open-world streaming stutter. Locked-bootloader safe: uses a private mount namespace (vanishes on exit/crash), drops back to app UID, and auto-falls back after a reboot.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (rootError != null) {
                Text(
                    rootError!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        SettingsDivider()
        SettingToggle(
            "Direct ext4/f2fs Storage Mount (Root)",
            fuseBypass
        ) { enable ->
            rootError = null
            if (!enable) {
                onFuseBypassChanged(false)
            } else if (RootThermalManager.isRootConfirmedByUser(context)) {
                onFuseBypassChanged(true)
            } else {
                showRootConfirm = true
            }
        }
        if (fuseBypass) {
            SettingsDivider()
            SettingToggle(
                "Read-Only Direct Storage (Extra Safety)",
                fuseReadOnly
            ) { onFuseReadOnlyChanged(it) }
        }
    }

    if (showRootConfirm) {
        AlertDialog(
            onDismissRequest = { if (!probingRoot) showRootConfirm = false },
            title = { Text("Verify Root for FUSE Storage Bypass?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Requires root (su / temp-root) to bind-mount game drives directly from ext4/f2fs inside a private mount namespace.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Locked-bootloader safe: zero writes to /system, /vendor, or boot partitions; mounts are invisible to Android and vanish automatically on exit/crash; permanently drops back to app UID before launching Wine; gracefully falls back to normal launch after a reboot.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (probingRoot) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Verifying root (uid=0)...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !probingRoot,
                    onClick = { showRootConfirm = false }
                ) {
                    Text("Cancel")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !probingRoot,
                    onClick = {
                        probingRoot = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                RootThermalManager.probeRoot(context)
                            }
                            probingRoot = false
                            showRootConfirm = false
                            if (res.granted) {
                                rootError = null
                                onFuseBypassChanged(true)
                                Toast.makeText(context, "Root verified — FUSE Storage Bypass enabled", Toast.LENGTH_SHORT).show()
                            } else {
                                rootError = "Root not detected (${res.detail}) — activate root / temp-root first."
                            }
                        }
                    }
                ) {
                    Text("Verify Root")
                }
            }
        )
    }
}
