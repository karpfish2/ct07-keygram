#!/bin/bash
# Установка на CT07: WRITE_SECURE_SETTINGS и «режим мыши» (ct07-install.sh), доступ к памяти для «Сохранить в Загрузки»,
# перезапуск с уже выданными правами.
set -e
PKG=io.github.keygram
"$(dirname "$0")/scripts/ct07-install.sh" "$(dirname "$0")/build/app.apk" .MainActivity
S=$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')
for perm in WRITE_EXTERNAL_STORAGE READ_EXTERNAL_STORAGE CAMERA RECORD_AUDIO; do
    adb -s "$S" shell pm grant $PKG android.permission.$perm
done
adb -s "$S" shell am force-stop $PKG
adb -s "$S" shell am start -n $PKG/.MainActivity
