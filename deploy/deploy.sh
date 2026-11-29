#!/usr/bin/env bash
# 需求010：在服务器上拉取 GHCR 镜像并更新容器。镜像由 GitHub Actions 构建，这里不做任何构建。
# 用法（在服务器上以 root 执行）：
#   deploy.sh test            # 更新测试环境，使用 :test 镜像
#   deploy.sh test <commit>   # 测试环境回退到某个提交对应的镜像（:test-<完整sha>）
set -euo pipefail

target="${1:-}"
commit="${2:-}"

case "$target" in
  test) dir=/opt/lipicturecloud-test ;;
  *) echo "用法：deploy.sh test [commit]（正式环境的流程见需求001，暂未接入本脚本）" >&2; exit 1 ;;
esac

cd "$dir"
[ -f .env ] || { echo "缺少 $dir/.env" >&2; exit 1; }

if [ -n "$commit" ]; then
  export IMAGE_TAG="${target}-${commit}"
else
  export IMAGE_TAG="${target}"
fi

echo "== $(date '+%F %T') 部署 $target，镜像标签 $IMAGE_TAG"
docker compose pull
docker compose up -d --remove-orphans

echo "== 等待后端健康检查"
for i in $(seq 1 40); do
  status=$(docker inspect -f '{{.State.Health.Status}}' "lipicturecloud-${target}-backend" 2>/dev/null || echo missing)
  if [ "$status" = "healthy" ]; then
    echo "后端已就绪"
    break
  fi
  if [ "$i" = 40 ]; then
    echo "后端 10 分钟内没有就绪，最近日志：" >&2
    docker logs --tail 80 "lipicturecloud-${target}-backend" >&2
    exit 1
  fi
  sleep 15
done

docker compose ps
# 只清理本项目不再使用的旧镜像，不碰其他项目
docker image ls --format '{{.Repository}}:{{.Tag}} {{.ID}}' | awk '$1 ~ /^ghcr.io\/53214mm\/lipicturecloud-/ {print $2}' \
  | xargs -r docker image rm 2>/dev/null || true
echo "== 完成"
