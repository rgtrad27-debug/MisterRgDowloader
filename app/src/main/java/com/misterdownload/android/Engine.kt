package com.misterdownload.android

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

object Engine {
    lateinit var app: Context
    @Volatile var ytReady = false
    @Volatile var ytError: String? = null

    const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val calls = ConcurrentHashMap<Long, CopyOnWriteArrayList<Call>>()
    private var ticker: Job? = null

    /** What a capture hands over: address, referrer, cookies, User-Agent, file name, size, type. */
    class Req(
        val url: String, val referer: String? = null, val ua: String? = null, val cookies: String? = null,
        val name: String? = null, val size: Long = -1, val mime: String? = null, val disposition: String? = null,
        val kind: String = "http", val fmt: String? = null, val extra: String? = null,
    )

    // ---- client / headers -----------------------------------------------------------------
    fun proxyOrNull(): Proxy? {
        if (!Settings.proxyOn) return null
        val p = Settings.proxy.trim().removePrefix("http://").split(":")
        val port = p.getOrNull(1)?.toIntOrNull() ?: return null
        return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(p[0], port))
    }

    fun http(): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(true)
        proxyOrNull()?.let { b.proxy(it) }
        return b.build()
    }

    private fun headers(b: Request.Builder, d: Dl): Request.Builder {
        b.header("User-Agent", d.ua ?: DEFAULT_UA)
        d.referer?.let { b.header("Referer", it) }
        d.cookies?.let { b.header("Cookie", it) }
        return b
    }

    // ---- file names -----------------------------------------------------------------------
    fun sanitize(n: String): String =
        n.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trim('.').take(180).ifBlank { "download" }

    private fun encodedWords(s: String): String = Regex("=\\?([^?]+)\\?([bBqQ])\\?([^?]*)\\?=").replace(s) { m ->
        try {
            val cs = m.groupValues[1]
            if (m.groupValues[2].equals("b", true)) String(Base64.decode(m.groupValues[3], Base64.DEFAULT), charset(cs))
            else URLDecoder.decode(m.groupValues[3].replace('_', ' ').replace("=", "%"), cs)
        } catch (_: Exception) { m.value }
    }

    fun dispositionName(cd: String?): String? {
        if (cd.isNullOrBlank()) return null
        Regex("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
            try {
                return URLDecoder.decode(m.groupValues[2].trim().trim('"').replace("+", "%2B"), m.groupValues[1].ifBlank { "UTF-8" })
            } catch (_: Exception) {}
        }
        Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)?.let { return encodedWords(it.groupValues[1].trim()) }
        return null
    }

    fun addressName(url: String): String? = try {
        val seg = URI(url).path?.substringAfterLast('/') ?: ""
        if (seg.isBlank()) null else URLDecoder.decode(seg.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) { null }

    fun guessName(url: String, cd: String?, mime: String?): String {
        var n = dispositionName(cd) ?: addressName(url) ?: Rules.hostOf(url).ifBlank { "download" }
        if (Rules.extensionOf(n).isEmpty() && mime != null) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime.substringBefore(';').trim())?.let { n += ".$it" }
        }
        return sanitize(n)
    }

    // ---- queue ----------------------------------------------------------------------------
    /** URL fragments are client-side metadata and must never be sent as part of a media request. */
    private fun requestUrl(raw: String): String = raw.substringBefore('#')

    /** Direct file URLs bypass yt-dlp; playlists (m3u8/mpd) remain with the video extractor. */
    private fun isDirectMediaUrl(raw: String): Boolean {
        val path = try { URI(raw).path?.lowercase().orEmpty() } catch (_: Exception) { raw.substringBefore('#').substringBefore('?').lowercase() }
        val ext = path.substringAfterLast('.', "")
        return ext in setOf("mp4", "m4v", "mov", "webm", "mkv", "avi", "wmv", "flv", "mpg", "mpeg", "3gp", "mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "weba", "mka", "aif", "aiff", "wma", "pdf", "zip", "rar", "7z", "apk")
    }

    /** Translate common storage XML errors into actionable messages without hiding the HTTP status. */
    private fun httpError(r: okhttp3.Response): String {
        val body = try { r.peekBody(16 * 1024).string() } catch (_: Exception) { "" }
        val code = Regex("<Code>\\s*([^<]+)\\s*</Code>", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.trim()
        val message = Regex("<Message>\\s*([^<]+)\\s*</Message>", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.trim()
        return when (code) {
            "UserProjectAccountProblem" -> t("The hosting provider has a billing/account configuration problem. The file cannot be served until its owner fixes it.", "O servidor de hospedagem está com problema de faturamento/configuração da conta. O arquivo só poderá ser servido quando o proprietário corrigir isso.")
            "NoSuchKey", "NotFound" -> t("The file does not exist at this address (HTTP ${r.code}).", "O arquivo não existe nesse endereço (HTTP ${r.code}).")
            "AccessDenied" -> t("The server denied access to this file (HTTP ${r.code}). It may require permission or a valid session.", "O servidor negou acesso a este arquivo (HTTP ${r.code}). Pode exigir permissão ou uma sessão válida.")
            else -> when (r.code) {
                401 -> t("Access requires authentication (HTTP 401).", "O acesso exige autenticação (HTTP 401).")
                403 -> t("The server denied access (HTTP 403). Check permission, session, or hotlink restrictions.", "O servidor negou acesso (HTTP 403). Verifique permissão, sessão ou restrição de acesso externo.")
                404 -> t("The file or address was not found (HTTP 404).", "O arquivo ou endereço não foi encontrado (HTTP 404).")
                429 -> t("The server is limiting requests (HTTP 429). Try again later.", "O servidor está limitando as solicitações (HTTP 429). Tente novamente mais tarde.")
                else -> message?.takeIf { it.isNotBlank() }?.let { "HTTP ${r.code}: $it" } ?: "HTTP ${r.code}"
            }
        }
    }

    fun add(r: Req): Dl {
        val cleanUrl = requestUrl(r.url)
        // direct files go through the fast HTTP engine — unless an MP3
        // conversion was asked for, which only yt-dlp + FFmpeg can do
        val wantsMp3 = try { JSONObject(r.extra ?: "{}").optBoolean("audioMp3") } catch (_: Exception) { false }
        val actualKind = if (isDirectMediaUrl(cleanUrl) && !wantsMp3) "http" else r.kind
        val d = Dl(
            Store.nextId(), cleanUrl, r.name?.let { sanitize(it) } ?: guessName(cleanUrl, r.disposition, r.mime),
            size = r.size, referer = r.referer, ua = r.ua, cookies = r.cookies, kind = actualKind,
            fmt = r.fmt, extra = r.extra, mime = r.mime,
        )
        Store.add(d)
        pump()
        return d
    }

    @Synchronized fun pump() {
        var free = Settings.maxParallel - Store.list().count { it.status == St.RUNNING }
        for (d in Store.list().filter { it.status == St.WAITING }.sortedBy { it.id }) {
            if (free <= 0) break
            start(d); free--
        }
        if (Store.list().any { it.status == St.RUNNING }) {
            app.startForegroundService(Intent(app, DownloadService::class.java))
            ensureTicker()
        }
    }

    private fun start(d: Dl) {
        d.status = St.RUNNING; d.error = null; d.speed = 0
        Store.changed()
        jobs[d.id] = scope.launch {
            try {
                var attempt = 0
                while (true) {
                    try {
                        if (d.kind == "ytdlp") runYtdlp(d) else runHttp(d)
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (d.status == St.PAUSED) return@launch
                        val msg = e.message ?: e.toString()
                        if (++attempt >= 3 || msg.startsWith("HTTP 4") || d.kind == "ytdlp") throw e
                        delay(2000L * attempt)
                    }
                }
            } catch (e: CancellationException) {
                // paused or removed: the status was set by whoever cancelled
            } catch (e: Exception) {
                if (d.status != St.PAUSED) { d.status = St.FAILED; d.error = e.message ?: e.toString(); d.speed = 0; Store.changed() }
            } finally {
                jobs.remove(d.id); calls.remove(d.id)
                pump()
            }
        }
    }

    private fun stopWork(d: Dl) {
        jobs[d.id]?.cancel()
        calls[d.id]?.forEach { it.cancel() }
        if (d.kind == "ytdlp") try { YoutubeDL.getInstance().destroyProcessById("mdm-${d.id}") } catch (_: Exception) {}
    }

    fun pause(id: Long) {
        val d = Store.get(id) ?: return
        if (d.status != St.RUNNING && d.status != St.WAITING) return
        d.status = St.PAUSED; d.speed = 0
        stopWork(d); Store.changed()
    }

    fun resume(id: Long) {
        val d = Store.get(id) ?: return
        if (d.status == St.PAUSED || d.status == St.FAILED) { d.status = St.WAITING; d.error = null; Store.changed(); pump() }
    }

    fun again(id: Long) {
        val d = Store.get(id) ?: return
        if (d.status == St.RUNNING) return
        d.status = St.WAITING; d.done = 0; d.seg = LongArray(0); d.error = null; d.uri = null; d.finished = 0
        File(app.filesDir, "parts/${d.id}.part").delete()
        Store.changed(); pump()
    }

    fun remove(id: Long, deleteFile: Boolean) {
        val d = Store.get(id) ?: return
        if (d.status == St.RUNNING) d.status = St.PAUSED
        stopWork(d)
        File(app.filesDir, "parts/${d.id}.part").delete()
        File(app.cacheDir, "ytdlp/${d.id}").deleteRecursively()
        if (deleteFile) d.uri?.let { try { app.contentResolver.delete(Uri.parse(it), null, null) } catch (_: Exception) {} }
        Store.remove(d)
    }

    fun clearFinished() { Store.list().filter { it.status == St.DONE }.forEach { Store.remove(it) } }

    // ---- HTTP engine: several connections, resume ----------------------------------------
    private fun runHttp(d: Dl) {
        val c = http()
        val part = File(app.filesDir, "parts").apply { mkdirs() }.let { File(it, "${d.id}.part") }
        val list = calls.getOrPut(d.id) { CopyOnWriteArrayList() }

        // 1. what the server says about it (size, ranges, name, type)
        var ranged = d.seg.size > 1
        if (d.seg.isEmpty() || d.size <= 0) {
            val probe = headers(Request.Builder().url(d.url).header("Range", "bytes=0-0"), d).build()
            val call = c.newCall(probe); list.add(call)
            call.execute().use { r ->
                if (!r.isSuccessful) error(httpError(r))
                var total = -1L
                if (r.code == 206) {
                    ranged = true
                    total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1
                } else {
                    ranged = false
                    total = r.body?.contentLength() ?: -1
                }
                d.size = total
                d.mime = d.mime ?: r.header("Content-Type")?.substringBefore(';')
                dispositionName(r.header("Content-Disposition"))?.let { d.file = sanitize(it) }
                val n = if (ranged && total >= 2L * 1024 * 1024) Settings.connections else 1
                d.seg = LongArray(n)
                d.done = 0
                part.delete()
            }
        }
        val n = d.seg.size
        val total = d.size
        if (!ranged && n == 1 && d.done > 0) { d.seg = LongArray(1); d.done = 0; part.delete() }  // can't resume a plain stream

        // 2. the segments
        RandomAccessFile(part, "rw").use { raf ->
            if (total > 0 && raf.length() != total) raf.setLength(total)
            val ch = raf.channel
            val chunk = if (total > 0) (total + n - 1) / n else 0L
            runBlocking {
                (0 until n).map { i ->
                    async(Dispatchers.IO) {
                        val start = if (total > 0) i * chunk else 0L
                        val end = if (total > 0) minOf(total - 1, start + chunk - 1) else Long.MAX_VALUE
                        var pos = start + d.seg[i]
                        if (total > 0 && pos > end) return@async
                        val rb = headers(Request.Builder().url(d.url), d)
                        if (ranged) rb.header("Range", "bytes=$pos-" + (if (total > 0) end.toString() else ""))
                        val call = c.newCall(rb.build()); list.add(call)
                        call.execute().use { r ->
                            if (ranged && r.code != 206) error("The server ignored the range (HTTP ${r.code})")
                            if (!r.isSuccessful) error(httpError(r))
                            val src = r.body!!.byteStream()
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val k = src.read(buf)
                                if (k < 0) break
                                ch.write(ByteBuffer.wrap(buf, 0, k), pos)
                                pos += k
                                d.seg[i] = d.seg[i] + k
                                d.done = d.seg.sum()
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        d.done = d.seg.sum()
        if (total > 0 && d.done < total) error(t("The connection ended early.", "A conexão terminou antes do fim."))
        if (total <= 0) d.size = d.done

        // 3. into the phone's Downloads folder
        val uri = publish(part, d.file, d.mime)
        part.delete()
        finish(d, uri)
    }

    // ---- yt-dlp: videos, streams (HLS/DASH), qualities, audio, subtitles, parts -----------
    private fun runYtdlp(d: Dl) {
        if (!ytReady) error(ytError ?: t("The video engine (yt-dlp) is still starting. Try again in a moment.", "O motor de vídeo (yt-dlp) ainda está iniciando. Tente de novo em instantes."))
        val dir = File(app.cacheDir, "ytdlp/${d.id}").apply { mkdirs() }
        val o = JSONObject(d.extra ?: "{}")
        val req = YoutubeDLRequest(d.url)
        req.addOption("-o", "${dir.absolutePath}/%(title).150B.%(ext)s")
        req.addOption("--no-playlist")
        req.addOption("--newline")
        req.addOption("--no-mtime")
        // robustness for flaky sites/streams (certificates are still checked)
        req.addOption("--retries", "10")
        req.addOption("--fragment-retries", "10")
        req.addOption("--concurrent-fragments", "4")
        req.addOption("--socket-timeout", "30")
        req.addOption("--geo-bypass")
        d.fmt?.let { req.addOption("-f", it) }
        if (o.optBoolean("audioMp3")) {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            req.addOption("--audio-quality", "0")          // best VBR quality
            req.addOption("--embed-metadata")              // artist/title/album tags
            req.addOption("--embed-thumbnail")             // cover art
            req.addOption("--convert-thumbnails", "jpg")   // MP3 covers need jpg/png
        } else if (o.optBoolean("embedMetadata")) {
            req.addOption("--embed-metadata")
        }
        o.optString("merge").takeIf { it.isNotBlank() }?.let { req.addOption("--merge-output-format", it) }
        o.optString("subs").takeIf { it.isNotBlank() }?.let {
            req.addOption("--write-subs"); req.addOption("--write-auto-subs"); req.addOption("--sub-langs", it); req.addOption("--embed-subs")
        }
        o.optString("section").takeIf { it.isNotBlank() }?.let { req.addOption("--download-sections", it) }
        d.referer?.let { req.addOption("--referer", it) }
        d.ua?.let { req.addOption("--user-agent", it) }
        d.cookies?.let { req.addOption("--add-header", "Cookie:$it") }
        proxyOrNull()?.let { req.addOption("--proxy", "http://${Settings.proxy.trim().removePrefix("http://")}") }
        d.size = 100_000
        YoutubeDL.getInstance().execute(req, "mdm-${d.id}") { progress, _, _ ->
            d.done = (progress.coerceIn(0f, 100f) * 1000).toLong()
        }
        val out = dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && !it.name.endsWith(".temp") }
            .maxByOrNull { it.length() } ?: error(t("No file was produced.", "Nenhum arquivo foi gerado."))
        d.file = sanitize(out.name)
        d.size = out.length(); d.done = d.size
        val uri = publish(out, d.file, null)
        dir.deleteRecursively()
        finish(d, uri)
    }

    private fun finish(d: Dl, uri: Uri?) {
        d.uri = uri?.toString(); d.status = St.DONE; d.speed = 0; d.finished = System.currentTimeMillis()
        Store.changed()
        try {
            val n = NotificationCompat.Builder(app, "downloads").setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(t("Download complete", "Download concluído")).setContentText(d.file)
                .setContentIntent(openApp()).setAutoCancel(true).build()
            NotificationManagerCompat.from(app).notify((1000 + d.id).toInt(), n)
        } catch (_: SecurityException) {}
    }

    fun publish(file: File, name: String, mime: String?): Uri? {
        val type = mime ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(Rules.extensionOf(name)) ?: "application/octet-stream"
        val cv = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, type)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MisterDownload")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val res = app.contentResolver
        val uri = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: error("Could not create the file in Downloads")
        res.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out, 256 * 1024) } }
        cv.clear(); cv.put(MediaStore.Downloads.IS_PENDING, 0)
        res.update(uri, cv, null, null)
        return uri
    }

    // ---- notification / ticker ------------------------------------------------------------
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun notification(): Notification {
        val run = Store.list().filter { it.status == St.RUNNING }
        val speed = run.sumOf { it.speed }
        val text = if (run.isEmpty()) t("Starting…", "Iniciando…")
        else t("Downloading: ${run.size}", "Baixando: ${run.size}") + (if (speed > 0) " · ${fmtBytes(speed)}/s" else "")
        val total = run.filter { it.size > 0 }.sumOf { it.size }
        val done = run.filter { it.size > 0 }.sumOf { it.done }
        return NotificationCompat.Builder(app, "downloads").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Mister Download").setContentText(text).setOnlyAlertOnce(true).setOngoing(true)
            .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total <= 0)
            .setContentIntent(openApp()).build()
    }

    private fun ensureTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            val last = HashMap<Long, Long>()
            var lastT = System.currentTimeMillis()
            while (isActive) {
                delay(1000)
                val now = System.currentTimeMillis(); val dt = (now - lastT).coerceAtLeast(1); lastT = now
                val run = Store.list().filter { it.status == St.RUNNING }
                if (run.isEmpty()) { app.stopService(Intent(app, DownloadService::class.java)); break }
                for (d in run) {
                    val prev = last[d.id] ?: d.done
                    d.speed = ((d.done - prev) * 1000 / dt).coerceAtLeast(0)
                    last[d.id] = d.done
                    d.etaSec = if (d.speed > 0 && d.size > 0) (d.size - d.done) / d.speed else -1
                }
                Store.changed()
                try { NotificationManagerCompat.from(app).notify(1, notification()) } catch (_: SecurityException) {}
            }
        }
    }

    fun fmtBytes(n: Long): String {
        if (n < 1024) return "$n B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = n / 1024.0; var i = 0
        while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
        return String.format(if (v >= 100) "%.0f %s" else "%.1f %s", v, u[i])
    }
}

class DownloadService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        startForeground(1, Engine.notification())
        return START_NOT_STICKY
    }
}
