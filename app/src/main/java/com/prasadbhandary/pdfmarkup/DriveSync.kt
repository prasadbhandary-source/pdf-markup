package com.prasadbhandary.pdfmarkup

import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Google Drive mirror of the phone folder: My Drive › "Prasad Bhandary Pixel PDF and scans". */
object DriveSync {
    // drive.file: the app can only see and change files it created itself — not the rest of your Drive.
    private const val SCOPE = "https://www.googleapis.com/auth/drive.file"

    private fun sp(c: Context) = c.getSharedPreferences("drive", Context.MODE_PRIVATE)
    fun connected(c: Context) = sp(c).getBoolean("connected", false)
    fun setConnected(c: Context, v: Boolean) { sp(c).edit().putBoolean("connected", v).apply(); state.value = v }
    fun folderId(c: Context): String? = sp(c).getString("folderId", null)
    fun setFolderId(c: Context, v: String) = sp(c).edit().putString("folderId", v).apply()
    fun lastError(c: Context): String? = sp(c).getString("error", null)
    fun setLastError(c: Context, v: String?) { sp(c).edit().putString("error", v).apply(); error.value = v }

    /** For the home screen. */
    val state = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    fun request(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    suspend fun authorize(c: Context): AuthorizationResult =
        Identity.getAuthorizationClient(c).authorize(request()).await()

    fun enqueue(c: Context) {
        if (!connected(c)) return
        val req = OneTimeWorkRequestBuilder<DriveWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork("drive-sync", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }
}

class DriveHttpException(val code: Int, msg: String) : IOException("Drive error $code: $msg")

/** Uploads new and changed files from the phone folder. Waits for a connection and retries. */
class DriveWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val todo = Library.entries(c).filter { it.dirty }
        if (todo.isEmpty()) return Result.success()
        val auth = try { DriveSync.authorize(c) } catch (e: Exception) { null }
        val token = auth?.takeIf { !it.hasResolution() }?.accessToken
        if (token == null) {
            DriveSync.setConnected(c, false)
            DriveSync.setLastError(c, "Sign in to Google Drive again")
            return Result.success()
        }
        val drive = DriveApi(token)
        return try {
            val folder = drive.ensureFolder(DriveSync.folderId(c), Library.FOLDER)
            DriveSync.setFolderId(c, folder)
            for (e in todo) {
                val tmp = File(c.cacheDir, "upload.pdf")
                try {
                    c.contentResolver.openInputStream(Uri.parse(e.uri))?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                        ?: continue
                } catch (_: Exception) {
                    // Deleted from the phone folder: stop tracking it (the Drive copy is left alone).
                    Library.update(c, e.uri) { it.copy(dirty = false) }
                    continue
                }
                var id = e.driveId
                if (id != null) {
                    try { drive.updateContent(id, tmp) } catch (x: DriveHttpException) {
                        if (x.code == 404) id = null else throw x
                    }
                }
                if (id == null) id = drive.create(tmp, e.name, folder)
                Library.update(c, e.uri) { it.copy(driveId = id, dirty = it.hash != e.hash) }
                tmp.delete()
            }
            DriveSync.setLastError(c, null)
            if (Library.entries(c).any { it.dirty }) Result.retry() else Result.success()
        } catch (x: DriveHttpException) {
            if (x.code == 401) runCatching { GoogleAuthUtil.clearToken(c, token) }
            DriveSync.setLastError(c, x.message)
            Result.retry()
        } catch (x: IOException) {
            Result.retry()
        } finally {
            Library.refreshPending(c)
        }
    }
}

/** Tiny Drive v3 REST client — only the calls this app needs. */
private class DriveApi(private val token: String) {
    private val api = "https://www.googleapis.com/drive/v3"
    private val upload = "https://www.googleapis.com/upload/drive/v3"

    private fun open(url: String, method: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000; readTimeout = 120_000
            setRequestProperty("Authorization", "Bearer $token")
            if (method == "PATCH") {
                requestMethod = "POST"
                setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else requestMethod = method
        }

    private fun HttpURLConnection.readJson(): JSONObject {
        val code = responseCode
        if (code !in 200..299) {
            val err = errorStream?.bufferedReader()?.readText().orEmpty()
            val msg = runCatching { JSONObject(err).getJSONObject("error").getString("message") }.getOrDefault(err.take(200))
            throw DriveHttpException(code, msg)
        }
        val body = inputStream.bufferedReader().readText()
        return if (body.isBlank()) JSONObject() else JSONObject(body)
    }

    fun ensureFolder(cachedId: String?, name: String): String {
        if (cachedId != null) {
            val ok = runCatching {
                !open("$api/files/$cachedId?fields=id,trashed", "GET").readJson().optBoolean("trashed", false)
            }.getOrElse { e -> if (e is DriveHttpException && e.code == 404) false else throw e }
            if (ok) return cachedId
        }
        val q = "name = '${name.replace("'", "\\'")}' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val found = open("$api/files?q=${URLEncoder.encode(q, "UTF-8")}&fields=files(id)&spaces=drive", "GET")
            .readJson().optJSONArray("files")
        if (found != null && found.length() > 0) return found.getJSONObject(0).getString("id")
        val conn = open("$api/files?fields=id", "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        conn.outputStream.use {
            it.write(JSONObject().put("name", name).put("mimeType", "application/vnd.google-apps.folder").toString().toByteArray())
        }
        return conn.readJson().getString("id")
    }

    fun create(file: File, name: String, folderId: String): String {
        val boundary = "pdfmarkup" + System.nanoTime()
        val meta = JSONObject().put("name", name).put("mimeType", "application/pdf").put("parents", JSONArray().put(folderId))
        val head = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta" +
            "\r\n--$boundary\r\nContent-Type: application/pdf\r\n\r\n").toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        val conn = open("$upload/files?uploadType=multipart&fields=id", "POST")
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(head.size + file.length() + tail.size)
        conn.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        conn.outputStream.buffered().use { out ->
            out.write(head); file.inputStream().use { it.copyTo(out) }; out.write(tail)
        }
        return conn.readJson().getString("id")
    }

    fun updateContent(id: String, file: File) {
        val conn = open("$upload/files/$id?uploadType=media&fields=id", "PATCH")
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(file.length())
        conn.setRequestProperty("Content-Type", "application/pdf")
        conn.outputStream.buffered().use { out -> file.inputStream().use { it.copyTo(out) } }
        conn.readJson()
    }
}
