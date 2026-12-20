#!/bin/bash
# 把编译好的产物按 Release 命名整理到 dist/ 对应子目录，供 publish-release.sh 上传。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
HERE="$ROOT/dist"
mkdir -p "$HERE/player" "$HERE/server"

copy() {
  local src="$1" dst="$2"
  if [ -f "$src" ]; then
    cp -f "$src" "$dst"
    echo "OK  $(basename "$dst")  <-  ${src#$ROOT/}"
  else
    echo "缺失  $src"
  fi
}

# 播放器 APK（从 android-app 编译产物）
copy "$ROOT/android-app/app/build/outputs/apk/debug/app-universal-debug.apk" "$HERE/player/bjiptv-universal.apk"
copy "$ROOT/android-app/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk"     "$HERE/player/bjiptv-arm64.apk"
copy "$ROOT/android-app/app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk"   "$HERE/player/bjiptv-armv7a.apk"

# 服务端 APK 与 Windows 服务端
copy "$ROOT/server-app/app/build/outputs/apk/debug/app-debug.apk" "$HERE/server/bjiptv-server.apk"
copy "$ROOT/server/iptv-server.exe"                               "$HERE/server/iptv-server.exe"

echo "=== 整理结果 ==="
find "$HERE/player" "$HERE/server" -type f -exec ls -lh {} \;
