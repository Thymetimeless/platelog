package app.platelog

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.glance.action.ActionParameters
import android.os.Bundle
import app.platelog.update.UpdateWorker
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.platelog.ui.AddScreen
import app.platelog.ui.AppViewModel
import app.platelog.ui.ContributeScreen
import app.platelog.ui.ReviewScreen
import app.platelog.ui.IdeasScreen
import app.platelog.ui.HistoryScreen
import app.platelog.ui.LocalPalette
import app.platelog.ui.LoginScreen
import app.platelog.ui.PlateLogTheme
import app.platelog.ui.Screen
import app.platelog.ui.SettingsScreen
import app.platelog.ui.TodayScreen
import app.platelog.ui.millisUntilMidnight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Updates arrive as notifications, so ask once for the permission to show them (as the expense tracker app does).
        val prefs = getSharedPreferences("platelog", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean(ASKED_NOTIFICATIONS, false)) {
            prefs.edit().putBoolean(ASKED_NOTIFICATIONS, true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        UpdateWorker.schedule(this)
        if (savedInstanceState == null) handle(intent)
        // Pick up changes from other devices whenever the app comes back to the front.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.showToday()
            vm.sync(); vm.checkUpdate()
            // Still open at midnight: move on to the new day by ourselves.
            while (true) { delay(millisUntilMidnight()); vm.showToday() }
        } }
        setContent {
            PlateLogTheme {
                val s by vm.state.collectAsStateWithLifecycle()
                val focus = LocalFocusManager.current
                // Tapping outside a text field closes the keyboard, on every screen.
                Box(Modifier.pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }) {
                when (s.screen) {
                    Screen.Loading -> Box(Modifier.fillMaxSize().background(LocalPalette.current.bg))
                    Screen.Login -> LoginScreen(s.server, s.loginError, s.busy, vm::login)
                    Screen.Today -> TodayScreen(s, vm)
                    Screen.Settings -> SettingsScreen(s, vm)
                    Screen.History -> HistoryScreen(s, vm)
                    Screen.Add -> AddScreen(s, vm)
                    Screen.Review -> ReviewScreen(s, vm)
                    Screen.Ideas -> IdeasScreen(s, vm)
                    Screen.Contribute -> ContributeScreen(s, vm)
                }
                }
            }
        }
    }

    /** The widget's buttons open the app with an extra saying what to start (camera, scan). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val what = intent?.getStringExtra(OPEN) ?: return
        intent.removeExtra(OPEN) // not again after rotation
        vm.openFrom(what)
    }

    companion object {
        private const val ASKED_NOTIFICATIONS = "asked_notification_permission"
        const val OPEN = "open"
        val OPEN_KEY = ActionParameters.Key<String>(OPEN)
    }
}
