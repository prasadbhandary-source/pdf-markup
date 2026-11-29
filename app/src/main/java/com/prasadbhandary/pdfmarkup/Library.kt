package com.prasadbhandary.pdfmarkup

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** One PDF kept in the phone folder (and mirrored to Google Drive). */
data class LibEntry(
    val uri: String,          // MediaStore uri of the copy in the phone folder
    val name: String,
    val hash: String,         // SHA-1 of its contents, to avoid storing the same file twice
    val source: String?,      // where it was opened from, if it was copied in
    val driveId: String?,     // Google Drive file id once uploaded
    val dirty: Boolean,       // needs uploading to Drive
)

/**
 * Every PDF the app opens, saves or scans is kept in
 * Internal storage › Documents › "Prasad Bhandary Pixel PDF and scans",
 * and the same folder is mirrored to Google Drive (My Drive › same name).
 */
object Library {
    const val FOLDER = "Prasad Bhandary Pixel PDF and scans"
    private val relativePath = Environment.DIRECTORY_DOCUMENTS + "/" + FOLDER + "/"

    private val _pending = MutableStateFlow(0)
    /** How many files are waiting to go up to Google Drive. */
    val pending: StateFlow<Int> = _pending

    private fun prefs(c: Context) = c.getSharedPreferences("library", Context.MODE_PRIVATE)

    @Synchronized
    fun entries(c: Context): List<LibEntry> = try {
        val a = JSONArray(prefs(c).getString("entries", "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            LibEntry(
                o.getString("u"), o.getString("n"), o.optString("h"),
                o.optString("s").ifBlank { null }, o.optString("d").ifBlank { null }, o.optBoolean("x", true),
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    @Synchronized
    private fun save(c: Context, list: List<LibEntry>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("u", it.uri).put("n", it.name).put("h", it.hash)
                .put("s", it.source ?: "").put("d", it.driveId ?: "").put("x", it.dirty))
        }
        prefs(c).edit().putString("entries", a.toString()).commit()
        _pending.value = list.count { it.dirty }
    }

    @Synchronized
    fun update(c: Context, uri: String, change: (LibEntry) -> LibEntry) =
        save(c, entries(c).map { if (it.uri == uri) change(it) else it })

    fun refreshPending(c: Context) { _pending.value = entries(c).count { it.dirty } }

    fun owns(c: Context, uri: Uri): Boolean = entries(c).any { it.uri == uri.toString() }

    private fun sha1(f: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun exists(c: Context, uri: String): Boolean = try {
        c.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
    } catch (_: Exception) {
        false
    }

    private fun pdfName(name: String): String {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "-").trim().trimEnd('.').ifBlank { "Document" }
        return if (clean.endsWith(".pdf", ignoreCase = true)) clean else "$clean.pdf"
    }

    /** Puts a new file into the phone folder. Returns its uri. */
    private fun insert(c: Context, file: File, name: String): Uri {
        val cr = c.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, pdfName(name))
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Couldn't create the file in $FOLDER")
        try {
            (cr.openOutputStream(uri, "w") ?: throw IOException("Couldn't write")).use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { cr.delete(uri, null, null) }
            throw e
        }
        return uri
    }

    /** Adds a file (a scan, or a copy of a PDF opened from elsewhere) unless the same file is already there. */
    fun add(c: Context, file: File, name: String, source: Uri?): Uri {
        val hash = sha1(file)
        val list = entries(c).filter { exists(c, it.uri) }   // forget files deleted in the Files app
        list.firstOrNull { it.hash == hash || (source != null && it.source == source.toString()) }?.let { e ->
            if (e.hash != hash) return replace(c, Uri.parse(e.uri), file)
            if (source != null && e.source == null) save(c, list.map { if (it.uri == e.uri) it.copy(source = source.toString()) else it })
            else save(c, list)
            return Uri.parse(e.uri)
        }
        val uri = insert(c, file, name)
        val actual = PdfIO.displayName(c, uri)
        save(c, list + LibEntry(uri.toString(), actual, hash, source?.toString(), null, dirty = true))
        DriveSync.enqueue(c)
        return uri
    }

    /** Overwrites a folder file with new contents (e.g. after annotating) and queues the Drive update. */
    private fun replace(c: Context, uri: Uri, file: File): Uri {
        (c.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Couldn't write")).use { out ->
            file.inputStream().use { it.copyTo(out) }
        }
        val hash = sha1(file)
        update(c, uri.toString()) { it.copy(hash = hash, dirty = true) }
        DriveSync.enqueue(c)
        return uri
    }

    /**
     * Called after the document opened from [opened] was saved as [saved] (the file now written).
     * Keeps the phone-folder copy (and so Drive) in step.
     */
    fun afterSave(c: Context, opened: Uri, target: Uri, saved: File) {
        try {
            val list = entries(c)
            val direct = list.firstOrNull { it.uri == target.toString() }
            if (direct != null) {
                // Saved straight into the folder file.
                update(c, direct.uri) { it.copy(hash = sha1(saved), dirty = true) }
                DriveSync.enqueue(c)
                return
            }
            val copy = list.firstOrNull { it.source == opened.toString() || it.uri == opened.toString() }
            if (copy != null && exists(c, copy.uri)) replace(c, Uri.parse(copy.uri), saved)
            else add(c, saved, PdfIO.displayName(c, target), opened)
        } catch (_: Exception) {
            // The folder copy is a convenience; never let it break saving.
        }
    }
}
