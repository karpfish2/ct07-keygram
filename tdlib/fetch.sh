#!/bin/bash
# Ядро TDLib из модуля Telegram X (github.com/TGX-Android/tdlib, Boost Software License 1.0):
# готовая libtdjni.so (armeabi-v7a, собрана под API 23) и Java-обёртка org.drinkless.tdlib.
# Коммит модуля — в version.txt рядом. git-lfs не нужен: .so берётся с media.githubusercontent.com.
set -euo pipefail
D="$(cd "$(dirname "$0")" && pwd)"
APP="$(dirname "$D")"
REV="$(cat "$D/version.txt")"
LIBDIR="${TDLIB_LIBDIR:-30.0.16248370/android-23}"
RAW="https://raw.githubusercontent.com/TGX-Android/tdlib/$REV"
LFS="https://media.githubusercontent.com/media/TGX-Android/tdlib/$REV"
mkdir -p "$APP/lib/armeabi-v7a" "$APP/src/org/drinkless/tdlib"
OUT="$APP/lib/armeabi-v7a"
curl -fL --retry 3 -o "$OUT/libtdjni.so" "$LFS/src/main/libs/$LIBDIR/armeabi-v7a/libtdjni.so"
# OpenSSL от TGX переименован (libcryptox/libsslx), чтобы не путаться с системным
for f in libcryptox.so libsslx.so; do
    curl -fL --retry 3 -o "$OUT/$f" "$LFS/openssl/$LIBDIR/armeabi-v7a/lib/$f"
done
# libc++_shared.so нужна от NDK 30 (tdjni зовёт std::__ndk1::__hash_memory, которой нет в NDK 29):
# берём её из релизного APK Telegram X (вариант marshmallow) — там та же сборка NDK 30
TGX_APK_URL="${TGX_APK_URL:-https://github.com/TGX-Android/Telegram-X/releases/download/v0.29.2.1834-beta/Telegram-X-0.29.2.1834-marshmallow-beta.apk}"
TMPD="$(mktemp -d)"
curl -fL --retry 3 -o "$TMPD/tgx.apk" "$TGX_APK_URL"
unzip -o -j "$TMPD/tgx.apk" lib/armeabi-v7a/libc++_shared.so -d "$OUT/"
rm -rf "$TMPD"
for f in TdApi.java Client.java; do
    curl -fL --retry 3 -o "$APP/src/org/drinkless/tdlib/$f" "$RAW/src/main/java/org/drinkless/tdlib/$f"
done
curl -fL --retry 3 -o "$D/LICENSE_1_0.txt" "$RAW/LICENCE" || true
for f in libtdjni.so libcryptox.so libsslx.so libc++_shared.so; do
    head -c 4 "$OUT/$f" | grep -q ELF || { echo "$f не ELF (LFS-указатель?)" >&2; exit 1; }
done
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
NDK="$ANDROID_HOME/ndk/$(ls "$ANDROID_HOME/ndk" | sort -V | tail -1)"
"$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-strip" --strip-unneeded "$OUT/libcryptox.so" "$OUT/libsslx.so" "$OUT/libtdjni.so"
# javac -source 8 с bootclasspath android.jar не компилирует лямбды: единственную в Client.java меняем на анонимный класс
perl -0pi -e 's/resultHandler = handler != null \? object -> handler\.onResult\(answer\) : null;/final TdApi.Object fAnswer = answer;\n            resultHandler = handler != null ? new ResultHandler() { public void onResult(TdApi.Object o) { handler.onResult(fAnswer); } } : null;/' "$APP/src/org/drinkless/tdlib/Client.java"
grep -q 'fAnswer' "$APP/src/org/drinkless/tdlib/Client.java" || { echo "патч Client.java не применился" >&2; exit 1; }
ls -l "$APP/lib/armeabi-v7a/" "$APP/src/org/drinkless/tdlib/"
