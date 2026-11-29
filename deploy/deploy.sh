#!/usr/bin/env bash
# 需求010：服务器上的部署脚本。由本地的 deploy/package.ps1 上传产物后自动调用，也可以手动执行。
#
# 服务器访问 GHCR / Docker Hub 太慢（实测一个多小时拉不下来），所以改成：
#   本地打包 jar 和前端 dist → 上传到服务器 <环境目录>/artifacts/ → 这里用现成的基础镜像只做一次 COPY，
#   几秒就能构建完，几乎不占内存，也不需要联网。
#   - 后端基础镜像 lipicturecloud-runtime:jre21（里面有 JRE 21、app 用户、nc）
#   - 前端基础镜像 nginx:alpine
#
# 用法（root）：deploy.sh test
set -euo pipefail

target="${1:-}"
case "$target" in
  test) dir=/opt/lipicturecloud-test ;;
  *) echo "用法：deploy.sh test（正式环境的流程见需求001，暂未接入本脚本）" >&2; exit 1 ;;
esac

art="$dir/artifacts"
cd "$dir"
[ -f .env ] || { echo "缺少 $dir/.env" >&2; exit 1; }
for f in app.jar dist.tar.gz nginx.conf VERSION; do
  [ -f "$art/$f" ] || { echo "缺少 $art/$f，先在本地运行 deploy/package.ps1" >&2; exit 1; }
done
version=$(tr -d '[:space:]' < "$art/VERSION")
backend="lipicturecloud-${target}-backend"
web="lipicturecloud-${target}-web"

echo "== $(date '+%F %T') 部署 $target，版本 $version"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

cp "$art/app.jar" "$work/app.jar"
docker build -q -t "$backend:$version" -t "$backend:current" -f - "$work" <<'EOF'
FROM lipicturecloud-runtime:jre21
COPY --chown=app:app app.jar /app/app.jar
EOF

mkdir -p "$work/web/dist"
tar -xzf "$art/dist.tar.gz" -C "$work/web/dist"
cp "$art/nginx.conf" "$work/web/nginx.conf"
docker build -q -t "$web:$version" -t "$web:current" -f - "$work/web" <<'EOF'
FROM nginx:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY dist /usr/share/nginx/html
EOF

docker compose up -d --remove-orphans

echo "== 等待后端健康检查（第一次启动要跑数据库迁移，会比较慢）"
for i in $(seq 1 40); do
  status=$(docker inspect -f '{{.State.Health.Status}}' "$backend" 2>/dev/null || echo missing)
  if [ "$status" = "healthy" ]; then
    echo "后端已就绪"
    break
  fi
  if [ "$i" = 40 ]; then
    echo "后端 10 分钟内没有就绪，最近日志：" >&2
    docker logs --tail 80 "$backend" >&2
    exit 1
  fi
  sleep 15
done

docker compose ps
echo "$(date '+%F %T') $version" >> "$dir/deploy-history.log"

# 只保留最近 3 个版本的镜像，方便回滚：deploy.sh 用的是 :current 标签，回滚时把旧版本重新打成 current 再 up 即可
for repo in "$backend" "$web"; do
  docker image ls "$repo" --format '{{.Tag}}' | grep -v '^current$' | tail -n +4 | xargs -r -I{} docker image rm "$repo:{}" >/dev/null 2>&1 || true
done
echo "== 完成"
