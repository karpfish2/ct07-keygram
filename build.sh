#!/bin/bash
# Сборка KeyGram: ядро TDLib из модуля Telegram X (tdlib/fetch.sh, если ещё не скачано),
# ключи API из api.properties (иначе — публичные тестовые ключи TDLib), затем APK скриптом скилла ctyon-ct07.
# Результат: build/app.apk
set -euo pipefail
D="$(cd "$(dirname "$0")" && pwd)"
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
mkdir -p "$D/res/values"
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
VERSION_NAME="${VERSION_NAME:-1.0}" exec "$D/scripts/build.sh" "$D" "$@"
