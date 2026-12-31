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
import android.widget.HorizontalScrollView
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
 * NERO AI Studio v3 — ruang grup tim, pemantau limit 10 akun Muse,
 * dan chat per pekerja.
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

    private var vpnDismissed = false
    private var lastData: JSONObject? = null
    private var statusMessage: String? = null
    private var currentScreen = "main"
    private var chatReturnToGroup = false
    private var lastDiscussions: JSONObject? = null
    private var lastDiscussionDetail: JSONObject? = null
    private var currentDiscussionId: String? = null
    private var groupStatusMessage: String? = null
    private var groupPolling = false
    private val groupPollRunnable = object : Runnable {
        override fun run() {
            val id = currentDiscussionId ?: return
            if (currentScreen != "groupDetail") return
            loadDiscussionDetail(id)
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
        val messageCount: Int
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
        if (SecureKeyStore.hasKey(this)) {
            showMain()
            refresh()
        } else {
            statusMessage =
                "Kunci admin belum diisi. Buka Pengaturan dan tempel kunci adminmu sekali, " +
                    "setelah itu data pekerja tampil otomatis."
            showMain()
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
            currentScreen == "groupDetail" -> {
                currentDiscussionId = null
                handler.removeCallbacks(groupPollRunnable)
                showGroup()
                loadDiscussions()
            }
            currentScreen != "main" -> showMain()
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }

    // ---------- Layar utama ----------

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
            "👥  Buka ruang grup",
            "➕  Diskusi grup baru",
            "🧑  Tambahkan akun",
            "↻  Segarkan data",
            "⚙  Pengaturan kunci admin"
        )
        AlertDialog.Builder(this)
            .setTitle("Mau apa?")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> { showGroup(); loadDiscussions() }
                    1 -> { showGroup(); showCreateDiscussion() }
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
            showMain()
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
        val circle = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(slotColor, darken(slotColor))
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(3), Color.WHITE)
        }
        val face = TextView(this).apply {
            text = if (worker.registered) animalFor(worker) else "➕"
            textSize = 38f
            gravity = Gravity.CENTER
            background = circle
            layoutParams = FrameLayout.LayoutParams(dp(84), dp(84))
        }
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
        box.addView(text("👥  Ruang Grup Tim", 18f, textMain, true))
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
        box.addView(pillButton("💬  Buka ruang grup", accent, darkText) { showGroup(); loadDiscussions() })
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

    private fun showGroup() {
        currentScreen = "group"
        currentChatWorker = null
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)

        val workers = parseWorkers(lastData)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(pillButton("←", cardBgSoft, textMain) { showMain() })
        header.addView(spacerHorizontal(10))
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        titleBox.addView(text("👥 Ruang Grup", 24f, textMain, true))
        titleBox.addView(
            text(
                "${workers.count { it.registered }} dari 10 AI terhubung • " +
                    "ketuk avatar untuk chat pribadi",
                12f, textMuted
            )
        )
        header.addView(titleBox)
        header.addView(plusButton { showPlusMenu() })
        root.addView(header)
        root.addView(spacer(14))

        // Deretan anggota: nama di atas avatar, lencana limit di avatar.
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for (worker in workers) {
            strip.addView(memberStripCard(worker))
            strip.addView(spacerHorizontal(10))
        }
        val stripScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }
        root.addView(stripScroll)
        root.addView(spacer(14))

        root.addView(taskQueueCard())
        root.addView(spacer(12))

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        buttonRow.addView(
            pillButton("➕  Diskusi baru", accent, darkText) { showCreateDiscussion() },
            weightParams(1f)
        )
        buttonRow.addView(spacerHorizontal(10))
        buttonRow.addView(
            pillButton("↻  Segarkan", cardBgSoft, textMain) {
                refresh()
                loadDiscussions()
            },
            weightParams(1f)
        )
        root.addView(buttonRow)
        root.addView(spacer(16))

        root.addView(text("💬  Diskusi terbaru", 16f, textMain, true))
        root.addView(spacer(8))
        groupStatusMessage?.let {
            root.addView(infoCard(it))
            root.addView(spacer(10))
        }
        val discussions = parseDiscussions()
        if (discussions.isEmpty()) {
            root.addView(
                text(
                    "Belum ada diskusi yang tampil. Buat diskusi baru di atas, " +
                        "atau segarkan untuk mengambil diskusi terakhir dari resepsionis.",
                    13f, textMuted
                )
            )
        }
        for (discussion in discussions) {
            root.addView(discussionCard(discussion, workers))
            root.addView(spacer(10))
        }

        root.addView(spacer(6))
        root.addView(adminCard(workers))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        }
        setContentView(scroll)
    }

    private fun memberStripCard(worker: WorkerInfo): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(cardBg)
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(132), ViewGroup.LayoutParams.WRAP_CONTENT)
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
        // Nama AI di atas avatar, sesuai permintaan pengguna.
        box.addView(text(worker.name, 15f, textMain, true).apply {
            gravity = Gravity.CENTER
        })
        box.addView(spacer(8))
        box.addView(avatarWithPercent(worker, slotColor(worker)))
        box.addView(spacer(8))
        box.addView(statusPill(worker))
        box.addView(spacer(6))
        box.addView(speechBubble(worker))
        return box
    }

    private fun discussionCard(
        discussion: DiscussionInfo,
        workers: List<WorkerInfo>
    ): View {
        val box = card(cardBg)
        box.isClickable = true
        box.isFocusable = true
        box.setOnClickListener { showDiscussionDetail(discussion.id) }
        box.addView(text(discussion.topic, 15f, textMain, true))
        box.addView(spacer(6))
        val names = discussion.agentIds.joinToString(", ") { id ->
            workers.firstOrNull { it.id == id }?.name ?: id
        }
        box.addView(
            text(
                "${discussionStatusLabel(discussion.status)} • " +
                    "${discussion.turnsCompleted}/${discussion.maxRounds} giliran • " +
                    "${discussion.messageCount} pesan",
                12f, textMuted
            )
        )
        box.addView(spacer(2))
        box.addView(text("👥 $names", 12f, textMuted))
        return box
    }

    private fun discussionStatusLabel(status: String): String = when (status) {
        "berjalan" -> "🔄 Berjalan"
        "selesai" -> "✅ Selesai"
        "menunggu" -> "⏳ Menunggu AI tersedia"
        "gagal" -> "❌ Gagal"
        else -> status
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
            hint = "Topik atau tugas untuk tim..."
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
                "Peserta yang dipilih akan mendapat giliran bicara, lalu " +
                    "peserta pertama menjadi koordinator kesimpulan.",
                12f, textMuted
            )
        )
        val names = workers.map { "${animalFor(it)} ${it.name}" }.toTypedArray()
        val checked = BooleanArray(workers.size) { true }
        AlertDialog.Builder(this)
            .setTitle("➕ Diskusi grup baru")
            .setView(container)
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Mulai diskusi") { _, _ ->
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
        groupStatusMessage = "Membuat diskusi di resepsionis..."
        showGroup()
        thread {
            var error: String? = null
            var newId: String? = null
            try {
                val body = JSONObject()
                    .put("topic", topic)
                    .put("mode", "group")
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
                loadDiscussions(openId = newId)
            }
        }
    }

    private fun loadDiscussions(openId: String? = null) {
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            groupStatusMessage =
                "Kunci admin belum diisi. Buka Pengaturan dan tempel kunci adminmu sekali."
            if (currentScreen == "group") showGroup()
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
                    if (openId == null) groupStatusMessage = null
                } else {
                    groupStatusMessage = error
                }
                when {
                    openId != null -> showDiscussionDetail(openId)
                    currentScreen == "group" -> showGroup()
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
                    messageCount = item.optInt("message_count", 0)
                )
            )
        }
        return list
    }

    private fun showDiscussionDetail(discussionId: String) {
        currentScreen = "groupDetail"
        currentDiscussionId = discussionId
        currentChatWorker = null
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(groupPollRunnable)
        renderDiscussionDetail()
        loadDiscussionDetail(discussionId)
        handler.postDelayed(groupPollRunnable, POLL_INTERVAL_MS)
    }

    private fun renderDiscussionDetail() {
        val workers = parseWorkers(lastData)
        val detail = lastDiscussionDetail
        val discussion = detail?.optJSONObject("discussion")
        val topic = discussion?.optString("topic", "Diskusi grup")
            ?: "Diskusi grup"
        val status = discussion?.optString("status", "") ?: ""

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(pillButton("←", cardBgSoft, textMain) {
            currentDiscussionId = null
            handler.removeCallbacks(groupPollRunnable)
            showGroup()
            loadDiscussions()
        })
        header.addView(spacerHorizontal(10))
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = weightParams(1f)
        }
        titleBox.addView(text("💬 Diskusi Grup", 20f, textMain, true))
        if (status.isNotEmpty()) {
            titleBox.addView(text(discussionStatusLabel(status), 12f, textMuted))
        }
        header.addView(titleBox)
        header.addView(plusButton { showPlusMenu() })
        root.addView(header)
        root.addView(spacer(10))
        root.addView(infoCard("📌 $topic"))
        root.addView(spacer(10))

        groupStatusMessage?.let {
            root.addView(infoCard(it))
            root.addView(spacer(10))
        }

        val messageBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val messages = detail?.optJSONArray("messages")
        if (messages == null || messages.length() == 0) {
            messageBox.addView(
                systemBubble("Memuat pesan diskusi dari resepsionis...")
            )
        } else {
            for (i in 0 until messages.length()) {
                val item = messages.optJSONObject(i) ?: continue
                messageBox.addView(groupMessageBubble(item, workers))
                messageBox.addView(spacer(8))
            }
        }

        val tasks = detail?.optJSONArray("tasks")
        if (tasks != null && tasks.length() > 0) {
            messageBox.addView(spacer(4))
            messageBox.addView(text("🧾 Status tugas diskusi", 14f, textMain, true))
            messageBox.addView(spacer(6))
            for (i in 0 until tasks.length()) {
                val task = tasks.optJSONObject(i) ?: continue
                val workerName = workers.firstOrNull {
                    it.id == task.optString("preferred_worker_id")
                }?.name ?: task.optString("preferred_worker_id")
                messageBox.addView(
                    text(
                        "• ${taskKindLabel(task.optString("kind"))} — $workerName: " +
                            taskStatusLabel(task.optString("status")),
                        12f, textMuted
                    )
                )
                messageBox.addView(spacer(2))
            }
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(messageBox)
        }
        root.addView(scroll)
        root.addView(spacer(10))

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        actionRow.addView(
            pillButton("↻  Segarkan", cardBgSoft, textMain) {
                currentDiscussionId?.let { loadDiscussionDetail(it, manual = true) }
            },
            weightParams(1f)
        )
        actionRow.addView(spacerHorizontal(10))
        actionRow.addView(
            pillButton("💾  Simpan hasil", cardBgSoft, textMain) {
                saveDiscussionToDevice()
            },
            weightParams(1f)
        )
        root.addView(actionRow)
        root.addView(spacer(10))
        root.addView(
            text(
                "💡 Tulis @nama untuk memanggil anggota tertentu, misalnya " +
                    "@Yuki. Tanpa @nama, resepsionis memilih peserta yang " +
                    "limitnya paling aman. Balasan menunggu jadwal pekerja, " +
                    "sekitar tiap 15 menit.",
                12f, yellow
            )
        )
        root.addView(spacer(8))

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val input = EditText(this).apply {
            hint = "Pesan untuk grup... (@nama bila perlu)"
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
                sendGroupMessage(value)
            }
        })
        root.addView(inputRow)

        setContentView(root)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun groupMessageBubble(item: JSONObject, workers: List<WorkerInfo>): View {
        val sender = item.optString("sender", "?")
        val content = item.optString("content", "")
        val kind = item.optString("kind", "")
        if (sender == "ADMIN") {
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            wrap.addView(TextView(this).apply {
                text = "👤 Kamu\n$content"
                textSize = 14f
                setTextColor(darkText)
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(accent)
                }
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(40) }
            })
            return wrap
        }
        if (sender == "ORCHESTRATOR" || kind == "kesimpulan" || kind == "sistem") {
            val box = card(Color.parseColor("#24301E"))
            box.addView(
                text(
                    if (kind == "kesimpulan") "🏁 Kesimpulan koordinator"
                    else "🤖 Koordinator",
                    13f, green, true
                )
            )
            box.addView(spacer(4))
            box.addView(text(content, 14f, textMain))
            return box
        }
        val worker = workers.firstOrNull {
            it.id == item.optString("sender_worker_id") || it.name == sender
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        if (worker != null) {
            row.addView(smallAvatar(worker))
            row.addView(spacerHorizontal(8))
        }
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(cardBgSoft)
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(40) }
        }
        bubble.addView(text(sender, 12f, accent, true))
        bubble.addView(spacer(2))
        bubble.addView(text(content, 14f, textMain))
        row.addView(bubble)
        return row
    }

    private fun taskKindLabel(kind: String): String = when (kind) {
        "giliran_bicara" -> "🎤 Giliran bicara"
        "kesimpulan" -> "🏁 Kesimpulan"
        "pesan_admin" -> "💬 Balasan pesanmu"
        else -> kind.ifEmpty { "Tugas" }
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
            if (currentScreen == "groupDetail") renderDiscussionDetail()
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
                    lastDiscussionDetail = data
                    groupStatusMessage = null
                } else if (manual) {
                    groupStatusMessage = error
                }
                if (currentScreen == "groupDetail") renderDiscussionDetail()
            }
        }
    }

    private fun sendGroupMessage(value: String) {
        val discussionId = currentDiscussionId ?: return
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            toast("Kunci admin belum diisi. Buka Pengaturan dulu ya.")
            showSettings()
            return
        }
        groupStatusMessage = "Mengirim pesan ke grup..."
        renderDiscussionDetail()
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
        root.addView(pillButton("←  Kembali", cardBgSoft, textMain) { showMain() })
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
        if (chatReturnToGroup) {
            chatReturnToGroup = false
            showGroup()
            loadDiscussions()
        } else {
            showMain()
        }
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

    private fun smallAvatar(worker: WorkerInfo): View {
        val circle = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(slotColor(worker), darken(slotColor(worker)))
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(2), Color.WHITE)
        }
        return TextView(this).apply {
            text = animalFor(worker)
            textSize = 20f
            gravity = Gravity.CENTER
            background = circle
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        }
    }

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
                showMain()
                refresh()
            }
        })
        root.addView(spacer(10))
        root.addView(pillButton("🗑️  Hapus kunci", cardBgSoft, red) {
            SecureKeyStore.deleteKey(this)
            toast("Kunci admin dihapus dari ponsel ini.")
            showSettings()
        })
        root.addView(spacer(10))
        root.addView(pillButton("←  Kembali", cardBgSoft, textMain) { showMain() })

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
