package com.misterdownload.android

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The extension popup's "Downloads" tab: newest downloads, live, searchable, filtered, with actions. */
class DownloadsFragment : Fragment() {
    /** One line of the list, from this phone's engine or from a paired server. */
    class Row(
        val id: Long, val file: String, val url: String, val filter: String, val status: String,
        val progress: Int, val local: Dl?,
    )

    private class DownloadViewHolder(
        val box: LinearLayout, val name: TextView, val sub: TextView,
        val bar: ProgressBar, val primary: Button, val more: Button,
    ) : RecyclerView.ViewHolder(box)

    private var filter = "all"
    private var search = ""
    private lateinit var adapter: Adapter
    private lateinit var conn: TextView
    private lateinit var note: TextView
    private lateinit var empty: TextView
    private val chips = HashMap<String, Button>()
    private var remoteRows: List<Row> = emptyList()
    private var remoteMsg: String? = null

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        conn = ctx.label("", 12f).apply { setPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), 0) }
        root.addView(ctx.label("Mister Download Manager", 18f, true).apply { setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), 0) })
        root.addView(conn)

        val q = EditText(ctx).apply {
            hint = t("Search downloads", "Buscar downloads"); isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) { search = e?.toString().orEmpty(); refresh() }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }
        root.addView(q, lp().apply { setMargins(ctx.dp(12), 0, ctx.dp(12), 0) })

        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("all" to t("All", "Todos"), "running" to t("Running", "Em andamento"), "done" to t("Done", "Concluídos"),
            "failed" to t("Failed", "Falhas")).forEach { (k, name) ->
            val b = ctx.button(name) { filter = k; refresh() }.apply { textSize = 12f; minWidth = 0; minimumWidth = 0 }
            chips[k] = b; bar.addView(b, lp(0, weight = 1f))
        }
        root.addView(HorizontalScrollView(ctx).apply { addView(bar) })

        note = ctx.label("", 12f).apply { setPadding(ctx.dp(14), ctx.dp(4), ctx.dp(14), ctx.dp(4)); visibility = View.GONE }
        root.addView(note)

        adapter = Adapter()
        val rv = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx); adapter = this@DownloadsFragment.adapter }
        empty = ctx.label("", 14f).apply { gravity = Gravity.CENTER; setPadding(ctx.dp(24), ctx.dp(48), ctx.dp(24), 0) }
        val frame = FrameLayout(ctx)
        frame.addView(rv); frame.addView(empty)
        root.addView(frame, lp(h = 0, weight = 1f))

        val foot = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(ctx.dp(8), 0, ctx.dp(8), 0) }
        foot.addView(ctx.button(t("Clear finished", "Limpar concluídos")) { Actions.clearFinished(ctx) }, lp(0, weight = 1f))
        foot.addView(ctx.button(t("Open Downloads folder", "Abrir pasta Downloads")) { Actions.folder(ctx) }, lp(0, weight = 1f))
        root.addView(foot)
        return root
    }

    override fun onViewCreated(v: View, s: Bundle?) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Store.tick.collect { refresh() } }
                launch {   // a paired server: ask its list now and then (the extension's watch)
                    while (true) {
                        val r = Settings.active()
                        if (r != null) {
                            val x = withContext(Dispatchers.IO) { Remote.list(r) }
                            val arr = x.body?.optJSONArray("downloads")
                            if (x.status == 200 && arr != null) {
                                remoteMsg = null
                                remoteRows = (0 until arr.length()).map { k ->
                                    val o = arr.getJSONObject(k)
                                    val st = o.optString("status")
                                    val size = o.optLong("size", -1); val done = o.optLong("done", o.optLong("received", 0))
                                    Row(o.optLong("id"), o.optString("file"), o.optString("url"), filterOf(st), st.ifBlank { "—" },
                                        if (size > 0) (done * 100 / size).toInt() else -1, null)
                                }.sortedByDescending { it.id }
                            } else {
                                remoteRows = emptyList()
                                remoteMsg = if (x.status == 401) t("Not paired any more.", "Não está mais pareado.")
                                else t("Can't reach the Mister Download Manager at ${r.url}", "Não alcancei o Mister Download Manager em ${r.url}")
                            }
                            refresh()
                        }
                        delay(2000)
                    }
                }
            }
        }
    }

    private fun filterOf(st: String): String = when (st.lowercase()) {
        "downloading", "running", "active", "starting" -> "running"
        "done", "finished", "complete", "completed" -> "done"
        "failed", "error" -> "failed"
        else -> "other"
    }

    private fun localRow(d: Dl): Row {
        val f = when (d.status) { St.RUNNING -> "running"; St.DONE -> "done"; St.FAILED -> "failed"; else -> "other" }
        val pct = if (d.size > 0) (d.done * 100 / d.size).toInt() else -1
        val text = when (d.status) {
            St.RUNNING -> {
                val ytdlp = d.kind == "ytdlp"
                val a = if (ytdlp) "${d.done / 1000}%" else if (d.size > 0) t("${Engine.fmtBytes(d.done)} of ${Engine.fmtBytes(d.size)}", "${Engine.fmtBytes(d.done)} de ${Engine.fmtBytes(d.size)}") else Engine.fmtBytes(d.done)
                val sp = if (d.speed > 0 && !ytdlp) " · ${Engine.fmtBytes(d.speed)}/s" else ""
                val eta = if (d.etaSec >= 0 && !ytdlp) " · " + t("${d.etaSec / 60}:${"%02d".format(d.etaSec % 60)} left", "faltam ${d.etaSec / 60}:${"%02d".format(d.etaSec % 60)}") else ""
                if (d.done == 0L && d.speed == 0L) t("Starting...", "Iniciando...") else a + sp + eta
            }
            St.PAUSED -> t("Paused", "Pausado")
            St.WAITING -> t("Waiting", "Na fila")
            St.FAILED -> t("Failed: ${d.error}", "Falhou: ${d.error}")
            St.DONE -> t("Done", "Concluído") + (if (d.size > 0) " · ${Engine.fmtBytes(d.size)}" else "")
        }
        return Row(d.id, d.file, d.url, f, text, if (d.status == St.DONE) 100 else pct, d)
    }

    private fun refresh() {
        if (!isAdded || view == null) return
        val ctx = requireContext()
        val remote = Settings.active()
        val all = if (remote != null) remoteRows else Store.list().sortedByDescending { it.id }.map { localRow(it) }
        val words = search.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        val matching = all.filter { r -> words.all { r.file.lowercase().contains(it) || r.url.lowercase().contains(it) } }
        val counts = mapOf("all" to matching.size, "running" to matching.count { it.filter == "running" },
            "done" to matching.count { it.filter == "done" }, "failed" to matching.count { it.filter == "failed" })
        val names = mapOf("all" to t("All", "Todos"), "running" to t("Running", "Em andamento"), "done" to t("Done", "Concluídos"), "failed" to t("Failed", "Falhas"))
        chips.forEach { (k, b) -> b.text = "${names[k]} ${counts[k]}"; b.isEnabled = k != filter }
        val rows = if (filter == "all") matching else matching.filter { it.filter == filter }
        adapter.submit(rows)

        val running = Store.list().count { it.status == St.RUNNING }
        conn.text = if (remote != null) t("Sending to ${remote.url}", "Enviando para ${remote.url}")
        else t("Connected", "Conectado") + (if (running > 0) " · " + t("$running downloading now", "$running baixando agora") else "") +
            (if (!Settings.take) " · " + t("Paused", "Pausado") else "")
        note.visibility = if (remote != null) View.VISIBLE else View.GONE
        note.text = remoteMsg ?: t("These are the downloads of the Mister Download Manager at ${remote?.url}. Open their files there.",
            "Estes são os downloads do Mister Download Manager em ${remote?.url}. Abra os arquivos lá.")
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when {
            all.isEmpty() -> t("No downloads yet\nWhat you download with Mister Download shows up here.", "Nenhum download ainda\nO que você baixar com o Mister Download aparece aqui.")
            words.isNotEmpty() -> t("Nothing matches", "Nada encontrado")
            else -> t("Nothing matches", "Nada encontrado")
        }
    }

    private inner class Adapter : RecyclerView.Adapter<DownloadViewHolder>() {
        private var rows: List<Row> = emptyList()
        fun submit(r: List<Row>) { rows = r; notifyDataSetChanged() }

        override fun onCreateViewHolder(p: ViewGroup, viewType: Int): DownloadViewHolder {
            val c = p.context
            val box = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(c.dp(14), c.dp(8), c.dp(6), c.dp(8))
                layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT) }
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            val name = c.label("", 15f, true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
            val sub = c.label("", 12f)
            val bar = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
            col.addView(name); col.addView(sub); col.addView(bar, lp(h = c.dp(10)))
            val primary = c.button("") {}.apply { minWidth = 0; minimumWidth = 0 }
            val more = c.button("⋯") {}.apply { minWidth = 0; minimumWidth = 0 }
            box.addView(col, lp(0, weight = 1f)); box.addView(primary); box.addView(more)
            return DownloadViewHolder(box, name, sub, bar, primary, more)
        }

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(h: DownloadViewHolder, pos: Int) {
            val r = rows[pos]; val ctx = h.box.context; val d = r.local
            h.name.text = r.file.ifBlank { r.url }
            h.sub.text = r.status
            h.bar.isIndeterminate = r.progress < 0 && r.filter == "running"
            h.bar.progress = r.progress.coerceAtLeast(0)
            h.bar.visibility = if (r.filter == "running" || r.filter == "other") View.VISIBLE else View.GONE
            h.box.setOnClickListener(null)
            if (d == null) {   // on a server: pause / start / remove only
                val remote = Settings.active() ?: return
                h.primary.text = if (r.filter == "running") "⏸" else "▶"
                h.primary.setOnClickListener {
                    val action = if (r.filter == "running") "pause" else "start"
                    lifecycleScope.launch { val ok = withContext(Dispatchers.IO) { Remote.act(remote, action, r.id) }
                        if (!ok) ctx.toast(t("That can't be done to this download now.", "Isso não pode ser feito agora.")) }
                }
                h.more.setOnClickListener {
                    PopupMenu(ctx, h.more).apply {
                        menu.add(t("Copy link", "Copiar link")).setOnMenuItemClickListener { Actions.copyLink(ctx, r.url); true }
                        menu.add(t("Remove from list", "Remover da lista")).setOnMenuItemClickListener {
                            lifecycleScope.launch { withContext(Dispatchers.IO) { Remote.act(remote, "remove", r.id) } }; true }
                    }.show()
                }
                return
            }
            h.primary.text = when (d.status) { St.RUNNING, St.WAITING -> "⏸"; St.PAUSED, St.FAILED -> "▶"; St.DONE -> t("Open", "Abrir") }
            h.primary.setOnClickListener {
                when (d.status) {
                    St.RUNNING, St.WAITING -> Engine.pause(d.id)
                    St.PAUSED, St.FAILED -> Engine.resume(d.id)
                    St.DONE -> Actions.open(ctx, d)
                }
            }
            if (d.status == St.DONE) h.box.setOnClickListener { Actions.open(ctx, d) }
            h.more.setOnClickListener {
                PopupMenu(ctx, h.more).apply {
                    fun item(title: String, f: () -> Unit) { menu.add(title).setOnMenuItemClickListener { f(); true } }
                    if (d.status == St.DONE) {
                        item(t("Open", "Abrir")) { Actions.open(ctx, d) }
                        item(t("Show in folder", "Mostrar na pasta")) { Actions.folder(ctx) }
                        item(t("Share...", "Compartilhar...")) { Actions.share(ctx, d) }
                        item(t("Copy file", "Copiar arquivo")) { Actions.copyFile(ctx, d) }
                    }
                    item(t("Copy link", "Copiar link")) { Actions.copyLink(ctx, d.url) }
                    if (d.status != St.RUNNING) {
                        item(t("Download again", "Baixar de novo")) { Engine.again(d.id); ctx.toast(t("Downloading ${d.file} again", "Baixando ${d.file} de novo")) }
                        item(t("Remove from list", "Remover da lista")) { Engine.remove(d.id, false); ctx.toast(t("${d.file} removed from the list", "${d.file} removido da lista")) }
                        if (d.status == St.DONE) item(t("Delete file...", "Apagar arquivo...")) { Actions.deleteFile(ctx, d) }
                    } else item(t("Pause", "Pausar")) { Engine.pause(d.id) }
                }.show()
            }
        }
    }
}
