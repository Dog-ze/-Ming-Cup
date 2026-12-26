# 一盏茗

一盏茗是一个面向日常饮茶场景的茶文化应用。用户可以根据天气和饮茶偏好选茶，向 AI 咨询冲泡方法，按建议逐泡计时，再把冲泡记录和品茶感受写进茶记。

项目包含用户端、后台管理端与 Spring Boot 后端，适合作为全栈课程设计或练习项目。

## 功能概览

- 根据天气、城市和用户偏好推荐茶叶
- 茶叶知识库、茶食搭配与附近店铺推荐
- 收藏茶叶，从推荐页或收藏列表直接开始冲泡
- AI 问茶支持流式对话，可通过冲泡建议卡片开始计时
- 智能冲泡支持跨页面计时、多泡递增、状态恢复和快速记录茶记
- 茶记支持评分、品茶感受、图片和每日积分奖励
- 积分中心支持每日领取积分、查看积分流水和 AI 功能扣分记录
- 后台管理：用户、积分、茶叶知识、茶食规则、店铺、操作日志等管理功能

## 项目结构

```text
.
├─ backend/       Spring Boot 后端服务
├─ frontend/      uni-app 用户端
└─ admin-web/     Vue 管理后台
```

## 技术栈

- 后端：Java 17、Spring Boot、MyBatis-Plus、MySQL、Flyway、JWT
- 用户端：Vue 3、uni-app、Pinia、uView Plus
- 管理后台：Vue 3、Vite、Element Plus、ECharts、Pinia
- AI：DeepSeek Chat API
- 外部服务：高德地图 Web 服务 API

## 本地运行

### 1. 准备环境

- JDK 17
- MySQL 8
- Node.js 与 npm，已用 Node.js 24 验证构建
- DeepSeek API Key（使用 AI 功能时需要）
- 高德地图 Web 服务 Key（使用天气、地理位置或店铺功能时需要）

### 2. 配置后端环境变量

后端通用配置在 `backend/src/main/resources/application.yml`，本地配置模板在：

```text
backend/src/main/resources/application-local.example.yml
```

请通过 IDE 的运行配置或系统环境变量设置以下变量，不能将真实值提交到 Git：

| 变量名 | 说明 |
| --- | --- |
| `DB_URL` | MySQL 连接地址 |
| `DB_USERNAME` | 数据库账号 |
| `DB_PASSWORD` | 数据库密码 |
| `JWT_SECRET` | 用户端 JWT 密钥 |
| `ADMIN_JWT_SECRET` | 管理端 JWT 密钥 |
| `AMAP_WEB_SERVICE_KEY` | 高德地图 Web 服务 Key |
| `DEEPSEEK_BASE_URL` | DeepSeek 服务地址，通常为 `https://api.deepseek.com` |
| `DEEPSEEK_API_KEY` | DeepSeek API Key |
| `DEEPSEEK_CHAT_MODEL` | DeepSeek 模型名称 |
| `FLYWAY_ENABLED` | 首次初始化或升级时设为 `true`，当前版本需要迁移到 V16 |

### 3. 启动后端

先创建独立的演示数据库并设置 `DB_URL`。首次启动时启用 Flyway，空库会从 V1 迁移到 V16。已有数据库的升级步骤见[发布检查清单](backend/deploy/release-checklist.md)。

使用 IntelliJ IDEA 时，打开 `backend/pom.xml` 导入 Maven 项目，选择 JDK 17，在运行配置中填写上述环境变量，运行 [BackendApplication](backend/src/main/java/com/example/backend/BackendApplication.java)。也可在项目根目录通过 Maven Wrapper 启动。

```bash
cd backend
./mvnw spring-boot:run
```

Windows PowerShell 可使用：

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

后端默认运行在 `http://localhost:8080`。

### 4. 启动用户端

本机 H5 演示可直接启动，默认通过同源代理访问本机 8080 后端。如果已有 `.env.development`，留空其中的 `VITE_API_BASE_URL` 即可使用同源代理。部署 H5 静态页面时，将同站点的 `/api/` 和 `/uploads/` 路由接到后端。

```bash
cd frontend
npm ci
npm run dev:h5
```

打开终端输出的 H5 地址，通常为 `http://127.0.0.1:5173`。验证跨标签页恢复时请复制完整的茶记地址，保留 `source=brew` 和 `taskId` 参数。`localhost` 与 `127.0.0.1` 属于不同站点，浏览器不会共享两者的本地存储。

App 和小程序需在对应模式的环境文件中设置设备可访问的 `VITE_API_BASE_URL`。真机联调可从 `frontend/.env.development.example` 复制一份开发配置，填入后端电脑当前的局域网地址。

### 5. 启动管理后台

```bash
cd admin-web
npm ci
npm run dev
```

管理后台默认运行在 `http://localhost:5174`，开发代理会转发请求到本机的 8080 端口。新建演示库后，后台登录需要单独在 `admin_user` 表中准备启用的管理员账号，`password_hash` 保存用 BCrypt 生成的密码哈希。

演示前可先用用户端注册账号、完成问卷、发起问茶并保存茶记，再用管理员账号查看用户和操作日志。

## 测试与构建

在各模块目录分别执行对应命令。

| 模块 | 命令 |
| --- | --- |
| 后端测试（Windows PowerShell） | `.\mvnw.cmd test` |
| 管理台测试和构建 | `npm test`、`npm run build` |
| 用户端测试和 H5 构建 | `node --test test/*.test.mjs`、`npm run build:h5` |

### 智能冲泡回归检查

在 `frontend` 目录运行计时器和草稿专项测试。

```bash
node --test test/brew-timer.test.mjs test/brew-record-draft.test.mjs
```

H5 手动验收时，以游客身份完成一泡，点击「记录茶记」，在摘要后追加一段备注。点击「保存记录」并登录，返回后先不要提交。依次刷新页面、在新标签页打开原地址，检查茶名、水温、摘要和手动备注是否一致。保留两个页面，在另一标签页退出登录，确认两个页面都隐藏旧草稿，再重新打开原地址确认无法恢复。

## 安全说明

- 不要提交 `application-local.yml`、`.env` 文件或任何真实密钥。
- 不要提交 `node_modules`、`target`、`dist`、`uploads` 和 IDE 本地配置。
- 如密钥曾公开出现，请在对应平台重新生成并废弃旧密钥。

## 开源说明

本项目采用 [MIT License](LICENSE) 开源，版权所有者为 Dog-ze。

你可以自由使用、复制、修改、发布和分发本项目，也可以将其用于商业项目；但在发布包含本项目代码的作品时，必须保留原始版权声明与 MIT 许可证文本。

本项目按“现状”提供，不附带任何明示或默示担保。使用、修改或部署本项目所产生的风险和责任由使用者自行承担。
