package ai.pranavpadidala.jarvisphone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One on-device edit, understood from a chat message like "resize to 1080 wide and convert to webp". */
sealed class MediaOp {
    data class Resize(val width: Int?, val height: Int?, val percent: Int?, val longest: Int? = null) : MediaOp()
    data class Convert(val format: String) : MediaOp()
    data class Compress(val maxKb: Int?) : MediaOp()
    data class Rotate(val degrees: Int) : MediaOp()
    data class Flip(val vertical: Boolean) : MediaOp()
    data object Grayscale : MediaOp()
    data class Crop(val ratioW: Int, val ratioH: Int) : MediaOp()
    data object ToPdf : MediaOp()
    data object PdfToImages : MediaOp()
    data class Trim(val startMs: Long, val endMs: Long?) : MediaOp()
    data class VideoResize(val height: Int) : MediaOp()
    data class VideoCompress(val maxMb: Int?) : MediaOp()
    data object ExtractAudio : MediaOp()
    data object Mute : MediaOp()
}

/** What the edit produced: images (base64) and/or files. */
data class MediaResult(val images: List<String>, val files: List<OutputFile>, val summary: String)
data class OutputFile(val name: String, val mime: String, val bytes: ByteArray)

/**
 * Editing, converting and resizing done entirely on the phone (no AI and no internet):
 * images, PDFs and video. AI image edits ("make the sky purple") use the image model instead.
 */
object MediaTools {

    // ------------------------------------------------------------------ understanding requests

    /**
     * Reads on-device edit requests. Returns null when the message isn't one, so it
     * goes to the AI as normal. Only kinds of files actually present are considered.
     */
    fun parse(prompt: String, hasImages: Boolean, hasPdf: Boolean, hasVideo: Boolean, hasText: Boolean): List<MediaOp>? {
        val p = prompt.lowercase().trim()
        if (p.isEmpty() || p.length > 300) return null
        val ops = ArrayList<MediaOp>()

        if (hasVideo) {
            trimOf(p)?.let { ops += it }
            if (Regex("\\b(extract|get|save|only)\\b.*\\baudio\\b|\\b(to|into|as) (mp3|m4a|audio)\\b|\\baudio only\\b").containsMatchIn(p)) ops += MediaOp.ExtractAudio
            if (Regex("\\b(mute|remove (the )?(sound|audio)|no sound|without (sound|audio))\\b").containsMatchIn(p)) ops += MediaOp.Mute
            Regex("\\b(2160|1440|1080|720|480|360|240)p\\b").find(p)?.let { ops += MediaOp.VideoResize(it.groupValues[1].toInt()) }
            if (Regex("\\b(to|into|as)\\s+mp4\\b").containsMatchIn(p)) ops += MediaOp.Convert("mp4")
            if (Regex("\\b(compress|smaller|shrink|reduce)\\b").containsMatchIn(p)) {
                ops += MediaOp.VideoCompress(Regex("(\\d+)\\s*mb").find(p)?.groupValues?.get(1)?.toIntOrNull())
            }
            return ops.takeIf { it.isNotEmpty() }
        }

        if (hasPdf && Regex("\\b(to|into|as)\\s+(images?|jpe?g|png|pictures?|photos?)\\b").containsMatchIn(p)) return listOf(MediaOp.PdfToImages)
        if ((hasImages || hasText) && Regex("\\b(to|into|as|make (a|it a)|create a|combine.*into( a)?)\\s+pdf\\b|\\bpdf\\b.*\\b(from|of) (these|this|the)\\b").containsMatchIn(p)) {
            return listOf(MediaOp.ToPdf)
        }
        if (!hasImages) return null

        val size = Regex("(\\d{2,5})\\s*[x×*]\\s*(\\d{2,5})").find(p)
        val percent = Regex("(\\d{1,3})\\s*%").find(p)
        val wide = Regex("(\\d{2,5})\\s*(px|pixels)?\\s*(wide|width|w\\b)|width\\s*(of|to|=)?\\s*(\\d{2,5})").find(p)
        val tall = Regex("(\\d{2,5})\\s*(px|pixels)?\\s*(tall|high|height|h\\b)|height\\s*(of|to|=)?\\s*(\\d{2,5})").find(p)
        val resizeWord = Regex("\\b(resize|rescale|scale|downscale|upscale|change (the )?size|dimensions?)\\b").containsMatchIn(p)
        val plain = Regex("\\b(?:to|at)\\s+(\\d{3,5})\\s*(?:px|pixels|p)?\\b(?!\\s*(?:kb|mb|%|x|×))").find(p)
        when {
            size != null -> ops += MediaOp.Resize(size.groupValues[1].toInt(), size.groupValues[2].toInt(), null)
            percent != null && resizeWord -> ops += MediaOp.Resize(null, null, percent.groupValues[1].toInt())
            wide != null || tall != null -> ops += MediaOp.Resize(
                wide?.let { (it.groupValues[1].ifEmpty { it.groupValues[5] }).toIntOrNull() },
                tall?.let { (it.groupValues[1].ifEmpty { it.groupValues[5] }).toIntOrNull() },
                null
            )
            plain != null && resizeWord -> ops += MediaOp.Resize(null, null, null, plain.groupValues[1].toInt())
            Regex("\\b(half|50 percent) (the )?size\\b").containsMatchIn(p) -> ops += MediaOp.Resize(null, null, 50)
        }
        Regex("\\b(square|1:1|16:9|9:16|4:3|3:4|4:5|3:2|2:3)\\b").find(p)?.takeIf { Regex("\\bcrop").containsMatchIn(p) }?.let {
            val ratio = if (it.value == "square") "1:1" else it.value
            val (w, h) = ratio.split(':').map(String::toInt)
            ops += MediaOp.Crop(w, h)
        }
        if (Regex("\\brotate").containsMatchIn(p)) {
            ops += MediaOp.Rotate(
                when {
                    p.contains("180") || p.contains("upside") -> 180
                    p.contains("left") || p.contains("anticlockwise") || p.contains("counterclockwise") || p.contains("270") -> 270
                    else -> 90
                }
            )
        }
        if (Regex("\\b(flip|mirror)").containsMatchIn(p)) ops += MediaOp.Flip(p.contains("vertical") || p.contains("upside"))
        if (Regex("\\b(black and white|black & white|grayscale|greyscale|b&w|monochrome)\\b").containsMatchIn(p)) ops += MediaOp.Grayscale
        if (Regex("\\b(compress|smaller file|reduce (the )?(file )?size|under \\d+\\s*kb|less than \\d+\\s*kb|for whatsapp)\\b").containsMatchIn(p)) {
            ops += MediaOp.Compress(Regex("(\\d+)\\s*kb").find(p)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("(\\d+)\\s*mb").find(p)?.groupValues?.get(1)?.toIntOrNull()?.times(1024))
        }
        Regex("\\b(to|into|as|in)\\s+(jpe?g|png|webp)\\b").find(p)?.let { ops += MediaOp.Convert(it.groupValues[2].replace("jpeg", "jpg")) }
        return ops.takeIf { it.isNotEmpty() }
    }

    private fun trimOf(p: String): MediaOp.Trim? {
        if (!Regex("\\b(trim|cut|clip|shorten|keep)\\b").containsMatchIn(p)) return null
        val time = "(\\d{1,2}:\\d{2}(?::\\d{2})?|\\d+(?:\\.\\d+)?\\s*(?:s|sec|secs|seconds)?)"
        Regex("from\\s+$time\\s+(?:to|-|until)\\s+$time").find(p)?.let {
            return MediaOp.Trim(ms(it.groupValues[1]), ms(it.groupValues[2]))
        }
        Regex("\\bfirst\\s+$time").find(p)?.let { return MediaOp.Trim(0, ms(it.groupValues[1])) }
        Regex("\\b(?:from|after|start at)\\s+$time").find(p)?.let { return MediaOp.Trim(ms(it.groupValues[1]), null) }
        return null
    }

    private fun ms(value: String): Long {
        val v = value.replace(Regex("[a-z\\s]"), "")
        if (v.contains(':')) {
            val parts = v.split(':').map { it.toLong() }
            return (parts.fold(0L) { acc, n -> acc * 60 + n }) * 1000
        }
        return ((v.toDoubleOrNull() ?: 0.0) * 1000).toLong()
    }

    fun describe(ops: List<MediaOp>): String = ops.joinToString(", ") { op ->
        when (op) {
            is MediaOp.Resize -> when {
                op.percent != null -> "resize to ${op.percent}%"
                op.longest != null -> "resize to ${op.longest}px (longest side)"
                op.width != null && op.height != null -> "resize to ${op.width}×${op.height}"
                op.width != null -> "resize to ${op.width}px wide"
                else -> "resize to ${op.height}px tall"
            }
            is MediaOp.Convert -> "convert to ${op.format.uppercase()}"
            is MediaOp.Compress -> if (op.maxKb != null) "compress under ${op.maxKb} KB" else "compress"
            is MediaOp.Rotate -> "rotate ${op.degrees}°"
            is MediaOp.Flip -> if (op.vertical) "flip vertically" else "flip horizontally"
            MediaOp.Grayscale -> "black and white"
            is MediaOp.Crop -> "crop to ${op.ratioW}:${op.ratioH}"
            MediaOp.ToPdf -> "make a PDF"
            MediaOp.PdfToImages -> "PDF pages to images"
            is MediaOp.Trim -> "trim"
            is MediaOp.VideoResize -> "resize video to ${op.height}p"
            is MediaOp.VideoCompress -> if (op.maxMb != null) "compress under ${op.maxMb} MB" else "compress video"
            MediaOp.ExtractAudio -> "extract audio"
            MediaOp.Mute -> "remove sound"
        }
    }

    // ------------------------------------------------------------------ images

    /** Applies image edits; returns base64 of the encoded result. */
    fun editImage(sourceBase64: String, ops: List<MediaOp>): Pair<String, String> {
        val bytes = Base64.decode(sourceBase64, Base64.NO_WRAP)
        var bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("Couldn't read the image.")
        val sourceMime = Attachments.imageMime(sourceBase64)
        var format = when (sourceMime) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
        var maxKb: Int? = null
        var compress = false
        for (op in ops) {
            bitmap = when (op) {
                is MediaOp.Resize -> {
                    val (w, h) = when {
                        op.percent != null -> (bitmap.width * op.percent / 100) to (bitmap.height * op.percent / 100)
                        op.longest != null -> {
                            val scale = op.longest.toFloat() / maxOf(bitmap.width, bitmap.height)
                            (bitmap.width * scale).toInt().coerceAtLeast(1) to (bitmap.height * scale).toInt().coerceAtLeast(1)
                        }
                        op.width != null && op.height != null -> op.width to op.height
                        op.width != null -> op.width to (bitmap.height.toLong() * op.width / bitmap.width).toInt()
                        else -> (bitmap.width.toLong() * op.height!! / bitmap.height).toInt() to op.height
                    }
                    if (w !in 1..8000 || h !in 1..8000) throw IOException("The largest supported size is 8000 pixels per side.")
                    Bitmap.createScaledBitmap(bitmap, w, h, true)
                }
                is MediaOp.Crop -> {
                    val target = op.ratioW.toFloat() / op.ratioH
                    var cw = bitmap.width
                    var ch = (cw / target).toInt()
                    if (ch > bitmap.height) { ch = bitmap.height; cw = (ch * target).toInt() }
                    Bitmap.createBitmap(bitmap, (bitmap.width - cw) / 2, (bitmap.height - ch) / 2, cw, ch)
                }
                is MediaOp.Rotate -> Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(op.degrees.toFloat()) }, true)
                is MediaOp.Flip -> Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                    Matrix().apply { if (op.vertical) preScale(1f, -1f) else preScale(-1f, 1f) }, true)
                MediaOp.Grayscale -> Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also { out ->
                    Canvas(out).drawBitmap(bitmap, 0f, 0f, Paint().apply {
                        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                    })
                }
                is MediaOp.Convert -> { format = op.format; bitmap }
                is MediaOp.Compress -> { compress = true; maxKb = op.maxKb; if (format == "png") format = "jpg"; bitmap }
                else -> bitmap
            }
        }
        val out = encode(bitmap, format, if (compress) 75 else 92, maxKb)
        return Base64.encodeToString(out, Base64.NO_WRAP) to format
    }

    private fun encode(source: Bitmap, format: String, quality: Int, maxKb: Int?): ByteArray {
        var bitmap = if (format == "jpg") flatten(source) else source
        fun once(q: Int): ByteArray = ByteArrayOutputStream().use { out ->
            val compressFormat = when (format) {
                "png" -> Bitmap.CompressFormat.PNG
                "webp" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.JPEG
            }
            bitmap.compress(compressFormat, q, out)
            out.toByteArray()
        }
        if (maxKb == null) return once(quality)
        val target = maxKb * 1024L
        repeat(10) {
            for (q in intArrayOf(90, 80, 70, 60, 50, 40, 30)) {
                val data = once(q)
                if (data.size <= target) return data
            }
            bitmap = Bitmap.createScaledBitmap(bitmap, (bitmap.width * 4 / 5).coerceAtLeast(1), (bitmap.height * 4 / 5).coerceAtLeast(1), true)
        }
        throw IOException("Couldn't get the image under $maxKb KB.")
    }

    /** JPEG has no transparency: put the image on white. */
    private fun flatten(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        return Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also { out ->
            Canvas(out).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
        }
    }

    // ------------------------------------------------------------------ PDFs

    fun imagesToPdf(imagesBase64: List<String>): ByteArray {
        val document = PdfDocument()
        try {
            imagesBase64.forEachIndexed { index, b64 ->
                val bytes = Base64.decode(b64, Base64.NO_WRAP)
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@forEachIndexed
                val width = 595
                val height = (595f * bitmap.height / bitmap.width).toInt().coerceAtLeast(1)
                val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                page.canvas.drawBitmap(bitmap, null, android.graphics.Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
                document.finishPage(page)
            }
            return ByteArrayOutputStream().use { out -> document.writeTo(out); out.toByteArray() }
        } finally {
            document.close()
        }
    }

    fun textToPdf(title: String, text: String): ByteArray {
        val document = PdfDocument()
        try {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = Color.BLACK }
            val margin = 48
            val width = 595 - 2 * margin
            val pageHeight = 842 - 2 * margin
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(2f, 1f)
                .build()
            var line = 0
            var pageNumber = 1
            while (line < layout.lineCount || pageNumber == 1) {
                val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, pageNumber).create())
                val top = layout.getLineTop(line.coerceAtMost(layout.lineCount - 1).coerceAtLeast(0))
                var last = line
                while (last < layout.lineCount && layout.getLineBottom(last) - top <= pageHeight) last++
                page.canvas.save()
                page.canvas.translate(margin.toFloat(), (margin - top).toFloat())
                page.canvas.clipRect(0, top, width, top + pageHeight)
                layout.draw(page.canvas)
                page.canvas.restore()
                document.finishPage(page)
                if (last == line) break
                line = last
                pageNumber++
            }
            return ByteArrayOutputStream().use { out -> document.writeTo(out); out.toByteArray() }
        } finally {
            document.close()
        }
    }

    // ------------------------------------------------------------------ video (Media3 Transformer, on the phone's hardware encoder)

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    suspend fun editVideo(context: Context, input: File, ops: List<MediaOp>): OutputFile {
        val trim = ops.filterIsInstance<MediaOp.Trim>().firstOrNull()
        val audioOnly = MediaOp.ExtractAudio in ops
        val mute = MediaOp.Mute in ops
        val compress = ops.filterIsInstance<MediaOp.VideoCompress>().firstOrNull()
        var height = ops.filterIsInstance<MediaOp.VideoResize>().firstOrNull()?.height

        val (durationMs, sourceHeight) = MediaMetadataRetriever().run {
            try {
                setDataSource(input.absolutePath)
                val duration = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val w = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                duration to minOf(w, h).takeIf { it > 0 }
            } finally {
                release()
            }
        }
        var bitrate: Int? = null
        if (compress != null && !audioOnly) {
            if (height == null && (sourceHeight ?: 0) > 720) height = 720
            val clipped = (trim?.let { (it.endMs ?: durationMs) - it.startMs } ?: durationMs).coerceAtLeast(1000)
            bitrate = if (compress.maxMb != null) {
                ((compress.maxMb * 8L * 1024 * 1024 * 1000 / clipped) * 0.9 - 128_000).toInt().coerceAtLeast(200_000)
            } else 2_500_000
        }

        val output = File(context.cacheDir, "jarvis_${System.currentTimeMillis()}." + if (audioOnly) "m4a" else "mp4")
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val item = MediaItem.Builder().setUri(Uri.fromFile(input)).apply {
                    if (trim != null) {
                        setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(trim.startMs)
                                .apply { trim.endMs?.let { setEndPositionMs(it) } }
                                .build()
                        )
                    }
                }.build()
                val effects = if (height != null && !audioOnly) Effects(emptyList(), listOf(Presentation.createForHeight(height))) else Effects.EMPTY
                val edited = EditedMediaItem.Builder(item)
                    .setRemoveAudio(mute)
                    .setRemoveVideo(audioOnly)
                    .setEffects(effects)
                    .build()
                val builder = Transformer.Builder(context)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (continuation.isActive) continuation.resume(Unit)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (continuation.isActive) continuation.resumeWithException(IOException("Video edit failed: " + (exportException.message ?: "unknown error"), exportException))
                        }
                    })
                if (!audioOnly) builder.setVideoMimeType(MimeTypes.VIDEO_H264)
                if (bitrate != null) {
                    builder.setEncoderFactory(
                        DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                            .build()
                    )
                }
                val transformer = builder.build()
                transformer.start(edited, output.absolutePath)
                continuation.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
            }
        }
        try {
            val name = "JARVIS_${System.currentTimeMillis()}." + output.extension
            return OutputFile(name, if (audioOnly) "audio/mp4" else "video/mp4", output.readBytes())
        } finally {
            output.delete()
        }
    }
}
