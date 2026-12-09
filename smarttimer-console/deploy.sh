#!/usr/bin/env bash
# 智能定时器 · 远程控制台 —— 一键更新线上页面
# 用法：在 Cloudflare 控制台 → 我的个人资料 → API 令牌 复制令牌后执行：
#   CF_TOKEN=xxxxxxxx ./deploy.sh
# 说明：只把 console.html 作为 index.html 发布到 Cloudflare Pages 项目 smarttimer-console
set -euo pipefail

cd "$(dirname "$0")"

if [ -z "${CF_TOKEN:-}" ]; then
  echo "缺少 CF_TOKEN。请先设置：CF_TOKEN=<你的 Cloudflare API 令牌> ./deploy.sh" >&2
  exit 1
fi

ACCOUNT_ID="54c98b40444761adfbbdda8ac1a63f26"
PROJECT="smarttimer-console-new"

rm -rf dist
mkdir -p dist
cp console.html dist/index.html
cp version.json dist/version.json
# 版本清单绝不能走 CDN 缓存：否则新 APK 上线后旧清单里的旧哈希会让 App 校验失败
cat > dist/_headers <<'HEADERS'
/version.json
  Cache-Control: no-store, must-revalidate
HEADERS
# 在线更新用的 APK：优先用参数指定的路径，否则用上级目录里最新的 v1.9.8 签名包
APK_SRC="${1:-../智能定时器_v1.9.13.apk}"
if [ -f "$APK_SRC" ]; then
  cp "$APK_SRC" dist/app-release.apk
  echo "已打包 APK：$APK_SRC → dist/app-release.apk"
else
  echo "警告：未找到 APK（$APK_SRC），本次发布不包含更新包" >&2
fi

CLOUDFLARE_API_TOKEN="$CF_TOKEN" \
CLOUDFLARE_ACCOUNT_ID="$ACCOUNT_ID" \
WRANGLER_SEND_METRICS=false \
CI=true \
npx --yes wrangler@latest pages deploy dist --project-name="$PROJECT" --branch=main --commit-dirty=true
