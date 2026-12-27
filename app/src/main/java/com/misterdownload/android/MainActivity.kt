package com.misterdownload.android

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private lateinit var downloads: DownloadsFragment
    private lateinit var browser: BrowserFragment
    private lateinit var music: MusicFragment
    private lateinit var settings: SettingsFragment
    private lateinit var nav: BottomNavigationView
    private lateinit var current: Fragment

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // a stable id, so fragments the system restores land back in this holder
        val holder = FrameLayout(this).apply { id = R.id.fragment_container }
        root.addView(holder, lp(h = 0, weight = 1f))
        nav = BottomNavigationView(this)
        nav.menu.add(0, 1, 0, t("Downloads", "Downloads")).setIcon(R.drawable.ic_download)
        nav.menu.add(0, 2, 1, t("Browser", "Navegador")).setIcon(R.drawable.ic_globe)
        nav.menu.add(0, 3, 2, t("Music", "Música")).setIcon(R.drawable.ic_music)
        nav.menu.add(0, 4, 3, t("Settings", "Ajustes")).setIcon(R.drawable.ic_settings)
        root.addView(nav, lp())
        setContentView(root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val s = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(s.left, s.top, s.right, s.bottom); ins
        }

        val fm = supportFragmentManager
        downloads = fm.findFragmentByTag("d") as? DownloadsFragment ?: DownloadsFragment()
        browser = fm.findFragmentByTag("b") as? BrowserFragment ?: BrowserFragment()
        music = fm.findFragmentByTag("m") as? MusicFragment ?: MusicFragment()
        settings = fm.findFragmentByTag("s") as? SettingsFragment ?: SettingsFragment()
        val tabs = listOf(downloads to "d", browser to "b", music to "m", settings to "s")
        // whichever tab was visible before a recreation stays visible
        current = tabs.map { it.first }.firstOrNull { it.isAdded && !it.isHidden } ?: downloads
        fm.beginTransaction().apply {
            for ((f, tag) in tabs) {
                if (!f.isAdded) add(holder.id, f, tag)
                if (f === current) show(f) else hide(f)
            }
        }.commitNow()
        nav.selectedItemId = when (current) {
            browser -> 2; music -> 3; settings -> 4; else -> 1
        }
        nav.setOnItemSelectedListener {
            show(when (it.itemId) { 2 -> browser; 3 -> music; 4 -> settings; else -> downloads }); true
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        // the toolbar button's count: downloads running now
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Store.tick.collect {
                    val n = Store.list().count { d -> d.status == St.RUNNING }
                    val badge = nav.getOrCreateBadge(1)
                    badge.isVisible = n > 0; badge.number = n
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (current === browser && browser.goBack()) return
                if (current !== downloads) nav.selectedItemId = 1
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
        // only a fresh launch handles its intent; a recreation must not repeat it
        if (b == null) handle(intent)
    }

    fun browserApplyProxy() = browser.applyProxy()

    private fun show(f: Fragment) {
        if (f === current) return
        supportFragmentManager.beginTransaction().hide(current).show(f).commit()
        current = f
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); handle(i) }

    /** Share sheet ("Download with Mister Download") and magnet links. */
    private fun handle(i: Intent?) {
        i ?: return
        when (i.action) {
            Intent.ACTION_SEND -> {
                val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
                val urls = Regex("https?://[^\\s\"'<>]+").findAll(text).map { it.value }.toList()
                if (urls.isEmpty()) return toast(t("No link found.", "Nenhum link encontrado."))
                if (urls.size > 1) LinkGrabber.show(this, urls, null, null)
                else {
                    val url = urls[0]
                    AlertDialog.Builder(this)
                        .setTitle(t("Download this link", "Baixar este link"))
                        .setMessage(url)
                        .setPositiveButton(t("Download", "Baixar")) { _, _ ->
                            Send.go(this, Engine.Req(url))
                        }
                        .setNeutralButton(t("Music (MP3)", "Música (MP3)")) { _, _ ->
                            val extra = JSONObject().put("audioMp3", true)
                                .put("embedMetadata", true).put("embedThumbnail", true).toString()
                            val req = Engine.Req(url, kind = "ytdlp", fmt = "ba/b", extra = extra)
                            // MP3 conversion happens on this phone (a paired server
                            // would only receive the bare URL)
                            if (Settings.active() != null) {
                                Engine.add(req)
                                toast(t("Downloading the MP3 on this phone", "Baixando o MP3 neste celular"))
                            } else Send.go(this, req)
                        }
                        .setNegativeButton(t("Cancel", "Cancelar"), null)
                        .show()
                }
            }
            Intent.ACTION_VIEW -> i.data?.toString()?.let { if (it.startsWith("magnet:")) Torrents.open(this, it) }
        }
        // consumed: rotating or relaunching must not handle it again
        setIntent(Intent(this, MainActivity::class.java))
    }
}
