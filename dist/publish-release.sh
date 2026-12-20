#!/bin/bash
# 一键把 dist/ 里的编译成果发布到 GitHub 和 Gitee 的 Release。
# 用法见同目录 README.md。核心原则：token 只从环境变量读，绝不写进脚本/仓库。
set -euo pipefail

# ---------- 需要你按实际情况修改的配置 ----------
TAG="${TAG:-v1.0.0}"                       # 版本标签
TITLE="${TITLE:-北京联通 IPTV 全屋播放方案 v1.0.0}"
BRANCH="${BRANCH:-main}"                   # Release 基于的分支（Gitee 必填 target_commitish）
GH_OWNER="${GH_OWNER:-bill-hu}"            # GitHub 用户名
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
# Windows schannel 常因无法检查证书吊销而报 CRYPT_E_NO_REVOCATION_CHECK，
# 加 --ssl-no-revoke 只跳过吊销检查，证书本身仍验证（非 -k）。支持的 curl 才加。
CURL="curl"
if curl --help all 2>/dev/null | grep -q -- '--ssl-no-revoke'; then
  CURL="curl --ssl-no-revoke"
fi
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
  "$PY" - "$TAG" "$TITLE" "$BRANCH" "$NOTES" "$1" <<'PYCODE'
import json, sys
tag, title, branch, notes_path, token_field = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
with open(notes_path, encoding="utf-8") as f:
    body = f.read()
data = {"tag_name": tag, "name": title, "body": body, "prerelease": False}
if token_field:
    # Gitee 要求 target_commitish 且 access_token 放 body
    data["access_token"] = token_field
    data["target_commitish"] = branch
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
  resp=$($CURL -sS -X POST \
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
    $CURL -sS -X POST \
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
  local id
  if [ -n "${GITEE_RELEASE_ID:-}" ]; then
    # 复用已有 Release（补传附件用），不重复创建
    id="$GITEE_RELEASE_ID"
    echo "复用已有 Gitee Release id=$id"
  else
    local payload resp
    payload="$(make_payload "$GITEE_TOKEN")"
    resp=$($CURL -sS -X POST \
      -H "Content-Type: application/json" \
      "https://gitee.com/api/v5/repos/$GT_OWNER/$GT_REPO/releases" \
      -d "$payload")
    id="$(echo "$resp" | json_field id 2>/dev/null || true)"
    if [ -z "$id" ]; then
      echo "Gitee 创建 Release 失败：$resp"; return 1
    fi
    echo "Gitee Release 已创建 id=$id"
  fi
  for entry in "${ASSETS[@]}"; do
    local name="${entry%%:*}" file="$HERE/${entry#*:}" http
    # SKIP_ASSET 可跳过已传过的附件，避免重复
    if [ -n "${SKIP_ASSET:-}" ] && [ "$name" = "$SKIP_ASSET" ]; then
      echo "  跳过 $name（已上传）"; continue
    fi
    echo "  上传 $name ..."
    # Git Bash 会转换 -F 里的 E:/... 路径导致 curl 26，改用相对路径并关掉路径转换
    local upfile="${file#$HERE/}"
    http=$(MSYS_NO_PATHCONV=1 $CURL -sS -o /tmp/gitee_up_resp -w '%{http_code}' -X POST \
      "https://gitee.com/api/v5/repos/$GT_OWNER/$GT_REPO/releases/$id/attach_files" \
      -F "access_token=$GITEE_TOKEN" \
      -F "file=@$upfile;filename=$name")
    case "$http" in
      2??) echo "    OK (HTTP $http)" ;;
      *)   echo "    失败 (HTTP $http): $(head -c 200 /tmp/gitee_up_resp)"; return 1 ;;
    esac
  done
  echo "Gitee 完成: https://gitee.com/$GT_OWNER/$GT_REPO/releases/tag/$TAG"
}

echo "发布版本: $TAG  (平台: ${PLATFORM:-both})"
case "${PLATFORM:-both}" in
  github) publish_github ;;
  gitee)  publish_gitee ;;
  *)      publish_github; publish_gitee ;;
esac
echo "全部完成。"
