# NeoDM Android toolchain environment — source with:  source ~/workspace/project-neo/ANDROID_ENV.sh
# JDK 17 (Temurin 17.0.21.1+2) + Android SDK (cmdline-tools, platform-tools 37.0.3,
# platforms android-36 + build-tools 36.0.0). Installed 2026-11-26.
# NOTE: platforms;android-37 is NOT installed — Google has not published API 37
# (absent from repository2-1.xml, platform-37_r01/r02.zip return 404). compileSdk 37
# cannot compile until Google publishes it; use compileSdk 36 meanwhile.
# NOTE: JVM network (sdkmanager / Gradle dependency downloads) is blocked on this VM
# for Java processes (sandbox intercepts Java sockets; curl/wget/python work fine).
# SDK packages below were installed manually from Google zips verified by SHA1.

export JAVA_HOME="$HOME/.local/jdk17"
export ANDROID_HOME="$HOME/Android/sdk"
export ANDROID_SDK_ROOT="$HOME/Android/sdk"
# Gradle otherwise resolves user.home to /root (passwd entry) instead of $HOME
export GRADLE_USER_HOME="$HOME/.gradle"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

# Proxy for JVM tools (sdkmanager, Gradle): derive credentials from the shell's
# https_proxy at source time — the secret is NEVER written into this file.
if [ -n "$https_proxy" ]; then
  _proxy_user=$(printf '%s' "$https_proxy" | sed -E 's#^https?://([^:@]+):([^@]+)@.*#\1#')
  _proxy_pass=$(printf '%s' "$https_proxy" | sed -E 's#^https?://([^:@]+):([^@]+)@.*#\2#')
  _proxy_host=$(printf '%s' "$https_proxy" | sed -E 's#^https?://[^@]+@([^:]+):([0-9]+)#\1#')
  _proxy_port=$(printf '%s' "$https_proxy" | sed -E 's#^https?://[^@]+@([^:]+):([0-9]+)#\2#')
  export SDKMANAGER_OPTS="-Dhttps.proxyHost=$_proxy_host -Dhttps.proxyPort=$_proxy_port -Dhttps.proxyUser=$_proxy_user -Dhttps.proxyPassword=$_proxy_pass -Dhttp.proxyHost=$_proxy_host -Dhttp.proxyPort=$_proxy_port -Dhttp.proxyUser=$_proxy_user -Dhttp.proxyPassword=$_proxy_pass -Djdk.http.auth.tunneling.disabledSchemes= -Djdk.http.auth.proxying.disabledSchemes="
  unset _proxy_user _proxy_pass _proxy_host _proxy_port
  # NOTE: JAVA_TOOL_OPTIONS is deliberately NOT set here — it would print the
  # proxy password into every JVM's stderr ("Picked up JAVA_TOOL_OPTIONS...").
  # Gradle proxy config belongs in the project's gradle.properties instead.
fi
