package com.misterdownload.android

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The extension popup's "Settings" tab plus the desktop app's Options that matter on a phone. */
class SettingsFragment : Fragment() {
    private lateinit var box: LinearLayout

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        box = ctx.vbox(16)
        return ScrollView(ctx).apply { addView(box) }
    }

    override fun onResume() { super.onResume(); build() }

    private fun switch(text: String, on: Boolean, f: (Boolean) -> Unit) = SwitchCompat(requireContext()).apply {
        this.text = text; isChecked = on; setOnCheckedChangeListener { _, v -> f(v) }
    }

    private fun field(hint: String, value: String, multi: Boolean = false, number: Boolean = false, f: (String) -> Unit) =
        EditText(requireContext()).apply {
            this.hint = hint; setText(value)
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
            else if (multi) { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 2 }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) = f(e?.toString().orEmpty())
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }

    private fun head(s: String) = requireContext().label(s, 16f, true).apply { setPadding(0, requireContext().dp(18), 0, requireContext().dp(4)) }

    private fun build() {
        val ctx = requireContext()
        box.removeAllViews()
        box.addView(ctx.label(t("Settings", "Ajustes"), 20f, true))

        box.addView(switch(t("Take downloads from this browser", "Receber downloads deste navegador"), Settings.take) { Settings.take = it })

        // ---- where downloads go ----
        box.addView(head(t("Send downloads to", "Enviar downloads para")))
        val remotes = Settings.remotes()
        box.addView(ctx.button((if (Settings.activeRemote.isEmpty()) "● " else "○ ") + t("This phone", "Este celular")) { Settings.activeRemote = ""; build() })
        remotes.forEach { r ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(ctx.button((if (Settings.activeRemote == r.url) "● " else "○ ") + r.url) { Settings.activeRemote = r.url; build() }, lp(0, weight = 1f))
            row.addView(ctx.button(t("Forget", "Esquecer")) {
                lifecycleScope.launch { withContext(Dispatchers.IO) { Remote.forget(r) }; build() }
            })
            box.addView(row)
        }
        box.addView(ctx.label(t("Another Mister Download Manager (a server): enter its https:// address and a code from its Options, Remote, Pair a device.",
            "Outro Mister Download Manager (servidor): digite o endereço https:// e um código de Options, Remote, Pair a device."), 12f))
        val addr = field("https://192.168.1.10:8463", "") {}
        val code = field(t("Pairing code", "Código de pareamento"), "", number = true) {}
        box.addView(addr); box.addView(code)
        box.addView(ctx.button(t("Pair", "Parear")) {
            val base = Remote.base(addr.text.toString()) ?: return@button ctx.toast(t("Enter its https:// address.", "Digite o endereço https://."))
            val cd = code.text.toString().trim()
            lifecycleScope.launch {
                val fpr = withContext(Dispatchers.IO) { Remote.fingerprint(base) }
                    ?: return@launch ctx.toast(Remote.whyText("unreachable"))
                AlertDialog.Builder(ctx).setTitle(t("Trust this server?", "Confiar neste servidor?"))
                    .setMessage(t("Its certificate is self-signed. Check that this fingerprint is the one its Options shows:\n\n$fpr", "O certificado é autoassinado. Confira se esta impressão digital é a mostrada nas Options dele:\n\n$fpr"))
                    .setPositiveButton(t("Trust and pair", "Confiar e parear")) { _, _ ->
                        lifecycleScope.launch {
                            val why = withContext(Dispatchers.IO) { Remote.pair(base, fpr, cd) }
                            if (why == null) { ctx.toast(t("Connected", "Conectado")); build() } else ctx.toast(Remote.whyText(why))
                        }
                    }.setNegativeButton(t("Cancel", "Cancelar"), null).show()
            }
        })

        // ---- rules: which downloads it takes ----
        box.addView(head(t("File types", "Tipos de arquivo")))
        box.addView(ctx.label(t("Downloads of these types are taken (wildcards like *.zip).", "Downloads destes tipos são recebidos (curingas como *.zip)."), 12f))
        box.addView(field("*.zip *.mp4 ...", Settings.types, multi = true) { Settings.types = it })
        box.addView(ctx.button(t("Restore the list", "Restaurar a lista")) { Settings.types = Settings.DEFAULT_TYPES; build() })
        box.addView(ctx.label(t("Minimum size (KB, 0 = off)", "Tamanho mínimo (KB, 0 = desligado)"), 12f))
        box.addView(field("0", Settings.minKb.toString(), number = true) { Settings.minKb = it.toIntOrNull() ?: 0 })
        box.addView(ctx.label(t("Sites left to the system (one per line)", "Sites deixados ao sistema (um por linha)"), 12f))
        box.addView(field("example.com", Settings.excludedSites, multi = true) { Settings.excludedSites = it })
        box.addView(ctx.label(t("Addresses left to the system (wildcards)", "Endereços deixados ao sistema (curingas)"), 12f))
        box.addView(field("https://example.com/private/*", Settings.excludedAddresses, multi = true) { Settings.excludedAddresses = it })
        box.addView(switch(t("Open magnet links and .torrent files with another app", "Abrir magnet links e .torrent com outro app"), Settings.torrentsOut) { Settings.torrentsOut = it })

        // ---- network ----
        box.addView(head(t("Proxy", "Proxy")))
        box.addView(switch(t("Send downloads through this proxy (also the browser)", "Enviar downloads por este proxy (e pelo navegador)"), Settings.proxyOn) {
            Settings.proxyOn = it; (activity as? MainActivity)?.browserApplyProxy()
        })
        box.addView(field("host:port", Settings.proxy) { Settings.proxy = it; if (Settings.proxyOn) (activity as? MainActivity)?.browserApplyProxy() })
        box.addView(ctx.label(t("Downloads at the same time", "Downloads ao mesmo tempo"), 12f))
        box.addView(field("3", Settings.maxParallel.toString(), number = true) { it.toIntOrNull()?.let { n -> Settings.maxParallel = n } })
        box.addView(ctx.label(t("Connections per download", "Conexões por download"), 12f))
        box.addView(field("4", Settings.connections.toString(), number = true) { it.toIntOrNull()?.let { n -> Settings.connections = n } })

        // ---- the video button ----
        box.addView(head(t("Download button over videos", "Botão de baixar sobre vídeos")))
        box.addView(switch(t("Hide the download button in full screen", "Ocultar o botão em tela cheia"), Settings.videoHideFullscreen) { Settings.videoHideFullscreen = it })
        box.addView(switch(t("Show the download button over YouTube's miniplayer", "Mostrar o botão sobre o miniplayer do YouTube"), Settings.videoMiniplayer) { Settings.videoMiniplayer = it })
        box.addView(ctx.button(t("Reset", "Redefinir")) {
            Settings.resetVideoButton()
            ctx.toast(t("Back in its corner, its menu showing everything, on every site", "De volta ao canto, em todos os sites"))
        })
        box.addView(ctx.label(t("Where you moved it, and the sites you turned it off on", "Onde você o moveu e os sites em que o desligou"), 11f))

        // ---- about ----
        box.addView(head(t("About", "Sobre")))
        val yt = when { Engine.ytReady -> t("Video engine (yt-dlp + FFmpeg): ready", "Motor de vídeo (yt-dlp + FFmpeg): pronto")
            Engine.ytError != null -> t("Video engine failed: ${Engine.ytError}", "Motor de vídeo falhou: ${Engine.ytError}")
            else -> t("Video engine (yt-dlp + FFmpeg): starting…", "Motor de vídeo (yt-dlp + FFmpeg): iniciando…") }
        box.addView(ctx.label(yt, 12f))
        // sites change often; the bundled yt-dlp can update itself in place
        val updateBtn = ctx.button(t("Update yt-dlp (video/music engine)", "Atualizar o yt-dlp (motor de vídeo/música)")) {}
        updateBtn.setOnClickListener {
            if (!Engine.ytReady) {
                ctx.toast(t("The engine is still starting. Try again in a moment.", "O motor ainda está iniciando. Tente de novo em instantes."))
                return@setOnClickListener
            }
            updateBtn.isEnabled = false
            updateBtn.text = t("Updating…", "Atualizando…")
            lifecycleScope.launch {
                val msg = try {
                    val status = withContext(Dispatchers.IO) {
                        YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext, YoutubeDL.UpdateChannel.STABLE)
                    }
                    when (status) {
                        YoutubeDL.UpdateStatus.DONE ->
                            t("yt-dlp updated. Newer sites should work now.", "yt-dlp atualizado. Sites mais novos devem funcionar agora.")
                        YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE ->
                            t("yt-dlp is already up to date.", "O yt-dlp já está atualizado.")
                        else -> t("yt-dlp update: $status", "Atualização do yt-dlp: $status")
                    }
                } catch (e: Exception) {
                    t("Couldn't update yt-dlp: ${e.message}", "Não consegui atualizar o yt-dlp: ${e.message}")
                }
                ctx.toast(msg)
                build()
            }
        }
        box.addView(updateBtn)
        box.addView(ctx.button(t("Help", "Ajuda")) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://misterdownloadmanager.com/help/browser-help.html")))
        })
    }
}
