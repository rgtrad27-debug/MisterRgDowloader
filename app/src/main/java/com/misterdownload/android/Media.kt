package com.misterdownload.android

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

// ---------------------------------------------------------------------------------------------
// Media found on the page (the extension's webRequest sniffing → "Media on this page")
// ---------------------------------------------------------------------------------------------
class MediaItem(val url: String, val kind: String, val page: String?) {
    @Volatile var live = false
    @Volatile var protectedStream = false
    @Volatile var probed = false
    val path: String get() = try { URI(url).path ?: "" } catch (_: Exception) { "" }
    val name: String get() = Engine.addressName(url) ?: url
}

object Sniffer {
    private val AUDIO = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "weba", "mka", "aif", "aiff", "wma", "mp2", "spx", "amr")
    private val VIDEO = setOf("mp4", "webm", "m4v", "mov", "mkv", "flv", "avi", "mpg", "mpeg", "3gp", "3g2", "wmv", "ogv", "m2v")

    /** video | audio | hls | dash | sub | null (not media) */
    fun kindOf(url: String): String? {
        if (!url.startsWith("http")) return null
        val path = try { URI(url).path?.lowercase() ?: "" } catch (_: Exception) { return null }
        val ext = path.substringAfterLast('.', "")
        return when {
            ext == "m3u8" -> "hls"
            ext == "mpd" -> "dash"
            ext in VIDEO -> "video"
            ext in AUDIO -> "audio"
            ext == "vtt" || ext == "srt" -> "sub"
            Regex("[?&]mime=video(%2f|/|&|$)", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "video"
            Regex("[?&]mime=audio(%2f|/|&|$)", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "audio"
            else -> null
        }
    }

    /** HLS: protected (SAMPLE-AES / DRM key formats), live (no ENDLIST). DASH: ContentProtection, dynamic. */
    fun probe(m: MediaItem, referer: String?, ua: String?, cookies: String?) {
        if (m.probed || (m.kind != "hls" && m.kind != "dash")) return
        m.probed = true
        try {
            val rb = Request.Builder().url(m.url).header("User-Agent", ua ?: Engine.DEFAULT_UA)
            referer?.let { rb.header("Referer", it) }
            cookies?.let { rb.header("Cookie", it) }
            Engine.http().newCall(rb.build()).execute().use { r ->
                val txt = r.body?.source()?.let { s -> s.request(96 * 1024L); s.buffer.clone().readUtf8() } ?: ""
                if (m.kind == "hls") {
                    m.protectedStream = Regex("#EXT-X-(SESSION-)?KEY:.*(SAMPLE-AES|com\\.apple\\.streamingkeydelivery|widevine|playready|fairplay)", RegexOption.IGNORE_CASE).containsMatchIn(txt)
                    m.live = txt.contains("#EXT-X-MEDIA-SEQUENCE") && !txt.contains("#EXT-X-ENDLIST") && !txt.contains("#EXT-X-STREAM-INF")
                } else {
                    m.protectedStream = txt.contains("<ContentProtection", true)
                    m.live = Regex("type\\s*=\\s*\"dynamic\"").containsMatchIn(txt)
                }
            }
        } catch (_: Exception) {}
    }
}

// ---------------------------------------------------------------------------------------------
// Video qualities through yt-dlp (the extension asks the desktop app's yt-dlp the same way)
// ---------------------------------------------------------------------------------------------
class Choice(
    val label: String, val sel: String, val audio: Boolean, val silent: Boolean,
    val ext: String, val codec: String, val size: Long, val compatible: Boolean, val height: Int,
    val opts: JSONObject = JSONObject(),
)

class Lookup(
    val title: String, val page: String, val choices: List<Choice>, val subs: List<String>,
    val playlist: List<Pair<String, String>>, val live: Boolean,
)

object Video {
    private val busy = Mutex()

    private fun family(v: String): String = when {
        v.startsWith("avc1") || v.startsWith("h264") -> "H.264"
        v.startsWith("vp9") || v.startsWith("vp09") -> "VP9"
        v.startsWith("av01") -> "AV1"
        v.startsWith("hev") || v.startsWith("hvc") || v.startsWith("h265") -> "H.265"
        else -> v.substringBefore('.').uppercase()
    }

    /** Runs yt-dlp --dump-single-json; throws with a readable message on failure. */
    suspend fun lookup(url: String, referer: String?, ua: String?, cookies: String?): Lookup {
        if (!Engine.ytReady) throw IllegalStateException(Engine.ytError ?: t("The video engine is still starting.", "O motor de vídeo ainda está iniciando."))
        if (!busy.tryLock()) throw IllegalStateException(t("Busy with other videos.", "Ocupado com outros vídeos."))
        try {
            val pid = "look-" + System.nanoTime()
            val req = YoutubeDLRequest(url)
            req.addOption("--dump-single-json"); req.addOption("--no-warnings"); req.addOption("--no-playlist"); req.addOption("--flat-playlist")
            req.addOption("--socket-timeout", "30"); req.addOption("--geo-bypass"); req.addOption("--retries", "3")
            referer?.let { req.addOption("--referer", it) }
            ua?.let { req.addOption("--user-agent", it) }
            cookies?.let { req.addOption("--add-header", "Cookie:$it") }
            Engine.proxyOrNull()?.let { req.addOption("--proxy", "http://${Settings.proxy.trim().removePrefix("http://")}") }
            val out = withContext(Dispatchers.IO) {
                val job = async { YoutubeDL.getInstance().execute(req, pid).out }
                withTimeoutOrNull(60_000) { job.await() } ?: run {
                    try { YoutubeDL.getInstance().destroyProcessById(pid) } catch (_: Exception) {}
                    throw IllegalStateException(t("Looking up took too long.", "A busca demorou demais."))
                }
            }
            return parse(JSONObject(out.substring(out.indexOf('{'))), url)
        } catch (e: Exception) {
            val m = e.message ?: e.toString()
            if (m.contains("DRM", true)) throw IllegalStateException(t("Protected video: can't be saved.", "Vídeo protegido: não pode ser salvo."))
            throw IllegalStateException(m.lines().lastOrNull { it.isNotBlank() } ?: m)
        } finally { busy.unlock() }
    }

    private fun parse(j: JSONObject, url: String): Lookup {
        val title = j.optString("title", url)
        val page = j.optString("webpage_url", url)
        if (j.optString("_type") == "playlist") {
            val e = j.optJSONArray("entries") ?: JSONArray()
            val items = (0 until e.length()).mapNotNull { i ->
                val o = e.optJSONObject(i) ?: return@mapNotNull null
                val u = o.optString("url").ifBlank { o.optString("webpage_url") }
                if (u.isBlank()) null else Pair(o.optString("title", u), u)
            }
            return Lookup(title, page, emptyList(), emptyList(), items, false)
        }
        val fm = j.optJSONArray("formats") ?: JSONArray()
        val fs = (0 until fm.length()).mapNotNull { fm.optJSONObject(it) }.map {
            VF(it.optString("format_id"), it.optString("ext"), it.optInt("height"), it.optString("vcodec", "none"),
                it.optString("acodec", "none"), it.optLong("filesize", it.optLong("filesize_approx", 0)), it.optDouble("abr", 0.0))
        }.filter { it.id.isNotEmpty() }
        val audios = fs.filter { (it.v == "none" || it.v.isEmpty()) && it.a != "none" }
        val bestAudio = audios.maxByOrNull { it.abr }
        val choices = mutableListOf<Choice>()

        // video lines: one per height and codec
        val groups = fs.filter { it.v != "none" && it.v.isNotEmpty() && it.h > 0 }.groupBy { Pair(it.h, it.v.substringBefore('.')) }
        for ((key, list) in groups.entries.sortedWith(compareBy<Map.Entry<Pair<Int, String>, List<VF>>>({ -it.key.first }, { it.key.second }))) {
            val (h, prefix) = key
            val fam = family(prefix)
            val vSize = list.maxOf { it.size }
            val muxed = list.any { it.a != "none" }
            val total = if (muxed) vSize else vSize + (bestAudio?.size ?: 0)
            val compat = prefix.startsWith("avc1") || prefix.startsWith("h264")
            val sel = if (compat)
                "bv*[height=$h][vcodec^=$prefix]+ba[ext=m4a]/bv*[height=$h][vcodec^=$prefix]+ba/b[height=$h][vcodec^=$prefix]"
            else "bv*[height=$h][vcodec^=$prefix]+ba/b[height=$h][vcodec^=$prefix]"
            val merge = if (compat) "mp4" else "mkv"
            choices += Choice("${h}p", sel, false, false, merge.uppercase(), fam, total, compat, h, JSONObject().put("merge", merge))
            choices += Choice("${h}p", "bv[height=$h][vcodec^=$prefix]/bv*[height=$h][vcodec^=$prefix]", false, true,
                list.first().ext.uppercase(), fam, vSize, false, h)
        }
        // sound-only lines: originals and an MP3
        audios.groupBy { it.ext }.forEach { (ext, l) ->
            val b = l.maxByOrNull { it.abr }!!
            choices += Choice(if (b.abr > 0) "${b.abr.toInt()} kbps" else ext.uppercase(), "ba[ext=$ext]/ba", true, false, ext.uppercase(),
                b.a.substringBefore('.').uppercase(), b.size, false, 0)
        }
        if (audios.isNotEmpty() || fs.isNotEmpty())
            choices += Choice("MP3", "ba/b", true, false, "MP3", "MP3", 0, false, 0, JSONObject().put("audioMp3", true))

        val subs = mutableListOf<String>()
        j.optJSONObject("subtitles")?.keys()?.forEach { subs += it }
        if (subs.isEmpty()) j.optJSONObject("automatic_captions")?.keys()?.asSequence()
            ?.filter { it == "en" || it == "pt" || it.startsWith("pt-") || it == java.util.Locale.getDefault().language }?.take(4)?.forEach { subs += it }
        return Lookup(title, page, choices, subs, emptyList(), j.optBoolean("is_live"))
    }
}

private class VF(val id: String, val ext: String, val h: Int, val v: String, val a: String, val size: Long, val abr: Double)
