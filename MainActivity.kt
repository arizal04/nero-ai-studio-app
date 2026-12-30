package id.nero.aistudio

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

/**
 * NERO AI Studio — pemantau limit 10 akun Muse.
 * Data diambil dari resepsionis Cloudflare Worker GET /api/dashboard
 * dengan header x-api-key. Kunci admin dimasukkan sekali oleh pengguna
 * di layar pengaturan dan disimpan terenkripsi; tidak ada kunci di kode.
 */
class MainActivity : Activity() {

    private val dashboardUrl =
        "https://nero-ai-studio.arizalfirmansyah04.workers.dev/api/dashboard"

    private val bg = Color.parseColor("#10131A")
    private val cardBg = Color.parseColor("#1B2130")
    private val textMain = Color.parseColor("#F5F7FA")
    private val textMuted = Color.parseColor("#9AA4B5")
    private val accent = Color.parseColor("#F5A623")
    private val green = Color.parseColor("#3ECF6E")
    private val yellow = Color.parseColor("#F5C542")
    private val red = Color.parseColor("#F0544F")

    private var vpnDismissed = false
    private var lastData: JSONObject? = null
    private var statusMessage: String? = null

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadCache()
        showMain()
        if (SecureKeyStore.hasKey(this)) {
            refresh()
        } else {
            statusMessage =
                "Kunci admin belum diisi. Buka Pengaturan dan tempel kunci adminmu sekali, " +
                    "setelah itu data pekerja tampil otomatis."
            showMain()
        }
    }

    // ---------- Layar utama ----------

    private fun showMain() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }

        root.addView(text("NERO AI Studio", 26f, textMain, bold = true))
        root.addView(text("Pemantau limit 10 akun Muse", 14f, textMuted))
        root.addView(spacer(12))

        if (!vpnDismissed) {
            root.addView(vpnBanner())
            root.addView(spacer(12))
        }

        val workers = parseWorkers(lastData)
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
                    "Data terakhir diambil: " + formatLocalTime(lastFetched),
                    12f, textMuted
                )
            )
            root.addView(spacer(8))
        }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        buttonRow.addView(button("Segarkan") { refresh() }, weightParams(1f))
        buttonRow.addView(spacerHorizontal(10))
        buttonRow.addView(button("Pengaturan") { showSettings() }, weightParams(1f))
        root.addView(buttonRow)
        root.addView(spacer(16))

        for (worker in workers) {
            root.addView(workerCard(worker))
            root.addView(spacer(10))
        }

        root.addView(spacer(6))
        root.addView(regionCard(lastData))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        }
        setContentView(scroll)
    }

    private fun vpnBanner(): View {
        val box = card()
        box.addView(text("VPN Belum aktif", 16f, accent, bold = true))
        box.addView(
            text(
                "Sebaiknya nyalakan VPN sebelum memakai video generator, " +
                    "agar region yang dipakai sesuai saran.",
                13f, textMuted
            )
        )
        box.addView(spacer(8))
        box.addView(button("VPN sudah aktif") {
            vpnDismissed = true
            showMain()
        })
        return box
    }

    private fun recommendationCard(workers: List<WorkerInfo>): View {
        val box = card()
        box.addView(text("Pakai berikutnya", 16f, textMain, bold = true))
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
                    "${best.name} — sisa limit ${formatPercent(best.percentRemaining)}" +
                        if (best.online) ", sedang online." else ", saat ini offline.",
                    14f, green
                )
            )
        }
        return box
    }

    private fun workerCard(worker: WorkerInfo): View {
        val box = card()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(avatar(worker))
        header.addView(spacerHorizontal(12))
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleBox.addView(text(worker.name, 17f, textMain, bold = true))
        val statusText = when {
            !worker.registered -> "Belum terdaftar di resepsionis"
            worker.online -> "Online"
            else -> "Offline"
        }
        val statusColor = when {
            !worker.registered -> textMuted
            worker.online -> green
            else -> red
        }
        titleBox.addView(text(statusText, 13f, statusColor))
        header.addView(titleBox)
        box.addView(header)
        box.addView(spacer(10))

        if (!worker.registered) {
            box.addView(
                text(
                    "Slot cadangan. Daftarkan akun ini di resepsionis untuk mulai memantau.",
                    13f, textMuted
                )
            )
            return box
        }

        if (worker.percentRemaining == null) {
            box.addView(text("Sisa limit belum diketahui.", 14f, textMuted))
        } else {
            box.addView(
                text(
                    "Sisa ${formatPercent(worker.percentRemaining)}" +
                        "  •  Terpakai ${formatPercent(worker.percentUsed)}",
                    14f, textMain
                )
            )
            box.addView(spacer(6))
            val bar = ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal
            ).apply {
                max = 100
                progress = worker.percentRemaining.toInt().coerceIn(0, 100)
                progressDrawable?.setTint(
                    when {
                        worker.percentRemaining > 50 -> green
                        worker.percentRemaining > 20 -> yellow
                        else -> red
                    }
                )
            }
            box.addView(
                bar,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(10)
                )
            )
        }

        if (worker.exhausted || (worker.percentRemaining ?: 1.0) <= 0.0) {
            box.addView(spacer(8))
            box.addView(text("Limit habis", 14f, red, bold = true))
        }
        worker.resetAt?.let {
            box.addView(spacer(4))
            box.addView(
                text("Reset: " + formatReset(it), 13f, textMuted)
            )
        }
        worker.lastSeenAt?.let {
            box.addView(
                text("Terakhir terlihat: " + formatReset(it), 12f, textMuted)
            )
        }
        return box
    }

    private fun regionCard(data: JSONObject?): View {
        val box = card()
        box.addView(text("Saran region video generator", 16f, textMain, bold = true))
        box.addView(text("Belum terverifikasi", 12f, accent, bold = true))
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
        val box = card()
        box.addView(text(message, 13f, yellow))
        return box
    }

    // ---------- Layar pengaturan ----------

    private fun showSettings() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }
        root.addView(text("Pengaturan", 24f, textMain, bold = true))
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
            root.addView(text("Kunci admin sudah tersimpan.", 14f, green))
            root.addView(spacer(12))
        }

        val input = EditText(this).apply {
            hint = "Kunci admin"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(textMain)
            setHintTextColor(textMuted)
        }
        root.addView(input)
        root.addView(spacer(12))
        root.addView(button("Simpan kunci") {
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
        root.addView(button("Hapus kunci") {
            SecureKeyStore.deleteKey(this)
            toast("Kunci admin dihapus dari ponsel ini.")
            showSettings()
        })
        root.addView(spacer(10))
        root.addView(button("Kembali") { showMain() })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        }
        setContentView(scroll)
    }

    // ---------- Ambil data ----------

    private fun refresh() {
        val key = SecureKeyStore.loadKey(this)
        if (key.isNullOrEmpty()) {
            statusMessage =
                "Kunci admin belum diisi. Buka Pengaturan dan tempel kunci adminmu sekali."
            showMain()
            return
        }
        statusMessage = "Mengambil data dari resepsionis..."
        showMain()
        thread {
            var message: String? = null
            var data: JSONObject? = null
            try {
                val connection = URL(dashboardUrl).openConnection()
                    as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 15000
                connection.readTimeout = 15000
                connection.setRequestProperty("x-api-key", key)
                connection.setRequestProperty("Accept", "application/json")
                val code = connection.responseCode
                val body = try {
                    (if (code in 200..299) connection.inputStream
                    else connection.errorStream)
                        ?.bufferedReader()?.readText().orEmpty()
                } catch (e: Exception) {
                    ""
                }
                when {
                    code in 200..299 -> data = JSONObject(body)
                    code == 401 || code == 403 -> message =
                        "Kunci admin ditolak resepsionis. Periksa kembali kunci " +
                            "yang kamu tempel di Pengaturan."
                    else -> message =
                        "Resepsionis menjawab dengan kode $code. Coba segarkan lagi sebentar."
                }
                connection.disconnect()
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
                showMain()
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
                    name = item.optString("display_name", "Akun $slot"),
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

    private fun avatar(worker: WorkerInfo): View {
        val colors = listOf(
            "#F5A623", "#3ECF6E", "#4FA3F5", "#B07FF5", "#F56E8C",
            "#3ED6CF", "#F5C542", "#8CF53E", "#F58C3E", "#6E8CF5"
        )
        val slot = worker.id.removePrefix("muse-").toIntOrNull() ?: 1
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(colors[(slot - 1) % colors.size]))
        }
        return TextView(this).apply {
            text = worker.name.take(1).uppercase(Locale.ROOT)
            textSize = 20f
            setTextColor(Color.parseColor("#10131A"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = circle
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }
    }

    private fun card(): LinearLayout {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(cardBg)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape
            setPadding(dp(14), dp(14), dp(14), dp(14))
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

    private fun button(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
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
        private const val KEY_LAST_JSON = "data_terakhir"
        private const val KEY_LAST_FETCHED = "diambil_pada"
    }
}
