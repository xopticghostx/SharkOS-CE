package com.sharkhome.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.sharkhome.launcher.container
import com.sharkhome.launcher.system.AppUpdater
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.LocalAccent

/**
 * Persistent, unobtrusive top-of-screen bar shown whenever a newer GitHub release is available
 * and has not been dismissed for this release tag.
 */
@Composable
fun UpdateBanner(onOpenUpdates: () -> Unit) {
    val c = LocalContext.current.container
    val updater = c.updater
    val state by updater.state.collectAsState()
    val hasUpdate by updater.hasUpdate.collectAsState()
    prefsTick()

    val release = when (val s = state) {
        is AppUpdater.State.UpdateAvailable -> s.release
        is AppUpdater.State.Downloading -> s.release
        is AppUpdater.State.ReadyToInstall -> s.release
        is AppUpdater.State.Installing -> s.release
        else -> null
    } ?: return

    if (!hasUpdate && state !is AppUpdater.State.Downloading && state !is AppUpdater.State.Installing) return
    if (c.prefs.dismissedUpdateTag == release.tagName &&
        state !is AppUpdater.State.Downloading &&
        state !is AppUpdater.State.Installing
    ) return

    val accent = LocalAccent.current
    val statusText = when (val s = state) {
        is AppUpdater.State.Downloading -> {
            val pct = if (s.totalBytes > 0L) "${((s.bytesRead * 100) / s.totalBytes).coerceIn(0, 100)}%" else "…"
            "Downloading SharkOS-CE ${release.tagName} · $pct"
        }
        is AppUpdater.State.Installing -> "Installing SharkOS-CE ${release.tagName}…"
        is AppUpdater.State.ReadyToInstall -> "SharkOS-CE ${release.tagName} downloaded and ready to install"
        else -> "Update available · SharkOS-CE ${release.tagName} (running v${updater.currentVersionName()})"
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 6.dp)
            .clip(Radius4)
            .background(accent.copy(alpha = 0.14f))
            .border(1.dp, accent.copy(alpha = 0.55f), Radius4)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(accent))
        DsIcon(Ic.Download, accent, 20.dp)
        T(statusText, 16, FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
        when (val s = state) {
            is AppUpdater.State.UpdateAvailable -> {
                if (release.apkAsset != null) {
                    DButton(
                        text = "Update now",
                        onClick = { updater.downloadAndInstall(release) },
                        style = BtnStyle.Primary,
                        height = 38.dp,
                        minWidth = 132.dp,
                        textSize = 14,
                    )
                }
            }
            is AppUpdater.State.ReadyToInstall -> {
                DButton(
                    text = "Install now",
                    onClick = { updater.installApk(release, s.apkFile) },
                    style = BtnStyle.Primary,
                    height = 38.dp,
                    minWidth = 132.dp,
                    textSize = 14,
                )
            }
            else -> Unit
        }
        DButton(
            text = "Details",
            onClick = onOpenUpdates,
            style = BtnStyle.Lightest,
            height = 38.dp,
            minWidth = 92.dp,
            textSize = 14,
        )
        if (state !is AppUpdater.State.Downloading && state !is AppUpdater.State.Installing) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(Radius4)
                    .clickable(onClickLabel = "Dismiss update banner") {
                        c.prefs.dismissedUpdateTag = release.tagName
                    },
                contentAlignment = Alignment.Center,
            ) {
                T("×", 24, FontWeight.Medium, C.InkMuted)
            }
        }
    }
}

/**
 * One-time alert popup shown when a newer GitHub release is detected.
 * Users can tap "Update now" for 1-tap download + install, "View details" for Settings › Updates,
 * or "Later" to stop this popup for this release tag (the banner stays; the popup returns on the next release).
 */
@Composable
fun UpdateAlertDialog(onOpenUpdates: () -> Unit, driving: Boolean = false) {
    val c = LocalContext.current.container
    val updater = c.updater
    val state by updater.state.collectAsState()
    val hasUpdate by updater.hasUpdate.collectAsState()
    prefsTick()

    var dismissedSessionTag by rememberSaveable { mutableStateOf("") }
    var activeDownloadTag by rememberSaveable { mutableStateOf("") }

    val release = when (val s = state) {
        is AppUpdater.State.UpdateAvailable -> s.release
        is AppUpdater.State.ReadyToInstall -> s.release
        is AppUpdater.State.Downloading -> s.release
        is AppUpdater.State.Installing -> s.release
        else -> null
    } ?: return

    val trackingActive = activeDownloadTag == release.tagName &&
        (state is AppUpdater.State.Downloading || state is AppUpdater.State.Installing || state is AppUpdater.State.ReadyToInstall)
    val shouldShow = trackingActive || (
        hasUpdate &&
            c.prefs.dismissedUpdateTag != release.tagName &&
            c.prefs.dismissedUpdateAlertTag != release.tagName &&
            dismissedSessionTag != release.tagName
        )
    // Never pop a new dialog over the screen while driving; it appears once the car is parked (the banner still shows).
    if (!shouldShow || (driving && !trackingActive)) return

    val accent = LocalAccent.current
    val busy = state is AppUpdater.State.Downloading || state is AppUpdater.State.Installing

    Dialog(onDismissRequest = { if (!busy) dismissedSessionTag = release.tagName }) {
        DCard(Modifier.width(780.dp), spacing = 16.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DsIcon(Ic.Download, accent, 28.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T("SharkOS-CE ${release.tagName} available", 26, FontWeight.SemiBold)
                    T(
                        "Installed v${updater.currentVersionName()} → ${release.tagName}" +
                            (release.publishedAt.takeIf { it.isNotBlank() }?.let { "  ·  $it" } ?: ""),
                        15,
                        color = C.InkMuted,
                    )
                }
            }

            if (release.notes.isNotBlank()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .clip(Radius4)
                        .background(C.SurfacePanel)
                        .border(1.dp, C.Line, Radius4)
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    T(release.notes.trim(), 15, color = C.InkSecondary, maxLines = Int.MAX_VALUE)
                }
            }

            when (val s = state) {
                is AppUpdater.State.Downloading -> {
                    val frac = if (s.totalBytes > 0L) (s.bytesRead.toFloat() / s.totalBytes.toFloat()).coerceIn(0f, 1f) else null
                    val pctText = frac?.let { "${(it * 100).toInt()}%" } ?: "…"
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        T("Downloading ${s.release.apkAsset?.name ?: s.release.tagName}…", 15, FontWeight.Medium)
                        T(pctText, 15, FontWeight.SemiBold, accent)
                    }
                    ThinBar(frac, color = accent, height = 8.dp)
                }
                is AppUpdater.State.Installing -> {
                    ThinBar(null, color = accent, height = 8.dp)
                    T("Installing update… SharkOS-CE will reopen automatically.", 15, color = C.InkSecondary)
                }
                else -> Unit
            }

            Hairline()

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DButton(
                    text = "Later",
                    onClick = {
                        if (!busy) {
                            // Only the popup: the banner stays as a reminder until updated or closed with ×.
                            c.prefs.dismissedUpdateAlertTag = release.tagName
                            dismissedSessionTag = release.tagName
                            activeDownloadTag = ""
                        }
                    },
                    modifier = Modifier.weight(1f),
                    style = BtnStyle.Lightest,
                    height = 52.dp,
                    textSize = 16,
                )
                DButton(
                    text = "View details",
                    onClick = {
                        if (!busy) {
                            dismissedSessionTag = release.tagName
                            activeDownloadTag = ""
                            onOpenUpdates()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    style = BtnStyle.Lightest,
                    height = 52.dp,
                    textSize = 16,
                )
                if (release.apkAsset != null || state is AppUpdater.State.ReadyToInstall) {
                    DButton(
                        text = when (state) {
                            is AppUpdater.State.Downloading -> "Downloading…"
                            is AppUpdater.State.Installing -> "Installing…"
                            is AppUpdater.State.ReadyToInstall -> "Install now"
                            else -> "Update now"
                        },
                        onClick = {
                            if (!busy) {
                                activeDownloadTag = release.tagName
                                updater.downloadAndInstall(release)
                            }
                        },
                        modifier = Modifier.weight(1.3f),
                        style = BtnStyle.Primary,
                        height = 52.dp,
                        textSize = 16,
                    )
                }
            }
        }
    }
}
