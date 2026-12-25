package app.platelog.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platelog.data.OffBasis

private const val OFF_SIGNUP_URL = "https://world.openfoodfacts.org/cgi/user.pl"

/**
 * "Add to Open Food Facts". Not testable here (no emulator): the form state is Compose snapshot state in the ViewModel
 * (ContributeModel), so the fields read what they just wrote and nothing is lost on rotation or while the camera is open.
 */
@Composable
fun ContributeScreen(s: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val m = vm.contribute
    val context = LocalContext.current
    val signedIn = s.offUser != null

    Column(Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().imePadding()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TopBar("Add to Open Food Facts") { vm.open(Screen.Add) }
            Text(m.code?.let { "Product $it" } ?: "Product", color = p.text, fontWeight = FontWeight.Bold)
            when {
                m.sent -> SentCard(vm)
                !signedIn -> SignInCard(vm, m)
                else -> ContributeFormCard(s.offUser ?: "", vm, m)
            }
        }
        // The underlined links stay pinned at the very bottom of the screen.
        if (!signedIn) BottomLinks("Create a free account" to {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OFF_SIGNUP_URL))) }
        }) else BottomLinks("Sign out of Open Food Facts" to { vm.signOutOff() })
    }
}

@Composable
private fun SignInCard(vm: AppViewModel, m: ContributeModel) {
    val p = LocalPalette.current
    ModeCard("🔑", "Open Food Facts account", p.skyBg) {
        Text("Open Food Facts is a free, open database. Adding a product needs your own free account.", color = p.text)
        Text("Your login is kept on this phone only and is sent only to Open Food Facts when you add a product.", color = p.muted, fontSize = 13.sp)
        OutlinedTextField(m.loginUser, { m.loginUser = it.take(60); m.loginError = null }, Modifier.fillMaxWidth(), singleLine = true,
            shape = RoundedCornerShape(16.dp), label = { Text("Username or email") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
        OutlinedTextField(m.loginPassword, { m.loginPassword = it.take(100); m.loginError = null }, Modifier.fillMaxWidth(), singleLine = true,
            shape = RoundedCornerShape(16.dp), label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done))
        m.loginError?.let { Text(it, color = p.danger) }
        GradientButton("Save login", enabled = m.loginUser.isNotBlank() && m.loginPassword.isNotEmpty()) { vm.saveOffLogin() }
        if (m.error != null) Text(m.error ?: "", color = p.danger)
    }
}

@Composable
private fun SentCard(vm: AppViewModel) {
    val p = LocalPalette.current
    ModeCard("🎉", "Thank you!", p.greenBg) {
        Text("Thank you! Your product was sent to Open Food Facts.", color = p.text)
        GradientButton("Log it now") { vm.logContributed() }
        SoftButton("Done", p.skyBg, Modifier.fillMaxWidth()) { vm.finishContribute() }
    }
}

@Composable
private fun ContributeFormCard(user: String, vm: AppViewModel, m: ContributeModel) {
    val p = LocalPalette.current
    val f = m.form
    val busy = m.working != null
    val context = LocalContext.current
    var optionalOpen by rememberSaveable { mutableStateOf(false) }

    // One camera and one gallery launcher shared by the three photo slots; pendingKey says which slot asked.
    var pendingKey by rememberSaveable { mutableStateOf(PHOTO_NUTRITION) }
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) cameraUri?.let { vm.setContributePhoto(pendingKey, it) } }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { vm.setContributePhoto(pendingKey, it) } }
    val take = { key: String -> pendingKey = key; Photos.newCameraUri(context).also { cameraUri = it; camera.launch(it) }; Unit }
    val choose = { key: String -> pendingKey = key; gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    Text("Signed in to Open Food Facts as $user", color = p.muted, fontSize = 13.sp)
    m.working?.let { Working(it) }

    Section {
        Heading("Required", p.danger)
        PhotoSlot("Nutrition label photo", "Required", PHOTO_NUTRITION, m, !busy, take, choose, vm)
        SoftButton("✨ Read the label for me", p.carbsBg, Modifier.fillMaxWidth(), enabled = !busy && PHOTO_NUTRITION in m.photos) { vm.readContributeLabel() }
        Text("The AI fills in the fields below from the photo. Check every value against the pack.", color = p.muted, fontSize = 12.sp)
        Field("Product name", f.name) { v -> vm.editContribute { it.copy(name = v.take(100)) } }
        Field("Brand(s), comma separated", f.brands) { v -> vm.editContribute { it.copy(brands = v.take(100)) } }
        Field("Quantity with unit, like 330 g or 1 L", f.quantity, KeyboardType.Text) { v -> vm.editContribute { it.copy(quantity = v.take(20)) } }
        Text("The values on the label are for:", color = p.text, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(f.basis == OffBasis.PER_100G, { vm.editContribute { it.copy(basis = OffBasis.PER_100G) } }, { Text("Per 100 g / 100 ml") })
            FilterChip(f.basis == OffBasis.PER_SERVING, { vm.editContribute { it.copy(basis = OffBasis.PER_SERVING) } }, { Text("Per serving") })
        }
        if (f.basis == OffBasis.PER_SERVING) Field("Serving size, like 30 g", f.servingSize, KeyboardType.Text) { v -> vm.editContribute { it.copy(servingSize = v.take(20)) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Num("Calories (kcal)", f.kcal, Modifier.weight(1f)) { v -> vm.editContribute { it.copy(kcal = v) } }
            Num("Protein (g)", f.protein, Modifier.weight(1f)) { v -> vm.editContribute { it.copy(protein = v) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Num("Carbs (g)", f.carbs, Modifier.weight(1f)) { v -> vm.editContribute { it.copy(carbs = v) } }
            Num("Fat (g)", f.fat, Modifier.weight(1f)) { v -> vm.editContribute { it.copy(fat = v) } }
        }
    }

    Section {
        Heading("Recommended", p.accent)
        PhotoSlot("Front of the pack photo", "Recommended", PHOTO_FRONT, m, !busy, take, choose, vm)
    }

    Section {
        Row(Modifier.fillMaxWidth().clickable { optionalOpen = !optionalOpen }, verticalAlignment = Alignment.CenterVertically) {
            Heading("Optional", p.muted, Modifier.weight(1f))
            Text(if (optionalOpen) "Hide ▴" else "Show ▾", color = p.muted, fontWeight = FontWeight.Bold)
        }
        if (optionalOpen) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Num("Sugars (g)", f.sugars, Modifier.weight(1f)) { v -> vm.editContribute { it.copy(sugars = v) } }
                Num("Fiber (g)", f.fiber, Modifier.weight(1f)) { v -> vm.editContribute { it.copy(fiber = v) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Num("Saturated fat (g)", f.saturatedFat, Modifier.weight(1f)) { v -> vm.editContribute { it.copy(saturatedFat = v) } }
                Num("Sodium (mg)", f.sodiumMg, Modifier.weight(1f)) { v -> vm.editContribute { it.copy(sodiumMg = v) } }
            }
            Field("Ingredients, as printed", f.ingredients, minLines = 3) { v -> vm.editContribute { it.copy(ingredients = v.take(2000)) } }
            Field("Categories, comma separated", f.categories) { v -> vm.editContribute { it.copy(categories = v.take(200)) } }
            PhotoSlot("Ingredients photo", "Optional", PHOTO_INGREDIENTS, m, !busy, take, choose, vm)
        }
    }

    val missing = f.missing(m.code, m.photos.keys)
    Text("Data you add becomes public on Open Food Facts under the Open Database Licence, and photos under CC BY-SA. " +
        "Only photograph products you hold, and only enter what is printed on the pack.", color = p.muted, fontSize = 12.sp)
    if (missing.isNotEmpty()) Text("Still needed: ${missing.joinToString(", ")}.", color = p.danger, fontSize = 13.sp)
    m.error?.let { Text(it, color = p.danger, fontWeight = FontWeight.Bold) }
    if (m.loginProblem) SoftButton("Re-enter my Open Food Facts login", p.skyBg, Modifier.fillMaxWidth()) { vm.signOutOff() }
    GradientButton(if (m.error != null && !m.loginProblem) "Try again" else "Send to Open Food Facts", enabled = missing.isEmpty() && !busy) { vm.submitContribute() }
}

@Composable
private fun Heading(text: String, color: Color, modifier: Modifier = Modifier) =
    Text(text.uppercase(), color = color, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, modifier = modifier)

@Composable
private fun Field(label: String, value: String, keyboard: KeyboardType = KeyboardType.Text, minLines: Int = 1, onChange: (String) -> Unit) {
    if (minLines == 1 && keyboard == KeyboardType.Text) TextBox(label, value, Modifier.fillMaxWidth(), onChange)
    else OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = minLines == 1, minLines = minLines, shape = RoundedCornerShape(16.dp),
        label = { Text(label) }, keyboardOptions = KeyboardOptions(keyboardType = keyboard))
}

/** One photo: a preview when taken, buttons to take or choose it, and a remove link. */
@Composable
private fun PhotoSlot(
    title: String, tag: String, key: String, m: ContributeModel, enabled: Boolean,
    take: (String) -> Unit, choose: (String) -> Unit, vm: AppViewModel,
) {
    val p = LocalPalette.current
    val photo = m.photos[key]
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = p.text, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(tag, color = p.muted, fontSize = 12.sp)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (photo != null) Image(photo.preview.asImageBitmap(), title, Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
        SoftButton(if (photo == null) "📷 Take photo" else "📷 Retake", p.peachBg, Modifier.weight(1f), enabled = enabled) { take(key) }
        SoftButton("🖼️ Gallery", p.skyBg, Modifier.weight(1f), enabled = enabled) { choose(key) }
    }
    if (photo != null) TextButton({ vm.removeContributePhoto(key) }) { Text("Remove photo", color = p.danger) }
}
