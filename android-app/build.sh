#!/bin/bash
# 用本地已安装的 Gradle 编译 BJ IPTV APK
set -e
GRADLE="/c/Users/bisha/.gradle/wrapper/dists/gradle-8.12-bin/44vqk2ghevbnadfkd1fqnh7ag4/gradle-8.12/bin/gradle"
cd "$(dirname "$0")"
"$GRADLE" assembleDebug --no-daemon "$@"
echo "=== APK 产物 ==="
find app/build/outputs/apk -name '*.apk' -exec ls -lh {} \;
