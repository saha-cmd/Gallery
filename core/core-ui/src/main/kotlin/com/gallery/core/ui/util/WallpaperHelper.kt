package com.gallery.core.ui.util

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class WallpaperTarget {
    HOME_SCREEN,
    LOCK_SCREEN,
    BOTH
}

object WallpaperHelper {

    suspend fun setWallpaper(
        context: Context,
        imageUri: Uri,
        target: WallpaperTarget
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val wallpaperManager = WallpaperManager.getInstance(context)
        if (!wallpaperManager.isWallpaperSupported) {
            return@withContext Result.failure(
                IllegalStateException("Wallpapers are not supported on this device")
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !wallpaperManager.isSetWallpaperAllowed) {
            return@withContext Result.failure(
                IllegalStateException("Setting wallpaper is not allowed on this device")
            )
        }

        val metrics = context.resources.displayMetrics
        val screenMaxDim = maxOf(metrics.widthPixels, metrics.heightPixels)
        val desiredMaxDim = maxOf(
            wallpaperManager.desiredMinimumWidth,
            wallpaperManager.desiredMinimumHeight
        )
        val maxDim = maxOf(screenMaxDim * 2, desiredMaxDim, 2560)

        var bitmap: Bitmap? = null
        try {
            bitmap = decodeBoundedBitmap(context, imageUri, maxDim)
                ?: return@withContext Result.failure(
                    IllegalStateException("Unable to decode image for wallpaper")
                )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val flags = when (target) {
                    WallpaperTarget.HOME_SCREEN -> WallpaperManager.FLAG_SYSTEM
                    WallpaperTarget.LOCK_SCREEN -> WallpaperManager.FLAG_LOCK
                    WallpaperTarget.BOTH -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
                }
                wallpaperManager.setBitmap(bitmap, null, true, flags)
            } else {
                wallpaperManager.setBitmap(bitmap)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            bitmap?.let {
                if (!it.isRecycled) it.recycle()
            }
        }
    }

    private fun decodeBoundedBitmap(
        context: Context,
        imageUri: Uri,
        maxDim: Int
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, imageUri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.isMutableRequired = false
                val width = info.size.width
                val height = info.size.height
                if (width > maxDim || height > maxDim) {
                    val scale = minOf(
                        maxDim.toFloat() / width.toFloat(),
                        maxDim.toFloat() / height.toFloat()
                    )
                    val targetW = (width * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (height * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(imageUri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sampleSize = 1
        while (rawW / (sampleSize * 2) >= maxDim && rawH / (sampleSize * 2) >= maxDim) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(imageUri)?.use { input ->
            BitmapFactory.decodeStream(input, null, decodeOpts)
        } ?: return null

        val orientation = readExifOrientation(context, imageUri)
        val matrix = matrixForExifOrientation(orientation)
        if (matrix.isIdentity) {
            return decoded
        }

        return try {
            val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (transformed !== decoded && !decoded.isRecycled) {
                decoded.recycle()
            }
            transformed
        } catch (_: Exception) {
            decoded
        }
    }

    private fun readExifOrientation(context: Context, imageUri: Uri): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return ExifInterface.ORIENTATION_NORMAL
        }
        return try {
            context.contentResolver.openInputStream(imageUri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun matrixForExifOrientation(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                setRotate(180f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                setRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                setRotate(-90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }

    fun createSystemWallpaperPickerIntent(
        context: Context,
        imageUri: Uri,
        mimeType: String?
    ): Intent? {
        val wallpaperManager = WallpaperManager.getInstance(context)
        try {
            val cropIntent = wallpaperManager.getCropAndSetWallpaperIntent(imageUri).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (cropIntent.resolveActivity(context.packageManager) != null) {
                return cropIntent
            }
        } catch (_: IllegalArgumentException) {
        } catch (_: SecurityException) {
        }

        val resolvedMime = mimeType?.takeIf { it.isNotBlank() } ?: "image/*"
        val attachIntent = Intent(Intent.ACTION_ATTACH_DATA).apply {
            setDataAndType(imageUri, resolvedMime)
            putExtra("mimeType", resolvedMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return if (attachIntent.resolveActivity(context.packageManager) != null) {
            Intent.createChooser(attachIntent, "Set as wallpaper").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            null
        }
    }
}
