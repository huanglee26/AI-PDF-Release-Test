package com.makitian.aipdf

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updates from the app's GitHub releases: checks the newest release, downloads its APK with Android's
 * download manager, and opens Android's installer. The installer asks the person to confirm; app data is kept.
 */
object Updater {
    const val REPO = "huanglee26/AI-PDF-Release-Test"
    const val PAGE = "https://github.com/$REPO/releases/latest"
    /** The AI-PDF feedback form (Google Forms); the device and app version are filled in for the person. */
    const val FEEDBACK_FORM = "https://docs.google.com/forms/d/e/1FAIpQLSdJnarJwqMfAKc4zhHpwU4zHAise159c4BLt56oqfTD4KiBWw/viewform"
    fun feedbackUrl(ctx: Context): String {
        val tablet = ctx.resources.configuration.smallestScreenWidthDp >= 600
        return FEEDBACK_FORM + "?usp=pp_url&entry.883836155=" + Uri.encode(if (tablet) "Android tablet" else "Android phone") +
            "&entry.1315589326=" + Uri.encode(current(ctx))
    }
    fun openFeedback(ctx: Context) = runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(feedbackUrl(ctx))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    data class Release(val tag: String, val name: String, val notes: String, val apkUrl: String?, val page: String)

    /** The newest published release, or null if it can't be reached. */
    fun latest(): Release? = runCatching {
        val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "AI-PDF")
        c.connectTimeout = 15000; c.readTimeout = 15000
        try {
            if (c.responseCode != 200) return@runCatching null
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            val assets = o.optJSONArray("assets")
            val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk", true) }?.optString("browser_download_url")
            Release(o.optString("tag_name"), o.optString("name"), o.optString("body"), apk, o.optString("html_url", PAGE))
        } finally { c.disconnect() }
    }.getOrNull()

    /** "v1.2" is newer than "1.1"; "1.1.1" is newer than "1.1". */
    fun newer(tag: String, current: String): Boolean {
        fun parts(v: String) = Regex("\\d+").findAll(v).map { it.value.toInt() }.toList()
        val a = parts(tag); val b = parts(current)
        if (a.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun current(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""

    /** Downloads the APK (progress 0..100 through [progress]) and returns the file, or null on failure. */
    suspend fun download(ctx: Context, r: Release, progress: (Int) -> Unit): File? {
        val url = r.apkUrl ?: return null
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
        dir.listFiles()?.filter { it.name.endsWith(".apk") }?.forEach { it.delete() }   // older downloads
        val file = File(dir, "AI-PDF-${r.tag}.apk")
        val dm = ctx.getSystemService(DownloadManager::class.java) ?: return null
        val id = dm.enqueue(DownloadManager.Request(Uri.parse(url))
            .setTitle("AI-PDF ${r.tag}").setDescription("Downloading the update")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(file)))
        while (true) {
            delay(800)
            dm.query(DownloadManager.Query().setFilterById(id))?.use { cur ->
                if (!cur.moveToFirst()) return null
                val st = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val got = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                if (total > 0) progress((got * 100 / total).toInt())
                when (st) {
                    DownloadManager.STATUS_SUCCESSFUL -> return file.takeIf { it.exists() && it.length() > 0 }
                    DownloadManager.STATUS_FAILED -> return null
                }
            } ?: return null
        }
    }

    /**
     * Opens Android's installer for the downloaded APK. Returns false if the person first has to allow
     * installing from this app (Android then shows that setting).
     */
    fun install(ctx: Context, apk: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            runCatching {
                ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}
