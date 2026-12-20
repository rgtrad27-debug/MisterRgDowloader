package com.misterdownload.android

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun Context.dp(n: Int) = (n * resources.displayMetrics.density).toInt()
fun Context.toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
fun ui(block: () -> Unit) = Handler(Looper.getMainLooper()).post(block)

fun Context.label(text: String, sizeSp: Float = 14f, bold: Boolean = false, color: Int? = null): TextView = TextView(this).apply {
    this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    color?.let { setTextColor(it) }
}

fun Context.button(text: String, onClick: () -> Unit): Button = Button(this).apply {
    this.text = text; isAllCaps = false; setOnClickListener { onClick() }
}

fun Context.vbox(pad: Int = 12): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}

fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    LinearLayout.LayoutParams(w, h, weight)

fun hide(v: View, gone: Boolean = true) { v.visibility = if (gone) View.GONE else View.VISIBLE }

/** What the extension's popup does with a finished or running download. */
object Actions {
    fun open(c: Context, d: Dl) {
        val uri = d.uri?.let { Uri.parse(it) } ?: return c.toast(t("Its file is no longer where it was saved.", "O arquivo não está mais onde foi salvo."))
        try {
            c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, c.contentResolver.getType(uri) ?: "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { c.toast(t("Its file is no longer where it was saved (moved or deleted).", "O arquivo foi movido ou apagado.")) }
    }
    fun folder(c: Context) {
        c.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    fun share(c: Context, d: Dl) {
        val uri = d.uri?.let { Uri.parse(it) } ?: return c.toast(t("Its file is no longer where it was saved.", "O arquivo não está mais onde foi salvo."))
        c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(c.contentResolver.getType(uri) ?: "*/*")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), d.file).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    fun copyLink(c: Context, url: String) {
        c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", url))
        c.toast(t("Link copied", "Link copiado"))
    }
    fun copyFile(c: Context, d: Dl) {
        val uri = d.uri?.let { Uri.parse(it) } ?: return c.toast(t("Its file is no longer where it was saved.", "O arquivo não está mais onde foi salvo."))
        c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(c.contentResolver, d.file, uri))
        c.toast(t("Copied ${d.file}. Paste it into a chat or a message.", "Copiado: ${d.file}. Cole em um chat ou mensagem."))
    }
    fun deleteFile(c: Context, d: Dl, after: () -> Unit = {}) {
        AlertDialog.Builder(c).setTitle(t("Delete the file?", "Apagar o arquivo?"))
            .setMessage(t("${d.file} will be deleted from your phone, and the download taken off the list. This can't be undone.",
                "${d.file} será apagado do celular e o download sairá da lista. Isso não pode ser desfeito."))
            .setPositiveButton(t("Delete", "Apagar")) { _, _ -> Engine.remove(d.id, true); c.toast(t("${d.file} deleted", "${d.file} apagado")); after() }
            .setNegativeButton(t("Cancel", "Cancelar"), null).show()
    }
    fun clearFinished(c: Context) {
        val n = Store.list().count { it.status == St.DONE }
        if (n == 0) return
        AlertDialog.Builder(c).setTitle(t("Clear finished downloads?", "Limpar downloads concluídos?"))
            .setMessage(t("The $n finished downloads go off the list. Their files stay where they are.", "Os $n downloads concluídos saem da lista. Os arquivos continuam onde estão."))
            .setPositiveButton(t("Clear", "Limpar")) { _, _ -> Engine.clearFinished() }
            .setNegativeButton(t("Cancel", "Cancelar"), null).show()
    }
}

/** Hands a capture to this phone's engine or to the paired server, as the extension does. */
object Send {
    private val io = CoroutineScope(Dispatchers.IO)

    fun go(c: Context, r: Engine.Req, quiet: Boolean = false) {
        val remote = Settings.active()
        if (remote == null) {
            Engine.add(r)
            if (!quiet) c.toast(t("Sent to Mister Download", "Enviado ao Mister Download"))
            return
        }
        io.launch {
            val ok = Remote.add(remote, r.url)
            withContext(Dispatchers.Main) {
                c.toast(if (ok) t("Sent to ${remote.url}", "Enviado para ${remote.url}") else t("Server not reached", "Servidor não alcançado"))
            }
        }
    }

    fun many(c: Context, urls: List<String>, referer: String?, ua: String?, cookies: (String) -> String?) {
        urls.forEach { go(c, Engine.Req(it, referer = referer, ua = ua, cookies = cookies(it)), quiet = true) }
        c.toast(t("Links sent: ${urls.size}", "Links enviados: ${urls.size}"))
    }
}

object Torrents {
    /** Magnet links and .torrent files go to a torrent app (Mister Download's torrent engine is the desktop app's). */
    fun open(c: Context, uri: String) {
        if (!Settings.torrentsOut) return c.toast(t("It's a torrent, and Open magnet links and .torrent files with another app is off in Settings.",
            "É um torrent, e abrir magnet links e arquivos .torrent com outro app está desligado em Ajustes."))
        try {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { c.toast(t("No torrent app is installed.", "Nenhum app de torrent instalado.")) }
    }
}
