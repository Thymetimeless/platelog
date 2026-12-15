package app.platelog

import app.platelog.data.Disk
import app.platelog.data.Entry
import app.platelog.data.Goals
import app.platelog.data.Nutrients
import app.platelog.data.Op
import app.platelog.data.Remote
import app.platelog.data.Repo
import app.platelog.data.streak
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MemDisk : Disk {
    val files = HashMap<String, String>()
    override fun read(name: String) = files[name]
    override fun write(name: String, text: String) { files[name] = text }
}

class FakeRemote(var status: Int = 200, var serverData: JSONObject? = JSONObject()) : Remote {
    val sent = mutableListOf<Op>()
    override suspend fun send(op: Op): Int { if (status in 200..499) sent += op; return status }
    override suspend fun data() = serverData
}

class RepoTest {
    private fun entry(id: String, date: String = "2026-12-15", time: String = "12:00", kcal: Double = 100.0) =
        Entry(id, date, time, "Food $id", null, Nutrients(kcal, 1.0, 2.0, 3.0), "manual")

    @Test fun changesAreSavedLocallyAndSurviveRestart() {
        val disk = MemDisk()
        Repo(disk, FakeRemote()).apply { addEntry(entry("a")); setWater("2026-12-15", 3) }
        val again = Repo(disk, FakeRemote())
        assertEquals(listOf("a"), again.entriesOn("2026-12-15").map { it.id })
        assertEquals(3, again.water("2026-12-15"))
        assertEquals(2, again.pending())
    }

    @Test fun newerWriteToSamePathReplacesQueuedOne() = runTest {
        val remote = FakeRemote()
        val repo = Repo(MemDisk(), remote)
        repo.setWater("2026-12-15", 1)
        repo.setWater("2026-12-15", 2)
        assertEquals(1, repo.pending())
        repo.flush()
        assertEquals(0, repo.pending())
        assertEquals(2, JSONObject(remote.sent.single().body!!).getInt("2026-12-15"))
    }

    @Test fun offlineKeepsQueueAndPullDoesNotOverwrite() = runTest {
        val remote = FakeRemote(status = -1, serverData = JSONObject().put("entries", JSONArray()))
        val repo = Repo(MemDisk(), remote)
        repo.addEntry(entry("a"))
        assertFalse(repo.pull())
        assertEquals(1, repo.pending())
        assertEquals(1, repo.entries().size) // the unsent entry is still here
    }

    @Test fun rejectedChangeIsDroppedAndSignOutStops() = runTest {
        var signedOut = false
        val remote = FakeRemote(status = 400)
        val repo = Repo(MemDisk(), remote) { signedOut = true }
        repo.addEntry(entry("a"))
        repo.flush()
        assertEquals(0, repo.pending())

        remote.status = 401
        repo.addEntry(entry("b"))
        repo.flush()
        assertTrue(signedOut)
        assertEquals(1, repo.pending())
    }

    @Test fun pullReplacesLocalCopyWhenNothingPending() = runTest {
        val server = JSONObject()
            .put("entries", JSONArray().put(entry("s", time = "08:00").toJson()).put(entry("t", time = "07:00").toJson()))
            .put("kv", JSONObject().put("settings", JSONObject().put("goals", JSONObject().put("kcal", 1800))))
        val repo = Repo(MemDisk(), FakeRemote(serverData = server))
        assertTrue(repo.pull())
        assertEquals(listOf("t", "s"), repo.entriesOn("2026-12-15").map { it.id }) // sorted by time
        assertEquals(1800, repo.goals().kcal)
        assertEquals(150, repo.goals().protein)
    }

    @Test fun setGoalsKeepsOtherSettingsAndClamps() = runTest {
        val server = JSONObject().put("kv", JSONObject().put("settings", JSONObject().put("provider", "gemini")))
        val remote = FakeRemote(serverData = server)
        val repo = Repo(MemDisk(), remote)
        repo.pull()
        repo.setGoals(Goals(kcal = 9999, protein = 160))
        assertEquals(Goals(kcal = 6000, protein = 160), repo.goals())
        repo.flush()
        val sent = JSONObject(remote.sent.single().body!!)
        assertEquals("kv/settings", remote.sent.single().path)
        assertEquals("gemini", sent.getString("provider"))
        assertEquals(160, sent.getJSONObject("goals").getInt("protein"))
    }

    @Test fun favoritesWeightsAndRecentFoods() = runTest {
        val remote = FakeRemote()
        val repo = Repo(MemDisk(), remote)
        repo.addEntry(entry("a", date = "2026-12-14", kcal = 300.0))
        repo.addEntry(entry("b", date = "2026-12-15", kcal = 300.0).copy(name = "Food a")) // same food as "a", newer
        assertEquals(1, repo.recentFoods().size)
        assertEquals("2026-12-15", repo.recentFoods().single().date)

        val fav = app.platelog.data.Favorite("f1", "Rice", 150.0, Nutrients(200.0, 4.0, 44.0, 0.5), "manual")
        repo.addFavorite(fav)
        repo.addFavorite(fav.copy(id = "f2")) // same food: not added twice
        assertEquals(1, repo.favorites().size)
        assertTrue(repo.isFavorite("Rice", 200.4))
        repo.removeFavorite("Rice", 200.0)
        assertTrue(repo.favorites().isEmpty())

        repo.saveWeight("2026-12-15", 70.0)
        repo.saveWeight("2026-12-14", 70.5)
        repo.saveWeight("2026-12-15", 69.8) // same day replaces
        assertEquals(listOf(70.5, 69.8), repo.weights().map { it.kg })
        repo.flush()
        val sentWeights = remote.sent.last { it.path == "kv/weights" }
        assertEquals(2, JSONArray(sentWeights.body).length())
    }

    @Test fun deleteQueuesDelete() = runTest {
        val remote = FakeRemote()
        val repo = Repo(MemDisk(), remote)
        repo.addEntry(entry("a"))
        repo.deleteEntry("a")
        repo.flush()
        assertEquals(listOf("DELETE"), remote.sent.map { it.method })
        assertTrue(repo.entries().isEmpty())
    }
}

class ModelTest {
    @Test fun entryParsingRejectsBadDataAndKeepsShape() {
        assertNull(Entry.from(JSONObject().put("id", "x").put("date", "15/12/2026")))
        val o = JSONObject("""{"id":"x","date":"2026-12-15","time":"9:5","name":"","grams":null,
            "nutrients":{"kcal":250,"protein":10,"carbs":-3},"source":"photo","barcode":"abc"}""")
        val e = Entry.from(o)!!
        assertEquals("00:00", e.time)
        assertEquals("Food", e.name)
        assertEquals(0.0, e.nutrients.carbs, 0.0)
        assertNull(e.barcode)
        assertEquals(250.0, Entry.from(e.toJson())!!.nutrients.kcal, 0.0)
    }

    @Test fun goalsFallBackAndClamp() {
        assertEquals(Goals(), Goals.from(null))
        val g = Goals.from(JSONObject().put("goals", JSONObject().put("kcal", 100).put("water", "x")))
        assertEquals(800, g.kcal)
        assertEquals(8, g.water)
    }

    @Test fun numbersShowAsRecorded() {
        val fmt = app.platelog.ui.AppViewModel.Companion::fmt
        assertEquals("0.1", fmt(0.1))
        assertEquals("54", fmt(54.0))
        assertEquals("16.95", fmt(16.95))
        assertEquals("13.33", fmt(13.333333))
        assertEquals("1260", fmt(1260.0))
        assertEquals("0", fmt(0.0))
    }

    @Test fun streakCountsBackFromTodayOrYesterday() {
        val today = LocalDate.parse("2026-12-15")
        assertEquals(2, streak(setOf("2026-12-14", "2026-12-13", "2026-12-11"), today))
        assertEquals(3, streak(setOf("2026-12-15", "2026-12-14", "2026-12-13"), today))
        assertEquals(0, streak(setOf("2026-12-12"), today))
    }
}
