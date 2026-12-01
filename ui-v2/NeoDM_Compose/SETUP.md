# NeoDM UI – Project mein connect karne ka tareeqa

Steps tarteeb se karein. Pehle UI ko demo mode mein chalayein (Step 1–4), phir apna engine lagayein.

## Step 1: Files copy karein
ZIP kholein aur `com/neodm/ui` folder yahan copy karein:

```
app/src/main/java/com/neodm/ui/
├── NeoDmApp.kt          <- UI ka entry point
├── model/NeoState.kt    <- state + NeoEngine interface
├── theme/Theme.kt       <- colors, fonts
├── components/          <- icons, buttons, switch waghera
└── screens/             <- tamam screens
```
Agar project `src/main/kotlin` use karta hai to wahan copy karein.

## Step 2: Gradle
`app/build.gradle.kts`:

```kotlin
plugins {
    // pehle wale plugins ke saath. Kotlin 2.0+ ke liye zaroori:
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    buildFeatures { compose = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
}
```

Root `build.gradle.kts` ke `plugins` mein (version aap ke Kotlin version jaisa):

```kotlin
id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
```

- Project mein ye libraries ya naye versions pehle se hon to apne versions rakhein, dobara add na karein.
- `libs.versions.toml` use karte hain to yehi libraries wahan add karein.
- Kotlin 1.9 ya purana ho to plugin ki jagah `composeOptions { kotlinCompilerExtensionVersion = "..." }` chahiye
  (version Kotlin ke mutabiq), aur upar wali library versions bhi purani leni pad sakti hain. Behtar hai Kotlin 2.0+ use karein.
- `compileSdk` kam se kam 34 rakhein.

## Step 3: AndroidManifest.xml
Apni activity par `adjustResize` lagayein, taake keyboard "Add download" sheet ko na chhupaye:

```xml
<activity
    android:name=".MainActivity"
    android:exported="true"
    android:windowSoftInputMode="adjustResize">
    <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
    </intent-filter>
</activity>
```
Download ya WebView ke liye `<application>` se bahar:

```xml
<uses-permission android:name="android.permission.INTERNET" />
```

## Step 4: MainActivity (demo mode)

```kotlin
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.neodm.ui.NeoDmApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { NeoDmApp() }
    }
}
```
**Sync Now** dabayein aur Run karein. Sample downloads chalte nazar aane chahiye.
Demo mode mein screen rotate karne par state reset hoti hai; Step 5 ka ViewModel ye theek karta hai.

## Step 5: Apna download engine lagayein
`NeoEngine` mein teen functions hain: `start`, `pause`, `resume`.
Engine dene par sample downloads aur fake progress **band** ho jate hain.

`NeoViewModel.kt` (apne app package mein):

```kotlin
import androidx.lifecycle.ViewModel
import com.neodm.ui.model.Download
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.NeoEngine
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.extensionOf
import com.neodm.ui.model.fileNameOf

class NeoViewModel : ViewModel(), NeoEngine {
    val ui = NeoState(engine = this)

    private var nextId = 1L
    private var items = listOf<Download>()

    override fun start(url: String) {
        val name = fileNameOf(url)
        val item = Download(
            id = nextId++, name = name, ext = extensionOf(name),
            sizeMb = 0f, progress = 0f, status = DlStatus.Waiting,
        )
        publish(listOf(item) + items)
        // TODO: yahan apna downloader start karein
    }

    override fun pause(id: Long) {
        // TODO: apna downloader pause karein
        setStatus(id, DlStatus.Paused)
    }

    override fun resume(id: Long) {
        // TODO: apna downloader resume karein
        setStatus(id, DlStatus.Running)
    }

    /** Apne downloader ke progress callback se ye call karein (main thread par). */
    fun onProgress(id: Long, sizeMb: Float, percent: Float, wifiMbps: Float) {
        publish(items.map {
            if (it.id != id) it else it.copy(
                sizeMb = sizeMb, progress = percent, speed = wifiMbps,
                status = if (percent >= 100f) DlStatus.Done else DlStatus.Running,
            )
        })
    }

    private fun setStatus(id: Long, status: DlStatus) {
        publish(items.map {
            if (it.id != id) it else it.copy(status = status, speed = 0f, mobileSpeed = 0f)
        })
    }

    private fun publish(list: List<Download>) {
        items = list
        ui.updateDownloads(list)
    }
}
```
Is example mein asli download **nahi** hota. `TODO` wali jagah aap ka code aayega; tab tak naya item "Waiting for Wi‑Fi" dikhata hai.

`MainActivity`:

```kotlin
setContent {
    val vm: NeoViewModel = viewModel()   // import androidx.lifecycle.viewmodel.compose.viewModel
    NeoDmApp(state = vm.ui)
}
```

### Data ke rules
| Field | Matlab |
|---|---|
| `id` | Har download ka alag, kabhi na badalne wala number |
| `sizeMb` | File size MB mein |
| `progress` | 0 se 100 |
| `speed` | Wi‑Fi speed, MB/s (megabytes) |
| `mobileSpeed` | Mobile data speed, MB/s. Dual connection na ho to 0 |
| `status` | `Running`, `Paused`, `Waiting`, `Done` |

- `updateDownloads()` sirf **main thread** se call karein (background se ho to `viewModelScope.launch`).
- Progress har 0.5–1 second mein bhejna kaafi hai, har byte par nahi.
- Android par app band ya background mein ho to download jari rakhne ke liye Foreground Service
  ya WorkManager chahiye. Us surat mein engine ko ViewModel ke bajaye service / repository mein rakhein.
- App dobara khulne par list wapas lane ke liye apne database se `updateDownloads()` call karein.

## Step 6: Asli browser (WebView)
```kotlin
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

NeoDmApp(
    state = vm.ui,
    pageContent = { url ->
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = WebViewClient()
                }
            },
            update = { web ->
                if (web.tag != url) {
                    web.tag = url
                    web.loadUrl("https://$url")
                }
            },
        )
    },
)
```
Ye sirf shuruaati example hai:
- Search bar abhi `neodm.search/?q=` (nakli address) kholta hai. `NeoState.openPage()` mein apna search URL dein.
- Shortcuts naam se `.org` address banate hain, jo har site ke liye sahi nahi. `openPage()` mein asli URLs dein.
- Page close karne par WebView khatam ho jata hai. WebView ki history ke liye Back button, aur asli tabs, aap ko alag banane honge.
- "Download media" button khali sheet kholta hai. Media detect karne ka code aap ka hoga; mila hua link
  `state.openAddSheet(url)` se sheet mein bhejein. Us button par "2" abhi fixed hai.

## Step 7: Settings aur buttons
Settings ki values `NeoState` mein hain: `dualEnabled`, `aiEnabled`, `themeMode`, `liteMode`, `pauseOnMobile`,
`adBlock`, `httpsOnly`, `warnBeforeData`, `stopOnRoaming`, `aiAutoOff`, `askBeforeRemove`.

Ye app band hone par save **nahi** hoti. DataStore mein save karein, aur change sun'ne ke liye:

```kotlin
// kisi composable ke andar
LaunchedEffect(vm) {
    snapshotFlow { vm.ui.dualEnabled }.collect { enabled -> /* engine aur DataStore update */ }
}
// imports: androidx.compose.runtime.LaunchedEffect, androidx.compose.runtime.snapshotFlow
```

Jin buttons ka action app ko dena hai:

```kotlin
NeoDmApp(
    state = vm.ui,
    onItemClick = { name ->
        when (name) {
            "Download folder" -> { /* folder picker */ }
            "Speed limit" -> { /* dialog */ }
            "History" -> { /* history screen */ }
        }
    },
)
```
`onItemClick` Settings ki link rows, data limit rows aur browser menu ke zyada tar items ke liye hai.
Scan, Share aur feed ka More button sirf toast dikhate hain (`BrowserScreen.kt` mein badlein).

## Step 8: Release se pehle placeholders
Ye sab sirf design hai. Asli feature lagayein ya UI se hata dein:
- QR code, pairing code `4829 1736`, endpoint `192.168.1.24`, "Recent activity" (`SubScreens.kt`)
- Dual connection, MCP server / AI control, ad blocker, HTTPS-only
- "Video found on your last page" card aur uska Get button (`BrowserScreen.kt`). Engine laga ho to Get sample link engine ko bhejta hai.
- "Wi‑Fi + 4G · 2 GB daily cap", "2 GB", "8 connections", "Downloads" folder, "All modules healthy"
- "Download media 2" ka count, "(2) inactive items", tab search

## Package name badalna
Android Studio mein `com.neodm.ui` folder par right click > **Refactor > Rename** (ya Move).

## Geist font (preview jaisa look)
1. Google Fonts se Geist aur Geist Mono download karein.
2. Static `.ttf` files `app/src/main/res/font/` mein rakhein. Naam sirf lowercase, numbers aur `_`
   (maslan `geist_regular.ttf`).
3. `theme/Theme.kt` mein `NeoFonts.Sans` aur `NeoFonts.Mono` badlein:

```kotlin
val Sans: FontFamily = FontFamily(
    Font(R.font.geist_regular, FontWeight.Normal),
    Font(R.font.geist_medium, FontWeight.Medium),
    Font(R.font.geist_semibold, FontWeight.SemiBold),
    Font(R.font.geist_bold, FontWeight.Bold),
    Font(R.font.geist_extrabold, FontWeight.ExtraBold),
)
```
Imports: `androidx.compose.ui.text.font.Font`, `androidx.compose.ui.text.font.FontWeight`, aur apni app ka `R`.

## Aam errors
| Error | Hal |
|---|---|
| `Unresolved reference: compose` | Step 2 ki dependencies aur Gradle Sync |
| "Compose Compiler Gradle plugin is required" | `org.jetbrains.kotlin.plugin.compose` plugin lagayein |
| `Unresolved reference: WindowCompat` | `androidx.core:core-ktx` add karein |
| `Unresolved reference: viewModel` | `lifecycle-viewmodel-compose` add karein |
| compileSdk ka error | `compileSdk` barhayein, jitna error mein likha ho |
| Upar title bar do baar | Activity theme `NoActionBar` wala rakhein |
| Keyboard sheet ko chhupata hai | Step 3 ka `adjustResize` aur Step 4 ka `enableEdgeToEdge()` |

Koi aur error aaye to poora error text, file ka naam aur line number bhej dein.
