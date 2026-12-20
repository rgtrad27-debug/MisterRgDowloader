package com.misterdownload.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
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

class MainActivity : AppCompatActivity() {
    private val downloads = DownloadsFragment()
    private val browser = BrowserFragment()
    private val settings = SettingsFragment()
    private lateinit var nav: BottomNavigationView
    private var current: Fragment = downloads

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val holder = FrameLayout(this).apply { id = View.generateViewId() }
        root.addView(holder, lp(h = 0, weight = 1f))
        nav = BottomNavigationView(this)
        nav.menu.add(0, 1, 0, t("Downloads", "Downloads")).setIcon(R.drawable.ic_download)
        nav.menu.add(0, 2, 1, t("Browser", "Navegador")).setIcon(R.drawable.ic_globe)
        nav.menu.add(0, 3, 2, t("Settings", "Ajustes")).setIcon(R.drawable.ic_settings)
        root.addView(nav, lp())
        setContentView(root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val s = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(s.left, s.top, s.right, s.bottom); ins
        }

        if (b == null) {
            supportFragmentManager.beginTransaction()
                .add(holder.id, downloads, "d").add(holder.id, browser, "b").hide(browser)
                .add(holder.id, settings, "s").hide(settings).commit()
        } else {
            // restored by the system: find them again
            (supportFragmentManager.findFragmentByTag("d") as? DownloadsFragment)?.let { current = it }
        }
        nav.setOnItemSelectedListener {
            show(when (it.itemId) { 2 -> browser; 3 -> settings; else -> downloads }); true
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
        handle(intent)
    }

    fun browserApplyProxy() = browser.applyProxy()

    private fun show(f: Fragment) {
        if (f === current) return
        supportFragmentManager.beginTransaction().hide(current).show(f).commit()
        current = f
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }

    /** Share sheet ("Download with Mister Download") and magnet links. */
    private fun handle(i: Intent?) {
        i ?: return
        when (i.action) {
            Intent.ACTION_SEND -> {
                val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
                val urls = Regex("https?://[^\\s\"'<>]+").findAll(text).map { it.value }.toList()
                if (urls.isEmpty()) return toast(t("No link found.", "Nenhum link encontrado."))
                if (urls.size == 1) Send.go(this, Engine.Req(urls[0]))
                else LinkGrabber.show(this, urls, null, null)
            }
            Intent.ACTION_VIEW -> i.data?.toString()?.let { if (it.startsWith("magnet:")) Torrents.open(this, it) }
        }
    }
}
