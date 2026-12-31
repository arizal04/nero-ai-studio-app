package id.nero.aistudio

import android.app.Activity
import android.content.ContentValues
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.text.Editable
import android.text.TextWatcher
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.concurrent.thread

/**
 * NERO AI Studio v5 — layar awal dan grup Worker gaya WhatsApp, info grup,
 * pemantau limit 10 akun Muse, dan chat per pekerja.
 *
 * Data limit diambil dari resepsionis Cloudflare Worker GET /api/dashboard.
 * Layar grup memakai GET/POST /api/discussions dan
 * POST /api/discussions/{id}/messages untuk diskusi tim dengan @nama.
 * Tap avatar pekerja membuka layar chat: pesan dikirim sebagai tugas
 * POST /api/tasks dengan preferred_worker_id pekerja itu, lalu aplikasi
 * memantau GET /api/tasks/{id} sampai pekerja menjawab pada jadwalnya
 * (sekitar tiap 15 menit). Riwayat chat disimpan lokal per pekerja.
 *
 * Kunci admin dimasukkan sekali oleh pengguna di layar pengaturan dan
 * disimpan terenkripsi; tidak ada kunci di kode dan kunci tidak pernah
 * ditampilkan lagi setelah disimpan.
 */
class MainActivity : Activity() {

    private val baseUrl = "https://nero-ai-studio.arizalfirmansyah04.workers.dev"

    private val bg = Color.parseColor("#0E1119")
    private val cardBg = Color.parseColor("#1B2130")
    private val cardBgSoft = Color.parseColor("#232B3D")
    private val textMain = Color.parseColor("#F5F7FA")
    private val textMuted = Color.parseColor("#9AA4B5")
    private val accent = Color.parseColor("#F5A623")
    private val green = Color.parseColor("#3ECF6E")
    private val yellow = Color.parseColor("#F5C542")
    private val red = Color.parseColor("#F0544F")
    private val darkText = Color.parseColor("#10131A")
    // Palet grup chat gaya WhatsApp (mode gelap).
    private val waHeader = Color.parseColor("#1F2C34")
    private val waChatBg = Color.parseColor("#0B141A")
    private val waBubbleIn = Color.parseColor("#1F2C34")
    private val waBubbleOut = Color.parseColor("#005C4B")
    private val waGreen = Color.parseColor("#00A884")
    private val waMuted = Color.parseColor("#8696A0")

    private var vpnDismissed = false
    private var lastData: JSONObject? = null
    private var statusMessage: String? = null
    private var currentScreen = "main"
    private var chatReturnToGroup = false
    private var lastDiscussions: JSONObject? = null
    private var lastDiscussionDetail: JSONObject? = null
    private var currentDiscussionId: String? = null
    private var groupStatusMessage: String? = null
    private var groupDraft = ""
    private var lastGroupSignature = ""
    private var groupPolling = false
    private val groupPollRunnable = object : Runnable {
        override fun run() {
            if (currentScreen != "group") return
            val id = currentDiscussionId
            if (id != null) loadDiscussionDetail(id) else loadDiscussions()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    // Keadaan layar chat yang sedang terbuka (null bila di layar lain).
    private var currentChatWorker: WorkerInfo? = null
    private var chatPolling = false
    private val handler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            val worker = currentChatWorker ?: return
            checkPendingChat(worker)
            if (currentChatWorker != null) {
                handler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }
    }

    private data class WorkerInfo(
        val id: String,
        val name: String,
        val online: Boolean,
        val percentUsed: Double?,
        val percentRemaining: Double?,
        val exhausted: Boolean,
        val resetAt: String?,
        val lastSeenAt: String?,
        val registered: Boolean
    )

    private data class DiscussionInfo(
        val id: String,
        val topic: String,
        val status: String,
        val agentIds: List<String>,
        val maxRounds: Int,
        val turnsCompleted: Int,
        val messageCount: Int,
        val mode: String,
        val updatedAt: String
    )

    private data class ChatMessage(
        val role: String, // "user", "worker", atau "system"
        var text: String,
        val taskId: String?,
        var status: String, // menunggu, diklaim, selesai, menyerah, butuh_persetujuan, gagal_kirim, terkirim
        val createdAt: Long
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadCache()
        // Layar pertama daftar chat seperti membuka WhatsApp.
        showHome()
        if (SecureKeyStore.hasKey(this)) {
            refresh()
            loadDiscussions()
        } else {
            statusMessage =
                "Kunci admin belum diisi. Ketuk ikon pengaturan ⚙ di kanan " +
                    "atas, pilih Cek admin key, lalu tempel kunci adminmu sekali."
            showHome()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            currentChatWorker != null -> closeChat()
            currentScreen != "home" -> showHome()
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }


    // ---------- Layar awal daftar chat (gaya WhatsApp) ----------

    private fun showHome() {
        currentScreen = "home"
        currentChatWorker = null
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)
        val workers = parseWorkers(lastData)
        val registered = workers.filter { it.registered }
        val online = registered.count { it.online }
        val latest = parseDiscussions().firstOrNull()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(waChatBg)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(waHeader)
            setPadding(dp(18), dp(14), dp(8), dp(14))
        }
        header.addView(
            text("Nero Studio AI", 22f, textMain, true)
                .apply { layoutParams = weightParams(1f) }
        )
        header.addView(headerIcon("⚙", "Pengaturan") { showHomeSettingsMenu() })
        root.addView(header)

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(8), dp(6), dp(16))
        }
        statusMessage?.let {
            list.addView(systemBubble(it))
            list.addView(spacer(10))
        }
        // Baris grup Worker.
        val snippet = when {
            latest == null -> "Berikan tugas, tim akan berdiskusi dulu"
            latest.status == "selesai" -> "✅ Laporan selesai, menunggu penilaianmu"
            latest.status == "dikerjakan" -> "🛠️ Sedang dikerjakan pelaksana terpilih"
            latest.status == "kesimpulan" -> "🧭 Memutuskan siapa pelaksananya"
            latest.status == "perlu_revisi" -> "🔁 Revisi sedang dikerjakan"
            latest.status == "dinilai_sesuai" -> "✅ Hasil dinilai sesuai"
            else -> latest.topic
        }
        list.addView(chatListRow(
            groupAvatarView(54), "Worker", snippet,
            formatMessageTime(latest?.updatedAt ?: ""),
            if (online > 0) "$online online" else null
        ) {
            showGroup()
            loadDiscussions()
        })
        list.addView(spacer(4))
        list.addView(
            text("Anggota tim — ketuk untuk chat pribadi", 12f, waMuted)
                .apply { setPadding(dp(14), dp(10), dp(14), dp(6)) }
        )
        for (worker in registered) {
            val limit = worker.percentRemaining?.let {
                "Sisa limit ${it.toInt()}%"
            } ?: "Limit belum dilaporkan"
            list.addView(chatListRow(
                avatarView(worker, 54), worker.name,
                if (worker.online) "🟢 Online • $limit" else "⚪ Offline • $limit",
                "", null
            ) {
                chatReturnToGroup = false
                showChat(worker)
            })
        }
        if (registered.isEmpty()) {
            list.addView(systemBubble(
                "Anggota tim belum tampil. Periksa kunci admin lewat " +
                    "ikon pengaturan ⚙, atau segarkan data."
            ))
            list.addView(spacer(10))
            list.addView(pillButton("↻  Segarkan", waGreen, Color.WHITE) {
                refresh(); loadDiscussions()
            })
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setBackgroundColor(waChatBg)
            addView(list)
        }
        root.addView(scroll)
        setContentView(root)
    }

    private fun chatListRow(
        avatar: View,
        title: String,
        snippet: String,
        time: String,
        badge: String?,
        action: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isClickable = true
            isFocusable = true
            contentDescription = title
            setOnClickListener { action() }
        }
        row.addView(avatar)
        row.addView(spacerHorizontal(12))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        texts.addView(text(title, 17f, textMain, true))
        texts.addView(text(snippet, 13f, waMuted).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(texts)
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        if (time.isNotEmpty()) right.addView(text(time, 12f, waGreen))
        badge?.let {
            right.addView(spacer(4))
            right.addView(text(it, 11f, waGreen, true).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#14332A"))
                }
                setPadding(dp(8), dp(2), dp(8), dp(2))
            })
        }
        row.addView(right)
        return row
    }

    private fun showHomeSettingsMenu() {
        val options = arrayOf(
            "➕  Tambahkan akun",
            "🛡️  Peringatan VPN aktif atau belum",
            "🔐  Cek admin key",
            "📊  Dashboard limit"
        )
        AlertDialog.Builder(this)
            .setTitle("Pengaturan")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showAddAccount(parseWorkers(lastData))
                    1 -> showVpnWarning()
                    2 -> checkAdminKey()
                    3 -> showMain()
                }
            }
            .show()
    }

    private fun showVpnWarning() {
        AlertDialog.Builder(this)
            .setTitle("🛡️ Peringatan VPN")
            .setMessage(
                "Aplikasi tidak bisa memastikan VPN kamu aktif atau belum, " +
                    "jadi anggap VPN belum aktif sampai kamu memeriksanya " +
                    "sendiri di aplikasi VPN ponselmu.\n\n" +
                    "Panduan: aktifkan VPN dengan region yang didukung " +
                    "sebelum membuka Muse atau video generator, lalu " +
                    "kembali ke aplikasi ini. Grup Worker tetap bisa " +
                    "dibaca tanpa VPN karena datanya dari resepsionis."
            )
            .setPositiveButton("Mengerti", null)
            .show()
    }

    private fun checkAdminKey() {
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("🔐 Cek admin key")
                .setMessage("Kunci admin belum tersimpan di ponsel ini.")
                .setPositiveButton("Isi kunci admin") { _, _ -> showSettings() }
                .setNegativeButton("Batal", null)
                .show()
            return
        }
        toast("Memeriksa kunci admin...")
        thread {
            var ok = false
            var detail = ""
            try {
                val (code, body) = httpRequest("GET", "/api/dashboard", key, null)
                ok = code in 200..299
                detail = if (ok) {
                    val count = JSONObject(body).optJSONArray("workers")
                        ?.length() ?: 0
                    "Kunci admin berhasil. Resepsionis menjawab dan " +
                        "memuat $count slot pekerja."
                } else {
                    "Kunci admin ditolak resepsionis (kode $code). " +
                        "Periksa lagi kunci yang kamu tempel."
                }
            } catch (e: Exception) {
                detail = "Resepsionis tidak terjangkau. Periksa koneksi " +
                    "atau VPN, lalu coba lagi."
            }
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle(if (ok) "✅ Admin key berhasil" else "❌ Admin key gagal")
                    .setMessage(detail)
                    .setPositiveButton("OK") { _, _ ->
                        if (ok) { refresh(); loadDiscussions() }
                    }
                    .show()
            }
        }
    }

    // ---------- Dashboard limit ----------

    private fun showMain() {
        currentScreen = "main"
        currentChatWorker = null
        currentDiscussionId = null
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }

        root.addView(pillButton("←  Kembali", cardBgSoft, textMain) {
            showHome()
        })
        root.addView(spacer(12))
        root.addView(headerCard())
        root.addView(spacer(14))

        if (!vpnDismissed) {
            root.addView(vpnBanner())
            root.addView(spacer(12))
        }

        val workers = parseWorkers(lastData)
        root.addView(groupEntryCard())
        root.addView(spacer(12))
        root.addView(taskQueueCard())
        root.addView(spacer(12))
        root.addView(recommendationCard(workers))
        root.addView(spacer(12))

        statusMessage?.let {
            root.addView(infoCard(it))
            root.addView(spacer(12))
        }

        val lastFetched = getSharedPreferences(CACHE_PREFS, MODE_PRIVATE)
            .getLong(KEY_LAST_FETCHED, 0L)
        if (lastFetched > 0L) {
            root.addView(
                text(
                    "🕐 Data terakhir diambil: " + formatLocalTime(lastFetched),
                    12f, textMuted
                )
            )
            root.addView(spacer(8))
        }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        buttonRow.addView(pillButton("↻  Segarkan", accent, darkText) { refresh() },
            weightParams(1f))
        buttonRow.addView(spacerHorizontal(10))
        buttonRow.addView(pillButton("⚙  Pengaturan", cardBgSoft, textMain) {
            showSettings()
        }, weightParams(1f))
        root.addView(buttonRow)
        root.addView(spacer(16))

        root.addView(text("🤖  Tim AI kamu — ketuk avatar untuk chat", 15f, textMain, true))
        root.addView(spacer(10))

        for (worker in workers) {
            root.addView(workerCard(worker))
            root.addView(spacer(10))
        }

        root.addView(addAccountCard(workers))
        root.addView(spacer(14))
        root.addView(regionCard(lastData))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        }
        setContentView(scroll)
    }

    private fun headerCard(): View {
        val shape = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.parseColor("#F5A623"),
                Color.parseColor("#F56E8C"),
                Color.parseColor("#B07FF5")
            )
        ).apply { cornerRadius = dp(20).toFloat() }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        titleBox.addView(text("🐱 NERO AI Studio", 24f, Color.WHITE, true))
        titleBox.addView(
            text("Ruang grup, limit & chat 10 akun Muse", 13f, Color.WHITE)
        )
        box.addView(titleBox)
        box.addView(plusButton { showPlusMenu() })
        return box
    }

    private fun plusButton(action: () -> Unit): View {
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return TextView(this).apply {
            text = "+"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(darkText)
            gravity = Gravity.CENTER
            background = circle
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            contentDescription = "Opsi tambah"
            setOnClickListener { action() }
        }
    }

    private fun showPlusMenu() {
        val workers = parseWorkers(lastData)
        val options = arrayOf(
            "💬  Buka grup chat",
            "👥  Berikan tugas baru (diskusi + eksekusi)",
            "🧑  Tambahkan akun",
            "↻  Segarkan data",
            "⚙  Pengaturan kunci admin"
        )
        AlertDialog.Builder(this)
            .setTitle("Mau apa?")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> { showGroup(); loadDiscussions() }
                    1 -> showCreateDiscussion()
                    2 -> showAddAccount(workers)
                    3 -> { refresh(); loadDiscussions() }
                    4 -> showSettings()
                }
            }
            .show()
    }

    private fun vpnBanner(): View {
        val box = card(Color.parseColor("#3A2E14"))
        box.addView(text("🛡️  VPN Belum aktif", 16f, accent, true))
        box.addView(spacer(4))
        box.addView(
            text(
                "Aplikasi tidak bisa memastikan status VPN dari dalam " +
                    "aplikasi. Periksa VPN-mu dan nyalakan sebelum memakai " +
                    "video generator, agar region yang dipakai sesuai saran.",
                13f, textMuted
            )
        )
        box.addView(spacer(10))
        box.addView(pillButton("✓  VPN sudah aktif", accent, darkText) {
            vpnDismissed = true
            showGroup()
        })
        return box
    }

    private fun recommendationCard(workers: List<WorkerInfo>): View {
        val box = card(cardBg)
        box.addView(text("⭐  Pakai berikutnya", 16f, textMain, true))
        box.addView(spacer(4))
        val best = workers
            .filter { it.registered && !it.exhausted && it.percentRemaining != null }
            .maxWithOrNull(
                compareBy<WorkerInfo> { it.online }
                    .thenBy { it.percentRemaining ?: 0.0 }
            )
        if (best == null) {
            box.addView(
                text(
                    "Belum ada rekomendasi. Isi kunci admin dan segarkan data, " +
                        "atau tunggu pekerja melaporkan sisa limitnya.",
                    13f, textMuted
                )
            )
        } else {
            box.addView(
                text(
                    "${animalFor(best)} ${best.name} — sisa limit " +
                        "${formatPercent(best.percentRemaining)}" +
                        if (best.online) ", sedang online. Ketuk kartunya untuk chat!"
                        else ", saat ini offline.",
                    14f, green
                )
            )
        }
        return box
    }

    private fun workerCard(worker: WorkerInfo): View {
        val slotColor = slotColor(worker)
        val box = card(cardBg)
        box.isClickable = true
        box.isFocusable = true
        box.setOnClickListener {
            if (worker.registered) {
                showChat(worker)
            } else {
                showAddAccount(parseWorkers(lastData))
            }
        }

        // Nama AI di bagian atas, di atas avatar.
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(
            text(worker.name, 19f, textMain, true).apply {
                layoutParams = weightParams(1f)
            }
        )
        nameRow.addView(statusPill(worker))
        box.addView(nameRow)
        box.addView(spacer(10))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        body.addView(avatarWithPercent(worker, slotColor))
        body.addView(spacerHorizontal(14))

        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        // Gelembung ucapan di samping avatar.
        side.addView(speechBubble(worker))
        side.addView(spacer(8))
        if (!worker.registered) {
            side.addView(
                text(
                    "Slot cadangan. Ketuk untuk cara mendaftarkan akun ini.",
                    13f, textMuted
                )
            )
        } else if (worker.percentRemaining == null) {
            side.addView(text("⚡ Sisa limit belum diketahui.", 13f, textMuted))
        } else {
            side.addView(
                text(
                    "⚡ Sisa ${formatPercent(worker.percentRemaining)}" +
                        "  •  Terpakai ${formatPercent(worker.percentUsed)}",
                    13f, textMain
                )
            )
            side.addView(spacer(6))
            side.addView(limitBar(worker.percentRemaining))
        }
        body.addView(side)
        body.addView(spacerHorizontal(8))
        body.addView(text("💬", 22f, textMain))
        box.addView(body)

        if (worker.registered) {
            val exhaustedNow = worker.exhausted ||
                (worker.percentRemaining ?: 1.0) <= 0.0
            if (exhaustedNow) {
                box.addView(spacer(8))
                box.addView(text("🔴 Limit habis", 14f, red, true))
            }
            worker.resetAt?.let {
                box.addView(spacer(4))
                box.addView(text("🕐 Reset: " + formatReset(it), 13f, textMuted))
            }
            worker.lastSeenAt?.let {
                box.addView(
                    text("👀 Terakhir terlihat: " + formatReset(it), 12f, textMuted)
                )
            }
        }
        return box
    }

    private fun statusPill(worker: WorkerInfo): View {
        val (label, color) = when {
            !worker.registered -> "○ Belum terdaftar" to textMuted
            worker.online -> "● Online" to green
            else -> "● Offline" to red
        }
        val shape = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(cardBgSoft)
            setStroke(dp(1), color)
        }
        return TextView(this).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            background = shape
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
    }

    private fun speechBubble(worker: WorkerInfo): View {
        val remaining = worker.percentRemaining
        val (message, color) = when {
            !worker.registered -> "Aku belum terdaftar, daftarkan aku ya! ➕" to textMuted
            worker.exhausted || (remaining != null && remaining < 10.0) ->
                "Aku sudah mencapai batasku :(" to red
            remaining == null -> "Limitku belum dilaporkan" to textMuted
            else -> "Aku siap membantu!" to green
        }
        val shape = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(cardBgSoft)
        }
        return TextView(this).apply {
            text = "💬 \"$message\""
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            background = shape
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
    }

    private fun avatarWithPercent(worker: WorkerInfo, slotColor: Int): View {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84))
        }
        val face = avatarView(worker, 84)
        face.layoutParams = FrameLayout.LayoutParams(dp(84), dp(84))
        frame.addView(face)

        // Lencana persentase sisa limit menempel di avatar.
        val percentText = when {
            !worker.registered -> "baru"
            worker.percentRemaining == null -> "?%"
            else -> formatPercent(worker.percentRemaining)
        }
        val badgeColor = when {
            !worker.registered -> textMuted
            worker.percentRemaining == null -> textMuted
            worker.percentRemaining > 50 -> green
            worker.percentRemaining > 20 -> yellow
            else -> red
        }
        val badgeShape = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(badgeColor)
            setStroke(dp(2), bg)
        }
        val badge = TextView(this).apply {
            text = percentText
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(darkText)
            gravity = Gravity.CENTER
            background = badgeShape
            setPadding(dp(8), dp(2), dp(8), dp(2))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
        }
        frame.addView(badge)
        return frame
    }

    private fun limitBar(percentRemaining: Double): View {
        val bar = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = percentRemaining.toInt().coerceIn(0, 100)
            progressDrawable?.setTint(
                when {
                    percentRemaining > 50 -> green
                    percentRemaining > 20 -> yellow
                    else -> red
                }
            )
        }
        bar.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(10)
        )
        return bar
    }

    private fun addAccountCard(workers: List<WorkerInfo>): View {
        val registered = workers.count { it.registered }
        val shape = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(2), accent)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape
            setPadding(dp(16), dp(16), dp(16), dp(16))
            isClickable = true
            isFocusable = true
            setOnClickListener { showAddAccount(workers) }
        }
        box.addView(plusButton { showAddAccount(workers) })
        box.addView(spacerHorizontal(14))
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        labels.addView(text("Tambahkan akun", 16f, accent, true))
        labels.addView(
            text("$registered dari 10 slot terisi", 13f, textMuted)
        )
        box.addView(labels)
        return box
    }

    private fun regionCard(data: JSONObject?): View {
        val box = card(cardBg)
        box.addView(text("🌍  Saran region video generator", 16f, textMain, true))
        box.addView(spacer(2))
        box.addView(text("Belum terverifikasi", 12f, accent, true))
        box.addView(spacer(4))
        val regions = data?.optJSONArray("recommended_regions")
        if (regions == null || regions.length() == 0) {
            box.addView(
                text(
                    "Belum ada daftar region dari resepsionis. " +
                        "Gunakan region yang selama ini terbukti bisa untuk akunmu.",
                    13f, textMuted
                )
            )
        } else {
            val names = (0 until regions.length()).joinToString(", ") {
                regions.optString(it)
            }
            box.addView(text(names, 14f, textMain))
        }
        return box
    }

    private fun infoCard(message: String): View {
        val box = card(Color.parseColor("#2E2A14"))
        box.addView(text("ℹ️  $message", 13f, yellow))
        return box
    }

    // ---------- Layar grup tim ----------

    private fun groupEntryCard(): View {
        val box = card(Color.parseColor("#1E2A3A"))
        box.isClickable = true
        box.isFocusable = true
        box.setOnClickListener { showGroup(); loadDiscussions() }
        box.addView(text("💬  Grup Chat Tim", 18f, textMain, true))
        box.addView(spacer(4))
        box.addView(
            text(
                "Diskusi Nero, Momo, Yuki, dan anggota berikutnya dalam satu " +
                    "ruang. Beri topik, pakai @nama untuk memanggil anggota, " +
                    "lalu koordinator menyimpulkan hasilnya.",
                13f, textMuted
            )
        )
        box.addView(spacer(10))
        box.addView(pillButton("💬  Buka grup chat", accent, darkText) { showGroup(); loadDiscussions() })
        return box
    }

    private fun taskQueueCard(): View {
        val box = card(cardBg)
        box.addView(text("🧾  Antrean Tugas", 16f, textMain, true))
        box.addView(spacer(6))
        val counts = lastData?.optJSONObject("task_counts")
        if (counts == null) {
            box.addView(
                text(
                    "Belum ada data antrean. Isi kunci admin lalu segarkan data.",
                    13f, textMuted
                )
            )
        } else {
            val labels = listOf(
                "menunggu" to "⏳ Menunggu",
                "diklaim" to "📌 Ditugaskan",
                "berjalan" to "🔄 Dikerjakan",
                "selesai" to "✅ Selesai",
                "gagal" to "❌ Gagal",
                "menyerah" to "🏳️ Menyerah",
                "butuh_persetujuan" to "⚠️ Butuh persetujuan"
            )
            val line = labels.joinToString("   ") { (key, label) ->
                "$label: ${counts.optInt(key, 0)}"
            }
            box.addView(text(line, 13f, textMain))
        }
        return box
    }

    private fun adminCard(workers: List<WorkerInfo>): View {
        val registered = workers.count { it.registered }
        val box = card(cardBg)
        box.addView(text("🛠️  Admin Tim", 16f, textMain, true))
        box.addView(spacer(4))
        box.addView(
            text(
                "$registered dari 10 anggota terdaftar. Tambah akun dilakukan " +
                    "dengan panduan di tombol (+): buat kunci pekerja, kirim " +
                    "hash-nya ke Nero untuk didaftarkan, lalu tempel kunci asli " +
                    "hanya di halaman aman konektor akun baru.",
                13f, textMuted
            )
        )
        box.addView(spacer(4))
        box.addView(
            text(
                "Catatan jujur: ubah nama, nonaktifkan, dan hapus anggota dari " +
                    "aplikasi belum tersedia karena endpoint adminnya belum ada " +
                    "di resepsionis. Untuk sekarang perubahan itu lewat Nero.",
                12f, yellow
            )
        )
        return box
    }

    // ---------- Grup chat tim (gaya grup WhatsApp) ----------
    //
    // Layar pertama aplikasi: satu ruang grup seperti grup WhatsApp.
    // Pengguna tinggal menulis pesan; pesan diteruskan ke diskusi grup
    // terakhir di resepsionis (POST /api/discussions/{id}/messages),
    // atau membuat diskusi baru (POST /api/discussions) bila belum ada.
    // Tanpa @nama, resepsionis memilih peserta yang limitnya paling
    // aman untuk menjawab; dengan @nama, anggota itu yang dipanggil.
    // Menu "Minta semua menjawab" membuat diskusi baru tempat semua
    // peserta bergiliran bicara lalu koordinator menyimpulkan.
    // Balasan menunggu jadwal pekerja sekitar tiap 15 menit, jadi
    // tidak seketika dan tidak bersamaan.

    private fun showGroup() {
        currentScreen = "group"
        currentChatWorker = null
        handler.removeCallbacks(pollRunnable)

        val workers = parseWorkers(lastData)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(waChatBg)
        }
        root.addView(groupHeader(workers))

        if (!vpnDismissed) {
            root.addView(vpnStrip())
        }

        val messageBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(6))
        }
        val detail = lastDiscussionDetail
        val messages = detail?.optJSONArray("messages")
        if (messages == null || messages.length() == 0) {
            messageBox.addView(
                systemBubble(
                    "👋 Selamat datang di grup Worker!\n\n" +
                        "Berikan tugas di bawah. Semua AI akan berdiskusi " +
                        "dulu membahas idenya dan memutuskan siapa yang " +
                        "mengerjakan, baru tugas dieksekusi dan hasilnya " +
                        "dilaporkan di grup ini.\n\n" +
                        "⏳ Tiap AI memeriksa grup sekitar tiap 15 menit, " +
                        "jadi balasan tidak seketika."
                )
            )
        } else {
            var lastDate = ""
            for (i in 0 until messages.length()) {
                val item = messages.optJSONObject(i) ?: continue
                val date = formatMessageDate(item.optString("created_at", ""))
                if (date.isNotEmpty() && date != lastDate) {
                    lastDate = date
                    messageBox.addView(dateChip(date))
                    messageBox.addView(spacer(8))
                }
                messageBox.addView(groupMessageBubble(item, workers))
                messageBox.addView(spacer(6))
            }
        }
        groupStatusMessage?.let {
            messageBox.addView(spacer(4))
            messageBox.addView(systemBubble(it))
        }
        groupStageLabel(detail, workers)?.let {
            messageBox.addView(spacer(4))
            messageBox.addView(dateChip(it))
            messageBox.addView(spacer(6))
        }
        pendingReplyLabel(detail, workers)?.let {
            messageBox.addView(spacer(4))
            messageBox.addView(systemBubble(it))
        }
        reportActionRow(detail)?.let {
            messageBox.addView(spacer(8))
            messageBox.addView(it)
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setBackgroundColor(waChatBg)
            addView(messageBox)
        }
        root.addView(scroll)

        // Kotak tulis membulat + tombol kirim bulat, seperti WhatsApp.
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(8), dp(6), dp(8), dp(10))
            setBackgroundColor(waChatBg)
        }
        val input = EditText(this).apply {
            hint = "Berikan tugas"
            setTextColor(textMain)
            setHintTextColor(waMuted)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(waBubbleIn)
            }
            setPadding(dp(18), dp(12), dp(18), dp(12))
            layoutParams = weightParams(1f)
            if (groupDraft.isNotEmpty()) {
                setText(groupDraft)
                setSelection(groupDraft.length)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence?, start: Int, count: Int, after: Int
                ) = Unit

                override fun onTextChanged(
                    s: CharSequence?, start: Int, before: Int, count: Int
                ) {
                    groupDraft = s?.toString().orEmpty()
                }

                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        inputRow.addView(input)
        inputRow.addView(spacerHorizontal(8))
        inputRow.addView(TextView(this).apply {
            text = "➤"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(waGreen)
            }
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
            contentDescription = "Berikan tugas ke grup Worker"
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val value = input.text.toString().trim()
                if (value.isEmpty()) {
                    toast("Tugas masih kosong.")
                } else {
                    groupDraft = ""
                    input.setText("")
                    sendGroupMessage(value)
                }
            }
        })
        root.addView(inputRow)

        setContentView(root)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        startGroupPolling()
    }

    private fun groupHeader(workers: List<WorkerInfo>): View {
        val registered = workers.filter { it.registered }
        val online = registered.count { it.online }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(waHeader)
            setPadding(dp(10), dp(10), dp(6), dp(10))
        }
        bar.addView(headerIcon("←", "Kembali ke daftar chat") { showHome() })
        val titleArea = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = weightParams(1f)
            isClickable = true
            isFocusable = true
            contentDescription = "Info grup Worker"
            setOnClickListener { showGroupInfo() }
        }
        titleArea.addView(groupAvatarView(46))
        titleArea.addView(spacerHorizontal(10))
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        titles.addView(text("Worker", 18f, textMain, true))
        val names = (listOf("Kamu") + registered.map { it.name })
            .joinToString(", ")
        titles.addView(
            text(
                if (registered.isEmpty()) "ketuk untuk info grup"
                else "$names • $online online",
                12f, waMuted
            ).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
        )
        titleArea.addView(titles)
        bar.addView(titleArea)
        bar.addView(headerIcon("⋮", "Menu grup") { showGroupMenu() })
        return bar
    }

    private fun headerIcon(label: String, description: String, action: () -> Unit): View =
        TextView(this).apply {
            text = label
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(48))
            contentDescription = description
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun vpnStrip(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#182229"))
            setPadding(dp(14), dp(8), dp(8), dp(8))
        }
        row.addView(
            text(
                "🛡️ VPN Belum aktif — aplikasi tidak bisa memastikan " +
                    "status VPN. Periksa VPN-mu sebelum memakai video generator.",
                12f, waMuted
            ).apply { layoutParams = weightParams(1f) }
        )
        row.addView(TextView(this).apply {
            text = "✕"
            textSize = 16f
            setTextColor(waMuted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            contentDescription = "Tutup pemberitahuan VPN"
            isClickable = true
            setOnClickListener {
                vpnDismissed = true
                showGroup()
            }
        })
        return row
    }

    private fun showGroupMenu() {
        val options = arrayOf(
            "ℹ️  Info grup",
            "👥  Berikan tugas baru (diskusi + eksekusi)",
            "💾  Simpan hasil diskusi",
            "↻  Segarkan",
            "📊  Dashboard limit",
            "⚙  Pengaturan kunci admin"
        )
        AlertDialog.Builder(this)
            .setTitle("Worker")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showGroupInfo()
                    1 -> showCreateDiscussion()
                    2 -> saveDiscussionToDevice()
                    3 -> {
                        refresh()
                        currentDiscussionId?.let {
                            loadDiscussionDetail(it, manual = true)
                        } ?: loadDiscussions()
                    }
                    4 -> showMain()
                    5 -> showSettings()
                }
            }
            .show()
    }

    // ---------- Info grup (ketuk header grup) ----------

    private fun showGroupInfo() {
        currentScreen = "groupInfo"
        currentChatWorker = null
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)

        val workers = parseWorkers(lastData)
        val registered = workers.filter { it.registered }
        val coordinatorId = lastDiscussionDetail
            ?.optJSONObject("discussion")
            ?.optString("coordinator_worker_id", "")
            ?.ifEmpty { null }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(waChatBg)
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(headerIcon("←", "Kembali ke grup") { showGroup() })
        topBar.addView(text("Info grup", 18f, textMain, true))
        root.addView(topBar)
        root.addView(spacer(18))

        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        center.addView(groupAvatarView(120))
        center.addView(spacer(12))
        center.addView(text("Worker", 24f, textMain, true))
        center.addView(spacer(4))
        center.addView(
            text(
                "Grup • ${registered.size + 1} anggota " +
                    "(${registered.size} AI + kamu, kapasitas 10 AI)",
                13f, waMuted
            )
        )
        center.addView(spacer(10))
        center.addView(
            text(
                "Tim AI kamu dalam satu grup. Tulis tugas atau pertanyaan, " +
                    "AI menjawab bergiliran sesuai sisa limit, saling " +
                    "mengkritik, lalu koordinator menyimpulkan hasilnya.",
                14f, textMain
            ).apply { gravity = Gravity.CENTER }
        )
        root.addView(center)
        root.addView(spacer(20))

        root.addView(infoActionRow("↻", "Segarkan data") {
            refresh()
            loadDiscussions()
            toast("Mengambil data terbaru...")
        })
        root.addView(infoActionRow("👥", "Berikan tugas baru (diskusi + eksekusi)") {
            showCreateDiscussion()
        })
        root.addView(infoActionRow("➕", "Tambahkan akun") {
            showAddAccount(workers)
        })
        root.addView(infoActionRow("💾", "Simpan hasil diskusi ke Download") {
            saveDiscussionToDevice()
        })
        root.addView(infoActionRow("📊", "Dashboard limit & antrean tugas") {
            showMain()
        })
        root.addView(infoActionRow("⚙", "Pengaturan kunci admin") {
            showSettings()
        })
        root.addView(spacer(18))

        root.addView(
            text("${registered.size + 1} anggota", 15f, waGreen, true)
        )
        root.addView(spacer(8))
        root.addView(youInfoRow())
        for (worker in workers) {
            root.addView(memberInfoRow(worker, coordinatorId))
        }
        root.addView(spacer(14))
        root.addView(adminCard(workers))
        root.addView(spacer(12))
        root.addView(taskQueueCard())
        root.addView(spacer(12))
        root.addView(
            text(
                "Avatar Nero memakai gambar aslinya. Avatar Momo dan Yuki " +
                    "sementara berupa inisial berwarna; kirim file avatar " +
                    "asli mereka ke Nero agar bisa dipasang persis seperti " +
                    "di chat Muse mereka.",
                12f, waMuted
            )
        )

        val scroll = ScrollView(this).apply {
            setBackgroundColor(waChatBg)
            addView(root)
        }
        setContentView(scroll)
    }

    private fun infoActionRow(icon: String, label: String, action: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(12), dp(6), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        row.addView(
            text(icon, 20f, waGreen, true).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(32))
            }
        )
        row.addView(text(label, 16f, textMain))
        return row
    }

    private fun youInfoRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(10), dp(6), dp(10))
        }
        row.addView(
            TextView(this).apply {
                text = "K"
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(darkText)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accent)
                }
                layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
            }
        )
        row.addView(spacerHorizontal(14))
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        labels.addView(text("Kamu", 16f, textMain, true))
        labels.addView(text("Admin grup", 13f, waMuted))
        row.addView(labels)
        return row
    }

    private fun memberInfoRow(worker: WorkerInfo, coordinatorId: String?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(10), dp(6), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (worker.registered) {
                    chatReturnToGroup = true
                    showChat(worker)
                } else {
                    showAddAccount(parseWorkers(lastData))
                }
            }
        }
        row.addView(avatarView(worker, 50))
        row.addView(spacerHorizontal(14))
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        labels.addView(text(worker.name, 16f, textMain, true))
        val role = when {
            !worker.registered -> "Slot kosong — ketuk untuk cara menambah akun"
            worker.id == coordinatorId -> "Koordinator diskusi terakhir"
            worker.id == "muse-1" -> "Ketua tim"
            else -> "Anggota tim"
        }
        val limitText = when {
            !worker.registered -> ""
            worker.percentRemaining == null -> " • sisa limit belum dilaporkan"
            else -> " • sisa limit ${formatPercent(worker.percentRemaining)}"
        }
        val statusText = when {
            !worker.registered -> ""
            worker.online -> " • ● online"
            else -> " • ● offline"
        }
        labels.addView(text(role + statusText + limitText, 13f, waMuted))
        val speech = speechBubble(worker)
        labels.addView(spacer(4))
        labels.addView(speech)
        row.addView(labels)
        if (worker.registered) {
            row.addView(text("💬", 18f, waMuted))
        }
        return row
    }

    // ---------- Avatar ----------

    /**
     * Avatar anggota: Nero memakai gambar aslinya
     * (res/drawable-nodpi/avatar_nero.png). Anggota lain sementara
     * inisial berwarna khasnya; ganti dengan file gambar asli mereka
     * di res/drawable-nodpi/avatar_<nama>.png lalu tambahkan cabang
     * di sini agar persis seperti avatar chat Muse mereka.
     */
    private fun avatarView(worker: WorkerInfo, sizeDp: Int): View {
        if (worker.registered && worker.id == "muse-1") {
            return ImageView(this).apply {
                setImageResource(R.drawable.avatar_nero)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
                contentDescription = "Avatar ${worker.name}"
            }
        }
        val color = slotColor(worker)
        return TextView(this).apply {
            text = if (worker.registered) {
                worker.name.trim().firstOrNull()?.uppercase() ?: "?"
            } else {
                "+"
            }
            textSize = (sizeDp * 0.42f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(darkText)
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(color, darken(color))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            contentDescription = "Avatar ${worker.name}"
        }
    }

    private fun groupAvatarView(sizeDp: Int): View =
        ImageView(this).apply {
            setImageResource(R.drawable.avatar_group)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            contentDescription = "Ikon grup Worker"
        }

    private fun discussionStatusLabel(status: String): String = when (status) {
        "berjalan" -> "💬 Berdiskusi"
        "kesimpulan" -> "🧭 Memutuskan pelaksana"
        "dikerjakan" -> "🛠️ Dikerjakan pelaksana"
        "perlu_revisi" -> "🔁 Perlu revisi"
        "selesai" -> "✅ Selesai, menunggu penilaian"
        "dinilai_sesuai" -> "✅ Dinilai sesuai"
        "menunggu" -> "⏳ Menunggu AI tersedia"
        "butuh_persetujuan" -> "⚠️ Butuh persetujuanmu"
        "gagal" -> "❌ Gagal"
        else -> status
    }

    private fun groupStageLabel(
        detail: JSONObject?,
        workers: List<WorkerInfo>
    ): String? {
        val discussion = detail?.optJSONObject("discussion") ?: return null
        val status = discussion.optString("status", "")
        if (status == "dikerjakan" || status == "perlu_revisi") {
            val tasks = detail.optJSONArray("tasks")
            var executorName: String? = null
            if (tasks != null) {
                for (i in tasks.length() - 1 downTo 0) {
                    val task = tasks.optJSONObject(i) ?: continue
                    val kind = task.optString("kind", "")
                    if (kind == "eksekusi" || kind == "revisi") {
                        val id = task.optString("preferred_worker_id", "")
                        executorName = workers.firstOrNull { it.id == id }?.name ?: id
                        break
                    }
                }
            }
            return if (status == "perlu_revisi") {
                "🔁 Perlu revisi" + (executorName?.let { " • dikerjakan $it" } ?: "")
            } else {
                "🛠️ Dikerjakan oleh ${executorName ?: "pelaksana terpilih"}"
            }
        }
        return discussionStatusLabel(status)
    }

    private fun reportActionRow(detail: JSONObject?): View? {
        val discussion = detail?.optJSONObject("discussion") ?: return null
        if (discussion.optString("status", "") != "selesai") return null
        val messages = detail.optJSONArray("messages") ?: return null
        var hasReport = false
        for (i in 0 until messages.length()) {
            if (messages.optJSONObject(i)?.optString("kind") == "laporan") {
                hasReport = true
            }
        }
        if (!hasReport) return null
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        row.addView(pillButton("✅ Sesuai", waGreen, Color.WHITE) {
            sendFollowupMessage("PENILAIAN: SESUAI — hasil diterima, terima kasih tim!")
        }, weightParams(1f))
        row.addView(spacerHorizontal(8))
        row.addView(pillButton("🔁 Perlu revisi", cardBgSoft, textMain) {
            showRevisionDialog()
        }, weightParams(1f))
        row.addView(spacerHorizontal(8))
        row.addView(pillButton("💾 Simpan", cardBgSoft, textMain) {
            saveDiscussionToDevice()
        }, weightParams(1f))
        return row
    }

    private fun showRevisionDialog() {
        val input = EditText(this).apply {
            hint = "Apa yang perlu diperbaiki?"
            setTextColor(textMain)
            setHintTextColor(textMuted)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
            maxLines = 6
        }
        AlertDialog.Builder(this)
            .setTitle("🔁 Minta revisi")
            .setView(input)
            .setPositiveButton("Kirim revisi") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isEmpty()) toast("Isi revisinya dulu ya.")
                else sendFollowupMessage("REVISI: $value")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showCreateDiscussion() {
        val workers = parseWorkers(lastData).filter { it.registered }
        if (workers.isEmpty()) {
            toast("Belum ada anggota terdaftar. Segarkan data dulu ya.")
            return
        }
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            toast("Kunci admin belum diisi. Buka Pengaturan dulu ya.")
            showSettings()
            return
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(0))
        }
        val topicInput = EditText(this).apply {
            hint = "Topik atau tugas untuk semua anggota..."
            setTextColor(textMain)
            setHintTextColor(textMuted)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
            maxLines = 6
        }
        container.addView(topicInput)
        container.addView(spacer(8))
        container.addView(
            text(
                "Semua peserta yang dipilih akan bergiliran menjawab, " +
                    "lalu peserta pertama menjadi koordinator kesimpulan. " +
                    "Balasan menunggu jadwal tiap AI, sekitar tiap 15 menit.",
                12f, textMuted
            )
        )
        val names = workers.map { it.name }.toTypedArray()
        val checked = BooleanArray(workers.size) { true }
        AlertDialog.Builder(this)
            .setTitle("👥 Berikan tugas ke tim")
            .setView(container)
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Mulai") { _, _ ->
                val topic = topicInput.text.toString().trim()
                val selected = workers.filterIndexed { index, _ -> checked[index] }
                when {
                    topic.isEmpty() -> toast("Topik masih kosong.")
                    selected.isEmpty() -> toast("Pilih minimal satu peserta.")
                    else -> createDiscussion(key, topic, selected)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun createDiscussion(
        key: String,
        topic: String,
        participants: List<WorkerInfo>
    ) {
        groupStatusMessage = "Mengirim ke grup..."
        lastDiscussionDetail = null
        currentDiscussionId = null
        showGroup()
        thread {
            var error: String? = null
            var newId: String? = null
            try {
                val body = JSONObject()
                    .put("topic", topic)
                    .put("mode", "tugas_grup")
                    .put("agent_ids", JSONArray(participants.map { it.id }))
                    .put("coordinator_worker_id", participants.first().id)
                    .put("max_rounds", participants.size)
                val (code, response) = httpRequest("POST", "/api/discussions", key, body)
                if (code in 200..299) {
                    newId = JSONObject(response)
                        .optJSONObject("discussion")?.optString("id", "")
                        ?.ifEmpty { null }
                } else {
                    error = httpErrorLabel(code, response)
                }
            } catch (e: Exception) {
                error = "Resepsionis tidak terjangkau. Periksa koneksi atau VPN."
            }
            runOnUiThread {
                groupStatusMessage = error
                if (newId != null) {
                    showDiscussionDetail(newId)
                } else if (currentScreen == "group") {
                    showGroup()
                }
            }
        }
    }

    private fun loadDiscussions(openId: String? = null) {
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            groupStatusMessage =
                "Kunci admin belum diisi. Ketuk ikon pengaturan ⚙, " +
                    "pilih Cek admin key, lalu tempel kunci adminmu sekali."
            if (currentScreen == "group") showGroup()
            if (currentScreen == "home") showHome()
            return
        }
        thread {
            var error: String? = null
            var data: JSONObject? = null
            try {
                val (code, body) = httpRequest("GET", "/api/discussions", key, null)
                if (code in 200..299) data = JSONObject(body)
                else error = httpErrorLabel(code, body)
            } catch (e: Exception) {
                error = "Resepsionis tidak terjangkau. Periksa koneksi atau VPN."
            }
            runOnUiThread {
                if (data != null) {
                    lastDiscussions = data
                    if (openId == null && currentDiscussionId == null) {
                        groupStatusMessage = null
                    }
                } else {
                    groupStatusMessage = error
                }
                val latestId = parseDiscussions().firstOrNull()?.id
                when {
                    openId != null -> showDiscussionDetail(openId)
                    currentDiscussionId == null && latestId != null &&
                        currentScreen == "group" -> showDiscussionDetail(latestId)
                    currentScreen == "group" -> showGroup()
                    currentScreen == "home" -> showHome()
                }
            }
        }
    }

    private fun parseDiscussions(): List<DiscussionInfo> {
        val array = lastDiscussions?.optJSONArray("discussions")
            ?: return emptyList()
        val list = mutableListOf<DiscussionInfo>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val agents = item.optJSONArray("agent_ids")
            val agentIds = mutableListOf<String>()
            if (agents != null) {
                for (j in 0 until agents.length()) {
                    agentIds.add(agents.optString(j))
                }
            }
            list.add(
                DiscussionInfo(
                    id = item.optString("id"),
                    topic = item.optString("topic", "(tanpa topik)"),
                    status = item.optString("status", ""),
                    agentIds = agentIds,
                    maxRounds = item.optInt("max_rounds", 0),
                    turnsCompleted = item.optInt("turns_completed", 0),
                    messageCount = item.optInt("message_count", 0),
                    mode = item.optString("mode", "group"),
                    updatedAt = item.optString("updated_at", "")
                )
            )
        }
        return list
    }

    private fun showDiscussionDetail(discussionId: String) {
        currentDiscussionId = discussionId
        lastGroupSignature = ""
        showGroup()
        loadDiscussionDetail(discussionId)
    }

    private fun startGroupPolling() {
        handler.removeCallbacks(groupPollRunnable)
        if (currentScreen == "group") {
            handler.postDelayed(groupPollRunnable, POLL_INTERVAL_MS)
        }
    }

    private fun dateChip(label: String): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        wrap.addView(TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(waMuted)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(waHeader)
            }
            setPadding(dp(12), dp(4), dp(12), dp(4))
        })
        return wrap
    }

    private fun groupMessageBubble(item: JSONObject, workers: List<WorkerInfo>): View {
        val sender = item.optString("sender", "?")
        val content = item.optString("content", "")
        val kind = item.optString("kind", "")
        val time = formatMessageTime(item.optString("created_at", ""))
        val displayContent = when {
            content.startsWith("PENILAIAN: SESUAI") ->
                "✅ Hasil sesuai — " + content.substringAfter("—").trim()
                    .ifEmpty { "hasil diterima" }
            content.startsWith("REVISI:") ->
                "🔁 Perlu revisi: " + content.removePrefix("REVISI:").trim()
            else -> content
        }
        if (sender == "ADMIN") {
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(waBubbleOut)
                }
                setPadding(dp(12), dp(8), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(56) }
            }
            bubble.addView(text(displayContent, 16f, textMain))
            if (time.isNotEmpty()) {
                bubble.addView(
                    text("$time  ✓✓", 11f, Color.parseColor("#A7C4BC")).apply {
                        gravity = Gravity.END
                    }
                )
            }
            wrap.addView(bubble)
            return wrap
        }
        if (sender == "ORCHESTRATOR" || kind == "sistem") {
            return systemBubble(content)
        }
        val worker = workers.firstOrNull {
            it.id == item.optString("sender_worker_id") || it.name == sender
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        if (worker != null) {
            val avatar = avatarView(worker, 34)
            avatar.isClickable = true
            avatar.setOnClickListener {
                if (worker.registered) {
                    chatReturnToGroup = true
                    showChat(worker)
                }
            }
            row.addView(avatar)
            row.addView(spacerHorizontal(6))
        }
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(
                    if (kind == "kesimpulan" || kind == "laporan")
                        Color.parseColor("#14332A") else waBubbleIn
                )
                if (kind == "kesimpulan" || kind == "laporan") {
                    setStroke(dp(1), waGreen)
                }
            }
            setPadding(dp(12), dp(8), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(48) }
        }
        val nameColor = worker?.let { slotColor(it) } ?: accent
        bubble.addView(
            text(
                when (kind) {
                    "kesimpulan" -> "$sender • 🧭 Keputusan koordinator"
                    "laporan" -> "$sender • 📋 Laporan hasil"
                    else -> sender
                },
                13f, nameColor, true
            ).apply {
                if (worker != null && worker.registered) {
                    isClickable = true
                    setOnClickListener {
                        chatReturnToGroup = true
                        showChat(worker)
                    }
                }
            }
        )
        bubble.addView(spacer(2))
        bubble.addView(text(content, 16f, textMain))
        if (time.isNotEmpty()) {
            bubble.addView(
                text(time, 11f, waMuted).apply { gravity = Gravity.END }
            )
        }
        row.addView(bubble)
        return row
    }

    private fun pendingReplyLabel(
        detail: JSONObject?,
        workers: List<WorkerInfo>
    ): String? {
        val tasks = detail?.optJSONArray("tasks") ?: return null
        for (i in tasks.length() - 1 downTo 0) {
            val task = tasks.optJSONObject(i) ?: continue
            val status = task.optString("status", "")
            if (status == "menunggu" || status == "diklaim" ||
                status == "berjalan"
            ) {
                val name = workers.firstOrNull {
                    it.id == task.optString("preferred_worker_id")
                }?.name ?: task.optString("preferred_worker_id")
                return "⏳ Menunggu balasan $name " +
                    "(${taskKindLabel(task.optString("kind"))}, " +
                    "${taskStatusLabel(status)}). " +
                    "Pekerja memeriksa grup sekitar tiap 15 menit."
            }
        }
        return null
    }

    private fun taskKindLabel(kind: String): String = when (kind) {
        "giliran_bicara" -> "💬 diskusi ide"
        "kesimpulan" -> "🧭 keputusan pelaksana"
        "eksekusi" -> "🛠️ eksekusi tugas"
        "revisi" -> "🔁 revisi"
        "pesan_admin" -> "💬 balasan pesanmu"
        else -> kind.ifEmpty { "tugas" }
    }

    private fun taskStatusLabel(status: String): String = when (status) {
        "menunggu" -> "⏳ menunggu"
        "diklaim" -> "📌 ditugaskan"
        "berjalan" -> "🔄 dikerjakan"
        "selesai" -> "✅ selesai"
        "gagal" -> "❌ gagal"
        "menyerah" -> "🏳️ menyerah"
        "butuh_persetujuan" -> "⚠️ butuh persetujuanmu"
        else -> status
    }

    private fun loadDiscussionDetail(discussionId: String, manual: Boolean = false) {
        if (groupPolling) return
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            groupStatusMessage = "Kunci admin belum diisi."
            if (currentScreen == "group") showGroup()
            return
        }
        groupPolling = true
        thread {
            var error: String? = null
            var data: JSONObject? = null
            try {
                val (code, body) = httpRequest(
                    "GET", "/api/discussions/$discussionId", key, null
                )
                if (code in 200..299) data = JSONObject(body)
                else error = httpErrorLabel(code, body)
            } catch (e: Exception) {
                error = "Resepsionis tidak terjangkau."
            }
            groupPolling = false
            runOnUiThread {
                if (currentDiscussionId != discussionId) return@runOnUiThread
                if (data != null) {
                    val signature = groupSignature(data)
                    lastDiscussionDetail = data
                    groupStatusMessage = null
                    // Hanya gambar ulang bila ada pesan/status baru,
                    // agar ketikan dan posisi gulir tidak terganggu.
                    if (currentScreen == "group" &&
                        (manual || signature != lastGroupSignature)
                    ) {
                        lastGroupSignature = signature
                        showGroup()
                    }
                } else if (manual) {
                    groupStatusMessage = error
                    if (currentScreen == "group") showGroup()
                }
            }
        }
    }

    private fun groupSignature(detail: JSONObject): String {
        val messages = detail.optJSONArray("messages")
        val count = messages?.length() ?: 0
        val last = if (count > 0) {
            messages?.optJSONObject(count - 1)?.optString("content", "")
                ?.hashCode()?.toString().orEmpty()
        } else {
            ""
        }
        val status = detail.optJSONObject("discussion")
            ?.optString("status", "").orEmpty()
        val tasks = detail.optJSONArray("tasks")
        val lastTaskStatus = if (tasks != null && tasks.length() > 0) {
            tasks.optJSONObject(tasks.length() - 1)
                ?.optString("status", "").orEmpty()
        } else {
            ""
        }
        return "$count|$last|$status|$lastTaskStatus"
    }

    private fun sendGroupMessage(value: String) {
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            toast("Kunci admin belum diisi. Buka Pengaturan dulu ya.")
            showSettings()
            return
        }
        val status = lastDiscussionDetail?.optJSONObject("discussion")
            ?.optString("status", "") ?: ""
        val active = currentDiscussionId != null && status in listOf(
            "berjalan", "kesimpulan", "dikerjakan", "perlu_revisi",
            "menunggu", "butuh_persetujuan"
        )
        if (!active) {
            // Tugas baru: semua anggota aktif berdiskusi dulu, koordinator
            // memutuskan pelaksana, lalu pelaksana mengeksekusi dan melapor.
            val participants = parseWorkers(lastData).filter { it.registered }
            if (participants.isEmpty()) {
                toast("Belum ada anggota terdaftar. Segarkan data dulu ya.")
                refresh()
                return
            }
            createDiscussion(key, value, participants)
            return
        }
        sendFollowupMessage(value)
    }

    private fun sendFollowupMessage(value: String) {
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            toast("Kunci admin belum diisi. Buka Pengaturan dulu ya.")
            showSettings()
            return
        }
        val discussionId = currentDiscussionId ?: run {
            toast("Belum ada tugas grup yang aktif.")
            return
        }
        // Tampilkan pesanmu langsung, seperti WhatsApp; salinan resmi
        // dari resepsionis menggantikannya saat pemuatan berikutnya.
        lastDiscussionDetail?.optJSONArray("messages")?.put(
            JSONObject()
                .put("sender", "ADMIN")
                .put("content", value)
                .put("kind", "pesan_admin")
                .put("created_at", "")
        )
        lastGroupSignature = ""
        showGroup()
        thread {
            var error: String? = null
            try {
                val body = JSONObject().put("message", value)
                val (code, response) = httpRequest(
                    "POST", "/api/discussions/$discussionId/messages", key, body
                )
                if (code !in 200..299) error = httpErrorLabel(code, response)
            } catch (e: Exception) {
                error = "Resepsionis tidak terjangkau. Periksa koneksi atau VPN."
            }
            runOnUiThread {
                groupStatusMessage = error
                loadDiscussionDetail(discussionId, manual = true)
            }
        }
    }

    private fun formatMessageTime(iso: String): String {
        val millis = parseIsoMillis(iso) ?: return ""
        return formatClock(millis)
    }

    private fun formatMessageDate(iso: String): String {
        val millis = parseIsoMillis(iso) ?: return ""
        val format = SimpleDateFormat("EEEE, d MMMM yyyy", Locale("id", "ID"))
        format.timeZone = TimeZone.getTimeZone("Asia/Jakarta")
        return format.format(millis)
    }

    private fun parseIsoMillis(iso: String): Long? {
        if (iso.isEmpty()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (pattern in patterns) {
            try {
                val parser = SimpleDateFormat(pattern, Locale.US)
                parser.timeZone = TimeZone.getTimeZone("UTC")
                return parser.parse(iso)?.time
            } catch (e: Exception) {
                // Coba pola berikutnya.
            }
        }
        return null
    }

    private fun saveDiscussionToDevice() {
        val detail = lastDiscussionDetail
        if (detail == null) {
            toast("Belum ada hasil diskusi untuk disimpan.")
            return
        }
        val discussion = detail.optJSONObject("discussion")
        val topic = discussion?.optString("topic", "Diskusi grup") ?: "Diskusi grup"
        val builder = StringBuilder()
        builder.appendLine("NERO AI Studio — Hasil Diskusi Grup")
        builder.appendLine()
        builder.appendLine("Topik: $topic")
        builder.appendLine(
            "Status: " + discussionStatusLabel(
                discussion?.optString("status", "") ?: ""
            )
        )
        builder.appendLine()
        val messages = detail.optJSONArray("messages")
        if (messages != null) {
            for (i in 0 until messages.length()) {
                val item = messages.optJSONObject(i) ?: continue
                builder.appendLine("${item.optString("sender", "?")}:")
                builder.appendLine(item.optString("content", ""))
                builder.appendLine()
            }
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
            .format(System.currentTimeMillis())
        saveTextToDevice("nero-diskusi-$stamp.txt", builder.toString())
    }

    private fun saveChatToDevice(worker: WorkerInfo) {
        val messages = loadChat(worker.id)
        if (messages.isEmpty()) {
            toast("Belum ada percakapan untuk disimpan.")
            return
        }
        val builder = StringBuilder()
        builder.appendLine("NERO AI Studio — Chat dengan ${worker.name}")
        builder.appendLine()
        for (message in messages) {
            val who = when (message.role) {
                "user" -> "Kamu"
                "worker" -> worker.name
                else -> "Sistem"
            }
            builder.appendLine("$who:")
            builder.appendLine(message.text)
            builder.appendLine()
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
            .format(System.currentTimeMillis())
        saveTextToDevice("nero-chat-${worker.id}-$stamp.txt", builder.toString())
    }

    private fun saveTextToDevice(fileName: String, content: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: throw IllegalStateException("URI kosong")
                contentResolver.openOutputStream(uri)?.use {
                    it.write(content.toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException("Stream kosong")
                toast("💾 Tersimpan di folder Download: $fileName")
            } else {
                val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: filesDir
                File(dir, fileName).writeText(content, Charsets.UTF_8)
                toast("💾 Tersimpan: ${File(dir, fileName).absolutePath}")
            }
        } catch (e: Exception) {
            toast("Gagal menyimpan file: ${e.message}")
        }
    }

    private fun httpErrorLabel(code: Int, body: String): String {
        val serverMessage = try {
            JSONObject(body).optString("error", "")
        } catch (e: Exception) {
            ""
        }
        return when {
            code == 401 || code == 403 ->
                "Kunci admin ditolak resepsionis. Periksa kunci di Pengaturan."
            serverMessage.isNotEmpty() -> "Resepsionis: $serverMessage"
            else -> "Resepsionis menjawab dengan kode $code."
        }
    }

    // ---------- Layar tambah akun ----------

    private fun showAddAccount(workers: List<WorkerInfo>) {
        currentScreen = "add"
        currentChatWorker = null
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)
        val nextSlot = workers.firstOrNull { !it.registered }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }
        root.addView(text("➕  Tambahkan akun", 24f, textMain, true))
        root.addView(spacer(10))
        if (nextSlot == null) {
            root.addView(
                text(
                    "Semua 10 slot sudah terisi. Kapasitas studio penuh untuk saat ini.",
                    14f, textMuted
                )
            )
        } else {
            root.addView(
                text(
                    "Slot berikutnya: ${nextSlot.id} (${nextSlot.name}).\n\n" +
                        "Cara mendaftarkannya sama seperti Momo dulu:\n" +
                        "1. Buat kunci pekerja acak dan simpan di catatan ponsel.\n" +
                        "2. Hitung hash SHA-256 kunci itu, kirim hash-nya ke Nero " +
                        "untuk didaftarkan di resepsionis sebagai ${nextSlot.id}.\n" +
                        "3. Di akun Muse baru, buat konektor ke resepsionis dan " +
                        "tempel kunci aslinya hanya di halaman aman konektor itu.\n" +
                        "4. Minta akun baru membuat jadwal tiap 15 menit: heartbeat, " +
                        "klaim tugas, kerjakan, kirim hasil.\n\n" +
                        "Setelah heartbeat pertamanya, akun itu tampil otomatis di sini " +
                        "dan bisa di-chat dengan mengetuk avatarnya.",
                    14f, textMuted
                )
            )
        }
        root.addView(spacer(16))
        root.addView(pillButton("←  Kembali", cardBgSoft, textMain) { showHome() })
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        }
        setContentView(scroll)
    }

    // ---------- Layar chat per pekerja ----------

    private fun showChat(worker: WorkerInfo) {
        currentScreen = "chat"
        currentChatWorker = worker
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // Kepala chat: tombol kembali, avatar, nama di atas status.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(pillButton("←", cardBgSoft, textMain) { closeChat() })
        header.addView(spacerHorizontal(10))
        header.addView(avatarWithPercent(worker, slotColor(worker)))
        header.addView(spacerHorizontal(12))
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        titleBox.addView(text(worker.name, 20f, textMain, true))
        titleBox.addView(speechBubble(worker))
        titleBox.addView(spacer(4))
        titleBox.addView(
            text(
                when {
                    worker.percentRemaining == null -> "⚡ Sisa limit belum diketahui"
                    else -> "⚡ Sisa limit ${formatPercent(worker.percentRemaining)}"
                } + if (worker.online) "  •  ● Online" else "  •  ● Offline",
                12f, textMuted
            )
        )
        header.addView(titleBox)
        root.addView(header)
        root.addView(spacer(10))
        root.addView(
            text(
                "⏳ ${worker.name} memeriksa resepsionis sekitar tiap 15 menit, " +
                    "jadi balasan tidak seketika. Pesanmu tersimpan dan jawaban " +
                    "akan tampil di sini.",
                12f, yellow
            )
        )
        root.addView(spacer(10))

        val messages = loadChat(worker.id)
        val messageBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (messages.isEmpty()) {
            messageBox.addView(
                systemBubble("Belum ada percakapan. Sapa ${worker.name} di bawah! 👋")
            )
        }
        for (message in messages) {
            messageBox.addView(messageBubble(worker, message))
            messageBox.addView(spacer(8))
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(messageBox)
        }
        root.addView(scroll)
        root.addView(spacer(10))

        val chatActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        chatActionRow.addView(
            pillButton("↻  Periksa jawaban", cardBgSoft, textMain) {
                checkPendingChat(worker, manual = true)
            },
            weightParams(1f)
        )
        chatActionRow.addView(spacerHorizontal(10))
        chatActionRow.addView(
            pillButton("💾  Simpan chat", cardBgSoft, textMain) {
                saveChatToDevice(worker)
            },
            weightParams(1f)
        )
        root.addView(chatActionRow)
        root.addView(spacer(10))

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val input = EditText(this).apply {
            hint = "Tulis pesan untuk ${worker.name}..."
            setTextColor(textMain)
            setHintTextColor(textMuted)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 4
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(cardBgSoft)
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = weightParams(1f)
        }
        inputRow.addView(input)
        inputRow.addView(spacerHorizontal(10))
        inputRow.addView(pillButton("Kirim ➤", accent, darkText) {
            val value = input.text.toString().trim()
            if (value.isEmpty()) {
                toast("Pesan masih kosong.")
            } else {
                input.setText("")
                sendChat(worker, value)
            }
        })
        root.addView(inputRow)

        setContentView(root)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

        // Periksa jawaban tertunda sekarang, lalu berkala selama layar terbuka.
        checkPendingChat(worker)
        handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
    }

    private fun closeChat() {
        currentChatWorker = null
        handler.removeCallbacks(pollRunnable)
        val backToGroup = chatReturnToGroup
        chatReturnToGroup = false
        if (backToGroup) showGroup() else showHome()
    }

    private fun messageBubble(worker: WorkerInfo, message: ChatMessage): View {
        return when (message.role) {
            "user" -> {
                val wrap = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.END
                }
                val shape = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(accent)
                }
                wrap.addView(TextView(this).apply {
                    text = message.text
                    textSize = 15f
                    setTextColor(darkText)
                    background = shape
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(48) }
                })
                wrap.addView(spacer(4))
                wrap.addView(
                    text(statusLabel(worker, message), 11f, textMuted).apply {
                        gravity = Gravity.END
                    }
                )
                wrap
            }
            "worker" -> {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                }
                row.addView(smallAvatar(worker))
                row.addView(spacerHorizontal(8))
                val shape = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(cardBgSoft)
                }
                row.addView(TextView(this).apply {
                    text = message.text
                    textSize = 15f
                    setTextColor(textMain)
                    background = shape
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(48) }
                })
                row
            }
            else -> systemBubble(message.text)
        }
    }

    private fun systemBubble(value: String): View {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(cardBg)
        }
        return TextView(this).apply {
            text = value
            textSize = 13f
            setTextColor(textMuted)
            gravity = Gravity.CENTER
            background = shape
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
    }

    private fun smallAvatar(worker: WorkerInfo): View =
        avatarView(worker, 42)

    private fun statusLabel(worker: WorkerInfo, message: ChatMessage): String {
        val time = formatClock(message.createdAt)
        return when (message.status) {
            "mengirim" -> "🕐 $time • mengirim ke resepsionis..."
            "menunggu" ->
                "🕐 $time • menunggu ${worker.name} (jadwal sekitar 15 menit)"
            "diklaim", "berjalan" -> "🕐 $time • sedang dikerjakan ${worker.name}..."
            "selesai" -> "✓ $time • sudah dijawab"
            "butuh_persetujuan" -> "⚠️ $time • butuh persetujuanmu di chat utama"
            "menyerah" -> "✕ $time • ${worker.name} menyerah setelah beberapa percobaan"
            "gagal_kirim" -> "✕ $time • gagal terkirim, periksa kunci admin/koneksi"
            else -> "🕐 $time • ${message.status}"
        }
    }

    private fun sendChat(worker: WorkerInfo, value: String) {
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            toast("Kunci admin belum diisi. Buka Pengaturan dulu ya.")
            showSettings()
            return
        }
        val taskId = "chat-${worker.id}-${System.currentTimeMillis()}-" +
            UUID.randomUUID().toString().take(8)
        val messages = loadChat(worker.id)
        val outgoing = ChatMessage(
            role = "user",
            text = value,
            taskId = taskId,
            status = "mengirim",
            createdAt = System.currentTimeMillis()
        )
        messages.add(outgoing)
        saveChat(worker.id, messages)
        showChat(worker)

        thread {
            var ok = false
            var error: String? = null
            try {
                val body = JSONObject()
                    .put("id", taskId)
                    .put("client_task_id", taskId)
                    .put("type", "chat")
                    .put("title", "Chat dari aplikasi untuk ${worker.name}")
                    .put("preferred_worker_id", worker.id)
                    .put(
                        "payload",
                        JSONObject()
                            .put("message", value)
                            .put("source", "android_app")
                            .put("worker_id", worker.id)
                            .put(
                                "instruction",
                                "Pengguna mengirim pesan ini dari aplikasi " +
                                    "NERO AI Studio. Balas dengan ramah dalam " +
                                    "bahasa yang sama dengan pesan pengguna, " +
                                    "dan kirim hasil dengan result berisi " +
                                    "field reply berisi balasanmu."
                            )
                    )
                val (code, _) = httpRequest("POST", "/api/tasks", key, body)
                ok = code in 200..299
                if (!ok) {
                    error = when (code) {
                        401, 403 -> "Kunci admin ditolak resepsionis."
                        else -> "Resepsionis menjawab dengan kode $code."
                    }
                }
            } catch (e: Exception) {
                error = "Resepsionis tidak terjangkau. Periksa koneksi atau VPN."
            }
            runOnUiThread {
                val current = loadChat(worker.id)
                current.firstOrNull { it.taskId == taskId }?.status =
                    if (ok) "menunggu" else "gagal_kirim"
                if (!ok && error != null) {
                    current.add(
                        ChatMessage(
                            "system", "⚠️ $error", null, "info",
                            System.currentTimeMillis()
                        )
                    )
                }
                saveChat(worker.id, current)
                if (currentChatWorker?.id == worker.id) showChat(worker)
            }
        }
    }

    private fun checkPendingChat(worker: WorkerInfo, manual: Boolean = false) {
        if (chatPolling) return
        val pending = loadChat(worker.id).filter {
            it.role == "user" && it.taskId != null &&
                it.status in PENDING_STATUSES
        }
        if (pending.isEmpty()) {
            if (manual) toast("Tidak ada pesan yang menunggu jawaban.")
            return
        }
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            if (manual) toast("Kunci admin belum diisi.")
            return
        }
        chatPolling = true
        thread {
            var changed = false
            var error: String? = null
            val messages = loadChat(worker.id)
            for (message in messages.filter {
                it.role == "user" && it.taskId != null &&
                    it.status in PENDING_STATUSES
            }) {
                try {
                    val (code, body) = httpRequest(
                        "GET", "/api/tasks/${message.taskId}", key, null
                    )
                    when {
                        code in 200..299 -> {
                            val data = JSONObject(body)
                            val task = data.optJSONObject("task")
                            val status = task?.optString("status", "") ?: ""
                            if (status.isNotEmpty() && status != message.status) {
                                message.status = status
                                changed = true
                            }
                            val result = data.optJSONObject("result")
                            if (status == "selesai" && result != null) {
                                val reply = extractReply(result)
                                val alreadyThere = messages.any {
                                    it.role == "worker" && it.taskId == message.taskId
                                }
                                if (!alreadyThere && reply.isNotEmpty()) {
                                    messages.add(
                                        ChatMessage(
                                            "worker", reply, message.taskId,
                                            "selesai", System.currentTimeMillis()
                                        )
                                    )
                                    changed = true
                                }
                            } else if (status == "butuh_persetujuan" ||
                                status == "menyerah"
                            ) {
                                val alreadyThere = messages.any {
                                    it.role == "system" && it.taskId == message.taskId
                                }
                                if (!alreadyThere) {
                                    messages.add(
                                        ChatMessage(
                                            "system",
                                            if (status == "butuh_persetujuan")
                                                "⚠️ ${worker.name} butuh persetujuanmu " +
                                                    "di chat utama sebelum melanjutkan."
                                            else
                                                "✕ ${worker.name} menyerah setelah " +
                                                    "beberapa percobaan. Coba kirim lagi.",
                                            message.taskId, status,
                                            System.currentTimeMillis()
                                        )
                                    )
                                    changed = true
                                }
                            }
                        }
                        code == 401 || code == 403 ->
                            error = "Kunci admin ditolak resepsionis."
                        code == 404 ->
                            error = "Tugas tidak ditemukan di resepsionis. " +
                                "Mungkin Worker belum diperbarui dengan endpoint baca tugas."
                        else -> error = "Resepsionis menjawab dengan kode $code."
                    }
                } catch (e: Exception) {
                    error = "Resepsionis tidak terjangkau."
                }
            }
            if (changed) saveChat(worker.id, messages)
            chatPolling = false
            runOnUiThread {
                if (manual) error?.let { toast(it) }
                if (manual && error == null && !changed) {
                    toast("Belum ada jawaban baru. ${worker.name} memeriksa " +
                        "resepsionis sekitar tiap 15 menit.")
                }
                if (changed && currentChatWorker?.id == worker.id) {
                    showChat(worker)
                }
            }
        }
    }

    private fun extractReply(result: JSONObject): String {
        if (!result.isNull("error_message")) {
            val err = result.optString("error_message", "")
            if (err.isNotEmpty() && result.isNull("result")) return err
        }
        val inner = result.opt("result") ?: return ""
        return when (inner) {
            is String -> inner
            is JSONObject -> {
                for (field in listOf("reply", "message", "text", "summary", "result", "answer")) {
                    val value = inner.optString(field, "")
                    if (value.isNotEmpty()) return value
                }
                inner.toString()
            }
            else -> inner.toString()
        }
    }

    // ---------- Riwayat chat lokal per pekerja ----------

    private fun loadChat(workerId: String): MutableList<ChatMessage> {
        val raw = getSharedPreferences(CHAT_PREFS, MODE_PRIVATE)
            .getString("chat_$workerId", null) ?: return mutableListOf()
        val list = mutableListOf<ChatMessage>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                list.add(
                    ChatMessage(
                        role = item.optString("role", "system"),
                        text = item.optString("text", ""),
                        taskId = item.optString("task_id", "").ifEmpty { null },
                        status = item.optString("status", "info"),
                        createdAt = item.optLong("created_at", 0L)
                    )
                )
            }
        } catch (e: Exception) {
            return mutableListOf()
        }
        return list
    }

    private fun saveChat(workerId: String, messages: List<ChatMessage>) {
        val array = JSONArray()
        for (message in messages.takeLast(200)) {
            array.put(
                JSONObject()
                    .put("role", message.role)
                    .put("text", message.text)
                    .put("task_id", message.taskId ?: JSONObject.NULL)
                    .put("status", message.status)
                    .put("created_at", message.createdAt)
            )
        }
        getSharedPreferences(CHAT_PREFS, MODE_PRIVATE).edit()
            .putString("chat_$workerId", array.toString())
            .apply()
    }

    // ---------- Layar pengaturan ----------

    private fun showSettings() {
        currentScreen = "settings"
        currentChatWorker = null
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }
        root.addView(text("⚙️  Pengaturan", 24f, textMain, true))
        root.addView(spacer(8))
        root.addView(
            text(
                "Tempel kunci admin resepsionis sekali di sini. Kunci disimpan " +
                    "terenkripsi di ponsel ini dan tidak pernah ditampilkan lagi.",
                14f, textMuted
            )
        )
        root.addView(spacer(16))

        if (SecureKeyStore.hasKey(this)) {
            root.addView(text("🔐 Kunci admin sudah tersimpan.", 14f, green, true))
            root.addView(spacer(12))
        }

        val input = EditText(this).apply {
            hint = "Kunci admin"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(textMain)
            setHintTextColor(textMuted)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(cardBgSoft)
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        root.addView(input)
        root.addView(spacer(12))
        root.addView(pillButton("💾  Simpan kunci", accent, darkText) {
            val value = input.text.toString().trim()
            if (value.isEmpty()) {
                toast("Kolom kunci masih kosong.")
            } else {
                SecureKeyStore.saveKey(this, value)
                input.setText("")
                toast("Kunci admin tersimpan aman.")
                showHome()
                refresh()
                loadDiscussions()
            }
        })
        root.addView(spacer(10))
        root.addView(pillButton("🗑️  Hapus kunci", cardBgSoft, red) {
            SecureKeyStore.deleteKey(this)
            toast("Kunci admin dihapus dari ponsel ini.")
            showSettings()
        })
        root.addView(spacer(10))
        root.addView(pillButton("←  Kembali", cardBgSoft, textMain) { showHome() })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        }
        setContentView(scroll)
    }

    // ---------- Jaringan ----------

    private fun httpRequest(
        method: String,
        path: String,
        key: String,
        body: JSONObject?
    ): Pair<Int, String> {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.setRequestProperty("x-api-key", key)
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use {
                    it.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val code = connection.responseCode
            val text = try {
                (if (code in 200..299) connection.inputStream
                else connection.errorStream)
                    ?.bufferedReader()?.readText().orEmpty()
            } catch (e: Exception) {
                ""
            }
            return code to text
        } finally {
            connection.disconnect()
        }
    }

    private fun refresh() {
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            statusMessage =
                "Kunci admin belum diisi. Buka Pengaturan dan tempel kunci adminmu sekali."
            if (currentScreen == "main") showMain()
            return
        }
        statusMessage = "Mengambil data dari resepsionis..."
        if (currentScreen == "main") showMain()
        thread {
            var message: String? = null
            var data: JSONObject? = null
            try {
                val (code, body) = httpRequest("GET", "/api/dashboard", key, null)
                when {
                    code in 200..299 -> data = JSONObject(body)
                    code == 401 || code == 403 -> message =
                        "Kunci admin ditolak resepsionis. Periksa kembali kunci " +
                            "yang kamu tempel di Pengaturan."
                    else -> message =
                        "Resepsionis menjawab dengan kode $code. Coba segarkan lagi sebentar."
                }
            } catch (e: Exception) {
                message =
                    "Resepsionis tidak terjangkau. Periksa koneksi internet atau VPN, " +
                        "lalu coba lagi. Data terakhir tetap ditampilkan bila ada."
            }
            runOnUiThread {
                if (data != null) {
                    lastData = data
                    saveCache(data)
                    statusMessage = null
                } else {
                    statusMessage = message
                }
                when (currentScreen) {
                    "main" -> showMain()
                    "group" -> showGroup()
                    "home" -> showHome()
                    "groupInfo" -> showGroupInfo()
                }
            }
        }
    }

    private fun parseWorkers(data: JSONObject?): List<WorkerInfo> {
        val byId = mutableMapOf<String, JSONObject>()
        val array = data?.optJSONArray("workers")
        if (array != null) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                byId[item.optString("id")] = item
            }
        }
        return (1..10).map { slot ->
            val id = "muse-$slot"
            val item = byId[id]
            if (item == null) {
                WorkerInfo(
                    id = id,
                    name = "Akun $slot",
                    online = false,
                    percentUsed = null,
                    percentRemaining = null,
                    exhausted = false,
                    resetAt = null,
                    lastSeenAt = null,
                    registered = false
                )
            } else {
                WorkerInfo(
                    id = id,
                    name = item.optString("display_name", "Akun $slot")
                        .ifEmpty { "Akun $slot" },
                    online = item.optBoolean("online", false),
                    percentUsed = item.optDoubleOrNull("percent_used"),
                    percentRemaining = item.optDoubleOrNull("percent_remaining"),
                    exhausted = item.optBoolean("exhausted", false),
                    resetAt = item.optStringOrNull("reset_at"),
                    lastSeenAt = item.optStringOrNull("last_seen_at"),
                    registered = true
                )
            }
        }
    }

    private fun JSONObject.optDoubleOrNull(name: String): Double? =
        if (isNull(name)) null else optDouble(name)

    private fun JSONObject.optStringOrNull(name: String): String? {
        if (isNull(name)) return null
        val value = optString(name, "")
        return value.ifEmpty { null }
    }

    // ---------- Cache data terakhir (tanpa kunci) ----------

    private fun saveCache(data: JSONObject) {
        getSharedPreferences(CACHE_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_LAST_JSON, data.toString())
            .putLong(KEY_LAST_FETCHED, System.currentTimeMillis())
            .apply()
    }

    private fun loadCache() {
        val raw = getSharedPreferences(CACHE_PREFS, MODE_PRIVATE)
            .getString(KEY_LAST_JSON, null) ?: return
        lastData = try {
            JSONObject(raw)
        } catch (e: Exception) {
            null
        }
    }

    // ---------- Bantuan tampilan ----------

    private fun animalFor(worker: WorkerInfo): String {
        val animals = listOf("🐱", "🐰", "🦊", "🐼", "🦉", "🐸", "🦁", "🐨", "🐯", "🦄")
        val slot = worker.id.removePrefix("muse-").toIntOrNull() ?: 1
        return animals[(slot - 1) % animals.size]
    }

    private fun slotColor(worker: WorkerInfo): Int {
        val colors = listOf(
            "#F5A623", "#3ECF6E", "#4FA3F5", "#B07FF5", "#F56E8C",
            "#3ED6CF", "#F5C542", "#8CF53E", "#F58C3E", "#6E8CF5"
        )
        val slot = worker.id.removePrefix("muse-").toIntOrNull() ?: 1
        return Color.parseColor(colors[(slot - 1) % colors.size])
    }

    private fun darken(color: Int): Int {
        val factor = 0.55f
        return Color.rgb(
            (Color.red(color) * factor).toInt(),
            (Color.green(color) * factor).toInt(),
            (Color.blue(color) * factor).toInt()
        )
    }

    private fun card(color: Int): LinearLayout {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(color)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
    }

    private fun text(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false
    ): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun pillButton(
        label: String,
        bgColor: Int,
        fgColor: Int,
        action: () -> Unit
    ): Button = Button(this).apply {
        text = label
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(fgColor)
        background = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(bgColor)
        }
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { action() }
    }

    private fun spacer(heightDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)
        )
    }

    private fun spacerHorizontal(widthDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun weightParams(weight: Float): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun formatPercent(value: Double?): String =
        if (value == null) "belum diketahui"
        else String.format(Locale("id", "ID"), "%.0f%%", value)

    private fun formatClock(millis: Long): String {
        if (millis <= 0L) return ""
        val format = SimpleDateFormat("HH:mm", Locale("id", "ID"))
        format.timeZone = TimeZone.getTimeZone("Asia/Jakarta")
        return format.format(millis)
    }

    private fun formatLocalTime(millis: Long): String {
        val format = SimpleDateFormat("EEE, d MMM yyyy HH:mm 'WIB'", Locale("id", "ID"))
        format.timeZone = TimeZone.getTimeZone("Asia/Jakarta")
        return format.format(millis)
    }

    private fun formatReset(iso: String): String {
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (pattern in patterns) {
            try {
                val parser = SimpleDateFormat(pattern, Locale.US)
                parser.timeZone = TimeZone.getTimeZone("UTC")
                val date = parser.parse(iso) ?: continue
                return formatLocalTime(date.time)
            } catch (e: Exception) {
                // Coba pola berikutnya.
            }
        }
        return iso
    }

    companion object {
        private const val CACHE_PREFS = "nero_ai_studio_cache"
        private const val CHAT_PREFS = "nero_ai_studio_chat"
        private const val KEY_LAST_JSON = "data_terakhir"
        private const val KEY_LAST_FETCHED = "diambil_pada"
        private const val POLL_INTERVAL_MS = 30_000L
        private val PENDING_STATUSES =
            setOf("mengirim", "menunggu", "diklaim", "berjalan")
    }
}
