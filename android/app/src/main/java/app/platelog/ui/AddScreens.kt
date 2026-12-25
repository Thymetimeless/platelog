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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platelog.data.FoodItem
import app.platelog.data.Gtin
import app.platelog.data.Nutrients
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val CardShape = RoundedCornerShape(22.dp)

@Composable
internal fun Section(content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(CardShape).background(p.card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}

@Composable
internal fun TopBar(title: String, onBack: () -> Unit) {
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
    // Which way of adding is open: null shows the tiles and quick picks (like the web app's "Add food" grid).
    var mode by rememberSaveable { mutableStateOf<String?>(if (a.notFound != null) "barcode" else null) }
    var typed by rememberSaveable { mutableStateOf("") }
    var typedError by remember { mutableStateOf<String?>(null) }
    val typing = remember { FocusRequester() }
    var note by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) cameraUri?.let(vm::addPhoto) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(AppViewModel.MAX_PHOTOS)) { uris ->
        uris.take(AppViewModel.MAX_PHOTOS - a.photos.size).forEach(vm::addPhoto)
    }
    var scanError by remember { mutableStateOf<String?>(null) }
    val full = a.photos.size >= AppViewModel.MAX_PHOTOS
    val takePhoto = { mode = "photo"; Photos.newCameraUri(context).also { cameraUri = it; camera.launch(it) } }
    val scan = {
        mode = "barcode" // cancelling the scanner leaves the user on the barcode card
        scanError = null
        GmsBarcodeScanning.getClient(context).startScan()
            .addOnSuccessListener { b -> b.rawValue?.let(vm::barcode) }
            .addOnFailureListener { e -> scanError = "The scanner could not start (${e.message}). Update Google Play services." }
    }
    // A nutrition label: one photo, read by the AI into per-100 g values.
    var labelUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val labelCamera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) labelUri?.let(vm::readLabel) }
    val labelPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(vm::readLabel) }
    val takeLabel = { mode = "label"; Photos.newCameraUri(context).also { labelUri = it; labelCamera.launch(it) } }
    // Opened from the widget (camera, barcode) or from a barcode Open Food Facts did not know (label): start it right away.
    LaunchedEffect(a.autostart) {
        when (a.autostart) {
            "camera" -> takePhoto()
            "scan" -> scan()
            "label" -> takeLabel()
        }
        if (a.autostart != null) vm.autostartDone()
    }

    // Content scrolls in the weighted area; the underlined links stay pinned at the very bottom.
    Column(Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().imePadding()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TopBar("Add food") { if (mode != null && a.photos.isEmpty()) mode = null else vm.open(Screen.Today) }
            a.working?.let { Working(it) }
            (a.error ?: scanError)?.let { Text(it, color = p.danger) }

            val busy = a.working != null
            when (if (a.photos.isNotEmpty() && mode == null) "photo" else mode) { // photos waiting: keep their card open
                "photo" -> ModeCard("📷", "Meal photo", p.peachBg) {
                    Text("Add up to ${AppViewModel.MAX_PHOTOS} photos and a description, then analyze them together.", color = p.muted, fontSize = 13.sp)
                    if (a.photos.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        a.photos.forEachIndexed { i, photo ->
                            Box {
                                Image(photo.preview.asImageBitmap(), "Photo ${i + 1}", Modifier.size(92.dp).clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Crop)
                                Box(
                                    Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp).clip(CircleShape).background(p.text.copy(alpha = 0.7f))
                                        .clickable { vm.removePhoto(i) }.semantics { contentDescription = "Remove photo ${i + 1}" },
                                    contentAlignment = Alignment.Center,
                                ) { Text("✕", color = p.bg, fontSize = 14.sp) }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SoftButton(if (a.photos.isEmpty()) "📷 Take photo" else "📷 Add another", p.peachBg, Modifier.weight(1f), enabled = !full && !busy) { takePhoto() }
                        SoftButton("🖼️ Gallery", p.skyBg, Modifier.weight(1f), enabled = !full && !busy) {
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    }
                    OutlinedTextField(note, { note = it.take(1000) }, Modifier.fillMaxWidth(), minLines = 2, shape = RoundedCornerShape(16.dp),
                        label = { Text("Description (optional)") }, placeholder = { Text("Less rice, no sugar, shared with a friend") })
                    GradientButton("✨ Analyze", enabled = !busy && a.photos.isNotEmpty()) { vm.analyze(note) }
                }
                "describe" -> ModeCard("✍️", "Describe a meal", p.violetBg) {
                    OutlinedTextField(note, { note = it.take(1000) }, Modifier.fillMaxWidth(), minLines = 3, shape = RoundedCornerShape(16.dp),
                        label = { Text("What did you eat?") }, placeholder = { Text("2 fried eggs on rice and an iced latte") })
                    GradientButton("✨ Estimate", enabled = !busy && note.isNotBlank()) { vm.analyze(note) }
                }
                "label" -> ModeCard("📄", "Nutrition label", p.carbsBg) {
                    Text("Photograph the nutrition table straight on. The AI reads the values for you to check.", color = p.muted, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SoftButton("📷 Take photo", p.carbsBg, Modifier.weight(1f), enabled = !busy) { takeLabel() }
                        SoftButton("🖼️ Gallery", p.skyBg, Modifier.weight(1f), enabled = !busy) {
                            labelPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    }
                }
                "barcode" -> ModeCard("🏷️", "Barcode", p.skyBg) {
                GradientButton("Scan barcode", enabled = !busy) { scan() }
                Text("or type the number printed under the barcode", color = p.muted, fontSize = 13.sp)
                OutlinedTextField(typed, { typed = it.filter(Char::isDigit).take(14); typedError = null }, Modifier.fillMaxWidth().focusRequester(typing),
                    singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Barcode number") }, isError = typedError != null,
                    supportingText = typedError?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { lookUp(typed, busy, vm) { typedError = it } }))
                SoftButton("Look up", p.skyBg, Modifier.fillMaxWidth(), enabled = !busy && typed.isNotEmpty()) { lookUp(typed, busy, vm) { typedError = it } }
                a.notFound?.let {
                    Text(if (a.notFoundNoValues) "Product $it has no nutrition values yet." else "Product $it is not in Open Food Facts yet.", color = p.text, fontWeight = FontWeight.Bold)
                }
            }
            "search" -> ModeCard("🔍", "Search", p.greenBg) {
                    OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
                        label = { Text("Food or product name") })
                    if (query.isNotBlank()) SoftButton("Search Open Food Facts for \"${query.trim()}\"", p.greenBg, Modifier.fillMaxWidth(), enabled = !busy) {
                        vm.searchOnline(query)
                    }
                    a.results?.forEach { r ->
                        FoodChoice(r.displayName(), r.defaultGrams(), r.nutrientsFor(r.defaultGrams())?.kcal ?: 0.0, p.greenBg) { vm.pickProduct(r, "search") }
                    }
                }
                else -> {
                    // The tiles, three per row, each with its own pastel colour (web app: .actions).
                    val tiles = listOf(
                        Tile("📷", "Photo", p.peachBg) { mode = "photo" },
                        Tile("🏷️", "Barcode", p.skyBg) { mode = "barcode" },
                        Tile("✍️", "Describe", p.violetBg) { mode = "describe" },
                        Tile("🔍", "Search", p.greenBg) { mode = "search" },
                        Tile("📄", "Label", p.carbsBg) { mode = "label" },
                        Tile("✏️", "By hand", p.proteinBg) { vm.manual() },
                    )
                    tiles.chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { row.forEach { TileButton(it, Modifier.weight(1f), enabled = !busy) } }
                    }
                }
            }

            // Quick picks: favorites and recent foods, filtered by the search text when searching.
            if (mode == null || mode == "search") {
                val q = if (mode == "search") query.trim().lowercase() else ""
                val favs = s.today.favorites.filter { q.isEmpty() || q in it.name.lowercase() }
                val recent = s.today.recent.filter { q.isEmpty() || q in it.name.lowercase() }
                if (favs.isNotEmpty()) {
                    Text("⭐ Favorites", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = p.text)
                    favs.take(if (q.isEmpty()) 6 else 20).forEach { f ->
                        FoodChoice(f.name, f.grams, f.nutrients.kcal, p.proteinBg) { vm.pick(FoodItem(f.name, f.grams ?: 0.0, f.nutrients), f.source, f.barcode) }
                    }
                }
                if (recent.isNotEmpty()) {
                    Text("🕘 Recent", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = p.text)
                    recent.take(if (q.isEmpty()) 8 else 20).forEach { e ->
                        FoodChoice(e.name, e.grams, e.nutrients.kcal, p.peachBg) { vm.pick(FoodItem(e.name, e.grams ?: 0.0, e.nutrients), e.source, e.barcode) }
                    }
                }
            }
        }
        if (mode == "barcode" && a.notFound != null) BottomLinks(
            "Enter number manually" to { typing.requestFocus() },
            "Add to Open Food Facts" to { vm.startContribute(a.notFound) },
        )
    }
}

private fun lookUp(input: String, busy: Boolean, vm: AppViewModel, onError: (String?) -> Unit) {
    if (busy) return
    val r = Gtin.parseTyped(input)
    onError(r.error)
    r.code?.let(vm::barcode)
}

/** Plain underlined text links, pinned to the bottom of the screen (put it below the weighted, scrolling content). */
@Composable
fun BottomLinks(vararg links: Pair<String, () -> Unit>) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        links.forEach { (text, onClick) ->
            Text(text, color = p.muted, fontSize = 14.sp, textDecoration = TextDecoration.Underline, textAlign = TextAlign.Center,
                modifier = Modifier.clickable(onClick = onClick).padding(vertical = 14.dp, horizontal = 8.dp))
        }
    }
}

private class Tile(val icon: String, val label: String, val color: Color, val onClick: () -> Unit)

@Composable
private fun TileButton(t: Tile, modifier: Modifier, enabled: Boolean) {
    val p = LocalPalette.current
    Column(
        modifier.shadow(6.dp, RoundedCornerShape(20.dp), ambientColor = p.accent.copy(alpha = 0.25f), spotColor = p.accent.copy(alpha = 0.25f))
            .clip(RoundedCornerShape(20.dp)).background(p.card).clickable(enabled = enabled, onClick = t.onClick).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(t.color), contentAlignment = Alignment.Center) {
            Text(t.icon, fontSize = 26.sp)
        }
        Text(t.label, color = p.text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

/** A card for one way of adding: coloured icon and title, then its controls. */
@Composable
internal fun ModeCard(icon: String, title: String, color: Color, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(p.card).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(color), contentAlignment = Alignment.Center) { Text(icon, fontSize = 22.sp) }
            Text(title, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp, color = p.text, modifier = Modifier.padding(start = 12.dp))
        }
        content()
    }
}

@Composable
internal fun SoftButton(text: String, color: Color, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(if (enabled) color else p.line).clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) p.text else p.muted, fontWeight = FontWeight.Bold, maxLines = 2) }
}

/** The main action of a card, in the app's orange-to-pink gradient. */
@Composable
fun GradientButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(if (enabled) Brush.linearGradient(listOf(p.gradA, p.gradB)) else Brush.linearGradient(listOf(p.line, p.line)))
            .clickable(enabled = enabled, onClick = onClick).padding(vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) Color.White else p.muted, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp) }
}

@Composable
private fun FoodChoice(name: String, grams: Double?, kcal: Double, color: Color, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.card).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(name, color = p.text, fontWeight = FontWeight.Bold, maxLines = 2)
            if (grams != null && grams > 0) Text("${AppViewModel.fmt(grams)} g", color = p.muted, fontSize = 12.sp)
        }
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(p.peachBg).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text("${AppViewModel.fmt(kcal)} kcal", color = p.accent, fontWeight = FontWeight.ExtraBold)
        }
    }
}

@Composable
internal fun Working(what: String) {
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
    val offNote = item.offNote
    val estimate = item.estimate
    val offCode = item.offCode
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
    }, offCode = offCode)

    companion object {
        fun r(v: Double) = AppViewModel.fmt(v) // as recorded (up to 2 decimals), so editing does not round the saved values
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
    val editing = a.editing
    var confirmDelete by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().imePadding()) {
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TopBar(if (editing != null) "Edit food" else "Check and save") { vm.open(if (editing != null) Screen.Today else Screen.Add) }
        if (editing != null) Text("Logged ${editing.date} at ${editing.time}", color = p.muted, fontSize = 13.sp)
        if (a.notes.isNotBlank()) Text(a.notes, color = p.muted, fontSize = 13.sp)
        drafts.forEachIndexed { i, d ->
            Section {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(d.name, { d.name = it.take(80) }, Modifier.weight(1f), label = { Text("Food") }, singleLine = true)
                    val item = d.toItem()
                    val fav = s.today.favorites.any { it.name == item.name && Math.round(it.nutrients.kcal) == Math.round(item.nutrients.kcal) }
                    TextButton({ vm.setFavorite(item, !fav, a.source) }, enabled = item.name.isNotBlank()) {
                        Text(if (fav) "★" else "☆", fontSize = 22.sp, color = if (fav) p.accent else p.muted,
                            modifier = Modifier.semantics { contentDescription = if (fav) "Remove from favorites" else "Save to favorites" })
                    }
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
                d.offNote?.let { Text(it, color = if (d.estimate != null) p.accent else p.muted, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                d.offCode?.let { OffLink(it) }
                d.estimate?.let { ai -> TextButton({ drafts[i] = Draft(ai) }) { Text("Use the AI estimate instead") } }
            }
        }
        SoftButton("+ Add another item", p.greenBg, Modifier.fillMaxWidth()) { drafts.add(Draft(FoodItem("", 100.0, Nutrients.ZERO))) }

        Text("Total ${AppViewModel.fmt(total.kcal)} kcal · Protein ${AppViewModel.fmt(total.protein)} g · Carbs ${AppViewModel.fmt(total.carbs)} g · Fat ${AppViewModel.fmt(total.fat)} g",
            color = p.text, fontWeight = FontWeight.Bold)
        GradientButton(if (editing != null) "Save changes" else if (drafts.size == 1) "Save" else "Save ${drafts.size} items", enabled = valid) {
            vm.saveItems(drafts.map { it.toItem() })
        }
        if (editing != null) SoftButton("🗑️ Delete this food", p.proteinBg, Modifier.fillMaxWidth()) { confirmDelete = true }
    }
    // A scanned product whose data looks wrong: the only way to correct it is to photograph its label. Pinned to the bottom.
    if (a.source == "barcode" && editing == null) BottomLinks("Wrong data?" to { vm.labelFor(a.barcode) })
    }

    if (confirmDelete && editing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${editing.name}?") },
            confirmButton = { TextButton({ confirmDelete = false; vm.deleteEditing() }) { Text("Delete", color = p.danger) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** Link to the product's own page, where its data comes from. */
@Composable
private fun OffLink(code: String) {
    val uri = LocalUriHandler.current
    Text("View on Open Food Facts", color = LocalPalette.current.accent, fontSize = 14.sp, textDecoration = TextDecoration.Underline,
        modifier = Modifier.clickable { runCatching { uri.openUri("https://world.openfoodfacts.org/product/$code") } }.padding(vertical = 8.dp))
}

/** AI meal ideas for what is left of today's goals; tapping one opens it for review. */
@Composable
fun IdeasScreen(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val a = s.add
    Column(
        Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TopBar("Meal ideas") { vm.open(Screen.Today) }
        val t = s.today
        Text("For what is left today: ${AppViewModel.fmt((t.goals.kcal - t.total.kcal).coerceAtLeast(0.0))} kcal, " +
            "protein ${AppViewModel.fmt((t.goals.protein - t.total.protein).coerceAtLeast(0.0))} g.", color = p.muted, fontSize = 13.sp)
        a.working?.let { Working(it) }
        a.error?.let { Text(it, color = p.danger) }
        a.ideas?.let { ideas ->
            if (ideas.notes.isNotBlank()) Text(ideas.notes, color = p.text)
            ideas.items.forEach { idea ->
                Section {
                    Text(idea.name, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = p.text)
                    val n = idea.nutrients
                    Text("${AppViewModel.fmt(n.kcal)} kcal · ${AppViewModel.fmt(idea.grams)} g", color = p.accent, fontWeight = FontWeight.Bold)
                    Text("Protein ${AppViewModel.fmt(n.protein)} g · Carbs ${AppViewModel.fmt(n.carbs)} g · Fat ${AppViewModel.fmt(n.fat)} g", color = p.muted, fontSize = 13.sp)
                    SoftButton("I ate this", p.peachBg, Modifier.fillMaxWidth()) { vm.pick(idea, "text") }
                }
            }
            GradientButton("✨ Other ideas", enabled = a.working == null) { vm.ideas() }
        }
    }
}

@Composable
internal fun Num(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(value, { v -> onChange(v.filter { it.isDigit() || it == '.' }.take(7)) }, modifier,
        label = { Text(label, fontSize = 12.sp) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
