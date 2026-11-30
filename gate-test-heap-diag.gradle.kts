// TEMPORARY VPS diagnostic — :mcp memory root-cause run. 2048m test heap +
// heap dump on OOM, so the failing run leaves evidence of what holds memory.
// Not committed, delete at gate end.
allprojects {
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        maxHeapSize = "2048m"
        jvmArgs("-XX:+HeapDumpOnOutOfMemoryError", "-XX:HeapDumpPath=/root/mcp-oom.hprof")
    }
}
