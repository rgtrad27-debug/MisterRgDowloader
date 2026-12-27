package com.misterdownload.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Music tab: download a song as MP3 from a link (yt-dlp covers most sites) or
 * by name (yt-dlp search), and recognize what is playing through the AudD
 * service (microphone or an audio file). Recognition needs the user's own
 * AudD token; without one the tab explains that instead of failing silently.
 */
class MusicFragment : Fragment() {

    private class Song(
        val artist: String, val title: String, val album: String,
        val date: String, val link: String,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("artist", artist).put("title", title).put("album", album)
            .put("date", date).put("link", link).put("at", System.currentTimeMillis())

        companion object {
            fun fromJson(o: JSONObject) = Song(
                o.optString("artist"), o.optString("title"), o.optString("album"),
                o.optString("date"), o.optString("link"),
            )
        }
    }

    private lateinit var box: LinearLayout
    private lateinit var linkField: EditText
    private lateinit var searchField: EditText
    private lateinit var tokenField: EditText
    private lateinit var status: TextView
    private lateinit var listenBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var resultBox: LinearLayout
    private lateinit var historyBox: LinearLayout

    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordStartedAt = 0L
    private var countdown: Job? = null
    @Volatile private var recording = false
    @Volatile private var recognizing = false
    private var lastSong: Song? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
        else setStatus(t(
            "Microphone permission denied. Allow it in Android Settings → Apps → Mister Download → Permissions to recognize by listening.",
            "Permissão do microfone negada. Libere em Ajustes do Android → Apps → Mister Download → Permissões para reconhecer ouvindo."))
    }

    private val pickAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) recognizePicked(uri)
    }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        box = ctx.vbox(16)
        build()
        return ScrollView(ctx).apply { addView(box) }
    }

    override fun onDestroyView() {
        countdown?.cancel()
        releaseRecorder(deleteFile = true)
        super.onDestroyView()
    }

    // ---- layout ----------------------------------------------------------------------------
    private fun head(s: String) = requireContext().label(s, 16f, true)
        .apply { setPadding(0, requireContext().dp(18), 0, requireContext().dp(4)) }

    private fun field(hint: String, password: Boolean = false) = EditText(requireContext()).apply {
        this.hint = hint
        isSingleLine = true
        inputType = if (password)
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    }

    private fun build() {
        val ctx = requireContext()
        box.removeAllViews()
        box.addView(ctx.label(t("Music", "Música"), 20f, true))
        box.addView(ctx.label(t(
            "Download songs as MP3 (with cover and tags) from a link or by name, or let the app listen and tell you what is playing.",
            "Baixe músicas em MP3 (com capa e informações) a partir de um link ou pelo nome, ou deixe o app ouvir e dizer o que está tocando."), 12f))

        // ---- download from a link ----
        box.addView(head(t("Download from a link", "Baixar de um link")))
        box.addView(ctx.label(t(
            "Paste a link from YouTube, SoundCloud, Vimeo and most other sites. Protected (DRM) or paid-login content can't be downloaded.",
            "Cole um link do YouTube, SoundCloud, Vimeo e da maioria dos outros sites. Conteúdo protegido (DRM) ou atrás de login pago não pode ser baixado."), 12f))
        linkField = field(t("Paste the song/video link", "Cole o link da música/vídeo"))
        box.addView(linkField)
        box.addView(ctx.button(t("Download music (MP3)", "Baixar música (MP3)")) { downloadFromLink(mp3 = true) })
        box.addView(ctx.button(t("Download best video/audio (original)", "Baixar melhor vídeo/áudio (original)")) { downloadFromLink(mp3 = false) })

        // ---- download by name ----
        box.addView(head(t("Download by name", "Baixar pelo nome")))
        searchField = field(t("Song and artist, e.g. Legião Urbana Tempo Perdido", "Música e artista, ex.: Legião Urbana Tempo Perdido"))
        box.addView(searchField)
        box.addView(ctx.button(t("Search and download MP3", "Buscar e baixar MP3")) {
            val q = searchField.text.toString().trim().replace(Regex("\\s+"), " ")
            if (q.isBlank()) ctx.toast(t("Type the song name first.", "Digite o nome da música primeiro."))
            else downloadMusic("ytsearch1:$q", q)
        })

        // ---- recognize ----
        box.addView(head(t("Recognize what's playing", "Reconhecer o que está tocando")))
        box.addView(ctx.label(t(
            "Recognition uses the AudD service and needs internet. Paste your free AudD token below (it stays only on this phone). The first requests are free; get a token at audd.io.",
            "O reconhecimento usa o serviço AudD e precisa de internet. Cole abaixo seu token gratuito da AudD (ele fica só neste celular). As primeiras consultas são grátis; pegue um token em audd.io."), 12f))
        tokenField = field(t("AudD token", "Token da AudD"), password = true)
        tokenField.setText(Settings.auddToken)
        tokenField.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) { Settings.auddToken = e?.toString()?.trim().orEmpty() }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        box.addView(tokenField)
        box.addView(ctx.button(t("Get a free token at audd.io", "Pegar token grátis em audd.io")) {
            openLink("https://audd.io/")
        })
        status = ctx.label("", 13f)
        listenBtn = ctx.button(t("🎧 Listen and recognize (12s)", "🎧 Ouvir e reconhecer (12s)")) { listen() }
        box.addView(listenBtn)
        stopBtn = ctx.button(t("Stop and recognize now", "Parar e reconhecer agora")) { stopRecording(recognize = true) }
        stopBtn.visibility = View.GONE
        box.addView(stopBtn)
        box.addView(ctx.button(t("Recognize from an audio file", "Reconhecer de um arquivo de áudio")) {
            if (tokenOrWarn() != null) pickAudio.launch(arrayOf("audio/*"))
        })
        box.addView(status)
        resultBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(resultBox)
        lastSong?.let { showSong(it) }

        // ---- history ----
        box.addView(head(t("Recently recognized", "Reconhecidas recentemente")))
        historyBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(historyBox)
        refreshHistory()
    }

    // ---- downloading -----------------------------------------------------------------------
    private fun mp3Extra(): String = JSONObject()
        .put("audioMp3", true).put("embedMetadata", true).put("embedThumbnail", true).toString()

    private fun downloadMusic(url: String, nameHint: String?) {
        val ctx = requireContext()
        val req = Engine.Req(
            url, name = nameHint?.let { Engine.sanitize(it) + ".mp3" },
            kind = "ytdlp", fmt = "ba/b", extra = mp3Extra(),
        )
        // A paired server only receives the bare URL, so format/MP3 choices
        // would be lost there; music downloads stay on this phone.
        if (Settings.active() != null) {
            Engine.add(req)
            ctx.toast(t("Downloading the MP3 on this phone", "Baixando o MP3 neste celular"))
        } else Send.go(ctx, req)
    }

    private fun downloadFromLink(mp3: Boolean) {
        val ctx = requireContext()
        val text = linkField.text.toString()
        val url = Regex("https?://[^\\s\"'<>]+").find(text)?.value
        if (url == null) {
            ctx.toast(t("Paste a valid link first (starting with http).", "Cole um link válido primeiro (começando com http)."))
            return
        }
        if (mp3) downloadMusic(url, null)
        else {
            val req = Engine.Req(url, kind = "ytdlp", fmt = "bv*+ba/b",
                extra = JSONObject().put("merge", "mp4").toString())
            if (Settings.active() != null) {
                Engine.add(req)
                ctx.toast(t("Downloading on this phone", "Baixando neste celular"))
            } else Send.go(ctx, req)
        }
    }

    // ---- recognition: microphone -----------------------------------------------------------
    private fun tokenOrWarn(): String? {
        val token = Settings.auddToken.trim()
        if (token.isNotBlank()) return token
        setStatus(t(
            "Paste your AudD token above first — recognition won't work without it. Tap “Get a free token at audd.io” to create one.",
            "Cole seu token da AudD acima primeiro — sem ele o reconhecimento não funciona. Toque em “Pegar token grátis em audd.io” para criar um."))
        tokenField.requestFocus()
        return null
    }

    private fun listen() {
        if (recording || recognizing) return
        if (tokenOrWarn() == null) return
        val ctx = requireContext()
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            startRecording()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    @Suppress("DEPRECATION") // MediaRecorder() without a context is the pre-Android-12 constructor
    private fun startRecording() {
        val ctx = requireContext()
        val dir = File(ctx.cacheDir, "recognize").apply { mkdirs() }
        val file = File(dir, "listen-${System.currentTimeMillis()}.m4a")
        try {
            val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(128_000)
            rec.setAudioSamplingRate(44_100)
            rec.setAudioChannels(2)
            rec.setMaxDuration(12_000)
            rec.setOutputFile(file.absolutePath)
            rec.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED)
                    ui { stopRecording(recognize = true) }
            }
            rec.prepare()
            rec.start()
            recorder = rec
            recordFile = file
            recordStartedAt = System.currentTimeMillis()
            recording = true
        } catch (e: Exception) {
            file.delete()
            setStatus(t("Couldn't start the microphone: ${e.message}", "Não consegui ligar o microfone: ${e.message}"))
            return
        }
        listenBtn.isEnabled = false
        stopBtn.visibility = View.VISIBLE
        countdown?.cancel()
        countdown = lifecycleScope.launch {
            for (left in 12 downTo 1) {
                if (!recording) return@launch
                setStatus(t("Listening… $left s — keep the music playing near the phone.",
                    "Ouvindo… $left s — deixe a música tocando perto do celular."))
                delay(1000)
            }
            if (recording) stopRecording(recognize = true)
        }
    }

    private fun stopRecording(recognize: Boolean) {
        if (!recording) return
        val elapsed = System.currentTimeMillis() - recordStartedAt
        if (recognize && elapsed < 3_000) {
            requireContext().toast(t("Listen for at least 3 seconds.", "Ouça por pelo menos 3 segundos."))
            return
        }
        recording = false
        countdown?.cancel()
        val file = recordFile
        var ok = true
        try { recorder?.stop() } catch (_: Exception) { ok = false }
        releaseRecorder(deleteFile = false)
        listenBtn.isEnabled = true
        stopBtn.visibility = View.GONE
        if (!recognize || file == null) { file?.delete(); setStatus(""); return }
        if (!ok || !file.exists() || file.length() < 4_096) {
            file.delete()
            setStatus(t("The recording came out empty. Try again, closer to the sound.",
                "A gravação saiu vazia. Tente de novo, mais perto do som."))
            return
        }
        recognizeFile(file, deleteAfter = true)
    }

    private fun releaseRecorder(deleteFile: Boolean) {
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        if (deleteFile) recordFile?.delete()
        recordFile = null
        recording = false
    }

    // ---- recognition: picked file ----------------------------------------------------------
    private fun recognizePicked(uri: Uri) {
        val ctx = requireContext()
        setStatus(t("Preparing the audio…", "Preparando o áudio…"))
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { copyPicked(uri) }
            if (file == null) {
                setStatus(t(
                    "Couldn't read that file, or it's bigger than 10 MB (AudD's limit). Pick a shorter clip — the first 12 seconds are what counts.",
                    "Não consegui ler esse arquivo, ou ele passa de 10 MB (limite da AudD). Escolha um trecho mais curto — os primeiros 12 segundos são o que conta."))
            } else recognizeFile(file, deleteAfter = true)
        }
    }

    private fun copyPicked(uri: Uri): File? {
        val ctx = requireContext()
        var name = "audio"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) {
                    cur.getString(0)?.let { name = it }
                    val size = if (cur.isNull(1)) -1 else cur.getLong(1)
                    if (size > 10L * 1024 * 1024) return null
                }
            }
        } catch (_: Exception) {}
        val ext = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..5 } ?: "m4a"
        val dir = File(ctx.cacheDir, "recognize").apply { mkdirs() }
        val out = File(dir, "picked-${System.currentTimeMillis()}.$ext")
        return try {
            val input = ctx.contentResolver.openInputStream(uri) ?: return null
            input.use { src ->
                out.outputStream().use { dst ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 10L * 1024 * 1024) { out.delete(); return null }
                        dst.write(buf, 0, n)
                    }
                }
            }
            if (out.length() > 0) out else { out.delete(); null }
        } catch (_: Exception) { out.delete(); null }
    }

    // ---- recognition: AudD call ------------------------------------------------------------
    private fun recognizeFile(file: File, deleteAfter: Boolean) {
        val token = tokenOrWarn() ?: run { if (deleteAfter) file.delete(); return }
        if (recognizing) { if (deleteAfter) file.delete(); return }
        recognizing = true
        listenBtn.isEnabled = false
        setStatus(t("Recognizing…", "Reconhecendo…"))
        lifecycleScope.launch {
            val result: Result<Song?> = withContext(Dispatchers.IO) {
                try { Result.success(audd(token, file)) } catch (e: Exception) { Result.failure(e) }
            }
            if (deleteAfter) file.delete()
            recognizing = false
            listenBtn.isEnabled = true
            result.fold(
                onSuccess = { song ->
                    if (song == null) {
                        setStatus(t(
                            "No match found. Try again with the music louder/closer and less talking over it — or it may not be in AudD's catalog.",
                            "Não encontrei essa música. Tente de novo com o som mais alto/perto e menos conversa por cima — ou ela pode não estar no catálogo da AudD."))
                    } else {
                        setStatus(t("Found it:", "Achei:"))
                        lastSong = song
                        showSong(song)
                        saveToHistory(song)
                    }
                },
                onFailure = { e -> setStatus(e.message ?: e.toString()) },
            )
        }
    }

    /** Returns the song, null for "no match", or throws with a friendly message. */
    private fun audd(token: String, file: File): Song? {
        val ext = file.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "m4a", "aac" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg", "opus", "oga" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wma" -> "audio/x-ms-wma"
            "aif", "aiff" -> "audio/aiff"
            else -> "application/octet-stream"
        }
        val market = Locale.getDefault().country.lowercase().takeIf { it.length == 2 } ?: "us"
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("api_token", token)
            .addFormDataPart("return", "spotify,apple_music,deezer")
            .addFormDataPart("market", market)
            .addFormDataPart("file", file.name, file.asRequestBody(mime.toMediaTypeOrNull()))
            .build()
        val client = Engine.http().newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder().url("https://api.audd.io/").post(body).build()
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val json = try { JSONObject(text) } catch (_: Exception) { null }
            if (json == null) throw IllegalStateException(
                t("AudD answered something unexpected (HTTP ${r.code}). Check your connection and try again.",
                    "A AudD respondeu algo inesperado (HTTP ${r.code}). Verifique sua conexão e tente de novo."))
            if (json.optString("status") == "error") {
                val err = json.optJSONObject("error")
                val code = err?.optInt("error_code") ?: 0
                val msg = err?.optString("error_message").orEmpty()
                throw IllegalStateException(when (code) {
                    900, 901, 903 -> t(
                        "AudD rejected the token. Check that you pasted it whole, or create a new one at audd.io.",
                        "A AudD recusou o token. Confira se colou ele inteiro, ou crie um novo em audd.io.")
                    902 -> t(
                        "AudD's free requests for this token ran out. Check your plan at audd.io.",
                        "As consultas grátis deste token da AudD acabaram. Veja seu plano em audd.io.")
                    904, 905 -> t(
                        "This AudD token's plan doesn't include recognition. Check it at audd.io.",
                        "O plano deste token da AudD não inclui reconhecimento. Verifique em audd.io.")
                    else -> t("AudD error $code: $msg", "Erro da AudD $code: $msg")
                })
            }
            if (json.isNull("result")) return null
            val s = json.optJSONObject("result") ?: return null
            val spotify = s.optJSONObject("spotify")?.optJSONObject("external_urls")?.optString("spotify").orEmpty()
            val apple = s.optJSONObject("apple_music")?.optString("url").orEmpty()
            val deezer = s.optJSONObject("deezer")?.optString("link").orEmpty()
            val link = listOf(s.optString("song_link"), spotify, apple, deezer).firstOrNull { it.isNotBlank() } ?: ""
            return Song(
                artist = s.optString("artist"),
                title = s.optString("title"),
                album = s.optString("album"),
                date = s.optString("release_date"),
                link = link,
            )
        }
    }

    // ---- result & history ------------------------------------------------------------------
    private fun setStatus(s: String) { if (::status.isInitialized) status.text = s }

    private fun openLink(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { requireContext().toast(t("No app can open that link.", "Nenhum app consegue abrir esse link.")) }
    }

    private fun showSong(song: Song) {
        val ctx = requireContext()
        resultBox.removeAllViews()
        val lines = StringBuilder()
        lines.append(song.title.ifBlank { t("(no title)", "(sem título)") })
        if (song.artist.isNotBlank()) lines.append("\n").append(song.artist)
        if (song.album.isNotBlank()) lines.append("\n").append(t("Album: ", "Álbum: ")).append(song.album)
        if (song.date.isNotBlank()) lines.append("\n").append(t("Released: ", "Lançamento: ")).append(song.date)
        resultBox.addView(ctx.label(lines.toString(), 16f, true))
        val query = listOf(song.artist, song.title).filter { it.isNotBlank() }.joinToString(" ")
        resultBox.addView(ctx.button(t("Download this song (MP3)", "Baixar esta música (MP3)")) {
            if (query.isNotBlank()) downloadMusic("ytsearch1:$query", query)
        })
        if (song.link.isNotBlank()) {
            resultBox.addView(ctx.button(t("Open link", "Abrir link")) { openLink(song.link) })
        }
        resultBox.addView(ctx.button(t("Copy", "Copiar")) {
            Actions.copyLink(ctx, listOf(query, song.link).filter { it.isNotBlank() }.joinToString("\n"))
        })
    }

    private fun history(): MutableList<Song> {
        val out = mutableListOf<Song>()
        try {
            val a = JSONArray(Settings.recognizedHistory)
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { out += Song.fromJson(it) }
        } catch (_: Exception) {}
        return out
    }

    private fun saveToHistory(song: Song) {
        val list = history()
        list.removeAll { it.artist.equals(song.artist, true) && it.title.equals(song.title, true) }
        list.add(0, song)
        val a = JSONArray()
        list.take(8).forEach { a.put(it.toJson()) }
        Settings.recognizedHistory = a.toString()
        refreshHistory()
    }

    private fun refreshHistory() {
        if (!::historyBox.isInitialized) return
        val ctx = requireContext()
        historyBox.removeAllViews()
        val list = history()
        if (list.isEmpty()) {
            historyBox.addView(ctx.label(t("Nothing recognized yet.", "Nada reconhecido ainda."), 12f))
            return
        }
        for (song in list) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val text = listOf(song.artist, song.title).filter { it.isNotBlank() }.joinToString(" — ")
            row.addView(ctx.label(text, 13f), lp(0, weight = 1f))
            row.addView(ctx.button("MP3") {
                val q = listOf(song.artist, song.title).filter { it.isNotBlank() }.joinToString(" ")
                if (q.isNotBlank()) downloadMusic("ytsearch1:$q", q)
            })
            historyBox.addView(row)
        }
        historyBox.addView(ctx.button(t("Clear history", "Limpar histórico")) {
            Settings.recognizedHistory = "[]"
            refreshHistory()
        })
    }
}
