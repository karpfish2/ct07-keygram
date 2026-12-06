#!/bin/bash
# Сборка KeyGram:
#   ./build.sh              — обычная версия без Xray → build/KeyGram.apk (+ build/app.apk)
#   XRAY=1 ./build.sh       — версия со встроенным Xray SOCKS5 + QR → build/KeyGram-Xray.apk (+ build/app.apk)
#   ./build.sh xray         — то же, что XRAY=1 ./build.sh
#   ./build.sh both         — собрать обе версии (build/KeyGram.apk и build/KeyGram-Xray.apk)
#   TEST_DC=1 ./build.sh    — проверочная сборка на тестовом сервере Telegram
set -euo pipefail
D="$(cd "$(dirname "$0")" && pwd)"

MODE="${XRAY:-0}"
if [ "${1:-}" = "both" ] || [ "${1:-}" = "all" ]; then
    MODE="both"; shift
elif [ "${1:-}" = "xray" ]; then
    MODE="1"; shift
elif [ "${1:-}" = "plain" ]; then
    MODE="0"; shift
fi

if [ ! -f "$D/lib/armeabi-v7a/libtdjni.so" ] || [ ! -f "$D/src/org/drinkless/tdlib/TdApi.java" ]; then
    "$D/tdlib/fetch.sh"
fi

API_ID=94575
API_HASH=a3406de8d171bb422bb6ddf3bbd800e2
if [ -f "$D/api.properties" ]; then
    API_ID=$(sed -n 's/^api_id *= *//p' "$D/api.properties" | tr -d '[:space:]')
    API_HASH=$(sed -n 's/^api_hash *= *//p' "$D/api.properties" | tr -d '[:space:]')
    echo "• ключи API: свои (api.properties)"
else
    echo "• ключи API: ТЕСТОВЫЕ TDLib — для постоянного пользования получите свои на my.telegram.org"
    echo "  и положите в $D/api.properties (api_id=… и api_hash=…)"
fi
mkdir -p "$D/res/values" "$D/build"
cat > "$D/res/values/api.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<!-- Создаётся build.sh из api.properties; не править вручную. -->
<resources>
    <string name="api_id" translatable="false">$API_ID</string>
    <string name="api_hash" translatable="false">$API_HASH</string>
    <string name="test_dc" translatable="false">${TEST_DC:-0}</string>
</resources>
EOF
[ "${TEST_DC:-0}" = 1 ] && echo "• ТЕСТОВЫЙ сервер Telegram (TEST_DC=1) — только для проверки"

build_variant() {
    local kind="$1"
    shift
    local out_name="KeyGram.apk"
    if [ "$kind" = "xray" ]; then
        out_name="KeyGram-Xray.apk"
        local xlib="$D/xray/lib/armeabi-v7a"
        if [ ! -f "$xlib/libxray.so" ] || [ ! -f "$D/xray/res/values/core.xml" ] || [ -n "$(find "$D/core" -newer "$xlib/libxray.so" -name '*.go' -o -newer "$xlib/libxray.so" -name 'go.*')" ]; then
            "$D/core/build.sh"
        fi
        if [ ! -f "$xlib/libqr.so" ] || [ -n "$(find "$D/qr" -newer "$xlib/libqr.so" -name '*.[ch]')" ]; then
            "$D/qr/build.sh"
        fi
    fi

    echo "=== Сборка: $out_name ($kind) ==="
    local stage="$D/build/stage-$kind"
    rm -rf "$stage"
    mkdir -p "$stage/res" "$stage/src" "$stage/lib/armeabi-v7a"

    if [ "$kind" = "xray" ]; then
        cp "$D/xray/AndroidManifest.xml" "$stage/AndroidManifest.xml"
    else
        cp "$D/AndroidManifest.xml" "$stage/AndroidManifest.xml"
    fi

    cp -R "$D/res/." "$stage/res/"
    if [ "$kind" = "xray" ]; then
        cp -R "$D/xray/res/." "$stage/res/"
    fi

    cp -R "$D/src/." "$stage/src/"
    if [ "$kind" = "xray" ]; then
        cp -R "$D/xray/src/." "$stage/src/"
    else
        cp -R "$D/plain/src/." "$stage/src/"
    fi

    for f in "$D/lib/armeabi-v7a/"*.so; do
        ln -s "$f" "$stage/lib/armeabi-v7a/$(basename "$f")"
    done
    if [ "$kind" = "xray" ]; then
        for f in "$D/xray/lib/armeabi-v7a/"*.so; do
            ln -s "$f" "$stage/lib/armeabi-v7a/$(basename "$f")"
        done
    fi

    VERSION_NAME="${VERSION_NAME:-1.0}" "$D/scripts/build.sh" "$stage" "$@"
    cp "$stage/build/app.apk" "$D/build/$out_name"
    cp "$stage/build/app.apk" "$D/build/app.apk"
    rm -rf "$stage"
    echo "→ $D/build/$out_name ($(stat -f %z "$D/build/$out_name") байт)"
}

if [ "$MODE" = "both" ]; then
    build_variant plain "$@"
    build_variant xray "$@"
elif [ "$MODE" = "1" ]; then
    build_variant xray "$@"
else
    build_variant plain "$@"
fi
