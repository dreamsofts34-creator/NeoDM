plugins {
    id("neodm.android.library")
}

android {
    namespace = "com.dreamsofts.neodm.torrent"
}

// No project dependencies, no production source (Phase 0.3 placeholder).
// The real torrent engine arrives in Phase 9; TorrentPlaceholderTest
// proves the module still ships empty.

dependencies {
    testImplementation(libs.junit)
}
