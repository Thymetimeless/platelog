package app.platelog.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

object Photos {
    private const val MAX_SIDE = 1280 // enough detail for the AI, small enough to upload quickly

    /** Decodes, turns upright (ImageDecoder applies EXIF rotation) and shrinks a photo, then encodes it as JPEG. */
    fun load(context: Context, uri: Uri): Photo {
        val bitmap = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val s = MAX_SIDE.toDouble() / max(info.size.width, info.size.height)
                if (s < 1) decoder.setTargetSize((info.size.width * s).toInt(), (info.size.height * s).toInt())
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            // shortcut: no EXIF rotation before Android 9; the AI reads sideways photos fine.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
            val full = context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                ?: error("unreadable image")
            val s = MAX_SIDE.toDouble() / max(full.width, full.height)
            if (s < 1) Bitmap.createScaledBitmap(full, (full.width * s).toInt(), (full.height * s).toInt(), true) else full
        }
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        val ps = 320.0 / max(bitmap.width, bitmap.height)
        val preview = if (ps < 1) Bitmap.createScaledBitmap(bitmap, (bitmap.width * ps).toInt(), (bitmap.height * ps).toInt(), true) else bitmap
        return Photo(Base64.encodeToString(jpeg, Base64.NO_WRAP), preview)
    }

    /** A private file the camera app writes the photo to. */
    fun newCameraUri(context: Context): Uri {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // only the latest shot is needed
        val file = File(dir, "meal-${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }
}
