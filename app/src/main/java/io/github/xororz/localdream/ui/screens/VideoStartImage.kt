package io.github.xororz.localdream.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Rect as AndroidRect
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.scale
import io.github.xororz.localdream.R
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The picture an image-to-video run starts from. The user chooses it and picks the part to use; it then
 * follows every change of the video size, so that it is never dropped without the user noticing.
 */
internal class VideoStartImage(private val context: Context, private val scope: CoroutineScope) {
    /** The first frame as it is sent, or null while none is chosen. */
    var frame by mutableStateOf<Bitmap?>(null)
        private set

    /** The upright copy to open the crop screen with, or null while that is closed. */
    var cropSource by mutableStateOf<Uri?>(null)
        private set

    var working by mutableStateOf(false)
        private set

    /** Counts what the user picked, so that the same part of another picture counts as new. */
    var picks by mutableIntStateOf(0)
        private set

    // In pixels of the upright copy.
    private var crop: IntRect? = null

    // The size of the file the generation service reads, or null while that is not up to date.
    private var written by mutableStateOf<IntSize?>(null)

    // One at a time: a cancelled fit() still finishes its file, and must not do so after the next one.
    private val files = Mutex()

    private val sourceFile = File(context.cacheDir, "video_start_image.jpg")
    private val pickedFile = File(context.cacheDir, "video_start_image_new.jpg")

    /** A picture is chosen. Its [frame] may still be on the way. */
    var isChosen by mutableStateOf(false)
        private set

    fun isReady(width: Int, height: Int) = !working && written == IntSize(width, height)

    fun pick(uri: Uri) {
        scope.launch {
            files.withLock {
                working = true
                try {
                    withContext(Dispatchers.IO) {
                        val upright = decodeUpright(uri)
                        pickedFile.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 98, it) }
                    }
                    cropSource = Uri.fromFile(pickedFile)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportFailure(e)
                } finally {
                    working = false
                }
            }
        }
    }

    /** Leaves the picture chosen before, if any, as it was. */
    fun cancelCrop() {
        cropSource = null
    }

    fun finishCrop(rect: AndroidRect) {
        cropSource = null
        if (!pickedFile.renameTo(sourceFile)) {
            reportFailure(null)
            return
        }
        frame = null
        written = null
        crop = IntRect(rect.left, rect.top, rect.right, rect.bottom)
        isChosen = true
        picks++
    }

    fun remove() {
        frame = null
        written = null
        crop = null
        isChosen = false
        sourceFile.delete()
    }

    /** Cuts the first frame for a width x height video and writes it where the generation service reads it. */
    suspend fun fit(width: Int, height: Int) = files.withLock<Unit> {
        val picked = crop ?: return@withLock
        working = true
        written = null
        try {
            frame = withContext(Dispatchers.IO) {
                val source = BitmapFactory.decodeFile(sourceFile.path) ?: error("Cannot read the image")
                val rect = fitCrop(picked, source.width, source.height, width, height)
                val part = Bitmap.createBitmap(source, rect.left, rect.top, rect.width, rect.height)
                val result = scaleSmoothly(part, width, height)
                File(context.filesDir, "tmp.txt").writeText(bitmapToBase64Png(result))
                result
            }
            written = IntSize(width, height)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            remove()
            reportFailure(e)
        } finally {
            working = false
        }
    }

    private fun decodeUpright(uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val longSide = maxOf(info.size.width, info.size.height)
            if (longSide > MAX_SIDE) {
                val s = MAX_SIDE.toFloat() / longSide
                decoder.setTargetSize(
                    (info.size.width * s).roundToInt().coerceAtLeast(1),
                    (info.size.height * s).roundToInt().coerceAtLeast(1),
                )
            }
        }
    }

    private fun reportFailure(e: Exception?) {
        Log.e("VideoStartImage", "cannot use the image", e)
        Toast.makeText(context, R.string.image_load_failed, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val MAX_SIDE = 4096

        // One bilinear step of more than a half skips pixels, and fine detail starts to flicker in the video.
        private fun scaleSmoothly(bitmap: Bitmap, width: Int, height: Int): Bitmap {
            var result = bitmap
            while (result.width >= width * 2 && result.height >= height * 2) {
                result = result.scale(result.width / 2, result.height / 2)
            }
            return if (result.width == width && result.height == height) result else result.scale(width, height)
        }
    }
}

/**
 * The part of a sourceWidth x sourceHeight picture to show in a width x height video: the picked one, or for
 * another shape one of the same area around the same centre, as far as the picture reaches.
 */
internal fun fitCrop(picked: IntRect, sourceWidth: Int, sourceHeight: Int, width: Int, height: Int): IntRect {
    val ratio = width.toDouble() / height
    val area = picked.width.coerceAtLeast(1).toDouble() * picked.height.coerceAtLeast(1)
    val w = minOf(sqrt(area * ratio), sourceWidth.toDouble(), sourceHeight * ratio)
    val cropWidth = w.roundToInt().coerceIn(1, sourceWidth)
    val cropHeight = (w / ratio).roundToInt().coerceIn(1, sourceHeight)
    val left = ((picked.left + picked.right - cropWidth) / 2).coerceIn(0, sourceWidth - cropWidth)
    val top = ((picked.top + picked.bottom - cropHeight) / 2).coerceIn(0, sourceHeight - cropHeight)
    return IntRect(left, top, left + cropWidth, top + cropHeight)
}

/** Remembers the picture of this screen and keeps it in step with the size of the video. */
@Composable
internal fun rememberVideoStartImage(width: Int, height: Int): VideoStartImage {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val image = remember { VideoStartImage(context, scope) }
    LaunchedEffect(image.picks, width, height) {
        if (image.isReady(width, height)) return@LaunchedEffect
        // The sliders report every step on the way.
        if (image.frame != null) delay(250)
        image.fit(width, height)
    }
    return image
}
