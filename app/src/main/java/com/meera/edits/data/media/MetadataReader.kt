package com.meera.edits.data.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.meera.edits.domain.model.SourceVideo
import com.meera.edits.domain.model.orientationOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/** metadata.js discoverVideos for one Uri: duration, rotation-applied size, recorded time (metadata, then file-name, then file time). */
@Singleton
class MetadataReader @Inject constructor(@ApplicationContext private val context: Context) {

    data class Picked(val uri: Uri, val name: String, val size: Long, val lastModified: Long)

    /** Videos inside a SAF tree, recursively, by MIME type or extension. */
    fun listTree(tree: Uri): List<Picked> {
        val root = DocumentFile.fromTreeUri(context, tree) ?: return emptyList()
        val out = ArrayList<Picked>()
        fun walk(dir: DocumentFile, depth: Int) {
            if (depth > 6) return
            for (f in dir.listFiles()) {
                if (f.isDirectory) walk(f, depth + 1)
                else if (isVideo(f.type, f.name)) out += Picked(f.uri, f.name ?: "video", f.length(), f.lastModified())
            }
        }
        walk(root, 0)
        return out
    }

    fun describe(uri: Uri): Picked {
        val doc = DocumentFile.fromSingleUri(context, uri)
        return Picked(uri, doc?.name ?: uri.lastPathSegment ?: "video", doc?.length() ?: 0L, doc?.lastModified() ?: 0L)
    }

    private fun isVideo(mime: String?, name: String?): Boolean {
        if (mime != null && mime.startsWith("video/")) return true
        val ext = name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT) ?: return false
        return ext in setOf("mp4", "mov", "m4v", "3gp", "mkv", "webm", "ts", "mts", "avi")
    }

    fun read(index: Int, uri: Uri, name: String, sizeBytes: Long, fileTime: Long): SourceVideo {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            val duration = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
            val rawW = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val hasVideo = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            val hasAudio = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            if (!hasVideo || duration <= 0 || rawW <= 0 || rawH <= 0) throw IllegalArgumentException("no usable video stream")
            val swap = kotlin.math.abs(rotation) % 180 == 90
            val w = if (swap) rawH else rawW
            val h = if (swap) rawW else rawH
            val meta = parseMetadataDate(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
            val fromName = parseFilenameTimestamp(name)
            val (createdAt, source) = when {
                meta != null -> meta to "metadata"
                fromName != null -> fromName to "file name timestamp"
                fileTime > 0 -> fileTime to "file modified time"
                else -> System.currentTimeMillis() to "now"
            }
            return SourceVideo(index, uri.toString(), name, duration, w, h, rotation, orientationOf(w, h), createdAt, source, hasAudio, sizeBytes)
        } finally {
            runCatching { mmr.release() }
        }
    }

    companion object {
        /** Android reports METADATA_KEY_DATE as "yyyyMMdd'T'HHmmss.SSS'Z'" or "yyyy-MM-dd'T'HH:mm:ss...". */
        fun parseMetadataDate(value: String?): Long? {
            if (value.isNullOrBlank()) return null
            val v = value.trim().removePrefix("UTC ").trim()
            val patterns = listOf("yyyyMMdd'T'HHmmss.SSS'Z'", "yyyyMMdd'T'HHmmss'Z'", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd HH:mm:ss")
            for (p in patterns) {
                val f = SimpleDateFormat(p, Locale.US).apply { if (p.endsWith("'Z'")) timeZone = TimeZone.getTimeZone("UTC") }
                val t = runCatching { f.parse(v)?.time }.getOrNull() ?: continue
                // Cameras with an unset clock write 1904/1970; such a time is not a recording time.
                if (t < 946_684_800_000L) return null
                return t
            }
            return null
        }

        private val NAME_PATTERN = Regex("(20\\d{2})[-_.]?(\\d{2})[-_.]?(\\d{2})[-_.T ]?(\\d{2})[-_.:]?(\\d{2})[-_.:]?(\\d{2})")

        /** metadata.js parseFilenameTimestamp: DJI_20260308174745, IMG_20240101_123456, PXL_..., VID_2024-01-01_12-34-56. */
        fun parseFilenameTimestamp(fileName: String, now: Long = System.currentTimeMillis()): Long? {
            val m = NAME_PATTERN.find(fileName) ?: return null
            val (y, mo, d, h, mi, s) = m.destructured
            val year = y.toInt(); val month = mo.toInt(); val day = d.toInt(); val hour = h.toInt(); val minute = mi.toInt(); val second = s.toInt()
            if (month !in 1..12 || day !in 1..31 || hour > 23 || minute > 59 || second > 59) return null
            val cal = java.util.Calendar.getInstance()
            cal.clear()
            cal.set(year, month - 1, day, hour, minute, second)
            val t = cal.timeInMillis
            if (year < 2000 || t > now + 365L * 24 * 60 * 60 * 1000) return null
            return t
        }
    }
}
