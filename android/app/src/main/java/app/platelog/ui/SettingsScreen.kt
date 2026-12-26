package app.platelog.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import kotlin.math.roundToInt
import app.platelog.data.DEFAULT_CHANNEL
import app.platelog.data.Goals
import app.platelog.update.Updates

@Composable
fun SettingsScreen(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val g = s.today.goals
    var kcal by rememberSaveable { mutableStateOf(g.kcal.toString()) }
    var carbs by rememberSaveable { mutableStateOf(g.carbs.toString()) }
    var protein by rememberSaveable { mutableStateOf(g.protein.toString()) }
    var fat by rememberSaveable { mutableStateOf(g.fat.toString()) }
    var water by rememberSaveable { mutableStateOf(g.water.toString()) }
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    BackHandler { vm.open(Screen.Today) }
    val context = LocalContext.current

    // Ranges match the web app (src/store.ts cleanGoals).
    fun bad(v: String, range: IntRange) = v.toIntOrNull()?.let { it in range } != true
    val errors = listOfNotNull(
        "Calories: 800 to 6000 kcal".takeIf { bad(kcal, 800..6000) },
        "Carbs: 0 to 1000 g".takeIf { bad(carbs, 0..1000) },
        "Protein: 0 to 1000 g".takeIf { bad(protein, 0..1000) },
        "Fat: 0 to 1000 g".takeIf { bad(fat, 0..1000) },
        "Water: 1 to 20 glasses".takeIf { bad(water, 1..20) },
    )
    val fromMacros = (carbs.toIntOrNull() ?: 0) * 4 + (protein.toIntOrNull() ?: 0) * 4 + (fat.toIntOrNull() ?: 0) * 9

    Column(
        Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("‹", "Back") { vm.open(Screen.Today) }
            Text("Settings", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = p.text, modifier = Modifier.padding(start = 10.dp))
        }

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.card).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Daily goals", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = p.text)
            NumberField("Calories (kcal)", kcal) { kcal = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Carbs (g)", carbs, Modifier.weight(1f)) { carbs = it }
                NumberField("Protein (g)", protein, Modifier.weight(1f)) { protein = it }
                NumberField("Fat (g)", fat, Modifier.weight(1f)) { fat = it }
            }
            Text("Carbs, protein and fat add up to $fromMacros kcal.", color = p.muted, fontSize = 13.sp)
            NumberField("Water (glasses)", water) { water = it }
            errors.forEach { Text(it, color = p.danger, fontSize = 13.sp) }
            Button(
                onClick = { vm.saveGoals(Goals(kcal.toInt(), carbs.toInt(), protein.toInt(), fat.toInt(), water.toInt())) },
                enabled = errors.isEmpty(), modifier = Modifier.fillMaxWidth(),
            ) { Text("Save goals", fontWeight = FontWeight.Bold) }
        }

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.card).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Widget", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = p.text)
            Text("Long-press the home screen, tap Widgets, then Kalculator. Resize it: each size has its own layout.", color = p.muted, fontSize = 13.sp)
            val (theme0, alpha0) = remember { vm.widgetLook() }
            var theme by rememberSaveable { mutableStateOf(theme0) }
            var alpha by rememberSaveable { mutableFloatStateOf(alpha0.toFloat()) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("system" to "Auto", "light" to "Light", "dark" to "Dark", "clear" to "Clear").forEach { (key, label) ->
                    FilterChip(selected = theme == key, onClick = { theme = key; vm.setWidgetLook(theme, alpha.roundToInt()) }, label = { Text(label) })
                }
            }
            if (theme != "clear") {
                Text("Background ${alpha.roundToInt()}%", color = p.muted, fontSize = 13.sp)
                Slider(alpha, { alpha = it }, valueRange = 0f..100f, onValueChangeFinished = { vm.setWidgetLook(theme, alpha.roundToInt()) })
            }
        }

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.card).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("App", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = p.text)
            Text("Kalculator ${s.version}", color = p.muted)
            val update = s.update
            if (update != null) {
                Text("Version ${update.versionName} is available.", color = p.text, fontWeight = FontWeight.Bold)
                if (update.notes.isNotBlank()) Text(update.notes, color = p.muted, fontSize = 13.sp)
                Button(onClick = { Updates.installIntent(context).send() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Install update", fontWeight = FontWeight.Bold)
                }
            } else {
                s.updateStatus?.let { Text(it, color = p.muted, fontSize = 13.sp) }
                OutlinedButton(onClick = { vm.checkUpdate() }, modifier = Modifier.fillMaxWidth()) { Text("Check for updates") }
            }
            var channel by rememberSaveable(s.channel) { mutableStateOf(s.channel) }
            var channelError by rememberSaveable { mutableStateOf<String?>(null) }
            TextBox("Update channel (GitHub owner/repo)", channel, Modifier.fillMaxWidth()) { channel = it.trim(); channelError = null }
            Text("Updates come from this repository's releases. Android only installs a build signed with the same key as the app you have; " +
                "to follow your own channel, install your own build once. Only choose a channel you trust.", color = p.muted, fontSize = 13.sp)
            channelError?.let { Text(it, color = p.danger, fontSize = 13.sp) }
            if (channel != s.channel) OutlinedButton(onClick = { channelError = vm.setChannel(channel) }, modifier = Modifier.fillMaxWidth()) { Text("Use this channel") }
            if (s.channel != DEFAULT_CHANNEL) TextButton({ vm.setChannel(DEFAULT_CHANNEL); channelError = null }) { Text("Back to the default channel") }
        }

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.card).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Account", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = p.text)
            Text("Signed in as ${s.username ?: "…"}", color = p.muted)
            Text(s.server, color = p.muted, fontSize = 13.sp)
            s.offUser?.let { off ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Open Food Facts: signed in as $off", color = p.muted, modifier = Modifier.weight(1f))
                    TextButton({ vm.signOutOff() }) { Text("Sign out", color = p.danger, fontWeight = FontWeight.Bold) }
                }
            }
            OutlinedButton(onClick = { confirmSignOut = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Sign out", color = p.danger, fontWeight = FontWeight.Bold)
            }
        }
    }

    if (confirmSignOut) {
        val unsent = s.today.pending
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = {
                Text(if (unsent > 0) "$unsent change(s) have not reached the server yet and will be lost. Connect to Tailscale first to keep them."
                     else "Your diary stays on the server. Sign in again to see it.")
            },
            confirmButton = { TextButton({ confirmSignOut = false; vm.logout() }) { Text("Sign out", color = p.danger) } },
            dismissButton = { TextButton({ confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NumberField(label: String, value: String, modifier: Modifier = Modifier.fillMaxWidth(), onChange: (String) -> Unit) {
    OutlinedTextField(
        value, { v -> onChange(cleanNumber(v).filter(Char::isDigit).take(5)) }, modifier,
        label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
    )
}
