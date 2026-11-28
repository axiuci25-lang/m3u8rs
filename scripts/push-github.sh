#!/usr/bin/env bash
# 把 m3u8rs 推到 GitHub。需要具备 repo 权限的 PAT。
#   GITHUB_TOKEN=github_pat_xxx bash scripts/push-github.sh [仓库名] [public|private]
set -euo pipefail
TOKEN="${GITHUB_TOKEN:?需要 GITHUB_TOKEN（repo 权限）}"
NAME="${1:-m3u8rs}"
VIS="${2:-public}"

USER_JSON=$(curl -s -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" https://api.github.com/user)
USER=$(printf '%s' "$USER_JSON" | python3 -c 'import sys,json;print(json.load(sys.stdin).get("login",""))')
if [ -z "$USER" ]; then
  echo "PAT 无效或没有读取用户信息的权限："; printf '%s\n' "$USER_JSON" | head -5; exit 1
fi
echo "账号：$USER  仓库：$NAME（$VIS）"

PRIVATE=false; [ "$VIS" = "private" ] && PRIVATE=true
CODE=$(curl -s -o /tmp/gh-create.json -w '%{http_code}' -X POST \
  -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" \
  https://api.github.com/user/repos \
  -d "{\"name\":\"$NAME\",\"private\":$PRIVATE,\"has_issues\":true,\"description\":\"M3U8Loader 的 Rust 重写版：Rust 内核 + Kotlin/Compose/Miuix 前端，targetSdk 36，支持 TS/fMP4-CMAF 与边下边看\"}")
case "$CODE" in
  201) echo "仓库已创建" ;;
  422) echo "仓库已存在，直接推" ;;
  *) echo "创建仓库失败 HTTP $CODE"; head -5 /tmp/gh-create.json; exit 1 ;;
esac

cd "$(dirname "$0")/.."
git remote remove origin 2>/dev/null || true
git remote add origin "https://x-access-token:$TOKEN@github.com/$USER/$NAME.git"
git push -u origin main
# 推完把 token 从 remote 里摘掉，避免留在 .git/config
git remote set-url origin "https://github.com/$USER/$NAME.git"
echo "完成：https://github.com/$USER/$NAME"
