#!/bin/bash
# 一键把 dist/ 里的编译成果发布到 GitHub 和 Gitee 的 Release。
# 用法见同目录 README.md。核心原则：token 只从环境变量读，绝不写进脚本/仓库。
set -euo pipefail

# ---------- 需要你按实际情况修改的配置 ----------
TAG="${TAG:-v1.0.0}"                       # 版本标签
TITLE="${TITLE:-北京联通 IPTV 全屋播放方案 v1.0.0}"
GH_OWNER="${GH_OWNER:-}"                   # GitHub 用户名，如 bill-hu1971
GH_REPO="${GH_REPO:-bj-unicom-iptv-player}"       # GitHub 仓库名
GT_OWNER="${GT_OWNER:-bill_hu1971}"              # Gitee 用户名
GT_REPO="${GT_REPO:-bj-unicom-iptv-player}"      # Gitee 仓库名
# token 从环境变量读取：GITHUB_TOKEN / GITEE_TOKEN
# ------------------------------------------------

HERE="$(cd "$(dirname "$0")" && pwd)"
NOTES="$HERE/RELEASE_NOTES.md"
PY="${PY:-python3}"
command -v "$PY" >/dev/null 2>&1 || PY=python

ASSETS=(
  "bjiptv-player-universal.apk:player/bjiptv-universal.apk"
  "bjiptv-player-arm64.apk:player/bjiptv-arm64.apk"
  "bjiptv-player-armv7a.apk:player/bjiptv-armv7a.apk"
  "bjiptv-server.apk:server/bjiptv-server.apk"
  "iptv-server.exe:server/iptv-server.exe"
)

command -v curl >/dev/null 2>&1 || { echo "缺少 curl，请先安装"; exit 1; }
[ -f "$NOTES" ] || { echo "找不到发布说明: $NOTES"; exit 1; }
for entry in "${ASSETS[@]}"; do
  rel="${entry#*:}"
  [ -f "$HERE/$rel" ] || { echo "缺少产物: $HERE/$rel（先运行 prepare-assets.sh）"; exit 1; }
done

mime() {
  case "$1" in
    *.apk) echo "application/vnd.android.package-archive";;
    *)     echo "application/octet-stream";;
  esac
}

# 生成创建 Release 的 JSON body（内容从文件读，避免转义地狱）
make_payload() {
  "$PY" - "$TAG" "$TITLE" "$NOTES" "$1" <<'PYCODE'
import json, sys
tag, title, notes_path, token_field = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
with open(notes_path, encoding="utf-8") as f:
    body = f.read()
data = {"tag_name": tag, "name": title, "body": body, "prerelease": False}
if token_field:
    data["access_token"] = token_field
print(json.dumps(data, ensure_ascii=False))
PYCODE
}

# 从响应 JSON 里取字段（成功返回 0 并打印，失败返回非 0）
json_field() {
  "$PY" -c 'import json,sys; d=json.load(sys.stdin); print(d.get(sys.argv[1]) or "")' "$1"
}

publish_github() {
  [ -n "${GITHUB_TOKEN:-}" ] || { echo "跳过 GitHub：未设置 GITHUB_TOKEN"; return 0; }
  [ -n "$GH_OWNER" ] || { echo "跳过 GitHub：未设置 GH_OWNER"; return 0; }
  echo "=== 发布到 GitHub: $GH_OWNER/$GH_REPO ==="
  local payload resp url id
  payload="$(make_payload '')"
  resp=$(curl -sS -X POST \
    -H "Accept: application/vnd.github+json" \
    -H "Authorization: Bearer $GITHUB_TOKEN" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "https://api.github.com/repos/$GH_OWNER/$GH_REPO/releases" \
    -d "$payload")
  id="$(echo "$resp" | json_field id 2>/dev/null || true)"
  if [ -z "$id" ]; then
    echo "GitHub 创建 Release 失败：$resp"; return 1
  fi
  url="$(echo "$resp" | json_field upload_url)"
  echo "GitHub Release 已创建 id=$id"
  for entry in "${ASSETS[@]}"; do
    local name="${entry%%:*}" file="$HERE/${entry#*:}"
    echo "  上传 $name ..."
    curl -sS -X POST \
      -H "Authorization: Bearer $GITHUB_TOKEN" \
      -H "Content-Type: $(mime "$name")" \
      --data-binary "@$file" \
      "${url%%\{*}?name=$name" >/dev/null || { echo "  上传 $name 失败"; return 1; }
  done
  echo "GitHub 完成: https://github.com/$GH_OWNER/$GH_REPO/releases/tag/$TAG"
}

publish_gitee() {
  [ -n "${GITEE_TOKEN:-}" ] || { echo "跳过 Gitee：未设置 GITEE_TOKEN"; return 0; }
  echo "=== 发布到 Gitee: $GT_OWNER/$GT_REPO ==="
  local payload resp id
  payload="$(make_payload "$GITEE_TOKEN")"
  resp=$(curl -sS -X POST \
    -H "Content-Type: application/json" \
    "https://gitee.com/api/v5/repos/$GT_OWNER/$GT_REPO/releases" \
    -d "$payload")
  id="$(echo "$resp" | json_field id 2>/dev/null || true)"
  if [ -z "$id" ]; then
    echo "Gitee 创建 Release 失败：$resp"; return 1
  fi
  echo "Gitee Release 已创建 id=$id"
  for entry in "${ASSETS[@]}"; do
    local name="${entry%%:*}" file="$HERE/${entry#*:}" ok=0
    echo "  上传 $name ..."
    # Gitee 附件端点历史上有 attach_files 和 attachments 两种，逐个尝试
    for ep in attach_files attachments; do
      if curl -sS -X POST \
        "https://gitee.com/api/v5/repos/$GT_OWNER/$GT_REPO/releases/$id/$ep" \
        -F "access_token=$GITEE_TOKEN" \
        -F "file=@$file;filename=$name" >/dev/null 2>&1; then
        ok=1; break
      fi
    done
    [ "$ok" = 1 ] || { echo "  上传 $name 失败"; return 1; }
  done
  echo "Gitee 完成: https://gitee.com/$GT_OWNER/$GT_REPO/releases/tag/$TAG"
}

echo "发布版本: $TAG"
publish_github
publish_gitee
echo "全部完成。"
