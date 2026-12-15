package app.platelog.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.platelog.BuildConfig
import app.platelog.data.Api
import app.platelog.data.Disk
import app.platelog.data.Entry
import app.platelog.data.Goals
import app.platelog.data.Me
import app.platelog.data.Nutrients
import app.platelog.data.Repo
import app.platelog.data.streak
import app.platelog.update.Installer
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
import java.io.File
import java.time.LocalDate

/** App files as the diary's storage; each write goes to a temp file first so a crash never leaves half a file. */
class FileDisk(private val dir: File) : Disk {
    override fun read(name: String): String? = File(dir, name).takeIf { it.exists() }?.readText()
    override fun write(name: String, text: String) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        tmp.renameTo(File(dir, name))
    }
}

enum class Screen { Loading, Login, Today, Settings }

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
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("platelog", Context.MODE_PRIVATE)
    private val api = Api(BuildConfig.SERVER_URL, prefs)
    private val repo = Repo(FileDisk(app.filesDir), api) { _state.update { it.copy(screen = Screen.Login, loginError = SESSION_ENDED) } }

    private val _state = MutableStateFlow(UiState(version = Installer.installedVersionName(app), update = Updates.available(app)))
    val state: StateFlow<UiState> = _state

    init {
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
        _state.update { it.copy(screen = Screen.Today, username = username) }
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

    fun open(screen: Screen) = _state.update { it.copy(screen = screen) }

    fun saveGoals(g: Goals) {
        change { repo.setGoals(g) }
        open(Screen.Today)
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
        private const val USER = "username"
        private const val SESSION_ENDED = "Your session has ended. Sign in again; changes on this phone are kept and will sync."
    }
}
