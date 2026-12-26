#!/usr/bin/env bash
# 手動ビルドパイプライン（LINE自動返信 v0.16.0）
# 依存jarとkotlincは映画記録プロジェクトの tools を共用する（読み取りのみ）。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME="$HOME/workspace/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$HOME/workspace/android-sdk"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
SHARED="$HOME/workspace/movie-record-native"
DEPS="$SHARED/tools/deps"
KOTLINC="$SHARED/tools/kotlinc"
OUT="$ROOT/build/manual34"
SRC="$ROOT/app/src/main"
VERSION_CODE=34
VERSION_NAME="0.17.0"
APK_OUT="$ROOT/build/line-autoreply-v${VERSION_NAME}.apk"

rm -rf "$OUT"
mkdir -p "$OUT/compiled-res" "$OUT/libres" "$OUT/classes" "$OUT/dex"

LIB_DIRS=(
  x-ui x-ui-graphics x-ui-text x-ui-unit x-ui-geometry x-ui-util
  x-foundation x-foundation-layout x-animation x-animation-core
  x-runtime x-runtime-saveable x-material3 x-material-ripple
  x-activity x-activity-compose x-activity-ktx
  x-lifecycle-runtime x-lifecycle-runtime-ktx x-lifecycle-viewmodel x-lifecycle-vm-savedstate
  x-lifecycle-runtime-compose x-lifecycle-livedata-core
  x-material-icons-core x-emoji2 x-interpolator
  x-savedstate x-savedstate-ktx x-core x-core-ktx x-poolingcontainer
  x-graphics-path x-tracing x-autofill x-versionedparcelable
)
LIB_JARS=()
for d in "${LIB_DIRS[@]}"; do
  if [ -f "$DEPS/$d/classes.jar" ]; then LIB_JARS+=( "$DEPS/$d/classes.jar" ); else echo "WARN: $d/classes.jar がありません" >&2; fi
done

APP_CP="$ANDROID_JAR"
for j in "$DEPS/core-common.jar" "$DEPS/x-core-runtime/classes.jar" \
         "$DEPS/annotation-jvm-1.9.1.jar" "$DEPS/collection-jvm-1.4.4.jar" "$DEPS/lifecycle-common-jvm.jar" \
         "$DEPS/kotlinx-coroutines-core-jvm-1.8.1.jar" "$DEPS/kotlinx-coroutines-android-1.8.1.jar" \
         "$DEPS/concurrent-futures-1.1.0.jar" "$DEPS/listenablefuture-1.0.jar" \
         "$DEPS/x-emoji2/libs/repackaged.jar" \
         "$SHARED/tools/kotlin-stdlib.jar" "${LIB_JARS[@]}"; do
  APP_CP="$APP_CP:$j"
done

echo "== aapt2 compile (app) =="
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/compiled-res"

echo "== aapt2 compile (libraries) =="
LIB_RES_INPUTS=()
EXTRA_PACKAGES=()
for d in "${LIB_DIRS[@]}"; do
  if [ -d "$DEPS/$d/res" ] && [ -n "$(find "$DEPS/$d/res" -type f | head -1)" ]; then
    "$BT/aapt2" compile --dir "$DEPS/$d/res" -o "$OUT/libres/$d.zip"
    LIB_RES_INPUTS+=( "$OUT/libres/$d.zip" )
    pkg="$(cat "$DEPS/$d/package.txt" 2>/dev/null || true)"
    if [ -n "$pkg" ]; then EXTRA_PACKAGES+=( "$pkg" ); fi
  fi
done
EXTRA_ARG=""
if [ "${#EXTRA_PACKAGES[@]}" -gt 0 ]; then
  EXTRA_ARG="--extra-packages $(IFS=:; echo "${EXTRA_PACKAGES[*]}")"
fi

echo "== aapt2 link =="
# shellcheck disable=SC2086
"$BT/aapt2" link \
  -o "$OUT/app-unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$SRC/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 35 \
  --version-code $VERSION_CODE --version-name $VERSION_NAME \
  $EXTRA_ARG \
  "$OUT/compiled-res"/*.flat "${LIB_RES_INPUTS[@]}"

echo "== kotlinc (Compose プラグイン) =="
find "$SRC/java" -name '*.kt' > "$OUT/sources.txt"
find "$OUT/gen" -name 'R.java' > "$OUT/gen-sources.txt" || true
"$KOTLINC/bin/kotlinc" \
  -Xmetadata-version=2.0 \
  -Xplugin="$KOTLINC/lib/compose-compiler-plugin.jar" \
  -classpath "$APP_CP" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt" @"$OUT/gen-sources.txt"

echo "== javac (R.java) =="
javac -encoding UTF-8 -cp "$OUT/classes:$APP_CP" -d "$OUT/classes" @"$OUT/gen-sources.txt"

echo "== d8 =="
DEX_INPUTS=( $(find "$OUT/classes" -name '*.class') )
for j in "$SHARED/tools/kotlin-stdlib.jar" \
         "$DEPS/kotlinx-coroutines-core-jvm-1.8.1.jar" "$DEPS/kotlinx-coroutines-android-1.8.1.jar" \
         "$DEPS/concurrent-futures-1.1.0.jar" "$DEPS/listenablefuture-1.0.jar" \
         "$DEPS/x-emoji2/libs/repackaged.jar" \
         "$DEPS/core-common.jar" "$DEPS/x-core-runtime/classes.jar" \
         "$DEPS/annotation-jvm-1.9.1.jar" "$DEPS/collection-jvm-1.4.4.jar" "$DEPS/lifecycle-common-jvm.jar" \
         "${LIB_JARS[@]}"; do
  DEX_INPUTS+=( "$j" )
done
"$BT/d8" --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" "${DEX_INPUTS[@]}"

echo "== dex とサービスファイルを APK へ =="
cd "$OUT"
cp app-unsigned.apk app-with-dex.apk
for dex in dex/*.dex; do
  zip -q app-with-dex.apk -j "$dex"
done
mkdir -p svc
cd svc
unzip -qo "$DEPS/kotlinx-coroutines-core-jvm-1.8.1.jar" 'META-INF/services/*' || true
unzip -qo "$DEPS/kotlinx-coroutines-android-1.8.1.jar" 'META-INF/services/*' || true
cd "$OUT"
if [ -d svc/META-INF/services ]; then
  (cd svc && zip -q ../app-with-dex.apk -r META-INF)
fi

echo "== native ライブラリ（graphics-path）を APK へ =="
rm -rf nativelib && mkdir -p nativelib
for abi_dir in "$DEPS/x-graphics-path/jni"/*/; do
  abi="$(basename "$abi_dir")"
  mkdir -p "nativelib/lib/$abi"
  cp "$abi_dir"/*.so "nativelib/lib/$abi/"
done
(cd nativelib && zip -0 -q ../app-with-dex.apk -r lib)

echo "== zipalign =="
"$BT/zipalign" -f -p 4 app-with-dex.apk app-aligned.apk

echo "== 署名 =="
PW="$(grep 'パスワード（ストア／キー共通）' "$ROOT/signing/README.md" | sed 's/.*: //')"
"$BT/apksigner" sign \
  --ks "$ROOT/signing/release.keystore" \
  --ks-key-alias lineautoreply-release \
  --ks-pass "pass:$PW" --key-pass "pass:$PW" \
  --out "$APK_OUT" \
  app-aligned.apk

echo "== 検証 =="
"$BT/apksigner" verify --print-certs "$APK_OUT" | head -3
for entry in "lib/arm64-v8a/libandroidx.graphics.path.so" \
             "META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"; do
  if ! unzip -l "$APK_OUT" | grep -q "$entry"; then
    echo "ERROR: APK に $entry がありません" >&2
    exit 1
  fi
done
DEX_TMP="$(mktemp -d)"
unzip -qo "$APK_OUT" 'classes*.dex' -d "$DEX_TMP"
for cls in "LocalLifecycleOwnerKt" "androidx/compose/material/icons/Icons" "EmojiCompat" \
           "ReplyService" "AiClient" "MainActivity" "BootReceiver" "HistoryStore" "LogStore" "ReplyHistoryStore" \
           "requestRebind" "generativelanguage.googleapis.com"; do
  if ! grep -aq "$cls" "$DEX_TMP"/classes*.dex; then
    echo "ERROR: dex に $cls が見つかりません" >&2
    exit 1
  fi
done
rm -rf "$DEX_TMP"
echo "依存チェック OK"
ls -la "$APK_OUT"
sha256sum "$APK_OUT"
echo "BUILD OK: $APK_OUT"
