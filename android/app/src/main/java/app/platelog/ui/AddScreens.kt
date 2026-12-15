package app.platelog.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platelog.data.FoodItem
import app.platelog.data.Nutrients
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val CardShape = RoundedCornerShape(22.dp)

@Composable
private fun Section(content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(CardShape).background(p.card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}

@Composable
private fun TopBar(title: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    BackHandler(onBack = onBack)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Pill("‹", "Back", onBack)
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = p.text, modifier = Modifier.padding(start = 10.dp))
    }
}

@Composable
fun AddScreen(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val a = s.add
    val context = LocalContext.current
    var note by rememberSaveable { mutableStateOf("") }
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) cameraUri?.let(vm::addPhoto) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(AppViewModel.MAX_PHOTOS)) { uris ->
        uris.take(AppViewModel.MAX_PHOTOS - a.photos.size).forEach(vm::addPhoto)
    }
    var scanError by remember { mutableStateOf<String?>(null) }
    val full = a.photos.size >= AppViewModel.MAX_PHOTOS
    val takePhoto = { Photos.newCameraUri(context).also { cameraUri = it; camera.launch(it) } }
    val scan = {
        scanError = null
        GmsBarcodeScanning.getClient(context).startScan()
            .addOnSuccessListener { b -> b.rawValue?.let(vm::barcode) }
            .addOnFailureListener { e -> scanError = "The scanner could not start (${e.message}). Update Google Play services." }
    }
    // Opened from the widget's camera or barcode button: start it right away.
    LaunchedEffect(a.autostart) {
        when (a.autostart) {
            "camera" -> takePhoto()
            "scan" -> scan()
        }
        if (a.autostart != null) vm.autostartDone()
    }

    Column(
        Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TopBar("Log food") { vm.open(Screen.Today) }

        Section {
            Text("📷 Meal photo", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = p.text)
            Text("Add up to ${AppViewModel.MAX_PHOTOS} photos and a description, then analyze them together.", color = p.muted, fontSize = 13.sp)
            if (a.photos.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                a.photos.forEachIndexed { i, photo ->
                    Box {
                        Image(photo.preview.asImageBitmap(), "Photo ${i + 1}", Modifier.size(92.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp).clip(CircleShape).background(p.text.copy(alpha = 0.7f))
                                .clickable { vm.removePhoto(i) }.semantics { contentDescription = "Remove photo ${i + 1}" },
                            contentAlignment = Alignment.Center,
                        ) { Text("✕", color = p.bg, fontSize = 14.sp) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { takePhoto() }, enabled = !full, modifier = Modifier.weight(1f)) {
                    Text("Take photo")
                }
                OutlinedButton(
                    onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = !full, modifier = Modifier.weight(1f),
                ) { Text("Choose photos") }
            }
            OutlinedTextField(note, { note = it.take(1000) }, Modifier.fillMaxWidth(), minLines = 2,
                label = { Text("Description") },
                placeholder = { Text(if (a.photos.isEmpty()) "Or just describe it: 2 fried eggs on rice, iced latte" else "Optional: less rice, no sugar, shared with a friend") })
            Button(onClick = { vm.analyze(note) }, enabled = a.working == null && (a.photos.isNotEmpty() || note.isNotBlank()), modifier = Modifier.fillMaxWidth()) {
                Text("✨ Analyze", fontWeight = FontWeight.Bold)
            }
        }

        Section {
            Text("Other ways", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = p.text)
            OutlinedButton(onClick = { scan() }, enabled = a.working == null, modifier = Modifier.fillMaxWidth()) { Text("🏷️ Scan a barcode") }
            OutlinedButton(onClick = vm::manual, enabled = a.working == null, modifier = Modifier.fillMaxWidth()) { Text("✏️ Enter by hand") }
        }

        a.working?.let { Working(it) }
        (a.error ?: scanError)?.let { Text(it, color = p.danger) }
    }
}

@Composable
private fun Working(what: String) {
    val p = LocalPalette.current
    var seconds by remember(what) { mutableIntStateOf(0) }
    LaunchedEffect(what) { while (true) { delay(1000); seconds++ } } // shows the app is still waiting, not frozen
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), color = p.accent)
        Text("$what… $seconds s", color = p.text)
    }
}

/** An item being edited. Changing the amount rescales the nutrients; editing a nutrient keeps the new value. */
private class Draft(item: FoodItem) {
    var name by mutableStateOf(item.name)
    var grams by mutableStateOf(AppViewModel.fmt(item.grams))
    var kcal by mutableStateOf(r(item.nutrients.kcal))
    var protein by mutableStateOf(r(item.nutrients.protein))
    var carbs by mutableStateOf(r(item.nutrients.carbs))
    var fat by mutableStateOf(r(item.nutrients.fat))
    private var base = item.nutrients // full precision, for [baseGrams]
    private var baseGrams = item.grams

    fun changeGrams(v: String) {
        grams = v
        val g = v.toDoubleOrNull() ?: return
        if (baseGrams <= 0 || g < 0) return
        val f = g / baseGrams
        kcal = r(base.kcal * f); protein = r(base.protein * f); carbs = r(base.carbs * f); fat = r(base.fat * f)
    }

    /** Typing a nutrient re-bases the scaling, so a later amount change keeps the user's numbers in proportion. */
    fun rebase() {
        val g = grams.toDoubleOrNull()
        if (g != null && g > 0) { base = current(); baseGrams = g }
    }

    private fun current() = Nutrients(kcal.d(), protein.d(), carbs.d(), fat.d())
    fun toItem() = FoodItem(name.trim(), grams.d(), current().let {
        // Keep sugar, fiber and sodium from the estimate, scaled to the amount logged.
        val f = if (baseGrams > 0) grams.d() / baseGrams else 1.0
        it.copy(sugar = base.sugar?.times(f), fiber = base.fiber?.times(f), sodium = base.sodium?.times(f))
    })

    companion object {
        fun r(v: Double) = AppViewModel.fmt(Math.round(v * 10) / 10.0)
        private fun String.d() = toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: 0.0
    }
}

@Composable
fun ReviewScreen(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val a = s.add
    // shortcut: edits live in the screen and are lost if the activity is recreated (e.g. rotation); move to the ViewModel if that bites.
    val drafts = remember(a.items) { mutableStateListOf(*a.items.map(::Draft).toTypedArray()) }
    val total = drafts.map { it.toItem().nutrients }.fold(Nutrients.ZERO) { x, y -> x + y }
    val valid = drafts.isNotEmpty() && drafts.all { it.grams.toDoubleOrNull() != null && it.kcal.toDoubleOrNull() != null }

    Column(
        Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TopBar("Check and save") { vm.open(Screen.Add) }
        if (a.notes.isNotBlank()) Text(a.notes, color = p.muted, fontSize = 13.sp)

        drafts.forEachIndexed { i, d ->
            Section {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(d.name, { d.name = it.take(80) }, Modifier.weight(1f), label = { Text("Food") }, singleLine = true)
                    if (drafts.size > 1) TextButton({ drafts.removeAt(i) }) { Text("Remove", color = p.danger) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Num("Amount (g)", d.grams, Modifier.weight(1f)) { d.changeGrams(it) }
                    Num("Calories (kcal)", d.kcal, Modifier.weight(1f)) { d.kcal = it; d.rebase() }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Num("Protein (g)", d.protein, Modifier.weight(1f)) { d.protein = it; d.rebase() }
                    Num("Carbs (g)", d.carbs, Modifier.weight(1f)) { d.carbs = it; d.rebase() }
                    Num("Fat (g)", d.fat, Modifier.weight(1f)) { d.fat = it; d.rebase() }
                }
            }
        }
        TextButton({ drafts.add(Draft(FoodItem("", 100.0, Nutrients.ZERO))) }) { Text("+ Add another item") }

        Text("Total ${total.kcal.roundToInt()} kcal · Protein ${total.protein.roundToInt()} g · Carbs ${total.carbs.roundToInt()} g · Fat ${total.fat.roundToInt()} g",
            color = p.text, fontWeight = FontWeight.Bold)
        Button(onClick = { vm.saveItems(drafts.map { it.toItem() }) }, enabled = valid, modifier = Modifier.fillMaxWidth()) {
            Text(if (drafts.size == 1) "Save" else "Save ${drafts.size} items", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Num(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(value, { v -> onChange(v.filter { it.isDigit() || it == '.' }.take(7)) }, modifier,
        label = { Text(label, fontSize = 12.sp) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
