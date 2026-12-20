package com.misterdownload.android

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The in-app browser: where the extension lives on a phone. It takes the downloads the page starts,
 * lists the media the page loads, puts a "Download video" button over videos, finds images and
 * links, and applies the same rules (file types, sites, minimum size, pause on site).
 */
class BrowserFragment : Fragment() {
    class Declined(val why: String, val name: String, val site: String)

    lateinit var web: WebView
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var pageBtn: Button
    val media = CopyOnWriteArrayList<MediaItem>()
    @Volatile var pageUrl = ""
    var pageTitle = ""
    var lastDeclined: Declined? = null
    @Volatile private var uaString = Engine.DEFAULT_UA
    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    private val js by lazy { requireContext().assets.open("mdm.js").bufferedReader().readText() }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        urlBar = EditText(ctx).apply {
            hint = t("Search or type an address", "Pesquise ou digite um endereço")
            isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_GO; setSelectAllOnFocus(true)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            setOnEditorActionListener { _, a, e ->
                if (a == EditorInfo.IME_ACTION_GO || (e?.keyCode == KeyEvent.KEYCODE_ENTER)) { go(text.toString()); true } else false
            }
        }
        root.addView(urlBar, lp().apply { setMargins(ctx.dp(8), 0, ctx.dp(8), 0) })

        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun tb(txt: String, f: () -> Unit) = ctx.button(txt) { f() }.apply { minWidth = 0; minimumWidth = 0 }.also { bar.addView(it, lp(0, weight = 1f)) }
        tb("◀") { if (web.canGoBack()) web.goBack() }
        tb("▶") { if (web.canGoForward()) web.goForward() }
        tb("⟳") { web.reload() }
        pageBtn = tb(t("This page", "Esta página")) { PageSheet.show(this) }
        val more = tb("⋮") {}
        more.setOnClickListener { v -> menu(v) }
        root.addView(bar)

        progress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        root.addView(progress, lp(h = ctx.dp(3)))

        web = WebView(ctx)
        uaString = web.settings.userAgentString
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            builtInZoomControls = true; displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            mediaPlaybackRequiresUserGesture = true
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) }
        web.addJavascriptInterface(Bridge(), "MDM")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            WebViewCompat.addDocumentStartJavaScript(web, js, setOf("*"))
        applyProxy()

        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, url: String, f: Bitmap?) {
                pageUrl = url; media.clear(); lastDeclined = null; badge()
                if (!urlBar.hasFocus()) urlBar.setText(url)
            }
            override fun onPageFinished(v: WebView, url: String) {
                v.evaluateJavascript(js, null)   // for browsers without document-start scripts; harmless twice
                pageTitle = v.title ?: ""
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val u = r.url.toString()
                if (u.startsWith("magnet:")) { Torrents.open(ctx, u); return true }
                if (!u.startsWith("http") && !u.startsWith("about:") && !u.startsWith("file:") && !u.startsWith("blob:") && !u.startsWith("data:")) {
                    try { startActivity(Intent.parseUri(u, Intent.URI_INTENT_SCHEME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                    return true
                }
                return false
            }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                val u = r.url.toString()
                val k = Sniffer.kindOf(u)
                if (k != null && k != "sub" && media.none { it.url == u }) {
                    val m = MediaItem(u, k, pageUrl)
                    media.add(m)
                    Thread { Sniffer.probe(m, pageUrl, uaString, CookieManager.getInstance().getCookie(u)) }.start()
                    ui { badge() }
                }
                return null
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) { progress.progress = p; progress.visibility = if (p in 1..99) View.VISIBLE else View.GONE }
            override fun onReceivedTitle(v: WebView, title: String?) { pageTitle = title ?: "" }
            override fun onShowCustomView(v: View, cb: CustomViewCallback) {
                customView = v; customCb = cb
                (requireActivity().window.decorView as ViewGroup).addView(v)
            }
            override fun onHideCustomView() {
                customView?.let { (requireActivity().window.decorView as ViewGroup).removeView(it) }
                customCb?.onCustomViewHidden(); customView = null
            }
        }
        web.setDownloadListener { url, ua, cd, mime, len -> onDownload(url, ua, cd, mime, len) }
        web.setOnLongClickListener {
            val h = web.hitTestResult
            val link = when (h.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE, WebView.HitTestResult.IMAGE_TYPE -> h.extra
                else -> null
            }
            if (link == null || !link.startsWith("http")) false else {
                AlertDialog.Builder(ctx).setTitle(link.take(80)).setItems(arrayOf(
                    t("Download with Mister Download", "Baixar com o Mister Download"), t("Copy link", "Copiar link"))) { _, w ->
                    if (w == 0) Send.go(ctx, Engine.Req(link, referer = web.url, ua = uaString, cookies = CookieManager.getInstance().getCookie(link)))
                    else Actions.copyLink(ctx, link)
                }.show(); true
            }
        }
        root.addView(web, lp(h = 0, weight = 1f))
        if (s == null) web.loadUrl("https://duckduckgo.com")
        return root
    }

    override fun onDestroyView() { super.onDestroyView(); web.destroy() }
    override fun onPause() { super.onPause(); CookieManager.getInstance().flush() }

    fun goBack(): Boolean {
        if (customView != null) { web.webChromeClient?.onHideCustomView(); return true }
        if (!isHidden && web.canGoBack()) { web.goBack(); return true }
        return false
    }

    fun go(input: String) {
        val s = input.trim()
        if (s.isEmpty()) return
        val u = when {
            s.startsWith("http://") || s.startsWith("https://") || s.startsWith("file://") -> s
            s.startsWith("magnet:") -> return Torrents.open(requireContext(), s)
            !s.contains(' ') && s.contains('.') -> "https://$s"
            else -> "https://duckduckgo.com/?q=" + Uri.encode(s)
        }
        web.loadUrl(u); web.requestFocus()
    }

    fun applyProxy() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        if (Settings.proxyOn && Settings.proxy.contains(":")) {
            ProxyController.getInstance().setProxyOverride(ProxyConfig.Builder().addProxyRule(Settings.proxy.trim().removePrefix("http://")).build(), { it.run() }, {})
        } else ProxyController.getInstance().clearProxyOverride({ it.run() }, {})
    }

    fun badge() {
        val n = media.count { it.kind != "sub" }
        if (::pageBtn.isInitialized) pageBtn.text = t("This page", "Esta página") + if (n > 0) " ($n)" else ""
    }

    fun cookies(url: String): String? = CookieManager.getInstance().getCookie(url)
    fun ua() = uaString

    // ---- the toolbar's menu: the extension's right-click page commands ----
    private fun menu(anchor: View) {
        PopupMenu(requireContext(), anchor).apply {
            menu.add(t("Download all links with Mister Download", "Baixar todos os links com o Mister Download")).setOnMenuItemClickListener { links("all"); true }
            menu.add(t("Download selected links with Mister Download", "Baixar links selecionados com o Mister Download")).setOnMenuItemClickListener { links("selected"); true }
            menu.add(t("Copy page link", "Copiar link da página")).setOnMenuItemClickListener { Actions.copyLink(requireContext(), web.url ?: ""); true }
            menu.add(t("Home", "Início")).setOnMenuItemClickListener { web.loadUrl("https://duckduckgo.com"); true }
        }.show()
    }

    fun evalJson(script: String, then: (JSONArray) -> Unit) {
        web.evaluateJavascript(script) { v ->
            try { then(JSONArray(JSONTokener(v).nextValue() as String)) } catch (_: Exception) { then(JSONArray()) }
        }
    }

    private fun links(mode: String) {
        val ctx = requireContext()
        evalJson("typeof __mdmLinks==='function'?__mdmLinks('$mode'):'[]'") { arr ->
            val all = (0 until arr.length()).map { arr.getString(it) }
            val capturable = all.filter { u ->
                u.startsWith("magnet:") || Rules.typeListed(Engine.addressName(u) ?: "")
            }
            val left = all.size - capturable.size
            when {
                all.isEmpty() && mode == "selected" -> ctx.toast(t("No links in the selection.", "Nenhum link na seleção."))
                capturable.isEmpty() -> ctx.toast(t("No capturable links ($left left out)", "Nenhum link capturável ($left ignorados)"))
                else -> LinkGrabber.show(ctx, capturable.take(500), web.url, uaString) { cookies(it) }
            }
        }
    }

    // ---- downloads the page starts (the extension's downloads.onCreated) ----
    private fun onDownload(url: String, ua: String?, cd: String?, mime: String?, len: Long) {
        val ctx = requireContext()
        if (url.startsWith("blob:") || url.startsWith("data:"))
            return ctx.toast(t("This page's player streams in pieces, so there's no file to take. Use its Download video button.",
                "O player desta página transmite em partes, então não há arquivo para pegar. Use o botão Baixar vídeo."))
        if (url.startsWith("magnet:")) return Torrents.open(ctx, url)
        val name = Engine.guessName(url, cd, mime)
        val why = Rules.declined(url, name, len, mime)
        if (why != null) {
            lastDeclined = Declined(why, name, Rules.hostOf(url))
            ctx.toast(t("Left to the system: ", "Deixado ao sistema: ") + Rules.declinedText(why))
            try {   // "the browser keeps it": Android's own download manager
                val r = DownloadManager.Request(Uri.parse(url)).setMimeType(mime)
                    .addRequestHeader("User-Agent", ua ?: uaString)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                cookies(url)?.let { r.addRequestHeader("Cookie", it) }
                ctx.getSystemService(DownloadManager::class.java).enqueue(r)
            } catch (_: Exception) {}
            return
        }
        lastDeclined = null
        Send.go(ctx, Engine.Req(url, referer = web.url, ua = ua ?: uaString, cookies = cookies(url), name = name, size = len, mime = mime, disposition = cd))
    }

    // ---- the video button's calls from the page ----
    inner class Bridge {
        @JavascriptInterface fun cfg(host: String): String = JSONObject()
            .put("off", Rules.siteListed(host, Settings.videoOffSites))
            .put("hideFs", Settings.videoHideFullscreen).put("mini", Settings.videoMiniplayer)
            .put("label", t("Download video", "Baixar vídeo"))
            .put("corner", JSONObject(Settings.videoCorners).optString(host, "tr")).toString()

        @JavascriptInterface fun corner(host: String, c: String) {
            Settings.videoCorners = JSONObject(Settings.videoCorners).put(host, c).toString()
        }

        @JavascriptInterface fun video(page: String, src: String, time: Double, title: String, menu: Boolean) {
            ui { onVideo(page, src, time, title, menu) }
        }
    }

    fun mediaName(url: String, title: String?, kind: String): String {
        var base = Engine.addressName(url)?.substringBefore('?') ?: "media"
        if (Rules.extensionOf(base).isEmpty()) base += when (kind) { "audio" -> ".m4a"; "hls", "dash" -> ".mp4"; else -> ".mp4" }
        return Engine.sanitize(if (Settings.mediaTitleName && !title.isNullOrBlank()) "$title - $base" else base)
    }

    fun onVideo(page: String, src: String, time: Double, title: String, menu: Boolean) {
        val ctx = requireContext()
        val ck = cookies(page)
        val kind = Sniffer.kindOf(src)
        if (!menu && (kind == "video" || kind == "audio")) {   // a plain file: straight to the engine
            Send.go(ctx, Engine.Req(src, referer = page, ua = uaString, cookies = cookies(src) ?: ck, name = mediaName(src, title, kind)))
            return
        }
        ctx.toast(t("Looking up the qualities…", "Buscando as qualidades…"))
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val lk = Video.lookup(page, page, uaString, ck)
                when {
                    lk.playlist.isNotEmpty() -> LinkGrabber.show(ctx, lk.playlist.map { it.second }, page, uaString, lk.playlist.map { it.first }) { cookies(it) }
                    lk.choices.isEmpty() -> ctx.toast(t("No video to download here", "Nenhum vídeo para baixar aqui"))
                    menu -> VideoSheet.show(this@BrowserFragment, lk, page, time)
                    else -> VideoSheet.best(lk)?.let { VideoSheet.start(ctx, this@BrowserFragment, lk, it, page, null, null) }
                }
            } catch (e: Exception) {
                if (src.startsWith("http") && (kind == "hls" || kind == "dash")) {
                    Send.go(ctx, Engine.Req(src, referer = page, ua = uaString, cookies = ck, kind = "ytdlp", fmt = "bv*+ba/b", name = mediaName(src, title, "hls")))
                } else ctx.toast(e.message ?: t("Could not look it up", "Não foi possível buscar"))
            }
        }
    }
}
