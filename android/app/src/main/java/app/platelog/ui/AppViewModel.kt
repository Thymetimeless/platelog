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
import app.platelog.data.OpenFoodFacts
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


enum class Screen { Loading, Login, Today, Settings, Add, Review }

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
    val autostart: String? = null, // "camera" or "scan" when opened from the widget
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
    val add: AddState = AddState(),
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Diary.prefs(app)
    private val api = Diary.api(app)
    private val repo = Diary.repo(app)

    private val _state = MutableStateFlow(UiState(version = Installer.installedVersionName(app), update = Updates.available(app)))
    val state: StateFlow<UiState> = _state

    init {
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
                logged = logged, pending = repo.pending(),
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

    fun login(username: String, password: String) = viewModelScope.launch {
        _state.update { it.copy(busy = true, loginError = null) }
        try {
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
        repo.clear()
        PlateWidget.redraw(getApplication())
        prefs.edit().remove(USER).apply()
        _state.update { UiState(screen = Screen.Login) }
    }

    fun showDay(day: LocalDate) {
        if (day.isAfter(LocalDate.now())) return
        _state.update { it.copy(today = it.today.copy(day = day)) }
        reload()
    }

    /** Asks the server for a newer app; the notification and Settings show it. */
    fun checkUpdate(): Job = viewModelScope.launch {
        if (!api.hasSession) return@launch
        val app = getApplication<Application>()
        val result = withContext(Dispatchers.IO) { Updates.check(app) }
        val status = when (result) {
            is UpdateCheck.Available -> null
            UpdateCheck.UpToDate -> "PlateLog is up to date."
            UpdateCheck.AuthFailed -> "Sign in again to check for updates."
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
                setAdd { it.copy(working = null, items = est.items, notes = est.notes, source = if (photos.isEmpty()) "text" else "photo", barcode = null) }
                open(Screen.Review)
            }
        } catch (e: Exception) {
            setAdd { it.copy(working = null, error = e.message ?: "The AI did not answer. Try again.") }
        }
    }

    /** A scanned code: Open Food Facts first, then review with one serving. */
    fun barcode(raw: String) = viewModelScope.launch {
        val code = Gtin.extract(raw)
        if (code == null) {
            setAdd { it.copy(error = "That code has no product number. Scan the barcode on the pack.") }
            return@launch
        }
        setAdd { it.copy(working = "Looking up $code", error = null) }
        try {
            val p = OpenFoodFacts.lookup(code)
            val grams = p?.defaultGrams() ?: 100.0
            val n = p?.nutrientsFor(grams)
            if (p == null || n == null) {
                // Not in the database (or no nutrition values): the user fills in the label values.
                setAdd { it.copy(working = null, items = listOf(FoodItem(p?.displayName() ?: "", grams, Nutrients.ZERO)), notes =
                    "Product $code is not in Open Food Facts${if (p != null) " without nutrition values" else ""}. Copy the values from the label.",
                    source = "barcode", barcode = code) }
            } else {
                setAdd { it.copy(working = null, items = listOf(FoodItem(p.displayName(), grams, n)), notes =
                    listOfNotNull(p.servingGrams?.let { g -> "One serving is ${fmt(g)} g" }, p.packageGrams?.let { g -> "the pack is ${fmt(g)} g" })
                        .joinToString(", ").replaceFirstChar { it.uppercase() }.let { if (it.isEmpty()) "Values from Open Food Facts." else "$it." },
                    source = "barcode", barcode = code) }
            }
            open(Screen.Review)
        } catch (e: Exception) {
            setAdd { it.copy(working = null, error = e.message ?: "Lookup failed.") }
        }
    }

    fun manual() {
        setAdd { it.copy(items = listOf(FoodItem("", 100.0, Nutrients.ZERO)), notes = "", source = "manual", barcode = null, error = null) }
        open(Screen.Review)
    }

    /** Logs the reviewed items on the day being viewed, at the current time. */
    fun saveItems(items: List<FoodItem>) {
        val a = _state.value.add
        val day = _state.value.today.day.toString()
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val hour = LocalTime.now().hour
        val meal = if (hour < 10) "breakfast" else if (hour < 15) "lunch" else if (hour < 21) "dinner" else "snack"
        change {
            items.forEach { f ->
                repo.addEntry(Entry(UUID.randomUUID().toString(), day, time, f.name.ifBlank { "Food" }, f.grams.takeIf { it > 0 },
                    f.nutrients, a.source, a.barcode, meal))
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
        fun fmt(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else "%.1f".format(v)
        private const val SESSION_ENDED = "Your session has ended. Sign in again; changes on this phone are kept and will sync."
    }
}
