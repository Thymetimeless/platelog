package app.platelog

import app.platelog.data.OffAccount
import app.platelog.data.OffBasis
import app.platelog.data.OffClient
import app.platelog.data.OffProduct
import app.platelog.data.OffResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder

// Offline only: everything talks to a fake server on localhost, never to Open Food Facts.
class OffClientTest {
    private class Seen(val path: String, val headers: Map<String, String>, val body: ByteArray)

    private val seen = mutableListOf<Seen>()
    private var productStatus = 200
    private var productBody = """{"status_verbose":"fields saved","status":1}"""
    private var imageBody = """{"status":"status ok","imgid":1}"""

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    init {
        Thread {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { c ->
                        val input = c.getInputStream()
                        fun line(): String? {
                            val b = ByteArrayOutputStream()
                            while (true) {
                                val x = input.read()
                                if (x < 0) return null
                                if (x == '\n'.code) break
                                if (x != '\r'.code) b.write(x)
                            }
                            return b.toString(Charsets.ISO_8859_1.name())
                        }
                        val path = line()?.split(" ")?.getOrNull(1) ?: return@use
                        val headers = mutableMapOf<String, String>()
                        while (true) {
                            val l = line()
                            if (l.isNullOrEmpty()) break
                            headers[l.substringBefore(":").lowercase()] = l.substringAfter(":").trim()
                        }
                        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0)
                        synchronized(seen) { seen += Seen(path, headers, body) }
                        val (status, reply) = if (path.contains("product_jqm2")) productStatus to productBody else 200 to imageBody
                        val bytes = reply.toByteArray()
                        val head = "HTTP/1.1 $status X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        c.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
                    }
                } catch (e: IOException) { /* closed */ }
            }
        }.apply { isDaemon = true; start() }
    }
    private val client = OffClient("http://127.0.0.1:${socket.localPort}/", "9.9")
    private val account = OffAccount("testuser", "not-a-real-password")
    private val product = OffProduct(
        code = "8851959132012", name = "ขนมทดสอบ", brands = "Test Brand", quantity = "330 g", basis = OffBasis.PER_100G,
        kcal = 250.0, protein = 6.5, carbs = 40.0, fat = 8.0, sugars = 12.0, sodiumMg = 420.0,
    )
    private val jpeg = ByteArray(300) { (it % 200).toByte() }

    @After fun stop() = socket.close()

    private fun submit(p: OffProduct = product, photos: Map<String, ByteArray> = emptyMap()) =
        runBlocking { client.submit(account, p, photos) }

    private fun form(body: ByteArray): Map<String, String> = String(body, Charsets.UTF_8).split("&").associate {
        URLDecoder.decode(it.substringBefore("="), "UTF-8") to URLDecoder.decode(it.substringAfter("="), "UTF-8")
    }

    @Test fun okReplySendsTheFormWithThaiTextIntact() {
        assertEquals(OffResult.Ok, submit())
        val req = seen.single()
        assertEquals("/cgi/product_jqm2.pl", req.path)
        assertTrue(req.headers["user-agent"]!!.startsWith("Kalculator/9.9 (open-source Android app;"))
        assertTrue(req.headers["content-type"]!!.startsWith("application/x-www-form-urlencoded"))
        val f = form(req.body)
        assertEquals("ขนมทดสอบ", f["product_name"])
        assertEquals("th", f["lc"]) // a Thai name is filed as Thai, not translated
        assertEquals("th", f["lang"])
        assertEquals("en", OffClient.buildProductForm(account, product.copy(name = "Test snack"), "1").toMap()["lc"])
        assertEquals("8851959132012", f["code"])
        assertEquals("testuser", f["user_id"])
        assertEquals("not-a-real-password", f["password"])
        assertEquals("100g", f["nutrition_data_per"])
        assertEquals("250", f["nutriment_energy-kcal"])
        assertEquals("kcal", f["nutriment_energy-kcal_unit"])
        assertEquals("6.5", f["nutriment_proteins"])
        assertEquals("420", f["nutriment_sodium"])
        assertEquals("mg", f["nutriment_sodium_unit"])
        assertEquals("Kalculator", f["app_name"])
        assertFalse(f.containsKey("nutriment_fiber"))
    }

    @Test fun statusZeroIsRejectedAndLoginFailureIsClear() {
        productBody = """{"status_verbose":"Edit against edit rules","status":0}"""
        val r = submit() as OffResult.Rejected
        assertTrue(r.message.contains("Edit against edit rules"))
        productBody = """{"status_verbose":"no user credentials","status":0}"""
        val login = submit() as OffResult.Rejected
        assertEquals("Open Food Facts did not accept this username and password.", login.message)
        assertFalse(login.message.contains(account.password))
    }

    @Test fun serverErrorIsANetworkFailure() {
        productStatus = 500
        assertTrue(submit() is OffResult.Network)
        socket.close()
        assertTrue(submit() is OffResult.Network)
    }

    @Test fun echoedPasswordIsScrubbedFromMessages() {
        productBody = """{"status_verbose":"bad ${account.password} here","status":0}"""
        assertFalse((submit() as OffResult.Rejected).message.contains(account.password))
    }

    @Test fun photosAreSentAsMultipartAfterTheProduct() {
        assertEquals(OffResult.Ok, submit(photos = mapOf("front" to jpeg, "nutrition" to jpeg)))
        assertEquals(listOf("/cgi/product_jqm2.pl", "/cgi/product_image_upload.pl", "/cgi/product_image_upload.pl"), seen.map { it.path })
        val up = seen[1]
        val boundary = up.headers["content-type"]!!.substringAfter("boundary=")
        val text = String(up.body, Charsets.ISO_8859_1)
        assertTrue(text.startsWith("--$boundary\r\n"))
        assertTrue(text.endsWith("\r\n--$boundary--\r\n"))
        for (name in listOf("code", "user_id", "password", "imagefield")) assertTrue(text.contains("name=\"$name\"\r\n\r\n"))
        assertTrue(text.contains("name=\"imagefield\"\r\n\r\nfront\r\n"))
        assertTrue(text.contains("name=\"imgupload_front\"; filename=\"front.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n"))
        assertTrue(String(up.body, Charsets.ISO_8859_1).contains(String(jpeg, Charsets.ISO_8859_1)))
    }

    @Test fun failedPhotoSaysTheDataWasSaved() {
        imageBody = """{"status":"status not ok","debug":"x"}"""
        val r = submit(photos = mapOf("front" to jpeg)) as OffResult.Rejected
        assertTrue(r.message.startsWith("The product data was saved"))
        assertFalse(r.message.contains(account.password))
    }

    @Test fun invalidInputIsRefusedWithoutSending() {
        val bad = listOf(
            product.copy(code = "8851959132013"),
            product.copy(name = " "),
            product.copy(brands = ""),
            product.copy(quantity = ""),
            product.copy(basis = OffBasis.PER_SERVING),
            product.copy(kcal = -1.0),
            product.copy(fat = Double.NaN),
            product.copy(sugars = Double.POSITIVE_INFINITY),
        )
        for (p in bad) assertTrue(submit(p) is OffResult.Rejected)
        assertTrue(submit(photos = mapOf("selfie" to jpeg)) is OffResult.Rejected)
        assertTrue(seen.isEmpty())
        val serving = product.copy(basis = OffBasis.PER_SERVING, servingSize = "30 g")
        assertEquals(OffResult.Ok, submit(serving))
        assertEquals("30 g", form(seen.single().body)["serving_size"])
    }

    @Test fun parsersHandleOddReplies() {
        assertTrue(OffClient.parseReply(200, "<html>") is OffResult.Rejected)
        assertTrue(OffClient.parseReply(503, "") is OffResult.Network)
        assertEquals(OffResult.Ok, OffClient.parseImageReply(200, """{"status":"status ok"}"""))
    }
}
