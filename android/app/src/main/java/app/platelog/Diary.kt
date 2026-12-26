package app.platelog

import android.content.Context
import android.content.SharedPreferences
import app.platelog.data.Api
import app.platelog.data.Disk
import app.platelog.data.Repo
import java.io.File

/** App files as the diary's storage; each write goes to a temp file first so a crash never leaves half a file. */
class FileDisk(private val dir: File) : Disk {
    override fun read(name: String): String? = File(dir, name).takeIf { it.exists() }?.readText()
    override fun write(name: String, text: String) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        tmp.renameTo(File(dir, name))
    }
}

/**
 * One diary per process, shared by the screens, the widget and the background workers, so a change made in one
 * place (say +1 glass on the widget) is never overwritten by an older copy held somewhere else.
 */
object Diary {
    @Volatile private var repo: Repo? = null
    @Volatile private var api: Api? = null

    /** Called when the server says the session has ended. The screens set this while they are open. */
    @Volatile var onSignedOut: () -> Unit = {}

    fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences("platelog", Context.MODE_PRIVATE)

    fun api(context: Context): Api = api ?: synchronized(this) {
        api ?: Api(BuildConfig.SERVER_URL, prefs(context)).also {
            api = it
            // Remember a built-in address, so a later public build (which has none) keeps using it.
            if (it.server.isNotEmpty()) it.useServer(it.server)
        }
    }

    fun repo(context: Context): Repo = repo ?: synchronized(this) {
        repo ?: Repo(FileDisk(context.applicationContext.filesDir), api(context)) { onSignedOut() }.also { repo = it }
    }
}
