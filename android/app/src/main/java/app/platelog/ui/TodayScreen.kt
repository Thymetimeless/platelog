package app.platelog.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platelog.data.Entry
import app.platelog.data.Weight
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

private val Card = RoundedCornerShape(22.dp)

@Composable
fun TodayScreen(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val t = s.today
    var weighing by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(p.bg).safeDrawingPadding()) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { Header(s, vm) }
        item { WeekStrip(t.day, t.logged, vm::showDay) }
        item { KcalCard(t) }
        item { MacroTiles(t) }
        item { WaterCard(t.water, t.goals.water, vm::setWater) }
        item { WeightCard(t.weights) { weighing = true } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Food", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = p.text, modifier = Modifier.weight(1f))
                if (t.day == LocalDate.now()) TextButton({ vm.ideas() }) { Text("✨ Meal ideas", color = p.accent, fontWeight = FontWeight.Bold) }
            }
        }
        if (t.entries.isEmpty()) item {
            Text("Nothing logged yet. Tap + to add a photo, a barcode or a description.", color = p.muted)
        }
        items(t.entries, key = { it.id }) { e -> FoodRow(e) { vm.edit(e) } }
    }
        Box(
            Modifier.align(Alignment.BottomEnd).padding(20.dp).size(56.dp)
                .shadow(8.dp, CircleShape, ambientColor = p.gradB, spotColor = p.gradB).clip(CircleShape)
                .background(Brush.linearGradient(listOf(p.gradA, p.gradB))).clickable(onClickLabel = "Add food") { vm.startAdd() }
                .semantics { contentDescription = "Add food" },
            contentAlignment = Alignment.Center,
        ) { Text("+", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 30.sp) }
    }

    if (weighing) WeightDialog(t.weights, onSave = { vm.saveWeight(it); weighing = false }, onDelete = vm::deleteWeight) { weighing = false }
}

/** Latest weight and the change over about a week. */
@Composable
private fun WeightCard(weights: List<Weight>, onClick: () -> Unit) {
    val p = LocalPalette.current
    val last = weights.lastOrNull()
    Row(
        Modifier.fillMaxWidth().clip(Card).background(p.card).clickable(onClickLabel = "Log weight", onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("⚖️ Weight", fontWeight = FontWeight.Bold, color = p.text)
            if (last == null) Text("Tap to log your weight.", color = p.muted, fontSize = 13.sp)
            else {
                // Change against the record closest to 7 days before the latest one.
                val weekAgo = LocalDate.parse(last.date).minusDays(7).toString()
                val before = weights.lastOrNull { it.date <= weekAgo } ?: weights.first().takeIf { it != last }
                val change = before?.let { last.kg - it.kg }
                val since = before?.let { " since ${LocalDate.parse(it.date).format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))}" } ?: ""
                Text(if (change == null) "Logged ${last.date}" else "%+.1f kg%s".format(change, since), color = p.muted, fontSize = 13.sp)
            }
        }
        Text(last?.let { "${AppViewModel.fmt(it.kg)} kg" } ?: "+", fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, color = p.text)
    }
}

@Composable
private fun WeightDialog(weights: List<Weight>, onSave: (Double) -> Unit, onDelete: (String) -> Unit, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    var kg by remember { mutableStateOf(weights.lastOrNull()?.let { AppViewModel.fmt(it.kg) } ?: "") }
    val value = kg.toDoubleOrNull()?.takeIf { it in 20.0..400.0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Weight today") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(kg, { v -> kg = v.filter { it.isDigit() || it == '.' }.take(5) }, singleLine = true,
                    label = { Text("Kilograms") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                weights.takeLast(5).reversed().forEach { w ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(w.date, color = p.muted, modifier = Modifier.weight(1f))
                        Text("${AppViewModel.fmt(w.kg)} kg", color = p.text)
                        TextButton({ onDelete(w.date) }) { Text("Delete", color = p.danger, fontSize = 12.sp) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ value?.let(onSave) }, enabled = value != null) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Close") } },
    )
}

@Composable
private fun Header(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val t = s.today
    val today = LocalDate.now()
    val title = when (t.day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> t.day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Pill("‹", "Previous day") { vm.showDay(t.day.minusDays(1)) }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = p.text)
            val sync = if (t.pending > 0) " · ${t.pending} to sync" else ""
            Text("🔥 ${t.streak}-day streak$sync", color = p.muted, fontSize = 13.sp)
        }
        if (t.day != today) Pill("›", "Next day") { vm.showDay(t.day.plusDays(1)) }
        Pill("⚙️", "Settings and goals") { vm.open(Screen.Settings) }
    }
}

@Composable
internal fun Pill(text: String, label: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier.padding(start = 6.dp).size(44.dp).clip(CircleShape).background(p.card).clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 20.sp, color = p.text, fontWeight = FontWeight.Bold) }
}

@Composable
private fun WeekStrip(day: LocalDate, logged: Set<String>, onPick: (LocalDate) -> Unit) {
    val p = LocalPalette.current
    val today = LocalDate.now()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 6 downTo 0) {
            val d = today.minusDays(i.toLong())
            val selected = d == day
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                    .background(if (selected) Brush.linearGradient(listOf(p.gradA, p.gradB)) else Brush.linearGradient(listOf(p.card, p.card)))
                    .clickable { onPick(d) }.padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val ink = if (selected) Color.White else p.muted
                Text(d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), fontSize = 12.sp, color = ink)
                Text("${d.dayOfMonth}", fontWeight = FontWeight.Bold, color = if (selected) Color.White else p.text)
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (d.toString() in logged) (if (selected) Color.White else p.accent) else Color.Transparent))
            }
        }
    }
}

@Composable
private fun KcalCard(t: TodayState) {
    val p = LocalPalette.current
    val eaten = t.total.kcal
    val left = t.goals.kcal - eaten
    val share = (eaten.toFloat() / t.goals.kcal).coerceIn(0f, 1f)
    Row(
        Modifier.fillMaxWidth().clip(Card).background(p.card).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = 14.dp.toPx()
                val arc = Size(size.width - w, size.height - w)
                val o = Offset(w / 2, w / 2)
                drawArc(p.line, -90f, 360f, false, o, arc, style = Stroke(w))
                drawArc(Brush.sweepGradient(listOf(p.gradA, p.gradB, p.gradA)), -90f, 360f * share, false, o, arc,
                    style = Stroke(w, cap = StrokeCap.Round))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(AppViewModel.fmt(kotlin.math.abs(left)), fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = if (left < 0) p.danger else p.text)
                Text(if (left < 0) "kcal over" else "kcal left", fontSize = 12.sp, color = p.muted)
            }
        }
        Column(Modifier.padding(start = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Stat("Eaten", "${AppViewModel.fmt(eaten)} kcal")
            Stat("Goal", "${t.goals.kcal} kcal")
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    val p = LocalPalette.current
    Column {
        Text(label, fontSize = 12.sp, color = p.muted)
        Text(value, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = p.text)
    }
}

@Composable
private fun MacroTiles(t: TodayState) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Macro("Carbs", t.total.carbs, t.goals.carbs, p.carbsBg, p.carbsInk, p.carbsBar)
        Macro("Protein", t.total.protein, t.goals.protein, p.proteinBg, p.proteinInk, p.proteinBar)
        Macro("Fat", t.total.fat, t.goals.fat, p.fatBg, p.fatInk, p.fatBar)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Macro(name: String, grams: Double, goal: Int, bg: Color, ink: Color, bar: Color) {
    Column(Modifier.weight(1f).clip(Card).background(bg).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, color = ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text("${AppViewModel.fmt(grams)} / $goal g", color = ink, fontSize = 13.sp)
        Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.6f))) {
            val f = if (goal > 0) (grams / goal).toFloat().coerceIn(0f, 1f) else 0f
            Box(Modifier.fillMaxWidth(f).height(8.dp).clip(CircleShape).background(bar))
        }
    }
}

@Composable
private fun WaterCard(glasses: Int, goal: Int, onSet: (Int) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(Card).background(p.waterBg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Water", color = p.waterInk, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("$glasses / $goal glasses · ${litres(glasses)} L", color = p.waterInk, fontSize = 13.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (i in 1..maxOf(goal, glasses)) {
                val full = i <= glasses
                Box(
                    Modifier.size(34.dp).clip(CircleShape).clickable { onSet(if (glasses == i) i - 1 else i) }
                        .semantics { contentDescription = "Set water to $i glasses" },
                    contentAlignment = Alignment.Center,
                ) { Text("💧", fontSize = 20.sp, modifier = Modifier.alpha(if (full) 1f else 0.25f)) }
            }
        }
    }
}

@Composable
private fun FoodRow(e: Entry, onDelete: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(Card).background(p.card).clickable(onClickLabel = "Delete", onClick = onDelete).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(e.time, color = p.muted, fontSize = 13.sp, modifier = Modifier.width(48.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, fontWeight = FontWeight.Bold, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val n = e.nutrients
            // Non-breaking spaces keep each "Fat 42 g" together when the line wraps.
            Text("Protein ${AppViewModel.fmt(n.protein)} g · Carbs ${AppViewModel.fmt(n.carbs)} g · Fat ${AppViewModel.fmt(n.fat)} g",
                color = p.muted, fontSize = 12.sp)
        }
        Text("${AppViewModel.fmt(e.nutrients.kcal)} kcal", fontWeight = FontWeight.ExtraBold, color = p.accent)
    }
}
