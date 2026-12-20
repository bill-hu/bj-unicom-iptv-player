#!/bin/bash
# 用本地已安装的 Gradle 编译 IPTV 服务端 APK
# 先从 ../server/main.go 交叉编译 armv7 原生二进制到 assets，确保 APK 与最新源码一致
set -e
GRADLE="/c/Users/bisha/.gradle/wrapper/dists/gradle-8.12-bin/44vqk2ghevbnadfkd1fqnh7ag4/gradle-8.12/bin/gradle"
cd "$(dirname "$0")"
echo "=== 编译 server/main.go -> assets/iptv-server (armv7) ==="
CGO_ENABLED=0 GOOS=linux GOARCH=arm GOARM=7 GO111MODULE=off \
  go build -o app/src/main/assets/iptv-server ../server/main.go
md5sum app/src/main/assets/iptv-server
"$GRADLE" assembleDebug --no-daemon "$@"
echo "=== APK 产物 ==="
find app/build/outputs/apk -name '*.apk' -exec ls -lh {} \;
