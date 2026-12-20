package com.misterdownload.android

import android.app.AlertDialog
import android.content.Context
import android.view.View
import android.widget.*
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.json.JSONObject

/** The extension's "Link grabber": the links found, ticked, sent to be downloaded. */
object LinkGrabber {
    fun show(c: Context, urls: List<String>, referer: String?, ua: String?, titles: List<String>? = null, cookies: (String) -> String? = { null }) {
        val items = urls.mapIndexed { i, u -> titles?.getOrNull(i)?.takeIf { it.isNotBlank() } ?: u.removePrefix("https://").removePrefix("http://").take(90) }.toTypedArray()
        val checked = BooleanArray(urls.size) { true }
        val dlg = AlertDialog.Builder(c).setTitle(t("Link grabber (${urls.size})", "Link grabber (${urls.size})"))
            .setMultiChoiceItems(items, checked) { _, i, b -> checked[i] = b }
            .setPositiveButton(t("Download", "Baixar")) { _, _ ->
                val sel = urls.filterIndexed { i, _ -> checked[i] }
                val magnets = sel.filter { it.startsWith("magnet:") }
                magnets.forEach { Torrents.open(c, it) }
                val rest = sel - magnets.toSet()
                if (rest.isNotEmpty()) Send.many(c, rest, referer, ua, cookies)
            }
            .setNeutralButton(t("All / none", "Todos / nenhum"), null)
            .setNegativeButton(t("Cancel", "Cancelar"), null).create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val all = checked.any { !it }
            for (i in checked.indices) { checked[i] = all; dlg.listView.setItemChecked(i, all) }
        }
    }
}

/** The popup's "This page" tab: site switches, why a download was left alone, media, video, images. */
object PageSheet {
    private class Img(val u: String, val w: Int, val h: Int, val type: String)

    fun show(f: BrowserFragment) {
        val ctx = f.requireContext()
        val dlg = BottomSheetDialog(ctx)
        val box = ctx.vbox(16)
        dlg.setContentView(ScrollView(ctx).apply { addView(box) })
        val url = f.web.url ?: ""
        if (!url.startsWith("http")) {
            box.addView(ctx.label(t("This isn't a web page: there's nothing to do here.", "Isto não é uma página da web: nada a fazer aqui.")))
            dlg.show(); return
        }
        val host = Rules.hostOf(url)

        box.addView(SwitchCompat(ctx).apply {
            text = t("Pause on $host", "Pausar em $host"); isChecked = host in Settings.pausedSites
            setOnCheckedChangeListener { _, on -> if (on) Settings.pausedSites.add(host) else Settings.pausedSites.remove(host) }
        })
        box.addView(ctx.label(t("Its downloads go to the system until you turn this off or close the app", "Os downloads dele vão para o sistema até você desligar isto ou fechar o app"), 11f))

        val listedExact = Rules.words(Settings.excludedSites).any { it.equals(host, true) }
        val byRule = Rules.siteListed(host, Settings.excludedSites) && !listedExact
        box.addView(SwitchCompat(ctx).apply {
            text = t("Never take downloads from $host", "Nunca receber downloads de $host")
            isChecked = listedExact || byRule; isEnabled = !byRule
            setOnCheckedChangeListener { _, on ->
                val w = Rules.words(Settings.excludedSites).filter { !it.equals(host, true) }
                Settings.excludedSites = (if (on) w + host else w).joinToString("\n")
            }
        })
        if (byRule) box.addView(ctx.label(t("Left to the system by a rule in Settings", "Deixado ao sistema por uma regra em Ajustes"), 11f))

        f.lastDeclined?.let { d ->
            box.addView(ctx.label(t("Left to the system: ${d.name}", "Deixado ao sistema: ${d.name}") + "\n" + Rules.declinedText(d.why), 12f).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(8)) })
        }

        // ---- video on this page (qualities as the video button's menu lists them) ----
        box.addView(ctx.label(t("Video on this page", "Vídeo nesta página"), 16f, true).apply { setPadding(0, ctx.dp(14), 0, 0) })
        box.addView(ctx.button(t("Look up qualities", "Buscar qualidades")) { dlg.dismiss(); f.onVideo(url, "", 0.0, f.pageTitle, true) })

        // ---- media the page has loaded ----
        box.addView(ctx.label(t("Media on this page", "Mídia nesta página"), 16f, true).apply { setPadding(0, ctx.dp(14), 0, 0) })
        box.addView(SwitchCompat(ctx).apply {
            text = t("Prefix media file names with the page title", "Prefixar nomes de arquivo com o título da página")
            isChecked = Settings.mediaTitleName; setOnCheckedChangeListener { _, on -> Settings.mediaTitleName = on }
        })
        val items = f.media.filter { it.kind != "sub" }
        if (items.isEmpty()) box.addView(ctx.label(t("No video or sound found on this page yet. Play it, then open this again.", "Nenhum vídeo ou som encontrado nesta página ainda. Reproduza e abra isto de novo."), 12f))
        items.forEach { m ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(ctx.label(m.name.take(60), 13f, true))
            col.addView(ctx.label(m.kind.uppercase() + (if (m.live) " · " + t("Live", "Ao vivo") else "") +
                (if (m.protectedStream) " · " + t("Protected", "Protegido") else ""), 11f))
            row.addView(col, lp(0, weight = 1f))
            row.addView(ctx.button(if (m.protectedStream) t("Protected", "Protegido") else t("Download", "Baixar")) {
                dlg.dismiss()
                val ck = f.cookies(m.url) ?: f.cookies(url)
                if (m.kind == "video" || m.kind == "audio")
                    Send.go(ctx, Engine.Req(m.url, referer = url, ua = f.ua(), cookies = ck, name = f.mediaName(m.url, f.pageTitle, m.kind)))
                else Send.go(ctx, Engine.Req(m.url, referer = url, ua = f.ua(), cookies = ck, kind = "ytdlp", fmt = "bv*+ba/b", name = f.mediaName(m.url, f.pageTitle, m.kind)))
            }.apply { isEnabled = !m.protectedStream })
            box.addView(row)
        }

        // ---- images: found only when asked, filtered, sent to the Link grabber ----
        box.addView(ctx.label(t("Images on this page", "Imagens nesta página"), 16f, true).apply { setPadding(0, ctx.dp(14), 0, 0) })
        box.addView(ctx.label(t("Find this page's pictures at the largest size it lists, then send the ones you want to Link grabber.",
            "Encontra as imagens da página no maior tamanho listado; depois envie as que quiser ao Link grabber."), 12f))
        val filters = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val count = ctx.label("", 12f)
        val send = ctx.button(t("Send to Link grabber", "Enviar ao Link grabber")) {}.apply { visibility = View.GONE }
        val find = ctx.button(t("Find images", "Buscar imagens")) {}
        box.addView(filters); box.addView(find); box.addView(send)
        find.setOnClickListener {
            f.evalJson("typeof __mdmImages==='function'?__mdmImages():'[]'") { arr ->
                val imgs = (0 until arr.length()).map { val o = arr.getJSONObject(it); Img(o.getString("u"), o.optInt("w"), o.optInt("h"), o.optString("t", "other")) }
                if (imgs.isEmpty()) { ctx.toast(t("No images found on this page.", "Nenhuma imagem encontrada nesta página.")); return@evalJson }
                filters.removeAllViews(); filters.visibility = View.VISIBLE; send.visibility = View.VISIBLE
                val sizeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
                fun num() = EditText(ctx).apply { hint = "0"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; isSingleLine = true }
                val minW = num(); val minH = num()
                sizeRow.addView(ctx.label(t("Smallest size, in pixels", "Menor tamanho, em pixels") + "  ", 12f))
                sizeRow.addView(minW, lp(ctx.dp(70))); sizeRow.addView(ctx.label(" × ", 12f)); sizeRow.addView(minH, lp(ctx.dp(70)))
                filters.addView(sizeRow)
                val typeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                val boxes = imgs.map { it.type }.distinct().sorted().map { ty ->
                    CheckBox(ctx).apply { text = ty.uppercase(); isChecked = true }.also { typeRow.addView(it) }
                }
                filters.addView(HorizontalScrollView(ctx).apply { addView(typeRow) })
                filters.addView(count)
                fun selected(): Pair<List<Img>, Int> {
                    val w = minW.text.toString().toIntOrNull() ?: 0; val h = minH.text.toString().toIntOrNull() ?: 0
                    val on = boxes.filter { it.isChecked }.map { it.text.toString().lowercase() }.toSet()
                    val typed = imgs.filter { it.type in on }
                    var unsized = 0
                    val keep = typed.filter { im ->
                        if (im.w == 0 && im.h == 0) { if (w > 0 || h > 0) unsized++; true } else im.w >= w && im.h >= h
                    }
                    return Pair(keep, unsized)
                }
                fun recount() {
                    val (keep, un) = selected()
                    count.text = t("${keep.size} of ${imgs.size} selected", "${keep.size} de ${imgs.size} selecionadas") +
                        if (un > 0) "  ·  " + t("Size not given, kept: $un", "Tamanho não informado, mantidas: $un") else ""
                }
                val watcher = object : android.text.TextWatcher {
                    override fun afterTextChanged(e: android.text.Editable?) = recount()
                    override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                    override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                }
                minW.addTextChangedListener(watcher); minH.addTextChangedListener(watcher)
                boxes.forEach { it.setOnCheckedChangeListener { _, _ -> recount() } }
                recount()
                send.setOnClickListener {
                    val keep = selected().first
                    if (keep.isEmpty()) return@setOnClickListener
                    dlg.dismiss()
                    LinkGrabber.show(ctx, keep.map { it.u }, url, f.ua()) { f.cookies(it) }
                }
            }
        }
        dlg.show()
    }
}

/** The menu of the download button over a video: best, qualities, audio, filters, subtitles, a part. */
object VideoSheet {
    fun best(lk: Lookup): Choice? {
        val vs = lk.choices.filter { !it.audio && !it.silent }
        if (vs.isEmpty()) return lk.choices.firstOrNull()
        val top = vs.filter { it.height == vs.maxOf { c -> c.height } }
        return top.firstOrNull { it.compatible } ?: top.first()
    }

    fun start(c: Context, f: BrowserFragment, lk: Lookup, ch: Choice, page: String, sub: String?, section: String?) {
        val o = JSONObject(ch.opts.toString())
        if (!sub.isNullOrBlank() && !ch.audio) o.put("subs", sub)
        if (!section.isNullOrBlank()) o.put("section", section)
        val ext = if (ch.audio) (if (ch.opts.optBoolean("audioMp3")) "mp3" else ch.ext.lowercase()) else ch.opts.optString("merge", ch.ext.lowercase())
        Send.go(c, Engine.Req(page, referer = page, ua = f.ua(), cookies = f.cookies(page), kind = "ytdlp", fmt = ch.sel,
            extra = o.toString(), name = Engine.sanitize(lk.title.take(100)) + "." + ext))
    }

    private fun clock(sec: Double): String { val s = sec.toInt(); return "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) }

    fun show(f: BrowserFragment, lk: Lookup, page: String, time: Double) {
        val ctx = f.requireContext()
        val dlg = BottomSheetDialog(ctx)
        val box = ctx.vbox(16)
        dlg.setContentView(ScrollView(ctx).apply { addView(box) })
        box.addView(ctx.label(lk.title, 16f, true))
        if (lk.live) box.addView(ctx.label(t("Live", "Ao vivo"), 12f))

        var audioTab = false; var typeF = ""; var codecF = ""; var silentOnly = false; var sub: String? = null
        val tabs = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        lateinit var render: () -> Unit

        tabs.addView(ctx.button(t("Video", "Vídeo")) { audioTab = false; render() }, lp(0, weight = 1f))
        tabs.addView(ctx.button(t("Audio", "Áudio")) { audioTab = true; render() }, lp(0, weight = 1f))
        box.addView(tabs); box.addView(chips); box.addView(list)

        fun chipRow(title: String, options: List<String>, cur: String, set: (String) -> Unit) {
            if (options.size < 2) return
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            row.addView(ctx.label("$title ", 12f))
            (listOf("") + options).forEach { o ->
                row.addView(ctx.button(if (o.isEmpty()) t("All", "Todos") else o) { set(o); render() }.apply { isEnabled = o != cur; textSize = 11f; minWidth = 0; minimumWidth = 0 })
            }
            chips.addView(HorizontalScrollView(ctx).apply { addView(row) })
        }

        render = {
            chips.removeAllViews(); list.removeAllViews()
            val pool = lk.choices.filter { if (audioTab) it.audio else !it.audio }
            if (!audioTab) {
                chipRow(t("File type", "Tipo"), pool.filter { !it.silent }.map { it.ext }.distinct(), typeF) { typeF = it }
                chipRow(t("Codec", "Codec"), pool.map { it.codec }.distinct(), codecF) { codecF = it }
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(ctx.button(t("Video only, no sound", "Só vídeo, sem som")) { silentOnly = !silentOnly; render() }.apply {
                    alpha = if (silentOnly) 1f else 0.6f; textSize = 11f })
                chips.addView(row)
                if (lk.subs.isNotEmpty()) chipRow(t("Subtitles", "Legendas"), lk.subs, sub ?: "") { sub = it.ifEmpty { null } }
            }
            val shown = pool.filter { (typeF.isEmpty() || it.ext == typeF || it.silent && it.ext == typeF) && (codecF.isEmpty() || it.codec == codecF) && (audioTab || it.silent == silentOnly) }
            val bestChoice = best(lk)
            if (!audioTab && bestChoice != null && typeF.isEmpty() && codecF.isEmpty() && !silentOnly)
                list.addView(ctx.button(t("Download best", "Baixar o melhor") + " · ${bestChoice.label} ${bestChoice.ext}" +
                    (if (bestChoice.size > 0) " · ${Engine.fmtBytes(bestChoice.size)}" else "")) { dlg.dismiss(); start(ctx, f, lk, bestChoice, page, sub, null) })
            shown.forEach { ch ->
                val txt = ch.label + " " + ch.ext + (if (ch.codec.isNotBlank() && !ch.audio) " · ${ch.codec}" else "") +
                    (if (ch.compatible) " · " + t("Most compatible", "Mais compatível") else "") +
                    (if (ch.audio && ch.opts.length() == 0) " · " + t("original", "original") else "") +
                    (if (ch.size > 0) " · ${Engine.fmtBytes(ch.size)}" else "")
                list.addView(ctx.button(txt) { dlg.dismiss(); start(ctx, f, lk, ch, page, sub, null) })
            }
            if (shown.isEmpty()) list.addView(ctx.label(t("No video to download here", "Nenhum vídeo para baixar aqui"), 12f))
        }
        render()

        // a part of the video, from where it is playing now
        box.addView(ctx.button(t("Download a part from here...", "Baixar um trecho a partir daqui...")) {
            val from = EditText(ctx).apply { setText(clock(time)); hint = "00:00:00" }
            val to = EditText(ctx).apply { hint = t("To (empty = until the end)", "Até (vazio = até o fim)") }
            val v = ctx.vbox(16).apply { addView(ctx.label(t("From (hh:mm:ss)", "De (hh:mm:ss)"))); addView(from); addView(to) }
            AlertDialog.Builder(ctx).setTitle(t("Download a part", "Baixar um trecho")).setView(v)
                .setPositiveButton(t("Download", "Baixar")) { _, _ ->
                    val ch = best(lk) ?: return@setPositiveButton
                    dlg.dismiss()
                    start(ctx, f, lk, ch, page, sub, "*${from.text.toString().ifBlank { "0" }}-${to.text.toString().ifBlank { "inf" }}")
                }.setNegativeButton(t("Cancel", "Cancelar"), null).show()
        })

        // the button's own settings
        val host = Rules.hostOf(page)
        box.addView(ctx.button(t("Hide on this page", "Ocultar nesta página")) { dlg.dismiss(); f.web.evaluateJavascript("typeof __mdmHide==='function'&&__mdmHide()", null) })
        box.addView(ctx.button(t("Never on $host", "Nunca em $host")) {
            Settings.videoOffSites = (Rules.words(Settings.videoOffSites) + host).distinct().joinToString("\n"); dlg.dismiss()
            ctx.toast(t("The button is off on $host (Settings → Reset brings it back)", "O botão está desligado em $host (Ajustes → Redefinir traz de volta)"))
        })
        box.addView(ctx.button(t("Put the button back in its corner", "Colocar o botão de volta no canto")) {
            Settings.videoCorners = JSONObject(Settings.videoCorners).apply { remove(host) }.toString(); dlg.dismiss()
            f.web.reload()
        })
        dlg.show()
    }
}
