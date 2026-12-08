#!/usr/bin/env bash
# 把智能定时器源码发布到 GitHub（公开仓库），并上传 APK 到 Release。
# 本机 github.com 的 git 协议不可用（代理 502），故全程走 api.github.com REST。
#
# 用法：
#   GH_TOKEN=ghp_xxx ./publish-github.sh [仓库名]
# 默认仓库名 smarttimer
set -euo pipefail

: "${GH_TOKEN:?请先设置 GH_TOKEN，需勾 repo 权限的 Personal Access Token}"
REPO="${1:-smarttimer}"
OWNER=""
API="https://api.github.com"

say() { echo "==> $*"; }

# 0. 取当前登录用户
say "确认令牌有效期与账号"
ME=$(curl -s --fail --max-time 20 -H "Authorization: Bearer $GH_TOKEN" "$API/user")
OWNER=$(python -c "import json,sys;print(json.load(sys.stdin)['login'])" <<< "$ME")
say "账号：$OWNER"

# 1. 建公开仓库（已存在则跳过）
say "建仓库 $OWNER/$REPO"
if curl -s -o /dev/null -w '%{http_code}' --max-time 20 \
    -H "Authorization: Bearer $GH_TOKEN" "$API/repos/$OWNER/$REPO" | grep -q '^200'; then
  say "仓库已存在，跳过创建"
else
  curl -s --fail --max-time 30 -X POST \
    -H "Authorization: Bearer $GH_TOKEN" -H "Content-Type: application/json" \
    -d "{\"name\":\"$REPO\",\"description\":\"智能定时器：精准闹钟 + 自动打卡 + 跨设备远程控制 + 在线更新\",\"private\":false,\"auto_init\":false}" \
    "$API/user/repos" >/dev/null
fi

# 2. 收集待提交文件（排除 .git 与 gitignore 命中的文件）
cd "$(dirname "$0")"
mapfile -t FILES < <(git ls-files)

# 3. 逐文件创建 blob
say "上传 ${#FILES[@]} 个文件（Git Data API）"
BLOBS=$(mktemp)
: > "$BLOBS"
i=0
for f in "${FILES[@]}"; do
  i=$((i+1))
  SHA=$(GH_TOKEN="$GH_TOKEN" GH_OWNER="$OWNER" GH_REPO="$REPO" python - "$f" <<'PY'
import base64,os,json,subprocess,sys
p=sys.argv[1]
data=open(p,'rb').read()
payload=json.dumps({"content":base64.b64encode(data).decode(),"encoding":"base64"}).encode()
out=subprocess.check_output(["curl","-s","--fail","--max-time","60","-X","POST",
  "-H","Authorization: Bearer "+os.environ["GH_TOKEN"],
  "-H","Content-Type: application/json","--data-binary","@-",
  "https://api.github.com/repos/"+os.environ["GH_OWNER"]+"/"+os.environ["GH_REPO"]+"/git/blobs"],
  input=payload)
print(json.loads(out)["sha"])
PY
)
  printf '%s %s\n' "$SHA" "$f" >> "$BLOBS"
  if [ $((i % 20)) -eq 0 ]; then say "  已上传 $i/${#FILES[@]}"; fi
done

# 4. 构造 tree
say "构造 commit tree"
python - "$BLOBS" > /tmp/st_tree.json <<'PY'
import json,sys
lines=open(sys.argv[1],encoding='utf-8').read().splitlines()
tree=[]
for ln in lines:
    sha,path=ln.split(' ',1)
    tree.append({"path":path,"mode":"100644","type":"blob","sha":sha})
print(json.dumps({"tree":tree}))
PY
TREE_SHA=$(curl -s --fail --max-time 30 -X POST \
  -H "Authorization: Bearer $GH_TOKEN" -H "Content-Type: application/json" \
  --data-binary @/tmp/st_tree.json "$API/repos/$OWNER/$REPO/git/trees" \
  | python -c "import json,sys;print(json.load(sys.stdin)['sha'])")

# 5. 创建 commit
say "创建 commit"
COMMIT_SHA=$(curl -s --fail --max-time 30 -X POST \
  -H "Authorization: Bearer $GH_TOKEN" -H "Content-Type: application/json" \
  -d "{\"message\":\"v1.9.6 initial import: 在线更新 + 远程控制台 + 云端双通道\",\"tree\":\"$TREE_SHA\"}" \
  "$API/repos/$OWNER/$REPO/git/commits" \
  | python -c "import json,sys;print(json.load(sys.stdin)['sha'])")

# 6. 建 main 分支指向该 commit
say "创建 main 分支"
curl -s --fail --max-time 30 -X POST \
  -H "Authorization: Bearer $GH_TOKEN" -H "Content-Type: application/json" \
  -d "{\"ref\":\"refs/heads/main\",\"sha\":\"$COMMIT_SHA\"}" \
  "$API/repos/$OWNER/$REPO/git/refs" >/dev/null

# 7. 上传 APK 到 Release
APK="智能定时器_v1.9.6.apk"
if [ -f "$APK" ]; then
  say "创建 Release 并上传 $APK"
  REL=$(curl -s --fail --max-time 30 -X POST \
    -H "Authorization: Bearer $GH_TOKEN" -H "Content-Type: application/json" \
    -d '{"tag_name":"v1.9.6","name":"v1.9.6 在线更新版","body":"新增在线更新（自动/手动检查，SHA-256 校验）；内置远程控制台；跨手机设备码+口令控制。","draft":false,"prerelease":false}' \
    "$API/repos/$OWNER/$REPO/releases")
  UPLOAD_URL=$(python -c "import json,sys;print(json.load(sys.stdin)['upload_url'])" <<< "$REL" | sed 's/{?name,label}//')
  curl -s --fail --max-time 120 -X POST \
    -H "Authorization: Bearer $GH_TOKEN" -H "Content-Type: application/vnd.android.package-archive" \
    --data-binary "@$APK" "$UPLOAD_URL?name=$(python -c "import urllib.parse;print(urllib.parse.quote('$APK'))")" >/dev/null
fi

say "完成：https://github.com/$OWNER/$REPO"
rm -f "$BLOBS" /tmp/st_tree.json
