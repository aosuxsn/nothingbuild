# WZH 2 APK: downloads the Gradle build tools in Termux (one time), with no window to watch.
# $1 = the app's local address. Reports each step to the app so it can show progress.
B="$1"
post() { curl -s -m 60 -X POST --data-binary "$2" "$B/$1" >/dev/null 2>&1; }
step() { post step "$1"; }
fail() { post status "fail: $1"; exit 1; }

export DEBIAN_FRONTEND=noninteractive
export PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
export PATH="$PREFIX/bin:$PATH"
W="$HOME/wzh_gradle"
mkdir -p "$W"

step "Checking Termux"
if ! curl --version >/dev/null 2>&1; then
  apt-get update -y >/dev/null 2>&1
  apt-get -y -o Dpkg::Options::=--force-confnew full-upgrade >/dev/null 2>&1
  apt-get -y install --reinstall curl libcurl openssl >/dev/null 2>&1
fi
curl --version >/dev/null 2>&1 || fail "Termux's curl does not start. Open Termux once, run: pkg upgrade, then try again."

have() { command -v "$1" >/dev/null 2>&1; }
# installs the first package name that works, saying every few seconds that it is still going
inst() {
  local label="$1" p ok=1
  shift
  ( while :; do step "$label"; sleep 6; done ) &
  local ka=$!
  for p in "$@"; do
    pkg install -y "$p" >"$W/setup.log" 2>&1 && { ok=0; break; }
  done
  kill "$ka" >/dev/null 2>&1; wait "$ka" 2>/dev/null
  return $ok
}

step "Updating package lists"
pkg update -y >"$W/setup.log" 2>&1

have java && have javac || inst "Downloading Java (about 150 MB)" openjdk-17 openjdk-21
have aapt2 || inst "Downloading aapt2" aapt2
have unzip || inst "Downloading unzip" unzip
have zip || inst "Downloading zip" zip
have gradle || inst "Downloading Gradle (about 100 MB)" gradle

step "Getting the Android SDK folder ready"
mkdir -p "$W/sdk/licenses"
printf '\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n84831b9409646a918e30573bab4c9c91346d8abd\n' > "$W/sdk/licenses/android-sdk-license"
printf '\n84831b9409646a918e30573bab4c9c91346d8abd\n' > "$W/sdk/licenses/android-sdk-preview-license"

MISSING=""
for t in java javac aapt2 unzip zip; do have "$t" || MISSING="$MISSING $t"; done
[ -n "$MISSING" ] && fail "could not download:$MISSING. Check your internet connection and try again."
step "Done"
post status ok
