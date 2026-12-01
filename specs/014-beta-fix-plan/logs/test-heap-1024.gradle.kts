// ENGINE lane (Beta fix plan) — local test-worker heap for the suite runs.
// 1024m matches the VPS gate-test-heap-1024 init script. No heap dump
// (local cell; the VPS diag script's /root path does not exist here).
allprojects {
    tasks.withType<Test>().configureEach {
        maxHeapSize = "1024m"
    }
}
