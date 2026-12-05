package com.sharkhome.launcher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sharkhome.launcher.car.CampMode
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.components.Radius4
import com.sharkhome.launcher.ui.components.BtnStyle
import com.sharkhome.launcher.ui.components.DButton
import com.sharkhome.launcher.ui.components.DCard
import com.sharkhome.launcher.ui.components.DsIcon
import com.sharkhome.launcher.ui.components.Eyebrow
import com.sharkhome.launcher.ui.components.Ic
import com.sharkhome.launcher.ui.components.PillSwitch
import com.sharkhome.launcher.ui.components.T

private fun clock(ms: Long): String = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(ms))

/**
 * The Camp page: start or stop Camp, and choose what it does. While Camp is on and the dark screen is chosen,
 * [CampDarkScreen] covers everything until it's tapped.
 */
@Composable
fun CampScreen() {
    val ctx = LocalContext.current
    val state by CampMode.state.collectAsState()
    val steps by CampMode.steps.collectAsState()
    val notes by CampMode.notes.collectAsState()
    val startedAt by CampMode.startedAt.collectAsState()
    var refusal by remember { mutableStateOf<String?>(null) }
    val on = state == CampMode.State.ON
    val busy = state == CampMode.State.STARTING || state == CampMode.State.STOPPING
    LaunchedEffect(refusal) { if (refusal != null) { kotlinx.coroutines.delay(5000); refusal = null } }

    Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            T("Camp", 32, FontWeight.Medium, modifier = Modifier.weight(1f))
            if (on && CampMode.Step.DARK in steps) DButton("Dark screen", { CampMode.darken(ctx) }, height = 52.dp)
            DButton(
                when (state) {
                    CampMode.State.STARTING -> "Starting…"
                    CampMode.State.STOPPING -> "Putting things back…"
                    CampMode.State.ON -> "Stop camping"
                    CampMode.State.OFF -> "Start camping"
                },
                {
                    if (busy) return@DButton
                    if (on) CampMode.stopAsync(ctx) else CampMode.startAsync(ctx) { refusal = it }
                },
                style = if (on) BtnStyle.Dark else BtnStyle.Primary, height = 52.dp, minWidth = 220.dp,
            )
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            DCard(Modifier.weight(1f).fillMaxHeight(), padding = 28.dp, spacing = 18.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    DsIcon(Ic.Tent, if (on) C.Ok else C.InkSecondary, size = 48.dp)
                    Column {
                        T(if (on) "Camping" else "Ready to camp", 28, FontWeight.SemiBold)
                        T(
                            if (on) "Since ${clock(startedAt)}. Tap Stop camping, or move out of P, to finish."
                            else "Keeps the ute powered in P with the screens dark and the lights down, then restores everything when you finish.",
                            16, color = C.InkMuted, maxLines = 2,
                        )
                    }
                }
                refusal?.let { T(it, 18, FontWeight.SemiBold, color = C.Warn) }
                if (notes.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    notes.forEach { T(it, 15, color = C.Warn, maxLines = 2) }
                }
                Spacer(Modifier.weight(1f))
                Eyebrow("Safety")
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    T("Only camp in the open air. When the battery runs low the engine starts on its own to recharge it.", 15, color = C.InkSecondary, maxLines = 3)
                    T("Don't leave anyone, or any pet, in the cabin. With the ute powered, BYD's child presence alert stays silent and the cabin can get hot or cold.", 15, color = C.InkSecondary, maxLines = 3)
                    T("Lock up and keep the key with you whenever you walk away.", 15, color = C.InkSecondary, maxLines = 2)
                }
            }
            DCard(Modifier.weight(1f).fillMaxHeight(), padding = 28.dp, spacing = 12.dp) {
                Eyebrow("While camping")
                T(if (on) "Stop camping to change these." else "Each of these is restored when you finish.", 15, color = C.InkMuted)
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CampMode.Step.entries.forEach { step ->
                        val sel = step in steps
                        Row(
                            Modifier.fillMaxWidth().clip(Radius4).background(C.P.btnLightest)
                                .clickable(enabled = !on && !busy) { CampMode.setStep(ctx, step, !sel) }
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                T(step.label, 18, FontWeight.SemiBold, color = if (on) C.InkMuted else C.Ink)
                                T(step.detail, 14, color = C.InkMuted, maxLines = 2)
                            }
                            PillSwitch(sel, { if (!on && !busy) CampMode.setStep(ctx, step, it) })
                        }
                    }
                }
            }
        }
    }
}

/**
 * Covers the whole app while Camp is on with the dark screen chosen. Pure black on purpose (the point is no light,
 * not a theme colour), with a faint clock. A tap wakes it and opens the Camp page.
 */
@Composable
fun CampDarkScreen(onWake: () -> Unit) {
    val ctx = LocalContext.current
    val state by CampMode.state.collectAsState()
    val steps by CampMode.steps.collectAsState()
    val awake by CampMode.awake.collectAsState()
    if (state != CampMode.State.ON || awake || CampMode.Step.DARK !in steps) {
        // Woken: back to dark by itself after a minute.
        if (state == CampMode.State.ON && awake && CampMode.Step.DARK in steps)
            LaunchedEffect(awake) { kotlinx.coroutines.delay(60_000); CampMode.darken(ctx) }
        return
    }
    val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); kotlinx.coroutines.delay(15_000) } }
    Box(
        Modifier.fillMaxSize().background(Color.Black).clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null,
        ) { CampMode.wake(ctx); onWake() },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            T(clock(now), 56, FontWeight.Light, color = C.InkSubtle.copy(alpha = 0.35f))
            T("Camping · tap anywhere to wake", 16, color = C.InkSubtle.copy(alpha = 0.3f))
        }
    }
}
