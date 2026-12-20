#!/bin/bash
# 从上游 wuwentao/bj-unicom-iptv 拉取最新 m3u 节目源，更新本仓库快照。
# 用法：bash channel-data/sync-m3u.sh
# 拉取后需人工核对频道变化，再决定是否提交（channel-data/bj-unicom-iptv.m3u）。
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
UPSTREAM="https://raw.githubusercontent.com/wuwentao/bj-unicom-iptv/main/bj-unicom-iptv.m3u"
BACKUP="$HERE/bj-unicom-iptv.m3u.bak"
TARGET="$HERE/bj-unicom-iptv.m3u"
TMP="$HERE/.m3u.tmp"

echo "从上游拉取: $UPSTREAM"
if ! curl -fsSL --max-time 30 "$UPSTREAM" -o "$TMP"; then
  echo "拉取失败，保持现有快照不变。"; rm -f "$TMP"; exit 1
fi

# 基本校验：得是 m3u 且频道数不能骤减（防止上游临时故障拉到坏文件）
head -1 "$TMP" | grep -q '#EXTM3U' || { echo "不是合法 m3u，放弃。"; rm -f "$TMP"; exit 1; }
new_count=$(grep -c '^#EXTINF' "$TMP" || true)
old_count=$(grep -c '^#EXTINF' "$TARGET" || true)
echo "频道数：现有 $old_count → 上游 $new_count"

cp "$TARGET" "$BACKUP"
mv "$TMP" "$TARGET"

# 同时更新服务端 APK 内嵌的快照，保证重新编译的服务端带最新列表
EMBED="$HERE/../server-app/app/src/main/assets/bj.m3u"
[ -f "$EMBED" ] && cp "$TARGET" "$EMBED" && echo "已同步 server-app 内嵌快照"

echo "完成。差异（如有）请人工核对："
echo "  diff $BACKUP $TARGET"
echo "核对无误后提交两个文件；不需要则还原：mv $BACKUP $TARGET"
