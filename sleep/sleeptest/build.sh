#!/usr/bin/env bash
# Build and sign the sleep test app. No Gradle, like probe/build.sh.
#
# targetSdk is 30 on purpose: below 31 an app needs no permission for exact alarms and
# no foreground service type, which keeps the test about sleep and nothing else.
#
#   ANDROID_SDK, BUILD_TOOLS, PLATFORM, JAVA_HOME can be overridden as in probe/build.sh.
set -e

here="$(cd "$(dirname "$0")" && pwd)"

if [ -z "$ANDROID_SDK" ]; then
  for c in "$ANDROID_HOME" "$HOME/AppData/Local/Android/Sdk" "$HOME/Android/Sdk" \
           "$HOME/Library/Android/sdk"; do
    [ -n "$c" ] && [ -d "$c/platform-tools" ] && ANDROID_SDK="$c" && break
  done
fi
[ -d "$ANDROID_SDK" ] || { echo "ANDROID_SDK not found; set it explicitly"; exit 1; }

BUILD_TOOLS="${BUILD_TOOLS:-$(ls -1 "$ANDROID_SDK/build-tools" | sort -V | tail -1)}"
PLATFORM="${PLATFORM:-$(ls -1 "$ANDROID_SDK/platforms" | grep -E '^android-[0-9]+$' | sort -V | tail -1)}"
BT="$ANDROID_SDK/build-tools/$BUILD_TOOLS"
AJ="$ANDROID_SDK/platforms/$PLATFORM/android.jar"

bt() {
  for e in "" ".bat" ".exe" ".cmd"; do
    [ -f "$BT/$1$e" ] && { echo "$BT/$1$e"; return; }
  done
  echo "build-tool not found: $1 (looked in $BT)" >&2; exit 1
}

JAVAC="$(command -v javac || true)"
if [ -n "$JAVA_HOME" ]; then
  jh="$JAVA_HOME"; command -v cygpath >/dev/null && jh="$(cygpath -u "$JAVA_HOME")"
  for j in "${jh%/}/bin/javac" "${jh%/}/bin/javac.exe"; do [ -f "$j" ] && JAVAC="$j" && break; done
fi
[ -n "$JAVAC" ] || { echo "javac not found; set JAVA_HOME"; exit 1; }
# d8.bat and apksigner.bat run java from JAVA_HOME, so point it at the JDK we compile with
# (a stale JAVA_HOME left over from a JDK update otherwise breaks them silently).
jdk="$(dirname "$(dirname "$(command -v "$JAVAC")")")"
command -v cygpath >/dev/null && jdk="$(cygpath -w "$jdk")"
export JAVA_HOME="$jdk"

echo "sdk=$ANDROID_SDK  build-tools=$BUILD_TOOLS  platform=$PLATFORM"
rm -rf "$here/build"; mkdir -p "$here/build/classes"

"$JAVAC" -Xlint:-options -source 11 -target 11 -classpath "$AJ" -d "$here/build/classes" \
    $(find "$here/src" -name '*.java')

"$(bt d8)" --lib "$AJ" --min-api 26 --output "$here/build/" \
    $(find "$here/build/classes" -name '*.class')
[ -f "$here/build/classes.dex" ] || { echo "d8 produced no classes.dex"; exit 1; }

"$(bt aapt2)" link -I "$AJ" --manifest "$here/AndroidManifest.xml" \
    --min-sdk-version 26 --target-sdk-version 30 -o "$here/build/unsigned.apk"

cd "$here/build"
python -c "
import zipfile
z = zipfile.ZipFile('unsigned.apk','a',zipfile.ZIP_DEFLATED)
z.write('classes.dex','classes.dex'); z.close()"

"$(bt zipalign)" -p -f 4 unsigned.apk aligned.apk

ks="${KEYSTORE:-$HOME/.android/debug.keystore}"
[ -f "$ks" ] || { echo "no keystore at $ks (build the probe once, or set KEYSTORE)"; exit 1; }
"$(bt apksigner)" sign --ks "$ks" --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias androiddebugkey --out sleeptest.apk aligned.apk 2>&1 \
  | grep -viE 'warning|restricted' || true

echo "built: $here/build/sleeptest.apk ($(wc -c < sleeptest.apk) bytes)"
