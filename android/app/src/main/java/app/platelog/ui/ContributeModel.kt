package app.platelog.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * State of the "Add to Open Food Facts" screen. It lives in the ViewModel (not in the screen) so rotation, or the camera app
 * taking over, does not lose what was typed. Compose snapshot state, so a text field sees its own edit at once.
 */
class ContributeModel {
    var code by mutableStateOf<String?>(null)
    var form by mutableStateOf(ContributeForm())
    val photos = mutableStateMapOf<String, Photo>()
    var sent by mutableStateOf(false)
    var working by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var loginProblem by mutableStateOf(false) // the last refusal was about the OFF login
    var loginUser by mutableStateOf("")
    var loginPassword by mutableStateOf("") // memory only until saved by OffAccountStore
    var loginError by mutableStateOf<String?>(null)

    fun reset(newCode: String?) {
        code = newCode; form = ContributeForm(); photos.clear(); sent = false; working = null; error = null; loginProblem = false
    }
}
