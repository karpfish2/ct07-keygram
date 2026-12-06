#!/bin/bash
# Установка на CT07: WRITE_SECURE_SETTINGS и «режим мыши» (ct07-install.sh), доступ к памяти и камере,
# перезапуск с уже выданными правами.
# Использование:
#   ./install.sh            — ставит последний собранный build/app.apk
#   ./install.sh plain      — ставит build/KeyGram.apk (обычный Telegram)
#   ./install.sh xray       — ставит build/KeyGram-Xray.apk (со встроенным Xray)
set -e
D="$(dirname "$0")"
PKG=io.github.keygram
case "${1:-}" in
    plain) APK="$D/build/KeyGram.apk" ;;
    xray)  APK="$D/build/KeyGram-Xray.apk" ;;
    "")    APK="$D/build/app.apk" ;;
    *)     APK="$1" ;;
esac
"$D/scripts/ct07-install.sh" "$APK" .MainActivity
S=$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')
for perm in WRITE_EXTERNAL_STORAGE READ_EXTERNAL_STORAGE CAMERA RECORD_AUDIO; do
    adb -s "$S" shell pm grant $PKG android.permission.$perm
done
adb -s "$S" shell am force-stop $PKG
adb -s "$S" shell am start -n $PKG/.MainActivity
