package app.platelog

import app.platelog.update.DownloadResult
import app.platelog.update.UpdateCheck
import app.platelog.update.UpdateClient
import app.platelog.update.UpdateInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.security.MessageDigest

class UpdateTest {
    private val apk = ByteArray(5000) { (it % 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private var latest = """{"version_code":5,"version_name":"0.5","size":${apk.size},"sha256":"$sha","notes":"New"}"""
    private var latestStatus = 200
    private var body = apk

    // A tiny HTTP server on a plain socket (the JDK's own server is not visible to Android unit tests).
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    init {
        Thread {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { c ->
                        val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val path = input.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                        while (!input.readLine().isNullOrEmpty()) { /* skip headers */ }
                        val (status, bytes) = if (path.endsWith("latest")) latestStatus to latest.toByteArray() else 200 to body
                        val head = "HTTP/1.1 $status X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        c.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
                    }
                } catch (e: IOException) { /* closed */ }
            }
        }.apply { isDaemon = true; start() }
    }
    private val client = UpdateClient { path ->
        URL("http://127.0.0.1:${socket.localPort}/api/$path").openConnection() as HttpURLConnection
    }

    @After fun stop() = socket.close()

    @Test fun offersOnlyNewerVersions() {
        assertTrue(client.check(4) is UpdateCheck.Available)
        assertEquals(UpdateCheck.UpToDate, client.check(5))
        latestStatus = 404
        assertEquals(UpdateCheck.UpToDate, client.check(1))
        latestStatus = 401
        assertEquals(UpdateCheck.AuthFailed, client.check(1))
        assertEquals(UpdateCheck.AuthFailed, UpdateClient { null }.check(1))
    }

    @Test fun rejectsImplausibleAnswers() {
        assertNull(UpdateInfo.parse("""{"version_code":5,"version_name":"0.5","size":10,"sha256":"xyz"}"""))
        latest = "not json"
        assertTrue(client.check(1) is UpdateCheck.Failed)
    }

    @Test fun downloadChecksSizeAndHash() {
        val info = (client.check(1) as UpdateCheck.Available).info
        val dest = File.createTempFile("update", ".apk").apply { delete() }
        val ok = client.download(info, dest)
        assertTrue(ok is DownloadResult.Ok)
        assertTrue(dest.readBytes().contentEquals(apk))

        body = apk.copyOf().also { it[0] = 99 } // same size, tampered
        assertTrue(client.download(info, dest) is DownloadResult.Failed)
        body = apk.copyOf(100) // cut short
        assertTrue(client.download(info, dest) is DownloadResult.Failed)
        assertFalse(File(dest.path + ".part").exists())
        dest.delete()
    }
}
