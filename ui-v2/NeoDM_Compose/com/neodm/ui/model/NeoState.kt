package com.neodm.ui.model

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.neodm.ui.theme.ThemeMode
import java.util.Locale
import kotlin.random.Random

enum class DlStatus { Running, Paused, Waiting, Done }
enum class DlFilter { All, Active, Done }
enum class NavTab { Browser, Downloads, Settings }
enum class SubPage { Dual, Ai }

data class Download(
    val id: Long,
    val name: String,
    val ext: String,
    val sizeMb: Float,
    val progress: Float,          // 0..100
    val status: DlStatus,
    val speed: Float = 0f,        // MB/s, Wi-Fi
    val byAi: Boolean = false,
    val mobileSpeed: Float = 0f,  // MB/s, mobile data (sirf real engine ke liye)
)

data class BrowserTab(val id: Long, val title: String)

/**
 * Apna download engine is interface se connect karein (SETUP.md dekhein).
 * Engine apni progress NeoState.updateDownloads() se wapas UI ko deta hai.
 */
interface NeoEngine {
    fun start(url: String)
    fun pause(id: Long)
    fun resume(id: Long)
}

const val SAMPLE_URL = "https://files.example.com/Hunza_Trip_4K.mp4"

/** DEMO: mobile data ki speed, Wi-Fi speed ka itna hissa. */
private const val DEMO_MOBILE_SHARE = .38f

/**
 * UI ki saari state yahan hai.
 * @param engine null ho to DEMO mode (sample downloads, fake progress).
 *               Engine dein to list khali shuru hoti hai aur actions engine ko jate hain.
 */
@Stable
class NeoState(private val engine: NeoEngine? = null) {
    private var nextId = 100L

    val isDemo: Boolean get() = engine == null

    val downloads = mutableStateListOf<Download>().apply { if (engine == null) addAll(sampleDownloads()) }

    private fun sampleDownloads() = listOf(
        Download(1, "Hunza_Trip_4K.mp4", "MP4", 842f, 62f, DlStatus.Running, 5.6f),
        Download(2, "ubuntu-24.04-desktop.iso", "ISO", 5800f, 31f, DlStatus.Running, 6.8f),
        Download(3, "Dataset_Part1.zip", "ZIP", 320f, 18f, DlStatus.Running, 3.1f, byAi = true),
        Download(4, "Lecture_Notes_Week5.pdf", "PDF", 14f, 45f, DlStatus.Paused),
        Download(5, "Podcast_Episode_42.mp3", "MP3", 68f, 12f, DlStatus.Waiting),
        Download(6, "Project_Assets.zip", "ZIP", 210f, 100f, DlStatus.Done),
    )
    val tabs = mutableStateListOf(
        BrowserTab(1, "New tab"), BrowserTab(2, "Wikipedia"), BrowserTab(3, "Ubuntu downloads"),
    )

    var navTab by mutableStateOf(NavTab.Downloads)
        private set
    var filter by mutableStateOf(DlFilter.All)
    var dualEnabled by mutableStateOf(true)
    var aiEnabled by mutableStateOf(false)
    var themeMode by mutableStateOf(ThemeMode.Auto)
    var liteMode by mutableStateOf(false)

    // Settings (apni app mein inhein DataStore / SharedPreferences mein save karein)
    var pauseOnMobile by mutableStateOf(true)
    var adBlock by mutableStateOf(true)
    var httpsOnly by mutableStateOf(true)
    var warnBeforeData by mutableStateOf(true)
    var stopOnRoaming by mutableStateOf(true)
    var aiAutoOff by mutableStateOf("30 min")
    var askBeforeRemove by mutableStateOf(true)

    var subPage by mutableStateOf<SubPage?>(null)
    var pageUrl by mutableStateOf<String?>(null)
    var tabsOpen by mutableStateOf(false)
    var menuOpen by mutableStateOf(false)
    var sheetOpen by mutableStateOf(false)
    var sheetUrl by mutableStateOf(if (engine == null) SAMPLE_URL else "")
    var toastMessage by mutableStateOf<String?>(null)
        private set
    var toastKey by mutableStateOf(0)
        private set

    fun go(tab: NavTab) {
        subPage = null
        pageUrl = null
        menuOpen = false
        navTab = tab
    }

    fun toast(message: String) {
        toastMessage = message
        toastKey++
    }

    fun clearToast() {
        toastMessage = null
    }

    fun openPage(name: String) {
        if (name == "Add") {
            toast("Add a shortcut")
            return
        }
        pageUrl = if (name == "search") "neodm.search/?q="
        else name.lowercase(Locale.US).filter { it in 'a'..'z' } + ".org"
    }

    fun addTab(announce: Boolean = false) {
        tabs.add(BrowserTab(nextId++, "New tab"))
        if (announce) toast("New tab opened")
    }

    /** Aakhri tab band ho to ek naya tab khul jata hai. */
    fun closeTab(id: Long) {
        tabs.removeAll { it.id == id }
        if (tabs.isEmpty()) addTab()
    }

    /** "+" button: sheet kholta hai. */
    fun openAddSheet(url: String = if (isDemo) SAMPLE_URL else "") {
        sheetUrl = url
        sheetOpen = true
    }

    /** Naya download: engine ho to usay URL deta hai, warna demo row banata hai. */
    fun startDownload(url: String, demoSizeMb: Float = if (url == SAMPLE_URL) 842f else 100f) {
        val link = url.trim()
        if (!isWebLink(link)) {
            toast("Enter a valid link")
            return
        }
        val current = engine
        if (current == null) {
            val name = fileNameOf(link)
            addDownload(name, extensionOf(name), demoSizeMb)
        } else {
            current.start(link)
            showDownloads()
        }
    }

    /** Engine se real list yahan dein. Sirf main thread se call karein. */
    fun updateDownloads(list: List<Download>) {
        downloads.clear()
        downloads.addAll(list)
    }

    private fun showDownloads() {
        filter = DlFilter.All
        go(NavTab.Downloads)
        toast("Download started")
    }

    private fun addDownload(name: String, ext: String, sizeMb: Float) {
        downloads.add(0, Download(nextId++, name, ext, sizeMb, 1f, DlStatus.Running, 5.2f))
        showDownloads()
    }

    fun toggleDownload(id: Long) {
        val i = downloads.indexOfFirst { it.id == id }
        if (i < 0) return
        val d = downloads[i]
        if (d.status == DlStatus.Done) return
        val running = d.status == DlStatus.Running
        val current = engine
        if (current != null) {
            if (running) current.pause(id) else current.resume(id)
            return
        }
        downloads[i] =
            if (running) d.copy(status = DlStatus.Paused, speed = 0f)
            else d.copy(status = DlStatus.Running, speed = 4f + Random.nextFloat() * 3f)
    }

    fun mobileSpeedOf(d: Download): Float = when {
        !dualEnabled || d.status != DlStatus.Running -> 0f
        !isDemo -> d.mobileSpeed
        d.sizeMb > 100f -> d.speed * DEMO_MOBILE_SHARE
        else -> 0f
    }

    fun usesDual(d: Download) = mobileSpeedOf(d) > 0f

    fun effectiveSpeed(d: Download) = d.speed + mobileSpeedOf(d)

    val wifiSpeed: Float
        get() = downloads.filter { it.status == DlStatus.Running }.map { it.speed }.sum()

    /** Har row ki mobile speed ka total, taake panel aur rows ka hisaab barabar rahe. */
    val mobileSpeed: Float
        get() = downloads.map { mobileSpeedOf(it) }.sum()

    /** DEMO: fake progress. Real engine lagane ke baad isay hata dein. */
    fun demoTick() {
        if (!isDemo) return
        for (i in downloads.indices) {
            val d = downloads[i]
            if (d.status != DlStatus.Running) continue
            val speed = maxOf(1.5f, d.speed + (Random.nextFloat() - .5f) * 1.2f)
            val moved = d.copy(speed = speed)
            val p = minOf(100f, d.progress + effectiveSpeed(moved) * 100f / d.sizeMb)
            downloads[i] = moved.copy(progress = p, status = if (p >= 100f) DlStatus.Done else DlStatus.Running)
        }
    }
}

fun formatSize(mb: Float): String =
    if (mb >= 1000f) String.format(Locale.US, "%.1f GB", mb / 1000f) else "${Math.round(mb)} MB"

fun formatSpeed(v: Float): String = String.format(Locale.US, "%.1f", v)

fun isWebLink(url: String): Boolean =
    (url.startsWith("https://", true) || url.startsWith("http://", true)) &&
        url.substringAfter("://").isNotBlank() && url.none { it.isWhitespace() }

fun fileNameOf(url: String): String =
    url.substringAfter("://").substringBefore('?').substringBefore('#')
        .substringAfter('/', "").trimEnd('/').substringAfterLast('/')
        .ifBlank { "download" }

fun extensionOf(name: String): String =
    name.substringAfterLast('.', "").take(4).uppercase(Locale.US).ifBlank { "FILE" }
