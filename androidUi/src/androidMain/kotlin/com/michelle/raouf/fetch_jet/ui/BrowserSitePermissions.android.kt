package com.michelle.raouf.fetch_jet.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.webkit.PermissionRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.michelle.raouf.fetch_jet.core.network.BrowserCapability
import com.michelle.raouf.fetch_jet.core.network.BrowserSiteAccess
import com.michelle.raouf.fetch_jet.core.network.BrowserSiteLabels

private val BrowserCapability.permission get() = when (this) {
    BrowserCapability.CAMERA -> Manifest.permission.CAMERA
    BrowserCapability.MICROPHONE -> Manifest.permission.RECORD_AUDIO
    BrowserCapability.LOCATION -> Manifest.permission.ACCESS_COARSE_LOCATION
}

internal fun Context.authorized(capability: BrowserCapability) =
    checkSelfPermission(capability.permission) == PackageManager.PERMISSION_GRANTED

internal fun PermissionRequest.answer(permit: (String, List<BrowserCapability>) -> Boolean) {
    val requested = resources.map {
        when (it) {
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> BrowserCapability.CAMERA
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> BrowserCapability.MICROPHONE
            else -> return deny()
        }
    }
    if (!permit(origin.toString(), requested)) return deny()
    grant(requested.map {
        if (it == BrowserCapability.CAMERA) PermissionRequest.RESOURCE_VIDEO_CAPTURE else PermissionRequest.RESOURCE_AUDIO_CAPTURE
    }.toTypedArray())
}

@Composable
internal fun BrowserSitePermissions(
    labels: BrowserSiteLabels,
    cancel: String,
    access: BrowserSiteAccess?,
    current: () -> Boolean,
    allow: (BrowserCapability) -> Boolean,
    revoke: () -> Unit
) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<BrowserCapability?>(null) }
    var denied by remember { mutableStateOf<BrowserCapability?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = if (granted) null else pending
        pending = null
    }
    var review by remember(access) { mutableStateOf<BrowserCapability?>(null) }
    var allowed by remember(access) { mutableStateOf(BrowserCapability.entries.filter { access?.allows(it) == true }) }
    SettingsGroup(labels.title, if (access != null) labels.summary else null) {
        if (access == null) {
            SettingRow(labels.secure)
            return@SettingsGroup
        }
        val origin = "\u2066${access.origin}\u2069"
        SettingRow(origin)
        review?.let { capability ->
            AlertDialog(
                onDismissRequest = { review = null },
                title = { Text(labels.label(capability)) },
                text = { Text(origin + "\n\n" + labels.summary) },
                confirmButton = {
                    TextButton(onClick = {
                        review = null
                        if (allow(capability)) allowed = allowed + capability
                        else denied = capability
                    }) { Text(labels.allow) }
                },
                dismissButton = { TextButton(onClick = { review = null }) { Text(cancel) } }
            )
        }
        BrowserCapability.entries.forEach { capability ->
            val feature = when (capability) {
                BrowserCapability.CAMERA -> PackageManager.FEATURE_CAMERA_ANY
                BrowserCapability.MICROPHONE -> PackageManager.FEATURE_MICROPHONE
                BrowserCapability.LOCATION -> PackageManager.FEATURE_LOCATION
            }
            val supported = context.packageManager.hasSystemFeature(feature)
            val authorized = context.authorized(capability)
            val active = capability in allowed
            SettingDivider()
            SettingRow(labels.label(capability), when {
                !supported -> labels.unavailable
                active && authorized -> labels.allowed
                !authorized && denied == capability -> labels.denied
                else -> null
            })
            if (supported && !active) {
                TextButton(
                    enabled = pending == null,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (!current()) return@TextButton
                        if (authorized) {
                            review = capability
                        } else {
                            pending = capability
                            launcher.launch(capability.permission)
                        }
                    }
                ) { Text(if (authorized) labels.allow else labels.request) }
            }
        }
        if (allowed.isNotEmpty()) {
            SettingDivider()
            TextButton(onClick = revoke, modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Text(labels.revoke, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
