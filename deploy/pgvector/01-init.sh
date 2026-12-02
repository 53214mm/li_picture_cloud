#!/bin/bash
# 需求013：pgvector 第一次初始化（数据卷为空时由官方镜像自动执行一次）。
# 正式库、测试库共用一个容器，各用一个库和一个账号，账号之间互相连不上（需求024 D-06 / 仓库 D-14）。
# 密码只从环境变量读取，不写在这里。
set -euo pipefail
: "${PGVECTOR_PROD_PASSWORD:?}" "${PGVECTOR_TEST_PASSWORD:?}"
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
     -v prod_pw="$PGVECTOR_PROD_PASSWORD" -v test_pw="$PGVECTOR_TEST_PASSWORD" <<'SQL'
CREATE ROLE lipicturecloud LOGIN PASSWORD :'prod_pw';
CREATE ROLE lipicturecloud_test LOGIN PASSWORD :'test_pw';
CREATE DATABASE lipicturecloud OWNER lipicturecloud;
CREATE DATABASE lipicturecloud_test OWNER lipicturecloud_test;
REVOKE CONNECT ON DATABASE lipicturecloud FROM PUBLIC;
REVOKE CONNECT ON DATABASE lipicturecloud_test FROM PUBLIC;
SQL
for db in lipicturecloud lipicturecloud_test; do
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$db" -c "CREATE EXTENSION IF NOT EXISTS vector;"
done
echo "01-init.sh: created lipicturecloud and lipicturecloud_test"
