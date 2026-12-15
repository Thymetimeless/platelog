package app.platelog.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Where the local copy lives (app files in the app, memory in tests). */
interface Disk {
    fun read(name: String): String?
    fun write(name: String, text: String)
}

/** One change for the server, the same operations the web app sends (src/sync.ts). */
data class Op(val method: String, val path: String, val body: String?) {
    fun toJson(): JSONObject = JSONObject().put("method", method).put("path", path).put("body", body ?: JSONObject.NULL)

    companion object {
        fun from(o: JSONObject) = Op(o.getString("method"), o.getString("path"), if (o.isNull("body")) null else o.getString("body"))
    }
}

/** The server side of sync. [send] returns the HTTP status, or -1 when the server cannot be reached. */
interface Remote {
    suspend fun send(op: Op): Int
    suspend fun data(): JSONObject?
}

/**
 * The diary on this phone: a local copy that works offline, plus a queue of changes for the server.
 * Rules match the web app: entries sync one by one, other documents (water, weights, settings...) as a whole,
 * a newer unsent write to the same path replaces the older one, and the server's copy never overwrites
 * changes it has not received yet.
 */
class Repo(private val disk: Disk, private val remote: Remote, private val onSignedOut: () -> Unit = {}) {
    private val lock = Any()
    private val flushing = Mutex()

    private var entries: MutableList<JSONObject>
    private var kv: JSONObject

    init {
        val saved = disk.read(DATA)?.let { runCatching { JSONObject(it) }.getOrNull() }
        entries = saved?.optJSONArray("entries").objects().toMutableList()
        kv = saved?.optJSONObject("kv") ?: JSONObject()
    }

    // ---------- reading ----------
    fun entries(): List<Entry> = synchronized(lock) { entries.mapNotNull(Entry::from) }
    fun entriesOn(date: String) = entries().filter { it.date == date }.sortedBy { it.time }
    fun loggedDates(): Set<String> = entries().mapTo(HashSet()) { it.date }
    fun settings(): JSONObject? = synchronized(lock) { kv.optJSONObject("settings") }
    fun goals() = Goals.from(settings())
    fun water(date: String): Int = synchronized(lock) { kv.optJSONObject("water")?.optInt(date, 0) ?: 0 }
    fun pending(): Int = synchronized(lock) { queue().size }

    // ---------- changes (saved locally first, then queued) ----------
    fun addEntry(e: Entry) {
        synchronized(lock) { entries.add(e.toJson()); save() }
        queue(Op("PUT", "entries/${e.id}", e.toJson().toString()))
    }

    fun updateEntry(e: Entry) {
        synchronized(lock) {
            val i = entries.indexOfFirst { it.optString("id") == e.id }
            if (i >= 0) entries[i] = e.toJson() else entries.add(e.toJson())
            save()
        }
        queue(Op("PUT", "entries/${e.id}", e.toJson().toString()))
    }

    fun deleteEntry(id: String) {
        synchronized(lock) { entries.removeAll { it.optString("id") == id }; save() }
        queue(Op("DELETE", "entries/$id", null))
    }

    fun setWater(date: String, glasses: Int) {
        val doc = synchronized(lock) {
            val w = kv.optJSONObject("water") ?: JSONObject()
            w.put(date, glasses.coerceIn(0, 50))
            kv.put("water", w)
            save()
            w.toString()
        }
        queue(Op("PUT", "kv/water", doc))
    }

    // ---------- favorites, recent foods and weight (same documents as the web app) ----------
    fun favorites(): List<Favorite> = synchronized(lock) { kv.optJSONArray("favorites").objects().mapNotNull(Favorite::from) }

    /** Foods logged before, newest first, one per name and calories (the web app's sameFood rule). */
    fun recentFoods(limit: Int = 30): List<Entry> =
        entries().sortedWith(compareByDescending<Entry> { it.date }.thenByDescending { it.time })
            .distinctBy { it.name to Math.round(it.nutrients.kcal) }.take(limit)

    fun isFavorite(name: String, kcal: Double) = favorites().any { it.name == name && Math.round(it.nutrients.kcal) == Math.round(kcal) }

    fun addFavorite(f: Favorite) {
        if (isFavorite(f.name, f.nutrients.kcal)) return
        putList("favorites", listOf(f.toJson()) + favorites().map { it.toJson() })
    }

    fun removeFavorite(name: String, kcal: Double) =
        putList("favorites", favorites().filterNot { it.name == name && Math.round(it.nutrients.kcal) == Math.round(kcal) }.map { it.toJson() })

    fun weights(): List<Weight> = synchronized(lock) { kv.optJSONArray("weights").objects().mapNotNull(Weight::from).sortedBy { it.date } }

    /** One record per day: saving again on the same day replaces it. */
    fun saveWeight(date: String, kg: Double) =
        putList("weights", (weights().filter { it.date != date } + Weight(date, kg)).sortedBy { it.date }.map { it.toJson() })

    fun deleteWeight(date: String) = putList("weights", weights().filter { it.date != date }.map { it.toJson() })

    private fun putList(key: String, items: List<JSONObject>) {
        val doc = synchronized(lock) {
            val arr = JSONArray(items)
            kv.put(key, arr)
            save()
            arr.toString()
        }
        queue(Op("PUT", "kv/$key", doc))
    }

    /** Saves goals inside the shared settings document, keeping the web app's other settings as they are. */
    fun setGoals(g: Goals) {
        val doc = synchronized(lock) {
            val s = kv.optJSONObject("settings") ?: JSONObject()
            s.put("goals", Goals.from(JSONObject().put("goals", g.toJson())).toJson()) // clamped to the valid ranges
            kv.put("settings", s)
            save()
            s.toString()
        }
        queue(Op("PUT", "kv/settings", doc))
    }

    // ---------- sync ----------
    private fun queue(): MutableList<Op> =
        disk.read(QUEUE)?.let { runCatching { JSONArray(it) }.getOrNull() }.objects().map(Op::from).toMutableList()

    private fun saveQueue(q: List<Op>) = disk.write(QUEUE, JSONArray(q.map { it.toJson() }).toString())

    private fun queue(op: Op) = synchronized(lock) { saveQueue(queue().filter { it.path != op.path } + op) }

    /** Sends queued changes in order; stops at the first failure and keeps the rest. */
    suspend fun flush() = flushing.withLock {
        while (true) {
            val op = synchronized(lock) { queue().firstOrNull() } ?: return@withLock
            val status = remote.send(op)
            when {
                status == 401 -> { onSignedOut(); return@withLock }
                status < 0 || status >= 500 -> return@withLock // offline or server trouble: retry later
                // 2xx done; 4xx the server will never accept it, so drop it instead of blocking the queue.
                else -> synchronized(lock) {
                    val q = queue()
                    if (q.firstOrNull() == op) saveQueue(q.drop(1)) // a newer write may have replaced it meanwhile
                }
            }
        }
    }

    /** Loads the account's diary from the server. False when offline or while local changes are still unsent. */
    suspend fun pull(): Boolean {
        flush()
        if (pending() > 0) return false
        val data = remote.data() ?: return false
        synchronized(lock) {
            if (queue().isNotEmpty()) return false // the user changed something while we were waiting
            entries = data.optJSONArray("entries").objects().toMutableList()
            kv = data.optJSONObject("kv") ?: JSONObject()
            save()
        }
        return true
    }

    /** Removes this phone's copy (sign out). */
    fun clear() = synchronized(lock) {
        entries = mutableListOf(); kv = JSONObject(); save(); saveQueue(emptyList())
    }

    private fun save() = disk.write(DATA, JSONObject().put("entries", JSONArray(entries)).put("kv", kv).toString())

    companion object {
        const val DATA = "diary.json"
        const val QUEUE = "queue.json"
    }
}

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
