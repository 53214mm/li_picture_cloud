# LiPictureCloud 智能数字素材管理平台

[![CI](https://github.com/53214mm/li_picture_cloud/actions/workflows/ci.yml/badge.svg)](https://github.com/53214mm/li_picture_cloud/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3-6DB33F?logo=springboot&logoColor=white)
![Vue](https://img.shields.io/badge/Vue-3-42B883?logo=vuedotjs&logoColor=white)

线上地址：[https://lipicturecloud.com](https://lipicturecloud.com)（不提供公共测试账号）

本项目是我的本科毕设《基于多模态大模型的智能数字素材管理平台设计与实现》，基础是我之前独立开发并上线的"智能云图库"。毕设阶段（2026-12 至 2027-03）计划做三件事：

1. 管理对象从图片扩展到文档等各类数字素材；
2. 自研素材 AI Agent，以"绫页"为形象：用多模态模型理解素材，有长期记忆，能按用户习惯调整，用户说一句话就能查找、整理素材；
3. 增加论坛等社区功能。

进度见 [STATE.md](STATE.md)，具体工作见[需求清单](docs/需求清单.md)。

## 现有功能

| 模块 | 能力 |
| --- | --- |
| 图片管理 | 本地 / URL 上传、批量抓取、检索、审核、编辑、下载、批量管理 |
| 空间与权限 | 公共图库、个人空间、团队空间；查看者 / 编辑者 / 管理员三种角色，REST 和 WebSocket 共用一套权限码 |
| 实时协同 | 团队成员实时同步旋转、缩放；Redis Lua 保存带版本号的权威状态，Pub/Sub 跨实例广播 |
| 图库分析 | 容量、分类、标签、大小分布、上传趋势、空间排行 |
| 绫页 | 喂图后由视觉模型理解图片并形成记忆（pgvector 向量召回）；带人格的聊天，有成长、心情、关系等状态 |
| 模型连接 | 用户自带 Key（BYOK）的模型接入、能力路由、调用记录；平台试用额度 |
| AI 助手 | SSE 流式对话，MCP 工具调用，按当前用户隔离上下文 |

## 技术架构

```mermaid
flowchart LR
    U["浏览器"] --> N["Nginx / HTTPS"]
    N --> F["Vue 3 前端"]
    N --> B["Spring Boot API / WebSocket"]
    B --> M["MySQL"]
    B --> P["PostgreSQL + pgvector"]
    B --> R["Redis"]
    B --> C["腾讯云 COS"]
    B --> A["大模型（DashScope / 兼容 OpenAI 接口）"]
```

| 分类 | 技术 |
| --- | --- |
| 后端 | Java 21、Spring Boot 3、MyBatis-Plus、Sa-Token、Spring AI / Spring AI Alibaba、Liquibase |
| 数据 | MySQL 8、PostgreSQL + pgvector、Redis 7、Caffeine、ShardingSphere（可选分表） |
| 前端 | Vue 3、Pinia、Vue Router、ECharts、Vite |
| 工程 | Maven Wrapper、GitHub Actions、Docker Compose、Nginx |

## 本地运行

需要 JDK 21、Node.js 22、MySQL 8、Redis 7；用到绫页记忆召回时还需要 PostgreSQL + pgvector（`compose.pgvector.yaml`）。

```powershell
# 后端，端口 8124。先按 docs/开发环境.md 准备 application-local.yaml
./mvnw spring-boot:run

# 前端
cd li-picture-cloud-frontend
npm ci
npm run dev
```

数据库初始化和初始账号见[初始化账号](docs/初始化账号.md)，服务器部署见[部署](docs/部署.md)。

## 测试

```powershell
./mvnw verify                      # 后端
cd li-picture-cloud-frontend
npm test; npm run lint; npm run build; npm run check:bundle   # 前端
```

## 目录

```text
.
├─ src/                        Spring Boot 后端（main 业务代码，test 测试）
├─ li-picture-cloud-frontend/  Vue 3 前端
├─ sql/                        老表的建表脚本和种子账号（迁移到 Liquibase 前使用）
├─ deploy/nginx/               Nginx 配置模板
├─ scripts/                    本地构建辅助脚本
├─ docs/                       工作规范、需求清单、开发 / 部署说明
├─ compose.yaml                生产容器编排
└─ Dockerfile                  后端镜像构建
```

## 文档

- [工作规范](docs/工作规范.md) · [需求清单](docs/需求清单.md)
- [开发环境](docs/开发环境.md) · [初始化账号](docs/初始化账号.md) · [部署](docs/部署.md) · [疑难杂症](docs/疑难杂症.md)
