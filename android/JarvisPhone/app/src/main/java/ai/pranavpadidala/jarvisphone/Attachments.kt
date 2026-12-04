package ai.pranavpadidala.jarvisphone

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** Reading, converting and exporting attachments. All work stays on the phone. */
object Attachments {
    /** Text up to this size is kept inline in the chat; longer text is stored as its own encrypted file. */
    const val INLINE_TEXT_CHARS = 20_000
    /** Per-file safety cap so a single huge file can't exhaust the phone's memory. */
    const val MAX_FILE_BYTES = 200L * 1024 * 1024

    data class Info(val name: String, val mime: String, val size: Long)

    fun info(context: Context, uri: Uri): Info {
        val resolver = context.contentResolver
        var name = "file"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val mime = resolver.getType(uri) ?: mimeFromName(name)
        return Info(name, mime, size)
    }

    fun mimeFromName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "docx" -> DOCX
        "pptx" -> PPTX
        "xlsx" -> XLSX
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic" -> "image/heic"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "csv" -> "text/csv"
        "md" -> "text/markdown"
        else -> "application/octet-stream"
    }

    fun isBinaryForModel(mime: String) =
        mime == "application/pdf" || mime.startsWith("audio/") || mime.startsWith("video/")

    fun isOfficeDocument(mime: String) = mime == DOCX || mime == PPTX || mime == XLSX

    /** Extracts readable text from Word, PowerPoint and Excel files. */
    fun extractOfficeText(bytes: ByteArray, mime: String): String {
        val entries = LinkedHashMap<String, String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                val wanted = when (mime) {
                    DOCX -> name == "word/document.xml"
                    PPTX -> name.startsWith("ppt/slides/slide") && name.endsWith(".xml")
                    else -> name == "xl/sharedStrings.xml" || (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
                }
                if (wanted) entries[name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return when (mime) {
            DOCX -> xmlText(entries["word/document.xml"].orEmpty(), "w:t", "</w:p>")
            PPTX -> entries.entries
                .sortedBy { it.key.filter(Char::isDigit).toIntOrNull() ?: 0 }
                .mapIndexed { i, (_, xml) -> "--- Slide ${i + 1} ---\n" + xmlText(xml, "a:t", "</a:p>") }
                .joinToString("\n\n")
            else -> excelText(entries)
        }.trim()
    }

    private fun xmlText(xml: String, tag: String, paragraphEnd: String): String {
        val textRegex = Regex("<$tag(?:\\s[^>]*)?>([^<]*)</$tag>")
        return xml.split(paragraphEnd).joinToString("\n") { paragraph ->
            textRegex.findAll(paragraph).joinToString("") { unescape(it.groupValues[1]) }
        }.replace(Regex("\n{3,}"), "\n\n")
    }

    private fun excelText(entries: Map<String, String>): String {
        val shared = Regex("<si>(.*?)</si>", RegexOption.DOT_MATCHES_ALL)
            .findAll(entries["xl/sharedStrings.xml"].orEmpty())
            .map { si -> Regex("<t(?:\\s[^>]*)?>([^<]*)</t>").findAll(si.groupValues[1]).joinToString("") { unescape(it.groupValues[1]) } }
            .toList()
        val cellRegex = Regex("<c\\s([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL)
        return entries.filterKeys { it.startsWith("xl/worksheets/") }.entries
            .sortedBy { it.key.filter(Char::isDigit).toIntOrNull() ?: 0 }
            .mapIndexed { i, (_, xml) ->
                val rows = Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { row ->
                    cellRegex.findAll(row.groupValues[1]).map { cell ->
                        val attrs = cell.groupValues[1]
                        val body = cell.groupValues[2]
                        val value = Regex("<v>([^<]*)</v>").find(body)?.groupValues?.get(1)
                        when {
                            attrs.contains("t=\"s\"") -> value?.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                            attrs.contains("t=\"inlineStr\"") -> Regex("<t[^>]*>([^<]*)</t>").find(body)?.groupValues?.get(1)?.let(::unescape).orEmpty()
                            else -> value?.let(::unescape).orEmpty()
                        }
                    }.joinToString("\t")
                }.filter { it.isNotBlank() }.joinToString("\n")
                "--- Sheet ${i + 1} ---\n$rows"
            }.joinToString("\n\n")
    }

    private fun unescape(s: String) = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")

    /** Decodes an image file, shrinks it to [maxSide] and returns JPEG bytes. */
    fun compressImage(context: Context, uri: Uri, maxSide: Int): ByteArray? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val scale = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
        val bitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true)
        } else decoded
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            if (bitmap !== decoded) decoded.recycle()
            bitmap.recycle()
            out.toByteArray()
        }
    }

    /** Decodes stored image bytes at roughly [targetPx] for display (keeps memory low with many images). */
    fun decodeSampled(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Image type of base64 data, from its first bytes. */
    fun imageMime(base64: String): String = when {
        base64.startsWith("iVBOR") -> "image/png"
        base64.startsWith("UklGR") -> "image/webp"
        base64.startsWith("R0lGOD") -> "image/gif"
        else -> "image/jpeg"
    }

    /** Renders PDF pages to JPEG (base64) for models that can't read PDFs directly. */
    fun renderPdfPages(context: Context, pdfBase64: String, maxPages: Int, width: Int = 1100): List<String> {
        val file = File.createTempFile("jarvis", ".pdf", context.cacheDir)
        try {
            file.writeBytes(Base64.decode(pdfBase64, Base64.NO_WRAP))
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    return (0 until minOf(renderer.pageCount, maxPages)).map { index ->
                        renderer.openPage(index).use { page ->
                            val height = (width.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val bytes = ByteArrayOutputStream().use { out ->
                                bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
                                out.toByteArray()
                            }
                            bitmap.recycle()
                            Base64.encodeToString(bytes, Base64.NO_WRAP)
                        }
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    /** Saves image bytes to Pictures/JARVIS. Returns false on Android 9 and older (use Share there). */
    fun saveToGallery(context: Context, bytes: ByteArray, mime: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val ext = if (mime == "image/png") "png" else if (mime == "image/webp") "webp" else "jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "JARVIS_${System.currentTimeMillis()}.$ext")
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/JARVIS")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } catch (ex: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }

    /** Writes an image to the share cache and returns a content:// URI other apps can read. */
    fun shareableImage(context: Context, bytes: ByteArray, mime: String): Uri {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3600_000) it.delete() }
        val ext = if (mime == "image/png") "png" else if (mime == "image/webp") "webp" else "jpg"
        val file = File(dir, "JARVIS_${System.currentTimeMillis()}.$ext")
        file.writeBytes(bytes)
        return androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }

    /**
     * Saves a file JARVIS made: images and videos to the gallery (Pictures/Movies/JARVIS),
     * everything else to Downloads/JARVIS. Returns false on Android 9 and older (use Share there).
     */
    fun saveFile(context: Context, bytes: ByteArray, name: String, mime: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val (collection, folder) = when {
            mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
            mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MUSIC
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/JARVIS")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } catch (ex: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }

    /** Writes any file to the share cache and returns a content:// URI other apps can read. */
    fun shareableFile(context: Context, bytes: ByteArray, name: String): Uri {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3600_000) it.delete() }
        val safe = name.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "JARVIS_file" }
        val file = File(dir, safe)
        file.writeBytes(bytes)
        return androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }

    const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
}
