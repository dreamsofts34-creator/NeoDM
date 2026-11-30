# Compile check 4.7 — PARTIAL (feature-browser green, :app blocked)

- Log: `build-4b-twentieth.log` (run 20, 2026-11-28 ~04:41 PKT).
- `:feature-browser:compileDebugKotlin` PASSED, `:feature-browser:compileDebugUnitTestKotlin` PASSED.
- Covers T066/T067 (WebPlatformTest), T069–T073 (policy in WebPlatform.kt: permissions, window/popup, fullscreen/PiP, cert interstitial, Safe Browsing/HTTPS-only/DNT/GPC, per-site JS).
- NOT done: T068 (WebChromeClient engine translations — file chooser / permission requests / fullscreen / JS dialogs / HTTP auth — policy done, engine hooks are lane 4A's T017 follow-up).
- BLOCKED: T074 (manifest permissions) + T075 (compile check) live in `:app`, whose compile failed at `:app:kspDebugKotlin` (Hilt KSP cannot resolve `Dns` in `AppModule.provideDns` — see compile-4-4.md). Needs run 21.
- WebView behaviour is on-device only (Phase 8.2), never claimed from JVM tests.
- No suites executed (compile-check only).
