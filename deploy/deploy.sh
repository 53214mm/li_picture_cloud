#!/usr/bin/env bash
# 需求010 / 需求001：服务器上的部署脚本。由本地 deploy/package.ps1 上传产物后自动调用，也可以手动执行。
#
# 服务器访问 GHCR / Docker Hub 太慢（实测一个多小时都拉不下来），所以采用：
#   本地打包 jar 和前端 dist → 上传到 <环境目录>/artifacts/ → 这里基于现成的基础镜像只做一次 COPY，
#   几秒就能构建完，几乎不占内存，也不需要联网。
#   - 后端基础镜像 lipicturecloud-runtime:jre21（里面有 JRE 21、app 用户、nc），不要删
#   - 前端基础镜像 nginx:alpine
#
# 用法（root）：
#   deploy.sh test   测试环境 /opt/lipicturecloud-test
#   deploy.sh prod   正式环境 /opt/lipicturecloud：部署前会先备份数据库，备份失败就停止部署
set -euo pipefail

target="${1:-}"
case "$target" in
  test)
    dir=/opt/lipicturecloud-test
    backend=lipicturecloud-test-backend; web=lipicturecloud-test-web
    backend_image=lipicturecloud-test-backend; web_image=lipicturecloud-test-web
    current_tag=current
    ;;
  prod)
    dir=/opt/lipicturecloud
    backend=lipicturecloud-backend; web=lipicturecloud-web
    # 正式环境的 compose.yaml 引用的是 :local 标签
    backend_image=lipicturecloud-backend; web_image=lipicturecloud-web
    current_tag=local
    ;;
  *) echo "用法：deploy.sh test|prod" >&2; exit 1 ;;
esac

art="$dir/artifacts"
cd "$dir"
[ -f .env ] || { echo "缺少 $dir/.env" >&2; exit 1; }
for f in app.jar dist.tar.gz nginx.conf VERSION; do
  [ -f "$art/$f" ] || { echo "缺少 $art/$f，先在本地运行 deploy/package.ps1" >&2; exit 1; }
done
version=$(tr -d '[:space:]' < "$art/VERSION")

echo "== $(date '+%F %T') 部署 $target，版本 $version"

if [ "$target" = prod ]; then
  backup=/opt/backups/lipicturecloud/mysql-before-$version-$(date +%Y%m%d-%H%M%S).sql.gz
  echo "== 备份正式数据库到 $backup"
  docker exec lipicturecloud-mysql sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --routines --triggers --databases "$MYSQL_DATABASE" 2>/dev/null' | gzip > "$backup"
  # 管道里 mysqldump 失败不会让 gzip 失败，所以再检查一下备份内容
  if ! zcat "$backup" | tail -1 | grep -q "Dump completed"; then
    echo "备份不完整，停止部署" >&2; exit 1
  fi
  ls -la "$backup"
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

cp "$art/app.jar" "$work/app.jar"
if grep -aFq -e 'BOOT-INF/classes/application-local.yaml' -e 'BOOT-INF/classes/application-local.yml' "$work/app.jar"; then
  echo "app.jar 含本机配置 application-local，停止部署" >&2
  exit 1
elif [ "$?" -ne 1 ]; then
  echo "无法检查 app.jar，停止部署" >&2
  exit 1
fi
docker build -q -t "$backend_image:$version" -t "$backend_image:$current_tag" -f - "$work" <<'EOF'
FROM lipicturecloud-runtime:jre21
COPY --chown=app:app app.jar /app/app.jar
EOF

mkdir -p "$work/web/dist"
tar -xzf "$art/dist.tar.gz" -C "$work/web/dist"
cp "$art/nginx.conf" "$work/web/nginx.conf"
docker build -q -t "$web_image:$version" -t "$web_image:$current_tag" -f - "$work/web" <<'EOF'
FROM nginx:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY dist /usr/share/nginx/html
EOF

docker compose up -d --no-build --remove-orphans

echo "== 等待后端健康检查（有数据库迁移时会比较慢）"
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

# 只保留最近 3 个版本的镜像，方便回滚（把旧版本重新打成当前标签，再 docker compose up -d --no-build）
for repo in "$backend_image" "$web_image"; do
  docker image ls "$repo" --format '{{.Tag}}' | grep -vE "^(current|local)$" | tail -n +4 \
    | xargs -r -I{} docker image rm "$repo:{}" >/dev/null 2>&1 || true
done
echo "== 完成"
