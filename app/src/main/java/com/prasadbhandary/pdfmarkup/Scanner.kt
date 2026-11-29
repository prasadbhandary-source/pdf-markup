package com.prasadbhandary.pdfmarkup

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import com.google.mlkit.vision.documentscanner.GmsDocumentScanner
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A finished scan, still sitting in the scanner's temporary storage. */
class ScannedPdf(val uri: Uri, val pages: Int, val images: List<Uri>)

/**
 * Camera scanning (same Google document scanner as Scan Vault): auto edge detection,
 * crop/rotate, cleanup filters, multiple pages, and photos picked from the gallery.
 */
object Scanner {
    fun client(): GmsDocumentScanner = GmsDocumentScanning.getClient(
        GmsDocumentScannerOptions.Builder()
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .setGalleryImportAllowed(true)
            .setPageLimit(100)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG, GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .build()
    )

    fun result(resultCode: Int, data: Intent?): ScannedPdf? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        val result = GmsDocumentScanningResult.fromActivityResultIntent(data) ?: return null
        val pdf = result.pdf ?: return null
        return ScannedPdf(pdf.uri, pdf.pageCount, result.pages?.map { it.imageUri } ?: emptyList())
    }

    fun defaultName(): String =
        "Scan " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.getDefault()).format(Date())

    fun copy(context: Context, from: Uri, to: Uri): Boolean = try {
        val cr = context.contentResolver
        cr.openInputStream(from).use { input ->
            val out = try { cr.openOutputStream(to, "wt") } catch (_: Exception) { null } ?: cr.openOutputStream(to, "w")
            out.use { o -> input!!.copyTo(o!!) }
        }
        true
    } catch (_: Exception) {
        false
    }
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
