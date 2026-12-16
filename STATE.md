# STATE · 当前状态

> AI 助手开工前先读本文件和 [DECISIONS.md](DECISIONS.md)，做完一个需求后更新"最近更新"。本文件只写现在的情况，不写过程。
> 文档和需求都不在仓库里：需求用 `G:\AAA_Project\req-tracker\req.cmd`，文档在 `G:\AAA_Project\lipicturecloud-worklog\项目文档`。

## 概览

- 阶段：毕设开发期（2026-12 至 2027-03）。前期清理已经全部上线（v2026.11.30），接下来做毕设三条主线：素材管理、素材 AI Agent、社区。
- 分支：`main` = 线上版本，tag 为 `v2026.11.30`；`test` = 测试环境；`dev` = 日常开发。
- 环境：
  - 正式环境：https://lipicturecloud.com
  - 测试环境：https://test.lipicturecloud.com
  - 两个环境共用服务器上的 MySQL、Redis 容器，数据隔离靠不同的库和 Redis 库号（正式 15，测试 14）。
- 部署：本地执行 `deploy/package.ps1 -Target test|prod`，服务器只做 COPY 构建（见 DECISIONS D-06）。部署正式环境前会自动备份数据库。
- 数据库：MySQL 存业务数据，表结构全部由 Liquibase 管理（老表已有基线）。PostgreSQL + pgvector 存绫页的记忆向量，线上暂时没有部署，绫页记忆召回走字面匹配兜底。
- 证书：正式站和测试站都用 Let's Encrypt，服务器 root 的 crontab 每周自动续期。

## 已知问题

| 问题 | 处理方式 |
|---|---|
| 线上没有 pgvector，绫页的语义记忆召回只能退回字面匹配 | 做 Agent 时一起评估内存够不够 |
| Sa-Token 的 `satoken` Cookie 没有设置 Secure | 还没登记，下次碰到登录相关的工作时处理 |
| 测试环境和正式环境共用一个 COS 桶 | 需要时在腾讯云另开一个测试桶，改测试环境 `.env` 就行 |

## 最近更新

| 日期 | 内容 |
|---|---|
| 2026-11-29 | 重新 clone 仓库，建立工作规范、需求管理工具，以及 dev / test / main 三条分支；仓库瘦身，文档移到仓库外 |
| 2026-11-30 | v2026.11.30 上线：删除以图搜图和 AI 遗留代码，表结构统一交给 Liquibase（删除 14 张废弃表），搭好测试环境，部署改为本地打包，修复 Cookie 安全属性（bug002），实时协同的允许来源改为正式域名，正式站证书换成 Let's Encrypt |
| 2026-12-01 | B1 在本地 dev 接入云图理解和「让绫页找图」，找回默认关闭；本批施工与验收记录在需求013工作目录。 |
| 2026-12-11 | 需求022 在本地 dev 接入空间 PDF 上传、逐页理解和按命中页阅读。R2 已接入扫描页内重试和 PDF 字面命中兜底；真实模型逐页数据、回归及验收状态见需求工作目录的 `施工/施工报告-R2.md`。 |
