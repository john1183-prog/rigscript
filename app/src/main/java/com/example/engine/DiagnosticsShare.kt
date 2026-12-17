package com.example.engine

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

/** The export log file in the report folder (P0.2). Fail-soft (I11): a logging problem never touches an export. */
object ExportLogFile {
    private const val TAG = "ExportLogFile"

    fun file(context: Context): File = File(DiagnosticsRunner.reportDir(context), ExportLog.FILE_NAME)

    fun append(context: Context, entries: List<ExportLog.Entry>) {
        runCatching {
            val f = file(context)
            f.parentFile?.mkdirs()
            val existing = if (f.exists()) f.readText(Charsets.UTF_8) else ""
            f.writeText(ExportLog.appendCapped(existing, entries.map { ExportLog.jsonLine(it) }), Charsets.UTF_8)
        }.onFailure { Log.w(TAG, "Export log not written: ${it.message}") }
    }

    fun tail(context: Context, maxLines: Int): List<String> = runCatching {
        val f = file(context)
        if (f.exists()) ExportLog.tail(f.readText(Charsets.UTF_8), maxLines) else emptyList()
    }.getOrDefault(emptyList())
}

/**
 * "Share summary" of the self-test (P0.2): the summary text with the export log under it, and the parity and sharpness
 * PNGs the summary names plus the log file as attachments. The report folder is under Android/data, which Android 14
 * hides from file managers, so the files are copied into the cache folder the FileProvider already shares.
 * NOT DEVICE-TESTED (Android glue).
 */
object DiagnosticsShare {

    fun intent(context: Context, summary: String): Intent {
        val text = ExportLog.shareText(summary, ExportLogFile.tail(context, ExportLog.SHARE_LINES))
        val files = runCatching { attachments(context, summary) }.getOrDefault(emptyList())
        if (files.isEmpty()) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "RigScript GLES self-test")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            return Intent.createChooser(send, "Share self-test summary")
        }
        val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) })
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_SUBJECT, "RigScript GLES self-test")
            putExtra(Intent.EXTRA_TEXT, text)
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            val clip = ClipData.newRawUri("RigScript self-test", uris[0])
            for (u in uris.drop(1)) clip.addItem(ClipData.Item(u))
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share self-test summary")
    }

    private fun attachments(context: Context, summary: String): List<File> {
        val src = DiagnosticsRunner.reportDir(context)
        val dst = File(context.cacheDir, "exports/diag")
        dst.deleteRecursively()
        dst.mkdirs()
        val out = ArrayList<File>()
        for (name in ExportLog.pngNamesIn(summary)) {
            val s = File(src, name)
            if (s.isFile) out += s.copyTo(File(dst, name), overwrite = true)
        }
        for (name in listOf(PerfReport.FILE_JSON, PerfReport.FILE_TEXT)) {
            val s = File(src, name)
            if (s.isFile) out += s.copyTo(File(dst, name), overwrite = true)
        }
        val log = ExportLogFile.file(context)
        if (log.isFile) out += log.copyTo(File(dst, ExportLog.FILE_NAME), overwrite = true)
        return out
    }
}
