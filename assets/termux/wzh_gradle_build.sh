# WZH 2 APK: on-phone build with REAL Gradle (the way AndroidIDE and Android Studio build).
# Runs inside Termux. The app serves the project on 127.0.0.1 and receives the log + the APK back.
# $1 = the app's local address, $2 = the app id to give the built app (optional),
# $3 = the Gradle task to run (assembleDebug when empty, e.g. assembleFreeRelease for a flavor + build type)
#
# What makes Gradle work on a phone (the AndroidIDE recipe):
#  - the project's own gradlew (the exact Gradle version it was made for), else Termux's gradle package
#  - Termux's ARM aapt2 instead of the x86 one the Android Gradle Plugin would download
#  - an SDK folder with the license accepted, so the plugin fetches the platform + build tools itself
#  - Kotlin compiled inside the Gradle process (no separate Kotlin daemon), no native Gradle libraries
B="$1"
APPID_ARG="$2"
TASK="${3:-assembleDebug}"
case "$TASK" in *[!A-Za-z0-9_:.-]*) TASK="assembleDebug" ;; esac
W="$HOME/wzh_gradle"
mkdir -p "$W"

post() { curl -s -m 60 -X POST --data-binary "$2" "$B/$1" >/dev/null 2>&1; }
step() { post step "$1"; }
sendlog() { [ -s "$1" ] && curl -s -m 120 -X POST --data-binary @"$1" "$B/log" >/dev/null 2>&1; }
fail() { post status "fail: $1"; exit 1; }

step "Checking the tools"
export DEBIAN_FRONTEND=noninteractive
export PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
export PATH="$PREFIX/bin:$PATH"
if ! curl --version >/dev/null 2>&1; then
  apt-get update -y >/dev/null 2>&1
  apt-get -y -o Dpkg::Options::=--force-confnew full-upgrade >/dev/null 2>&1
  apt-get -y install --reinstall curl libcurl openssl >/dev/null 2>&1
fi
wzh_have() { command -v "$1" >/dev/null 2>&1; }
# Installs the first package name that works, telling the app now and then that the build is alive.
wzh_pkg() {
  local ok=1 p
  ( while :; do step "Downloading $1 (first time only, use Wi-Fi)"; sleep 8; done ) &
  local ka=$!
  for p in "$@"; do
    pkg install -y "$p" >"$W/pkg.log" 2>&1 && { ok=0; break; }
  done
  kill "$ka" >/dev/null 2>&1; wait "$ka" 2>/dev/null
  [ $ok -ne 0 ] && sendlog "$W/pkg.log"
  return $ok
}

# JDK 17 is what the Android Gradle Plugin 8 needs (21 also works).
for d in java-17-openjdk java-21-openjdk; do
  [ -z "$JAVA_HOME" ] && [ -d "$PREFIX/lib/jvm/$d" ] && export JAVA_HOME="$PREFIX/lib/jvm/$d"
done
if ! wzh_have java || ! wzh_have javac; then
  wzh_pkg openjdk-17 openjdk-21 || true
  for d in java-17-openjdk java-21-openjdk; do
    [ -z "$JAVA_HOME" ] && [ -d "$PREFIX/lib/jvm/$d" ] && export JAVA_HOME="$PREFIX/lib/jvm/$d"
  done
fi
wzh_have aapt2 || wzh_pkg aapt2 || true
wzh_have unzip || wzh_pkg unzip || true
wzh_have zip   || wzh_pkg zip || true
for t in java javac aapt2 unzip curl; do
  wzh_have "$t" || fail "$t could not be downloaded. Check your internet connection, then try again."
done

step "Unpacking the project"
rm -rf "$W/p"
mkdir -p "$W/p"
curl -sf -m 300 -o "$W/project.zip" "$B/project.zip" || fail "could not get the project from the app"
unzip -q -o "$W/project.zip" -d "$W/p" || fail "could not unzip the project"
rm -f "$W/project.zip"

# The Gradle root: the folder with settings.gradle(.kts) closest to the top.
SET=$(find "$W/p" -type d \( -name build -o -name .gradle \) -prune -o \( -name settings.gradle -o -name settings.gradle.kts \) -print 2>/dev/null | awk '{print length($0) " " $0}' | sort -n | head -1 | cut -d' ' -f2-)
if [ -n "$SET" ]; then
  ROOT=$(dirname "$SET")
else
  # a single-module project without settings file: the folder holding the top build.gradle
  BG=$(find "$W/p" -type d \( -name build -o -name .gradle \) -prune -o \( -name build.gradle -o -name build.gradle.kts \) -print 2>/dev/null | awk '{print length($0) " " $0}' | sort -n | head -1 | cut -d' ' -f2-)
  [ -z "$BG" ] && fail "This is not a Gradle project: no settings.gradle or build.gradle was found. Use the fast build instead."
  ROOT=$(dirname "$BG")
fi
cd "$ROOT" || fail "could not open the project folder"

# --- Gradle itself ---
GR=()
if [ -f "$ROOT/gradlew" ] && [ -f "$ROOT/gradle/wrapper/gradle-wrapper.jar" ]; then
  sed -i 's/\r$//' "$ROOT/gradlew" 2>/dev/null
  chmod +x "$ROOT/gradlew" 2>/dev/null
  GR=(sh "$ROOT/gradlew")
else
  wzh_have gradle || wzh_pkg gradle || true
  wzh_have gradle && GR=(gradle)
fi
[ ${#GR[@]} -eq 0 ] && fail "Gradle could not be set up (no gradlew in the project and Termux's gradle package could not be installed)."

# --- the Android SDK folder: accepting the license lets the Android Gradle Plugin download what it needs ---
export ANDROID_HOME="$W/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
mkdir -p "$ANDROID_HOME/licenses"
printf '\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n84831b9409646a918e30573bab4c9c91346d8abd\n' > "$ANDROID_HOME/licenses/android-sdk-license"
printf '\n84831b9409646a918e30573bab4c9c91346d8abd\n' > "$ANDROID_HOME/licenses/android-sdk-preview-license"
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > "$ROOT/local.properties"

# --- init script: gives the app the id chosen in the editor (the project's own id when none) ---
cat > "$W/wzh.init.gradle" <<'EOF'
allprojects {
    afterEvaluate { p ->
        def id = System.getenv('WZH_APPID')
        if (id && p.plugins.hasPlugin('com.android.application')) {
            p.android.defaultConfig.applicationId = id
        }
    }
}
EOF
INIT=()
if [ -n "$APPID_ARG" ]; then
  export WZH_APPID="$APPID_ARG"
  INIT=(-I "$W/wzh.init.gradle")
fi

# Phone-friendly memory and process settings. The client JVM and the build JVM get the same options so
# Gradle does not start a second Java process.
JV="-Xmx1536m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8"
export GRADLE_OPTS="$JV -Dorg.gradle.native=false"
export GRADLE_USER_HOME="$HOME/.gradle"
mkdir -p "$GRADLE_USER_HOME"

step "Starting Gradle (the first build downloads a lot, use Wi-Fi)"
rm -f "$W/gradle.log" "$W/gradle.rc" "$W/start.marker"
touch "$W/start.marker"
(
  "${GR[@]}" "$TASK" \
    --no-daemon --console=plain --stacktrace \
    ${INIT[@]+"${INIT[@]}"} \
    -Dorg.gradle.jvmargs="$JV" \
    -Dorg.gradle.native=false \
    -Dkotlin.compiler.execution.strategy=in-process \
    -Pandroid.aapt2FromMavenOverride="$PREFIX/bin/aapt2" \
    > "$W/gradle.log" 2>&1
  echo $? > "$W/gradle.rc"
) &
GP=$!

# While Gradle runs: forward its output to the app a piece at a time and say which stage it is in.
OFF=0
LAST="Starting Gradle (the first build downloads a lot, use Wi-Fi)"
while kill -0 "$GP" 2>/dev/null; do
  sleep 3
  SZ=$(wc -c < "$W/gradle.log" 2>/dev/null || echo 0)
  if [ "$SZ" -gt "$OFF" ]; then
    tail -c +$((OFF+1)) "$W/gradle.log" | head -c $((SZ-OFF)) > "$W/chunk"
    OFF=$SZ
    sendlog "$W/chunk"
    T=$(grep -o '> Task [^ ]*' "$W/chunk" | tail -1)
    case "$T" in
      *kapt*|*ksp*|*ompile*Kotlin*|*ompile*Java*|*ompile*Sources*) LAST="Compiling your code" ;;
      *ex*Builder*|*ergeDex*|*ergeExtDex*|*ergeProjectDex*|*ergeLibDex*) LAST="Converting to dex" ;;
      *package*|*assemble*|*Sign*|*sign*|*ptimize*) LAST="Packaging" ;;
      *esource*|*anifest*|*Aapt*|*aapt*) LAST="Preparing resources" ;;
    esac
  fi
  # said every round, so a long silent download is not mistaken for a stuck build
  step "$LAST"
done
wait "$GP" 2>/dev/null
RC=$(cat "$W/gradle.rc" 2>/dev/null || echo 1)
SZ=$(wc -c < "$W/gradle.log" 2>/dev/null || echo 0)
if [ "$SZ" -gt "$OFF" ]; then
  tail -c +$((OFF+1)) "$W/gradle.log" > "$W/chunk"
  sendlog "$W/chunk"
fi

if [ "$RC" != "0" ]; then
  MSG=$(grep -m1 -E 'What went wrong' -A2 "$W/gradle.log" | tail -n +2 | tr '\n' ' ' | cut -c1-300)
  [ -z "$MSG" ] && MSG="Gradle stopped with an error (code $RC)."
  post status "fail: $MSG"
  exit 1
fi

# --- the finished app: the APK this run made (any flavor / build type), else the newest one there is ---
APK=$(find "$ROOT" -path '*/build/outputs/apk/*' -name '*.apk' ! -name '*unaligned*' ! -name '*androidTest*' -newer "$W/start.marker" -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
[ -z "$APK" ] && APK=$(find "$ROOT" -path '*/build/outputs/apk/*' -name '*.apk' ! -name '*unaligned*' ! -name '*androidTest*' -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
[ -z "$APK" ] && fail "Gradle finished but no app (APK) was made. Is there an Android application module?"
step "Packaging"
curl -sf -m 600 -X PUT -T "$APK" "$B/out.apk" >/dev/null 2>&1 || fail "could not send the finished app back"
post status ok
rm -rf "$W/p" "$W/chunk"
