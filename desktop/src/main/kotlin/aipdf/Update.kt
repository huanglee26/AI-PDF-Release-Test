package aipdf

import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** This app's version (the release tag without "v"); packageVersion in build.gradle.kts is the same as MAJOR.MINOR.BUILD. */
const val APP_VERSION = "1.11.1"

/**
 * Updates from the app's GitHub releases: finds the newest release's Windows zip, downloads it, and lets a
 * small PowerShell script swap the files in after the app closes, then start the new version.
 * Books, notes and AI models are kept: they live in %LOCALAPPDATA%\AI-PDF, not in the app folder.
 */
object Updater {
    const val REPO = "huanglee26/AI-PDF-Release-Test"
    const val PAGE = "https://github.com/$REPO/releases/latest"
    /** The AI-PDF feedback form (Google Forms); the device and app version are filled in for the person. */
    const val FEEDBACK_FORM = "https://docs.google.com/forms/d/e/1FAIpQLSdJnarJwqMfAKc4zhHpwU4zHAise159c4BLt56oqfTD4KiBWw/viewform"
    val feedbackUrl get() = "$FEEDBACK_FORM?usp=pp_url&entry.883836155=Windows+PC&entry.1315589326=$APP_VERSION"
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build()

    data class Release(val tag: String, val notes: String, val zipUrl: String?, val page: String)

    fun latest(): Release? = runCatching {
        val res = http.send(HttpRequest.newBuilder(URI("https://api.github.com/repos/$REPO/releases/latest"))
            .header("Accept", "application/vnd.github+json").header("User-Agent", "AI-PDF").timeout(Duration.ofSeconds(20)).GET().build(),
            HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) return@runCatching null
        val o = JSONObject(res.body())
        val assets = o.optJSONArray("assets")
        val zip = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".zip", true) && it.optString("name").contains("Windows", true) }?.optString("browser_download_url")
        Release(o.optString("tag_name"), o.optString("body"), zip, o.optString("html_url", PAGE))
    }.getOrNull()

    fun newer(tag: String, current: String = APP_VERSION): Boolean {
        fun parts(v: String) = Regex("\\d+").findAll(v).map { it.value.toInt() }.toList()
        val a = parts(tag); val b = parts(current)
        if (a.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** The folder with AI-PDF.exe, if the app runs from one it may write to (null: update by hand). */
    fun installDir(): File? {
        val exe = System.getProperty("jpackage.app-path")?.let(::File)?.takeIf { it.isFile } ?: return null
        val dir = exe.parentFile ?: return null
        val probe = File(dir, ".update-check")
        return if (runCatching { probe.writeText("x"); probe.delete() }.getOrDefault(false)) dir else null
    }

    fun download(r: Release, progress: (Int) -> Unit): File {
        val url = r.zipUrl ?: error("This release has no Windows download")
        val dir = File(APP_DIR, "update").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "AI-PDF-Windows.zip")
        val res = http.send(HttpRequest.newBuilder(URI(url)).header("User-Agent", "AI-PDF").GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        if (res.statusCode() != 200) error("Download failed (error ${res.statusCode()})")
        val total = res.headers().firstValueAsLong("content-length").orElse(-1)
        var got = 0L
        res.body().use { inp ->
            out.outputStream().use { o ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    o.write(buf, 0, n); got += n
                    if (total > 0) progress((got * 100 / total).toInt())
                }
            }
        }
        return out
    }

    /** The script that waits for the app to close, copies the new files over the old ones, and starts the app. */
    fun script(): String = """
param([int]${'$'}AppPid, [string]${'$'}Zip, [string]${'$'}Dest, [string]${'$'}Exe)
${'$'}ErrorActionPreference = 'Stop'
${'$'}log = Join-Path (Split-Path ${'$'}Zip) 'update.log'
try {
  Wait-Process -Id ${'$'}AppPid -Timeout 120 -ErrorAction SilentlyContinue
  Start-Sleep -Seconds 1
  ${'$'}tmp = Join-Path ${'$'}env:TEMP ('aipdf-update-' + [guid]::NewGuid())
  Expand-Archive -LiteralPath ${'$'}Zip -DestinationPath ${'$'}tmp -Force
  ${'$'}src = Get-ChildItem -LiteralPath ${'$'}tmp -Directory | Where-Object { Test-Path (Join-Path ${'$'}_.FullName 'AI-PDF.exe') } | Select-Object -First 1
  if (-not ${'$'}src) { if (Test-Path (Join-Path ${'$'}tmp 'AI-PDF.exe')) { ${'$'}src = Get-Item -LiteralPath ${'$'}tmp } else { throw 'AI-PDF.exe not found in the update' } }
  robocopy ${'$'}src.FullName ${'$'}Dest /E /R:5 /W:1 /NFL /NDL /NJH /NJS | Out-Null
  if (${'$'}LASTEXITCODE -ge 8) { throw ('Copying failed, robocopy code ' + ${'$'}LASTEXITCODE) }
  Remove-Item -LiteralPath ${'$'}tmp -Recurse -Force -ErrorAction SilentlyContinue
  'updated ' + (Get-Date) | Out-File ${'$'}log
} catch {
  ('failed ' + (Get-Date) + ': ' + ${'$'}_) | Out-File ${'$'}log
}
Start-Process -FilePath ${'$'}Exe
""".trimStart()

    /** Starts the swap; the caller then closes the app. */
    fun startSwap(zip: File, dest: File) {
        val ps1 = File(zip.parentFile, "update.ps1").apply { writeText(script()) }
        ProcessBuilder("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", ps1.path,
            "-AppPid", ProcessHandle.current().pid().toString(), "-Zip", zip.path, "-Dest", dest.path, "-Exe", File(dest, "AI-PDF.exe").path)
            .redirectErrorStream(true).redirectOutput(File(zip.parentFile, "update-start.log")).start()
    }
}
