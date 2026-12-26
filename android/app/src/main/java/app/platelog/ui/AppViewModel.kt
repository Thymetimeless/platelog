package app.platelog.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.platelog.Diary
import app.platelog.widget.PlateWidget
import app.platelog.widget.WidgetLook
import app.platelog.data.Entry
import app.platelog.data.Goals
import app.platelog.data.Me
import app.platelog.data.Nutrients
import app.platelog.data.streak
import android.graphics.Bitmap
import android.net.Uri
import app.platelog.data.FoodItem
import app.platelog.data.Gtin
import app.platelog.data.normalizeChannel
import app.platelog.data.normalizeServer
import app.platelog.data.MealAi
import kotlinx.coroutines.CancellationException
import app.platelog.data.OpenFoodFacts
import app.platelog.data.Favorite
import app.platelog.data.OffAccountStore
import app.platelog.data.OffApi
import app.platelog.data.OffClient
import app.platelog.data.OffResult
import app.platelog.data.MealEstimate
import app.platelog.data.Product
import app.platelog.data.Weight
import app.platelog.update.Installer
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import app.platelog.update.UpdateCheck
import app.platelog.update.UpdateInfo
import app.platelog.update.Updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate


enum class Screen { Loading, Login, Today, History, Settings, Add, Review, Ideas, Contribute }

/** A photo waiting to be analyzed: the JPEG sent to the AI and a small preview. */
class Photo(val jpegBase64: String, val preview: Bitmap)

/** Logging food: photos and note collected first, then one AI request (like the web app), then review. */
data class AddState(
    val photos: List<Photo> = emptyList(),
    val working: String? = null, // what we are waiting for, e.g. "Analyzing your meal"
    val error: String? = null,
    val items: List<FoodItem> = emptyList(), // to review
    val notes: String = "",
    val source: String = "manual",
    val barcode: String? = null,
    val notFound: String? = null, // a code Open Food Facts could not give us values for; the barcode card shows why
    val notFoundNoValues: Boolean = false, // true: the product exists but has no nutrition values
    val autostart: String? = null, // "camera", "scan" or "label": start it as soon as the add screen opens
    val editing: Entry? = null, // set when the review screen edits a logged entry
    val results: List<Product>? = null, // Open Food Facts search results
    val ideas: MealEstimate? = null,
)

data class TodayState(
    val day: LocalDate = LocalDate.now(),
    val entries: List<Entry> = emptyList(),
    val total: Nutrients = Nutrients.ZERO,
    val goals: Goals = Goals(),
    val water: Int = 0,
    val streak: Int = 0,
    val logged: Set<String> = emptySet(),
    val pending: Int = 0,
    val weights: List<Weight> = emptyList(),
    val favorites: List<Favorite> = emptyList(),
    val recent: List<Entry> = emptyList(),
    val history: List<Entry> = emptyList(), // everything, newest first
)

data class UiState(
    val screen: Screen = Screen.Loading,
    val username: String? = null,
    val today: TodayState = TodayState(),
    val loginError: String? = null,
    val busy: Boolean = false,
    val version: String = "",
    val update: UpdateInfo? = null,
    val updateStatus: String? = null, // result of the last "Check for updates"
    val server: String = "",
    val channel: String = "",
    val add: AddState = AddState(),
    val offUser: String? = null, // the saved Open Food Facts username (never the password)
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Diary.prefs(app)
    private val api = Diary.api(app)
    private val repo = Diary.repo(app)
    private val offAccount = OffAccountStore(prefs)

    /** The Open Food Facts client; tests can swap in a fake. */
    var offApi: OffApi = OffClient()
    val contribute = ContributeModel()

    private val _state = MutableStateFlow(UiState(version = Installer.installedVersionName(app), update = Updates.available(app), offUser = OffAccountStore(prefs).get()?.user))
    val state: StateFlow<UiState> = _state

    private fun blank() = UiState(screen = Screen.Login, version = _state.value.version, server = api.server, channel = Updates.channel(getApplication()))

    init {
        _state.update { it.copy(server = api.server, channel = Updates.channel(app)) }
        Diary.onSignedOut = { _state.update { it.copy(screen = Screen.Login, loginError = SESSION_ENDED) } }
        if (api.hasSession) {
            _state.update { it.copy(screen = Screen.Today, username = prefs.getString(USER, null)) }
            reload()
        }
        viewModelScope.launch {
            when (val me = api.me()) {
                is Me.SignedIn -> { remember(me.username); sync() }
                Me.SignedOut -> _state.update { it.copy(screen = Screen.Login) }
                Me.Offline -> if (!api.hasSession) _state.update { it.copy(screen = Screen.Login) } // else keep the cached diary
            }
        }
    }

    private fun remember(username: String) {
        prefs.edit().putString(USER, username).apply()
        _state.update { it.copy(screen = if (it.screen in listOf(Screen.Loading, Screen.Login)) Screen.Today else it.screen, username = username) }
    }

    /** Rebuilds the screen state from the local copy (fast, no network). */
    fun reload() {
        val day = _state.value.today.day
        val entries = repo.entriesOn(day.toString())
        val logged = repo.loggedDates()
        _state.update {
            it.copy(today = TodayState(
                day = day, entries = entries, total = entries.fold(Nutrients.ZERO) { a, e -> a + e.nutrients },
                goals = repo.goals(), water = repo.water(day.toString()), streak = streak(logged, LocalDate.now()),
                logged = logged, pending = repo.pending(), weights = repo.weights(),
                favorites = repo.favorites(), recent = repo.recentFoods(),
                history = repo.entries().sortedWith(compareByDescending<Entry> { it.date }.thenByDescending { it.time }),
            ))
        }
        viewModelScope.launch { PlateWidget.redraw(getApplication()) } // the widget shows the same numbers
    }

    /** Sends pending changes and loads the server's copy. */
    fun sync() = viewModelScope.launch {
        if (!api.hasSession) return@launch
        withContext(Dispatchers.IO) { repo.pull() }
        reload()
    }

    fun login(server: String, username: String, password: String) = viewModelScope.launch {
        val url = normalizeServer(server)
        if (url == null) {
            _state.update { it.copy(loginError = "Enter your server address, like https://your-host/platelog/") }
            return@launch
        }
        _state.update { it.copy(busy = true, loginError = null) }
        try {
            if (api.server.isNotEmpty() && api.server != url) { // another server is another diary
                repo.clear()
                prefs.edit().remove(USER).apply()
            }
            api.useServer(url)
            _state.update { it.copy(server = url) }
            val name = api.login(username.trim(), password)
            val previous = prefs.getString(USER, null)
            if (previous != null && !previous.equals(name, ignoreCase = true)) repo.clear() // another account's cache
            remember(name)
            withContext(Dispatchers.IO) { repo.pull() }
            reload()
            checkUpdate()
        } catch (e: Exception) {
            _state.update { it.copy(loginError = e.message ?: "Sign-in failed") }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    fun logout() = viewModelScope.launch {
        api.logout()
        offAccount.clear() // the Open Food Facts login belongs to this sign-in too
        _state.update { it.copy(offUser = null) }
        repo.clear()
        PlateWidget.redraw(getApplication())
        prefs.edit().remove(USER).apply()
        _state.update { blank() }
    }

    /** Jumps to today's date (app opened or midnight passed); leaves an add/review screen alone so a photo or scan in progress is not moved to another day. */
    fun showToday() {
        if (_state.value.screen in listOf(Screen.Add, Screen.Review, Screen.Ideas)) return
        showDay(LocalDate.now())
    }

    fun showDay(day: LocalDate) {
        if (day.isAfter(LocalDate.now())) return
        _state.update { it.copy(today = it.today.copy(day = day)) }
        reload()
    }

    /** Asks the server for a newer app; the notification and Settings show it. */
    fun checkUpdate(): Job = viewModelScope.launch {
        val app = getApplication<Application>()
        val result = withContext(Dispatchers.IO) { Updates.check(app) }
        val status = when (result) {
            is UpdateCheck.Available -> null
            UpdateCheck.UpToDate -> "Kalculator is up to date."
            UpdateCheck.AuthFailed -> "Could not check: the release page refused the request."
            is UpdateCheck.Failed -> "Could not check: ${result.reason}"
        }
        _state.update { it.copy(update = Updates.available(app), updateStatus = status) }
    }

    /** Widget theme (system, light, dark, clear) and background opacity 0..100, redrawn at once. */
    fun widgetLook(): Pair<String, Int> = (prefs.getString(WidgetLook.THEME, "system") ?: "system") to prefs.getInt(WidgetLook.ALPHA, 100)

    fun setWidgetLook(theme: String, alpha: Int) {
        prefs.edit().putString(WidgetLook.THEME, theme).putInt(WidgetLook.ALPHA, alpha.coerceIn(0, 100)).apply()
        viewModelScope.launch { PlateWidget.redraw(getApplication()) }
    }

    /** Where updates come from: a GitHub "owner/repo". Null on success, else why it was refused. */
    fun setChannel(input: String): String? {
        val channel = normalizeChannel(input) ?: return "Enter a GitHub repository, like owner/kalculator"
        Updates.setChannel(getApplication(), channel)
        _state.update { it.copy(channel = channel, update = null, updateStatus = null) }
        checkUpdate()
        return null
    }

    fun open(screen: Screen) = _state.update { it.copy(screen = screen) }

    fun saveGoals(g: Goals) {
        change { repo.setGoals(g) }
        open(Screen.Today)
    }

    // ---------- logging food ----------
    private fun setAdd(f: (AddState) -> AddState) = _state.update { it.copy(add = f(it.add)) }

    fun startAdd(autostart: String? = null) = _state.update { it.copy(screen = Screen.Add, add = AddState(autostart = autostart)) }

    /** Opened from the widget: "camera" or "scan" go straight to the camera or scanner on today's diary. */
    fun openFrom(what: String?) {
        if (what == null || !api.hasSession) return
        showDay(LocalDate.now())
        startAdd(autostart = what.takeIf { it == "camera" || it == "scan" })
    }

    fun autostartDone() = setAdd { it.copy(autostart = null) }

    fun addPhoto(uri: Uri) = viewModelScope.launch {
        if (_state.value.add.photos.size >= MAX_PHOTOS) return@launch
        val photo = withContext(Dispatchers.IO) { runCatching { Photos.load(getApplication(), uri) }.getOrNull() }
        if (photo == null) setAdd { it.copy(error = "Could not read that photo.") }
        else setAdd { if (it.photos.size < MAX_PHOTOS) it.copy(photos = it.photos + photo, error = null) else it }
    }

    fun removePhoto(i: Int) = setAdd { it.copy(photos = it.photos.filterIndexed { j, _ -> j != i }) }

    /** Sends the photos and/or the description in one AI request. */
    fun analyze(note: String) = viewModelScope.launch {
        val photos = _state.value.add.photos
        if (photos.isEmpty() && note.isBlank()) return@launch
        setAdd { it.copy(working = if (photos.isEmpty()) "Estimating your meal" else "Analyzing your photo" + if (photos.size > 1) "s" else "", error = null) }
        try {
            val est = api.estimateMeal(photos.map { it.jpegBase64 }, note.trim())
            if (est.items.isEmpty()) {
                setAdd { it.copy(working = null, error = "No food found. ${est.notes}".trim()) }
            } else {
                // With a description, look each food up in Open Food Facts too (the first few, to spare requests).
                var items = est.items
                if (note.isNotBlank()) {
                    setAdd { it.copy(working = "Checking Open Food Facts") }
                    items = items.mapIndexed { i, item -> if (i < 3) checkOff(note.trim(), item) else item }
                }
                setAdd { it.copy(working = null, items = items, notes = est.notes, source = if (photos.isEmpty()) "text" else "photo", barcode = null) }
                open(Screen.Review)
            }
        } catch (e: Exception) {
            setAdd { it.copy(working = null, error = e.message ?: "The AI did not answer. Try again.") }
        }
    }

    private suspend fun checkOff(description: String, item: FoodItem): FoodItem = try {
        val found = OpenFoodFacts.search(item.query.ifBlank { item.name }).filter { it.per100 != null || it.perServing != null }.take(8)
        MealAi.applyMatch(item, if (found.isEmpty()) null else api.pickMatch(description, item.name, found))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { // offline or rate limited: keep the estimate, and do not claim there is no match
        item.copy(offNote = "Could not check Open Food Facts. These are AI estimates.")
    }

    /** A scanned code: Open Food Facts first, then review with one serving. */
    fun barcode(raw: String) = viewModelScope.launch {
        val code = Gtin.extract(raw)
        if (code == null) {
            setAdd { it.copy(error = "That code has no product number. Scan the barcode on the pack.") }
            return@launch
        }
        setAdd { it.copy(working = "Looking up $code", error = null, notFound = null, notFoundNoValues = false) }
        try {
            val p = OpenFoodFacts.lookup(code)
            val grams = p?.defaultGrams() ?: 100.0
            val n = p?.nutrientsFor(grams)
            if (p == null || n == null) {
                // Not in the database (or no nutrition values): stay on the barcode card and say so.
                setAdd { it.copy(working = null, notFound = code, notFoundNoValues = p != null, barcode = code) }
                return@launch
            } else {
                setAdd { it.copy(working = null, items = listOf(FoodItem(p.displayName(), grams, n, offCode = code, servings = p.servingGrams?.let { 1.0 }, servingGrams = p.servingGrams)), notes =
                    listOfNotNull(p.servingGrams?.let { g -> "One unit is ${fmt(g)} g" }, p.packageGrams?.let { g -> "the pack is ${fmt(g)} g" })
                        .joinToString(", ").replaceFirstChar { it.uppercase() }.let { if (it.isEmpty()) "Values from Open Food Facts." else "$it." },
                    source = "barcode", barcode = code) }
            }
            open(Screen.Review)
        } catch (e: Exception) {
            setAdd { it.copy(working = null, error = e.message ?: "Lookup failed.") }
        }
    }

    /** Review one food (a favorite, a recent food, an idea or a search result) before logging it. */
    fun pick(item: FoodItem, source: String, barcode: String? = null, notes: String = "") {
        setAdd { it.copy(items = listOf(item.copy(offCode = item.offCode ?: barcode)), notes = notes, source = source, barcode = barcode, error = null, editing = null) }
        open(Screen.Review)
    }

    /** Search results carry no Thai name, so the product itself is read first; offline, the search result is used. */
    fun pickProduct(found: Product, source: String) = viewModelScope.launch {
        setAdd { it.copy(working = "Loading the product", error = null) }
        val p = found.copy(name = runCatching { OpenFoodFacts.lookup(found.code)?.name }.getOrNull() ?: found.name)
        setAdd { it.copy(working = null) }
        val grams = p.defaultGrams()
        val n = p.nutrientsFor(grams) ?: Nutrients.ZERO
        pick(FoodItem(p.displayName(), grams, n, servings = p.servingGrams?.let { 1.0 }, servingGrams = p.servingGrams), source, p.code.takeIf { Regex("""^\d{8,14}$""").matches(it) }, productNotes(p))
    }

    private fun productNotes(p: Product) =
        listOfNotNull(p.servingGrams?.let { g -> "One unit is ${fmt(g)} g" }, p.packageGrams?.let { g -> "the pack is ${fmt(g)} g" })
            .joinToString(", ").replaceFirstChar { it.uppercase() }.let { if (it.isEmpty()) "" else "$it." }

    fun searchOnline(query: String) = viewModelScope.launch {
        if (query.isBlank()) return@launch
        setAdd { it.copy(working = "Searching Open Food Facts", error = null, results = null) }
        try {
            val found = OpenFoodFacts.search(query).filter { it.per100 != null || it.perServing != null }
            setAdd { it.copy(working = null, results = found, error = if (found.isEmpty()) "Nothing found for \"$query\"." else null) }
        } catch (e: Exception) {
            setAdd { it.copy(working = null, error = e.message ?: "Search failed.") }
        }
    }

    /** Opens the "Add to Open Food Facts" screen for a code Open Food Facts does not know (null: no code yet). */
    fun startContribute(code: String?) {
        val c = code ?: _state.value.add.barcode
        setAdd { it.copy(barcode = c) }
        if (contribute.code != c || contribute.sent) contribute.reset(c) // coming back to the same product keeps what was typed
        open(Screen.Contribute)
    }

    // ---------- Open Food Facts contribution ----------
    fun saveOffLogin() {
        val c = contribute
        val problem = offLoginProblem(c.loginUser, c.loginPassword)
        c.loginError = problem
        if (problem != null) return
        offAccount.save(c.loginUser, c.loginPassword)
        c.loginPassword = ""; c.loginError = null; c.loginProblem = false; c.error = null
        _state.update { it.copy(offUser = offAccount.get()?.user) }
    }

    fun signOutOff() {
        offAccount.clear()
        contribute.loginUser = ""; contribute.loginPassword = ""
        _state.update { it.copy(offUser = null) }
    }

    fun editContribute(change: (ContributeForm) -> ContributeForm) { contribute.form = change(contribute.form) }

    fun setContributePhoto(key: String, uri: Uri) = viewModelScope.launch {
        val photo = withContext(Dispatchers.IO) { runCatching { Photos.load(getApplication(), uri) }.getOrNull() }
        if (photo == null) contribute.error = "Could not read that photo." else { contribute.photos[key] = photo; contribute.error = null }
    }

    fun removeContributePhoto(key: String) { contribute.photos.remove(key) }

    /** Reads the nutrition-label photo with the server AI and fills the form; everything stays editable. */
    fun readContributeLabel() = viewModelScope.launch {
        val c = contribute
        val photo = c.photos[PHOTO_NUTRITION] ?: return@launch
        c.working = "Reading the label"; c.error = null
        try {
            val p = api.readLabel(photo.jpegBase64, c.code ?: "")
            if (p == null || (p.per100 == null && p.perServing == null)) c.error = "No nutrition table found. Take the photo straight on, close to the table."
            else c.form = c.form.withLabel(p)
        } catch (e: Exception) {
            c.error = e.message ?: "Could not read the label."
        } finally {
            c.working = null
        }
    }

    fun submitContribute() = viewModelScope.launch {
        val c = contribute
        if (c.working != null) return@launch
        c.working = "Sending to Open Food Facts"; c.error = null; c.loginProblem = false
        try {
            val result = withContext(Dispatchers.IO) {
                val jpegs = c.photos.mapValues { android.util.Base64.decode(it.value.jpegBase64, android.util.Base64.NO_WRAP) }
                submitContribution(offApi, offAccount.get(), c.code, c.form, jpegs)
            }
            when (result) {
                OffResult.Ok -> c.sent = true
                is OffResult.Rejected -> { c.error = result.message; c.loginProblem = looksLikeLoginProblem(result.message) }
                is OffResult.Network -> c.error = "${result.message} Nothing was lost; you can try again."
            }
        } finally {
            c.working = null
        }
    }

    /** After a successful send: review the product just added, to log it now. */
    fun logContributed() {
        val code = contribute.code ?: return
        val item = contribute.form.toOffProduct(code)?.toFoodItem() ?: return
        contribute.reset(null)
        pick(item, "barcode", code)
    }

    fun finishContribute() {
        contribute.reset(null)
        open(Screen.Today)
    }

    /** Back to the add screen to photograph the label of a product Open Food Facts does not know. */
    fun labelFor(code: String?) {
        setAdd { it.copy(autostart = "label", barcode = code, items = emptyList()) }
        open(Screen.Add)
    }

    fun readLabel(uri: Uri) = viewModelScope.launch {
        val code = _state.value.add.barcode ?: ""
        setAdd { it.copy(working = "Reading the label", error = null) }
        try {
            val photo = withContext(Dispatchers.IO) { Photos.load(getApplication(), uri) }
            val p = api.readLabel(photo.jpegBase64, code)
            if (p == null || (p.per100 == null && p.perServing == null)) {
                setAdd { it.copy(working = null, error = "No nutrition table found. Take the photo straight on, close to the table.") }
            } else {
                setAdd { it.copy(working = null) }
                pick(FoodItem(p.displayName(), p.defaultGrams(), p.nutrientsFor(p.defaultGrams()) ?: Nutrients.ZERO, servings = p.servingGrams?.let { 1.0 }, servingGrams = p.servingGrams), "label",
                    code.ifEmpty { null }, productNotes(p).ifEmpty { "Values read from the label. Check them." })
            }
        } catch (e: Exception) {
            setAdd { it.copy(working = null, error = e.message ?: "Could not read the label.") }
        }
    }

    // ---------- favorites ----------
    fun isFavorite(name: String, kcal: Double) = repo.isFavorite(name, kcal)

    fun setFavorite(item: FoodItem, on: Boolean, source: String) = change {
        if (on) repo.addFavorite(Favorite(UUID.randomUUID().toString(), item.name.ifBlank { "Food" }, item.grams.takeIf { it > 0 }, item.nutrients, source, item.offCode, item.servings))
        else repo.removeFavorite(item.name, item.nutrients.kcal)
    }

    // ---------- editing a logged entry ----------
    fun edit(e: Entry) {
        setAdd { AddState(items = listOf(loggedItem(e.name, e.grams, e.nutrients, e.servings, e.barcode)), source = e.source, barcode = e.barcode, editing = e) }
        open(Screen.Review)
    }

    /** Shows the entry's day behind the editor, so saving returns to that day. */
    fun editFromHistory(e: Entry) {
        runCatching { LocalDate.parse(e.date) }.getOrNull()?.let(::showDay)
        edit(e)
    }

    fun deleteEditing() {
        _state.value.add.editing?.let { e -> change { repo.deleteEntry(e.id) } }
        _state.update { it.copy(screen = Screen.Today, add = AddState()) }
    }

    // ---------- meal ideas ----------
    fun ideas() = viewModelScope.launch {
        _state.update { it.copy(screen = Screen.Ideas, add = AddState(working = "Thinking of meals that fit")) }
        val t = _state.value.today
        val g = t.goals
        val left = Nutrients(g.kcal - t.total.kcal, g.protein - t.total.protein, g.carbs - t.total.carbs, g.fat - t.total.fat)
        try {
            val est = api.mealIdeas(left)
            setAdd { it.copy(working = null, ideas = est, error = if (est.items.isEmpty()) "No ideas came back. Try again." else null) }
        } catch (e: Exception) {
            setAdd { it.copy(working = null, error = e.message ?: "The AI did not answer. Try again.") }
        }
    }

    // ---------- weight ----------
    fun saveWeight(kg: Double) = change { repo.saveWeight(LocalDate.now().toString(), kg) }
    fun deleteWeight(date: String) = change { repo.deleteWeight(date) }

    fun manual() {
        setAdd { it.copy(items = listOf(FoodItem("", 0.0, Nutrients.ZERO, servings = 1.0)), notes = "", source = "manual", barcode = null, error = null) }
        open(Screen.Review)
    }

    /** Logs the reviewed items on the day being viewed, at the current time. */
    fun saveItems(items: List<FoodItem>) {
        val a = _state.value.add
        val day = _state.value.today.day.toString()
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val hour = LocalTime.now().hour
        val meal = if (hour < 10) "breakfast" else if (hour < 15) "lunch" else if (hour < 21) "dinner" else "snack"
        val edited = a.editing
        change {
            items.forEachIndexed { i, f ->
                val name = f.name.ifBlank { "Food" }
                if (edited != null && i == 0) {
                    repo.updateEntry(edited.copy(name = name, grams = f.grams.takeIf { it > 0 }, nutrients = f.nutrients, barcode = f.offCode, servings = f.servings?.takeIf { it > 0 }))
                } else {
                    // Items added while editing join the edited entry's day and time.
                    repo.addEntry(Entry(UUID.randomUUID().toString(), edited?.date ?: day, edited?.time ?: time, name, f.grams.takeIf { it > 0 },
                        f.nutrients, a.source, f.offCode, edited?.meal ?: meal, f.servings?.takeIf { it > 0 }))
                }
            }
        }
        _state.update { it.copy(screen = Screen.Today, add = AddState()) }
    }

    fun setWater(glasses: Int) = change { repo.setWater(_state.value.today.day.toString(), glasses) }
    fun deleteEntry(id: String) = change { repo.deleteEntry(id) }

    /** A local change: saved at once, shown at once, sent in the background. */
    private fun change(block: () -> Unit) {
        block()
        reload()
        viewModelScope.launch { withContext(Dispatchers.IO) { repo.flush() }; reload() }
    }

    companion object {
        const val MAX_PHOTOS = 3
        private const val USER = "username"
        /** A number as recorded, not rounded to whole units: 0.1 stays 0.1, 54.0 shows as 54 (at most 2 decimals). */
        fun fmt(v: Double): String =
            if (!v.isFinite()) "0" else java.math.BigDecimal.valueOf(v).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        private const val SESSION_ENDED = "Your session has ended. Sign in again; changes on this phone are kept and will sync."
    }
}
