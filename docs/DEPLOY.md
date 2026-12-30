# 格物 Gewu 部署指南

> 目标：全新机器 **30 分钟内**从零到第一次成功对话。
> **部署形态**：后端 + 数据库走 Docker Compose；**前端不容器化**——构建出静态产物（dist），由宿主机 nginx 托管并把 `/api` 反代到后端。
> 两种场景：**在线部署**（可拉镜像）与**离线部署**（内网，镜像包导入）。

---

## 0. 前置要求

| 项 | 要求 |
|---|---|
| 操作系统 | Linux（Ubuntu 22.04+/CentOS 8+）或 Windows Server 2019+ |
| Docker | ≥ 24（compose v2 内置；模式 A 全程容器内构建 / 模式 B 仅运行时打包，均需） |
| nginx | 宿主机已安装（前端托管 + API 反代） |
| Node.js | ≥ 20（仅构建前端产物时需要；可在任意机器构建后拷贝 dist） |
| 内存 | ≥ 8G（后端 JVM 1G + PG + nginx） |
| 磁盘 | ≥ 20G（镜像 + 数据卷 + 知识库文件） |
| 模型 Key | 任一 OpenAI 兼容端点的 API Key（火山方舟/DeepSeek/Moonshot 等）；两种配置方式：① `.env` 设置 `VOLC_API_KEY`，首次启动自动导入 llm_provider（seed）；② 部署后在网页「设置」里配（写库持久化，可随时覆盖 seed） |

---

> 构建入口索引（两种模式对比、为何配置文件在根目录、常见问题）：
> [docker/README.md](../docker/README.md)

## 0.5 部署边界契约与检查清单（V2.7.0 B3，必读）

容器化部署的核心风险集中在「宿主机 ↔ 容器」的资源边界：数据库、文件目录、网络端点三类资源在两侧各有一份语义，**未显式声明生效侧时只能在运行时暴露**。本节把这些契约固化，新部署按清单逐项核对可避免同类故障。

### 0.5.1 资源生效侧

| 资源 | 生效侧 | 关键约定 |
|---|---|---|
| **数据库** | 容器内 `gewu-db`（卷持久化） | ① `POSTGRES_DB`/`POSTGRES_USER` 与 init 脚本**仅在数据卷首次初始化时生效**；② 修改 `GEWU_DB_NAME` 对已存在的卷无效——需在容器内执行 `ALTER DATABASE <旧名> RENAME TO <新名>`（保数据）或删除卷重建（丢数据）；③ 宿主机 psql 端口见 `GEWU_DB_PORT`（默认 15432），容器网络内用 `gewu-db:5432` |
| **文件目录** | 宿主机路径经只读挂载进容器 | 挂载映射见下表；**代码里的默认路径必须是容器内路径**，宿主机路径只出现在 `.env` 的 `*_HOST` 变量中，禁止把宿主机绝对路径写成后端默认值 |
| **网络端点** | 由发起方所在侧决定 | ① 后端在容器内：访问宿主机服务须用 `host.docker.internal`，且宿主服务必须绑 `0.0.0.0`（绑 `127.0.0.1` 容器不可达）；② 容器间互访用服务名（`gewu-db`/`gewu-redis`/`gewu-minio`/自定义 MCP 容器名）；③ 容器内写 `localhost` 指容器自身，**不是宿主机** |

**挂载映射表**（compose 已配置，路径按部署平台填写）：

| 宿主机（`.env` 变量） | 容器内 | 用途 | 读写 |
|---|---|---|---|
| `./database/migrations` | `/app/database/migrations` | Flyway 增量迁移 | 只读 |
| `GEWU_SKILLS_DIR_HOST` | `/app/skills` | 公共 Skill 库扫描目录（同时透传进容器用于设置页展示「配置目录」） | 只读 |

### 0.5.2 边界故障排查成本盘点（B3.1）

V2.7.0 立项前集中爆发的 6 类边界故障，按性质归类如下——**4 类属契约缺失、2 类属环境准备**，前者已由本节契约消除，后两者靠检查清单前置发现：

| # | 现象 | 根因 | 性质 | 排查成本 | 规避手段 |
|---|---|---|---|---|---|
| 1 | 部署后 `FATAL: database "gewu" does not exist` | 数据卷为旧版本初始化，改库名对已存在卷不生效 | 契约缺失 | 高（易误判为配置丢失） | 0.5.1 数据库行 + 检查清单第 1 项 |
| 2 | Skill 目录填写真实路径仍提示不存在/不可读 | 默认值为宿主机 Windows 路径，容器内不存在该路径 | 契约缺失 | 中（报错指向"目录不存在"，实为路径语义错位） | 挂载映射表 + 检查清单第 3 项 |
| 3 | 插件安装报"无法连接端点" | 内置样例端点为 `localhost:800x`，容器内 localhost 是容器自身 | 契约缺失 | 中（占位数据误导，误认为代码缺陷） | 0.5.1 网络端点行 |
| 4 | 宿主机 MCP server 容器内不可达 | server 绑 `127.0.0.1`；且宿主临时进程会被系统回收 | 契约缺失 + 进程形态 | 高（需区分绑定地址/网络路径/进程存活三层） | 0.5.1 网络端点行 + 建议容器化托管 |
| 5 | 镜像构建失败 `docker-credential-desktop not found` | Docker Desktop 装在用户目录，其 bin 不在 PATH | 环境准备 | 低（报错明确） | 检查清单第 5 项 |
| 6 | Docker Desktop 反复崩溃 | 宿主机内存不足（镜像/卷/容器叠加占用） | 环境准备（硬件约束） | 中（容器表现为静默退出） | 0.5.3 内存要求 + 检查清单第 6 项 |

### 0.5.3 部署前检查清单

部署或重大变更前逐项核对，任一项不通过不开工：

- [ ] **1. 数据库卷状态**：`docker volume ls | grep gewu` 确认卷是否存在；已存在则核对容器内实际库名（`docker exec gewu-db psql -U postgres -l`）与 `.env` 的 `GEWU_DB_NAME` 是否一致，不一致执行改名或重建卷
- [ ] **2. 数据库连通**：`docker exec gewu-server sh -c 'nc -z gewu-db 5432 && echo OK'` 返回 OK
- [ ] **3. 挂载生效**：`docker exec gewu-server sh -c 'ls /app/skills | wc -l'` 数量与宿主机一致；`ls /app/database/migrations` 可见迁移文件
- [ ] **4. 端点可达**：若使用宿主机 MCP/外部服务，先在容器内实测（`nc -z host.docker.internal <port>`），并确认宿主服务绑 `0.0.0.0`
- [ ] **5. 构建环境**：镜像构建前确认 Docker 的 bin 目录在 PATH（`docker-credential-*` 可用），否则私有仓库拉取/凭证助手会失败
- [ ] **6. 内存余量**：宿主机可用内存 ≥ 8G（后端 JVM 1G + PG + Redis + MinIO + 构建缓存）；Docker Desktop 建议在设置中限制 WSL2 内存上限，避免宿主内存压力导致引擎退出
- [ ] **7. 模型 Key**：`.env` 的 `VOLC_API_KEY` 已配置，或部署后在网页「设置 → 模型配置」写入（两者任选，均写库持久化）

### 0.5.4 开发期与交付期的形态约定

- **开发期**：默认宿主机直跑（本机 PG + `mvn` + `vite`），反馈快
- **交付期**：容器化（`docker compose up -d`），环境一致、一键部署
- **强制要求**：涉及**挂载、网络端点、镜像构建**的改动，提交前必须容器验证一次——这类改动在宿主机直跑下无法暴露问题
- 形态评估结论与重启条件见 [decisions/0002-部署形态评估.md](./decisions/0002-部署形态评估.md)

## 1. 在线部署（推荐）

### 1.1 获取代码

```bash
git clone https://github.com/<owner>/gewu-agent.git gewu          # 后端 + 编排
git clone https://github.com/<owner>/gewu-web.git gewu-web        # 前端
```

### 1.2 构建前端产物（约 2 分钟）

```bash
cd gewu-web
npm ci
npm run build          # 产物在 dist/
```

把 dist 放到 nginx 站点目录（或直接引用该路径）：

```bash
sudo mkdir -p /var/www/gewu
sudo cp -r dist/* /var/www/gewu/
```

### 1.3 启动后端 + 数据库（约 5-8 分钟，含镜像构建）

```bash
cd ../gewu
cp .env.example .env
vi .env   # 必改：GEWU_DB_PASSWORD、GEWU_JWT_SECRET、GEWU_ENCRYPT_KEY
```

> ⚠️ **P0/sec-03（2026-12-11）**：`GEWU_ENCRYPT_KEY` 已升级为强制项——两个 compose 文件均用 `:?`
> 强制从 `.env` 注入；prod profile 下未配置时 `GewuCrypto` 直接拒绝加解密（fail-fast）。
> 若库中已有用旧开发密钥加密的模型 Key，首次配置真实密钥后需在「设置→模型配置」重新保存各 API Key。

> V2.9.0 R1 混合召回：`GEWU_KNOWLEDGE_RERANK_ENABLED` 默认 false（仅 RRF 融合）。
> 需要精排时需通过模型配置 API（当前前端仅有 chat/embedding 选项）写入 provider_type=rerank、
> vendor=aliyun 或 zhipu 的配置及 API Key，再将此开关置 true；
> 供应商不可达或 3s 超时会自动降级为 RRF 原序。
>
> V2.9.0 R2 工作流：定义目录默认 `database/workflows`（相对仓库根，与 Flyway 同约定，
> 可用 `GEWU_WORKFLOW_DEFINITIONS_DIR` / yml `gewu.workflow.definitions-dir` 覆盖），
> 示例定义 `demo-*.json` 随仓分发；运行留档表由 `V6__workflow_runtime_tables.sql` 迁移创建。

生成随机密钥（二选一）：

```bash
openssl rand -base64 24   # GEWU_DB_PASSWORD 用
openssl rand -base64 48   # GEWU_JWT_SECRET 用
openssl rand -base64 48   # GEWU_ENCRYPT_KEY 用（模型 API Key 加密密钥）
```

> ⚠️ **GEWU_JWT_SECRET / GEWU_ENCRYPT_KEY 与数据库备份分开存放**：JWT 密钥丢失只影响登录态；
> 加密密钥丢失则所有已入库的模型 API Key 无法解密（需在设置页重新保存）。三者别放同一目录同一权限。

```bash
docker compose up -d
docker compose ps        # 两个服务 healthy/running 即就绪
docker compose logs -f gewu-server   # 看到「格物 Gewu - 服务已启动」横幅
```

#### 镜像构建双模式（U5）

`docker compose up -d` 会按需构建 `gewu-server` 镜像，两种模式任选：

**模式 A：编译期打包（默认，`Dockerfile`）**——容器内多阶段构建，本机无需 JDK/Maven：

```bash
docker compose build gewu-server   # 或直接 up -d 触发；依赖层已缓存，源码变更增量很快
```

**模式 B：先自行打包，再用打包好的 jar 构建运行时镜像（`Dockerfile.jar`）**——内网/企业 CI 常用：

```bash
mvn package -DskipTests                                                # ① 本机或 CI 打 jar
cp gewu-web/target/gewu-web-1.0-SNAPSHOT.jar docker/jar/gewu-server.jar  # ② 放到约定位置（Windows 用 copy /Y）
```

③ 告诉 compose 用 `Dockerfile.jar` 构建——**推荐改 `.env`**（跨平台、一次设置永久生效）：
取消 `.env` 中 `# GEWU_SERVER_DOCKERFILE=Dockerfile.jar` 的注释，然后 `docker compose build gewu-server`。

命令行临时设置时，注意 `VAR=value cmd` 是 bash 语法，PowerShell 不支持（报「无法将…识别为 cmdlet」）：

```powershell
# PowerShell（Windows）
$env:GEWU_SERVER_DOCKERFILE = "Dockerfile.jar"; docker compose build gewu-server
```

```bash
# bash（Linux/macOS）
GEWU_SERVER_DOCKERFILE=Dockerfile.jar docker compose build gewu-server
```

> 模式 B 也可脱离 compose 直接构建（无需任何环境变量）：`docker build -f Dockerfile.jar -t gewu/gewu-server:latest .`
> 两种模式运行层完全一致（分层缓存 + healthcheck + 时区）。jar 不进 git。

首次启动自动执行 `database/gewu-init.sql` 建表（幂等）。

### 1.4 宿主机 nginx 站点配置

`/etc/nginx/conf.d/gewu.conf`：

```nginx
server {
    listen       80;
    server_name  _;                      # 换成你的域名或 IP

    root  /var/www/gewu;                 # §1.2 的 dist 产物目录
    index index.html;

    gzip on;
    gzip_types text/plain text/css application/json application/javascript image/svg+xml;
    gzip_min_length 1024;

    # API 反代到后端容器（GEWU_SERVER_PORT 默认 8080）
    location /api/ {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header Connection "";

        # SSE 必需：禁缓冲 + 长读超时（审批挂起流可长达数分钟）
        proxy_buffering off;
        proxy_cache off;
        proxy_read_timeout 600s;
        proxy_send_timeout 600s;
    }

    # SPA 路由回退
    location / {
        try_files $uri $uri/ /index.html;
    }

    # 带 hash 的静态产物长缓存
    location /assets/ {
        expires 30d;
        add_header Cache-Control "public, immutable";
    }
}
```

```bash
sudo nginx -t && sudo systemctl reload nginx
```

### 1.5 初始化使用（5 分钟）

1. 浏览器打开 `http://<服务器IP>`
2. **首个管理员**：用用户名 `admin` 注册（服务端 `AdminAccounts.USERNAMES` 名单内的用户名自动获得管理员角色，默认名单含 `admin`）→ **注册后立即在「设置」改强密码**
3. 进入 **设置 → 模型设置**：配置模型端点（baseUrl/apiKey/modelName），点「测试连通性」
4. 进入 **知识库**：上传一份 md/txt/docx/pdf 文档，等状态变为「已索引」
5. 进入 **对话**：选择刚上传的知识库文档，提问验证引用

✅ 验收完成：答案出现知识库引用标记即部署成功。

---

## 2. 离线部署（内网无外网）

在**有网的机器**上：

```bash
# 1. 构建后端镜像
cd gewu && docker build -t gewu/gewu-server:latest .
# 2. 拉取 PG 向量镜像
docker pull pgvector/pgvector:pg16
# 3. 导出离线镜像包（仅两个：server + pgvector；前端是静态文件不需要镜像）
docker save gewu/gewu-server:latest pgvector/pgvector:pg16 -o gewu-images.tar
# 4. 前端产物
cd ../gewu-web && npm ci && npm run build && tar czf gewu-dist.tgz -C dist .
# 5. 打部署包（代码目录含 init.sql / compose / .env.example / nginx 配置样例）
cd .. && tar czf gewu-deploy-pkg.tar.gz gewu-images.tar gewu-dist.tgz gewu/docker-compose.yml gewu/.env.example gewu/database gewu/docs/DEPLOY.md
```

拷贝到内网机器：

```bash
docker load -i gewu-images.tar
tar xzf gewu-deploy-pkg.tar.gz
# 按包内目录结构摆放：compose + database + .env → docker compose up -d
# gewu-dist.tgz 解压到 nginx 站点目录，nginx 配置同 §1.4
```

后续升级：重新导出/导入新版本 server 镜像 + 新 dist 包即可；数据在 named volume 中不受影响。

---

## 2.5 单容器模式：复用已有 PG / Redis / MinIO

> 适用：机器上已自建 PostgreSQL（含 pgvector 扩展）、Redis、MinIO，不想再起一套容器的场景。
> 提供编排文件 `docker-compose.standalone.yml`——**只起 `gewu-server` 一个容器**，数据库/缓存/存储全部指向已有服务。

### 前置条件

| 已有服务 | 要求 |
|---|---|
| PostgreSQL | **必须含 pgvector 扩展**（`CREATE EXTENSION IF NOT EXISTS vector;`），版本建议 PG14+；需预先创建好业务库（如 `gewu`） |
| Redis | 可选（应用不可达时自动降级 DB/内存）；密码/端口无特殊要求 |
| MinIO | 确保访问密钥可写、目标桶存在（不存在时应用启动会自动创建） |

### 操作步骤

```bash
cd gewu
cp .env.example .env
vi .env
```

`.env` 在标准项之外，**额外追加/确认以下变量**（standalone 编排读取）：

```bash
# ---------- 已有服务地址 ----------
# 容器访问宿主机服务固定用 host.docker.internal（编排已配 extra_hosts）；
# 服务在其他机器时直接写 IP，如 GEWU_EXT_DB_HOST=172.16.5.14
GEWU_EXT_DB_HOST=host.docker.internal
GEWU_EXT_DB_PORT=5432
GEWU_EXT_REDIS_HOST=host.docker.internal
GEWU_EXT_REDIS_PORT=6379
GEWU_EXT_REDIS_PASSWORD=            # 已有 Redis 有密码则填
GEWU_EXT_MINIO_HOST=host.docker.internal
GEWU_EXT_MINIO_PORT=9000

# ---------- 已有服务的真实凭据（覆盖 .env.example 的容器默认值） ----------
GEWU_DB_NAME=gewu                   # 已有 PG 上的业务库名
GEWU_DB_USER=postgres
GEWU_DB_PASSWORD=<已有PG真实密码>
GEWU_STORAGE_ENDPOINT=              # standalone 模式忽略此值，以 EXT_MINIO 为准
GEWU_STORAGE_PUBLIC_ENDPOINT=http://<服务器IP>:9000   # 浏览器可达的 MinIO 地址（预签名 URL 用）
GEWU_STORAGE_BUCKET=gewu
GEWU_STORAGE_ACCESS_KEY=<已有MinIO的AK>
GEWU_STORAGE_SECRET_KEY=<已有MinIO的SK>

# ---------- 模型 API Key（V2.13.1 补传） ----------
# yml 的 langchain4j.models.newapi 引用此变量；不透传时 newapi 模型 401（Invalid token）
NEWAPI_API_KEY=<NewAPI网关的Key>
```

启动（注意 `-f` 指定 standalone 编排）：

```bash
docker compose -f docker-compose.standalone.yml up -d
docker compose -f docker-compose.standalone.yml ps
docker compose -f docker-compose.standalone.yml logs -f gewu-server
```

### 与标准模式的差异

| 项 | 标准模式（docker-compose.yml） | standalone 模式 |
|---|---|---|
| 容器数 | 4（server + db + redis + minio） | 1（仅 server） |
| 建表 | 首次启动 init.sql 自动建表 | **不会执行**——需手工对已有库执行 `database/gewu-init.sql`（幂等）；之后 Flyway 自动打基线跑增量 |
| 数据卷 | compose named volume | 无新增卷，数据全在已有服务里 |
| 备份（§5） | `docker exec gewu-db pg_dump` | 用已有 PG 自己的备份方式 |
| 升级/重置 | `docker compose down -v` 会删数据卷 | `down` 不会碰已有服务的数据 |

### 注意事项

- **PG 必须允许来自 Docker 网段的连接**：Linux 上容器经 host-gateway 访问宿主机，若 PG 的 `pg_hba.conf` 限制了来源 IP，需放行 `172.17.0.0/16`（Docker 默认网段）
- **首次启动顺序**：建议先手工执行 init.sql 再启动容器，Flyway 首次启动会对该库打 baseline（`baseline-version=1`），日志出现 `Successfully baselined schema` 属预期
- **不要**参考准模式和 standalone 模式混用同一份 `.env` 里同名变量含义不同的项（`GEWU_DB_USER` 在标准模式指容器内 PG 的账号，在 standalone 指已有 PG 的账号）
- Windows/macOS 的 Docker Desktop 天然支持 `host.docker.internal`，无需 extra_hosts；standalone 编排里的 extra_hosts 只对 Linux 必要，其他平台留着无害

---

## 3. 常用运维

| 操作 | 命令 |
|---|---|
| 看服务状态 | `docker compose ps` |
| 看后端日志 | `docker compose logs -f gewu-server`（容器内文件日志：`/app/logs/gewu-web.log`） |
| 重启后端 | `docker compose restart gewu-server` |
| 升级后端 | 双模式见 §1.3：模式 A `docker compose build gewu-server`；模式 B 先 `mvn package` + 拷 jar 至 `docker/jar/`，在 `.env` 设 `GEWU_SERVER_DOCKERFILE=Dockerfile.jar` 后 build（PowerShell 内联 `VAR=value cmd` 语法不可用，见 Q8）；完成后 `docker compose up -d` |
| 前端发布 | 重新 `npm run build`，覆盖站点目录，浏览器强刷（产物带 hash 无缓存问题） |
| 备份数据库 | 见 §5 |
| 备份知识库文件 | `docker run --rm -v gewu_gewu-uploads:/data -v $PWD:/backup alpine tar czf /backup/uploads.tgz /data` |
| 彻底重置 | `docker compose down -v`（⚠️ 删除全部数据） |

---

## 4. 架构与端口

```
浏览器 ──80──▶ 宿主机 nginx
                ├─ 静态资源（dist 产物，/var/www/gewu）
                └─ /api/* ──反代──▶ 127.0.0.1:8080 ──▶ gewu-server 容器(8081)
                                                      ├─ JDBC ──▶ gewu-db 容器(5432, PG16+pgvector)
                                                      ├─ S3 API ──▶ gewu-minio 容器(9000, 文件存储)
                                                      └─ Redis ──▶ gewu-redis 容器(6379, 可选缓存)
宿主机端口：nginx 80 / GEWU_SERVER_PORT(8080) / GEWU_DB_PORT(15432，可注释不暴露)
           GEWU_MINIO_PORT(19000，浏览器预签名访问) / GEWU_MINIO_CONSOLE_PORT(19001，管理界面)
```

- 前端仓库：`gewu-web`（Vue 3 + Vite；**不容器化**，静态产物 + nginx）
- 后端仓库：本仓库（多模块 Maven：gewu-{common,client,security,web}）
- 开发模式不容器化：后端 `mvn spring-boot:run -pl gewu-web`（8081）+ 前端 `npm run dev`（3001，代理已配）
  - 本地开发需自行启动 MinIO（或 `docker run -p 9000:9000 minio/minio server /data`）；
    文件统一存 MinIO，本地不再落盘（V2.5.0 M1.1.1）

---

## 5. 数据备份与恢复

```bash
# 数据库备份（建议每日 cron）
docker exec gewu-db pg_dump -U gewu gewu | gzip > gewu-db-$(date +%F).sql.gz

# 恢复
gunzip -c gewu-db-2026-10-23.sql.gz | docker exec -i gewu-db psql -U gewu gewu
```

> ⚠️ 数据库备份 + GEWU_JWT_SECRET + 知识库文件卷，三者齐了才是完整备份；三者分开存放（JWT 密钥泄露=可伪造任意登录态，别和备份放一起）。

---

## 6. 常见问题（FAQ）

**Q1：`docker compose up` 后 gewu-server 一直 restarting？**
看日志 `docker compose logs gewu-server`。最常见：① DB 密码含特殊字符没加引号；② 数据库还没 ready（healthcheck 有 90s 启动窗口，等一下）；③ 端口被占用（改 .env 端口）。

**Q2：网页能开，对话报「模型连接失败」？**
模型 Key 未配置或端点不通。到 **设置 → 模型设置** 配置并点测试连通性。

**Q3：首次注册的账号不是管理员？**
管理员=用户名在服务端 `AdminAccounts.USERNAMES` 名单中的账号（默认 `admin`）。用用户名 `admin` 注册；若已被占用，改名单后重启。

**Q4：上传 pdf 后检索不到内容？**
当前版本解析**文本层** pdf；扫描件（无文本层）会明确报错提示，OCR 支持在路线图 v2.0。

**Q5：SSE 流式回答一次性出现而不是逐字？**
检查 nginx 的 `/api/` 反代是否配了 `proxy_buffering off`（§1.4 配置已含）；若中间还有其他代理层，同样要关缓冲。

**Q6：内网机器时间不对导致 token 频繁过期？**
容器内 TZ=Asia/Shanghai 已设，但宿主机时钟漂移会影响 JWT 校验，校时（ntp）即可。

**Q7：`docker compose build` 时提示找不到 `docker/jar/gewu-server.jar`（模式 B）？**
模式 B 需要三步缺一不可：① `mvn package -DskipTests` ② 拷 jar 到 `docker/jar/gewu-server.jar` ③ `.env` 设 `GEWU_SERVER_DOCKERFILE=Dockerfile.jar`。只想容器内编译就用默认模式 A（把该变量删掉即可）。

**Q8：PowerShell 执行 `GEWU_SERVER_DOCKERFILE=Dockerfile.jar docker compose build` 报「无法将…识别为 cmdlet」？**
`VAR=value cmd` 是 bash 的内联环境变量语法，PowerShell 不支持。改用任一方式：① 推荐 `.env` 设 `GEWU_SERVER_DOCKERFILE=Dockerfile.jar`（取消注释即可，跨平台永久生效）；② PowerShell 临时设置 `$env:GEWU_SERVER_DOCKERFILE = "Dockerfile.jar"` 后再跑 `docker compose build gewu-server`。详见 §1.3 模式 B。

**Q9：`docker compose build` 报 `failed to connect to the docker API ... daemon is running`？**
Docker 守护进程未运行——先启动 Docker Desktop（Windows），等托盘图标变为 Running 再执行构建。若 Docker Desktop 本身无法启动（引擎损坏），需先修复或重装；容器化非必需，裸机 `mvn spring-boot:run` + nginx 静态托管同样可完成部署（见 §1）。

**Q10：拉取 `minio/minio` 镜像报 `denied`？**
MinIO 已于 2025 年从 Docker Hub 下架社区镜像（官方源迁往 quay.io，但部分网络环境访问 quay.io 也会 401）。三种解法任选：
① 本地已有该镜像则无需处理（compose 默认本地有就不拉）；
② 经第三方同步仓库拉取后打回标准 tag（国内实测可用）：
```bash
docker pull swr.cn-north-4.myhuaweicloud.com/ddn-k8s/docker.io/minio/minio:latest
docker tag swr.cn-north-4.myhuaweicloud.com/ddn-k8s/docker.io/minio/minio:latest minio/minio:latest
```
③ 永久改 `docker-compose.yml` 中 gewu-minio 的 `image:` 为上述华为云完整地址（自担第三方源信任风险）。

**Q11：正常 `mvn package` 打出的 jar 里混入了 `$$SpringCGLIB$$` 类，运行期注入字段 NPE？**
CGLIB 代理类只在**运行期**生成，正常编译/打包不会产生；若 jar 里出现，是 `target/classes` 被某次带类落盘参数的运行污染（如 JVM agent/TroubleShooting 工具/调试参数触发 CGLIB 类落盘），而 `mvn package` **不 clean 会原样携带**陌生 class（Maven 只覆盖自己认识的文件）。修复：`mvn clean`（或手动删 target）后重新打包。防复发：**打包前 clean**（尤其模式 B 本地打包进镜像前），出现该症状先 `tar -tf <jar> | grep SpringCGLIB` 验证。

## U4 Redis

- compose 已内置 `gewu-redis`（redis:7-alpine，无持久化纯缓存），`gewu-server` 自动连接，无需额外配置。
- 宿主机调试端口：`GEWU_REDIS_PORT`（默认 16379）。
- 应用侧开关：`GEWU_REDIS_ENABLED`（默认 true；false 时全部走 DB/内存原路径）。
- Redis 不可用不影响业务：令牌校验/限流/配额/设置缓存自动降级回 DB/内存。

---

## V2.x 新增配置项一览

> 以下配置自 V2.0.0 起引入，均有默认值，不配置即可运行；生产环境按需覆盖。

### 沙箱与工具风险（V2.1.0 / V2.2.0 / V2.4.0）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_SANDBOX_SAFE` | `direct` | SAFE 级工具执行方式（direct / sandbox / disabled） |
| `GEWU_SANDBOX_DYNAMIC` | `direct` | DYNAMIC 级（含动态求值，如 calculator） |
| `GEWU_SANDBOX_EXTERNAL` | `direct` | EXTERNAL 级（MCP 桥接工具）——V2.2.0 起默认 direct（有界直执行） |
| `GEWU_SANDBOX_DANGEROUS` | `sandbox` | DANGEROUS 级，强制沙箱 |
| `GEWU_SANDBOX_ON_UNAVAILABLE` | `reject` | 沙箱不可用时的降级策略：`reject`（fail-closed）/ `allow-direct`（直执行 + ERROR 强告警） |
| `GEWU_SANDBOX_RUNNER_ENABLED` | `true` | 沙箱运行器总开关；false 时沙箱能力恒不可用 |
| `GEWU_SANDBOX_TIMEOUT_MS` | `5000` | 单次沙箱调用超时（毫秒），超时强杀子进程 |
| `GEWU_SANDBOX_XMX` | `256m` | 沙箱子 JVM 内存上限 |

### MCP 调用边界（V2.2.0）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_MCP_TIMEOUT_MS` | `30000` | MCP 工具调用超时（同时作用于 transport 与 toolExecutionTimeout） |
| `GEWU_MCP_MAX_RESULT_CHARS` | `100000` | 单次调用结果长度上限（超出截断并标注） |

### 限流（V2.2.0）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_RATELIMIT_ENABLED` | `true` | 限流总开关 |
| `GEWU_RATELIMIT_CHAT_CAPACITY` | `10` | 对话类接口桶容量（突发上限）；设为 0 即关闭该档 |
| `GEWU_RATELIMIT_CHAT_REFILL` | `0.5` | 对话类每秒补充令牌数（0.5 ≈ 每分钟 30 次） |
| `GEWU_RATELIMIT_DEFAULT_CAPACITY` | `60` | 其余受限接口桶容量 |
| `GEWU_RATELIMIT_DEFAULT_REFILL` | `5` | 其余受限接口每秒补充 |
| `GEWU_RATELIMIT_IDLE_EVICT_SECONDS` | `600` | 空闲桶回收阈值（秒） |

> 限流为**进程内令牌桶**，多实例部署时各实例独立计数。全局精确限流需改用 Redis 实现（见 ROADMAP V2.5.0）。
> **V2.17.4（arch-02）**：本项目当前为单实例部署形态——限流/审批网关/SSE/调度/工作流定义注册等多组件不支持水平扩容，完整清单与升级路径见 [docs/TRUST-MODEL

> **V3.0.0 R6（可多实例）**：调度双跳已由 CAS 抢占消除（T6.1），限流/配额仍是进程内单实例语义（各实例独立计数，总量 ≈ 单实例 × 实例数）——企业租户配额（tenant_tool_quota）同理；分布式限流/配额（Redis）列候选不强制。部署要点：
> - `gewu.task.pool-size`（`GEWU_TASK_POOL_SIZE`，默认 4）：异步派发池**每实例**大小，总并发 = 实例数 × pool-size，按核数与模型并发预算收紧；
> - Flyway：多实例同时启动时由 Flyway 自带数据库锁（PostgreSQL advisory lock）串行化迁移，无需额外配置；禁止 `out-of-order`，历史迁移文件一旦 apply 严禁修改（checksum 校验）；
> - HikariCP `maximum-pool-size: 20` 为每实例上限，多实例时对齐 PG `max_connections`（实例数 × 20 + 运维余量）；
> - SSE/审批网关：会话粘性由前端持长连接天然绑定单实例，多实例需 LB sticky-session 或改为 Redis 广播（候选，不强制）；
> - 取舍：只保证「可多实例部署」，不做 K8s 编排/自动扩缩。.md](./TRUST-MODEL.md)。

### 安全与日志（P1/mid-05，2026-12-11）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_SECURITY_TRUST_FORWARDED_FOR`（即 `gewu.security.trust-forwarded-for`） | `false` | 是否信任 `X-Forwarded-For` 首地址作为客户端 IP。**直连部署保持 false**（客户端可伪造 XFF 绕过登录限流/污染审计）；部署在会重写 XFF 的可信反代（nginx 已配 `proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for`）之后才设 true |
| `GEWU_LOG_LEVEL`（即 `logging.level.com.gewu`） | `INFO` | 应用日志级别；生产保持 INFO（DEBUG 会落盘业务敏感信息），开发调试临时开 DEBUG |
| `gewu.task.exec-timeout-ms` | `600000`（10 分钟） | Agent 任务执行超时；每 5 分钟巡检 running/queued 超 2× 该值的 stale 任务并标记 failed（0=看门狗与巡检均关闭） |

### 技能库（V2.0.0 / V2.0.1）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_SKILLS_DIR` | 容器 `/app/skills`；本机开发 `C:\Users\<user>\.agents\skills` | 公共 Skill 库扫描目录（每个子目录一个 SKILL.md）；Docker 部署时由 compose 注入并指向容器内挂载点 |
| `GEWU_SKILLS_DIR_HOST` | `C:/Users/<user>/.agents/skills` | 宿主机 skills 目录（只读挂载进容器 `/app/skills`；Windows 用正斜杠写法，Linux 部署按平台填） |

> 也可在「设置 → 公共 Skill」运行时切换目录（仅内存态，重启回退本变量/配置值）。

### 文件存储 MinIO（V2.5.0 M1.1.1）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_STORAGE_ENDPOINT` | `http://gewu-minio:9000` | 应用访问 MinIO 的端点（容器网络内） |
| `GEWU_STORAGE_PUBLIC_ENDPOINT` | `http://localhost:19000` | 预签名 URL 的对外端点（浏览器可达）；宿主机直跑留空即与 endpoint 相同 |
| `GEWU_STORAGE_BUCKET` | `gewu` | 桶名（不存在时启动自动创建） |
| `GEWU_STORAGE_ACCESS_KEY` / `GEWU_STORAGE_SECRET_KEY` | `minioadmin`（yml 兜底） | 访问凭据；compose 经 `:?` 强制从 `.env` 注入，生产必须改强密钥 |
| `GEWU_MINIO_PORT` / `GEWU_MINIO_CONSOLE_PORT` | `19000` / `19001` | 宿主机映射的 API / 控制台端口 |

**统一约定**：所有上传文件（知识库文档、对话附件）一律写入 MinIO，
**数据库仅存 object key / 访问链接，不存文件本体**。访问 URL 为 7 天有效期预签名，
按需重新生成（库表存 object key，稳定不变）。

**容器拓扑**：compose 新增 `gewu-minio` 服务（数据卷 `gewu-minio-data`），
`gewu-server` 依赖其健康检查；原 `uploads/` 本地目录与 `gewu-uploads` 卷已废弃。
本地直跑（非容器）时 yml 兜底 `minioadmin/minioadmin` + `localhost:9000`，
需先手动启动 MinIO 或跳过上传功能。

### n8n 静默后台（V2.23.0 N 组，可选启用）

n8n 作为**管理员侧外部 SaaS 自动化引擎**接入：管理员在 n8n 内预建自动化（邮件/表格/IM 通知等连接器），
gewu workflow 经 `n8nTrigger` 节点调用其 webhook。**SUL 合规红线**（2026-12-25 官方 License FAQ 核验）：

- n8n 仅作静默后台：只有 gewu 后端调用 n8n，终端用户**从不接触 n8n UI、不配置 n8n 工作流**（官方允许）
- **禁止**让用户/Agent 经任意通道（UI/API/MCP/AI Agent）配置 n8n 工作流（SUL 明确禁止，Enterprise 付费场景）
- compose 中 gewu-n8n 服务**无端口映射**——仅容器网络内可达；管理员临时编辑时用
  `docker compose exec gewu-n8n sh` 或临时 `-p 15678:5678` 后务必撤销
- n8n 遥测已关闭（`N8N_DIAGNOSTICS_ENABLED=false`，对齐 E2 数据流最小化声明）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_N8N_ENCRYPTION_KEY` | （必填启用时） | n8n 凭据加密 key（`openssl rand -hex 24` 生成） |
| `gewu.n8n.allowed-host` | 空 | 后端侧红线执行点：配置后 `n8nTrigger` 节点仅允许该域（含子域）的 webhook，防误配公网 n8n |

**审计**：每次 n8n 触发写审计事件 `workflow.n8n.trigger`（节点 id / 目标 host / 耗时 / 结果摘要 / 错误）。

### 数据库迁移 Flyway（V2.3.0）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_FLYWAY_ENABLED` | `true` | Flyway 增量迁移开关 |

**契约（重要）**：

- `database/gewu-init.sql` 仍是**建库真相源**（Docker compose 与空库初始化使用）
- Flyway 只管 **V2+ 增量**：`baseline-on-migrate=true` + `baseline-version=1`，
  已有库首次启动打基线后仅应用增量
- 增量 SQL 必须**幂等**（`CREATE TABLE IF NOT EXISTS` / `ADD COLUMN IF NOT EXISTS`）
- **每次新增迁移后必须同步更新 `init.sql`**（全量快照），否则新库需依赖 Flyway 跑完才完整
  以便与手工应用历史安全兼容
- 迁移文件位置：`database/migrations/V{n}__{描述}.sql`（与 `gewu-init.sql` 同目录，运维一处可见）
- 读取方式：`filesystem:database/migrations`（**相对进程工作目录**），可用 `GEWU_FLYWAY_LOCATIONS` 覆盖
  - 本地/裸 jar：在仓库根目录启动（`java -jar gewu-web/target/gewu-web-1.0-SNAPSHOT.jar`）
  - 其他工作目录：显式指定绝对路径，如 `GEWU_FLYWAY_LOCATIONS=filesystem:/opt/gewu/database/migrations`
  - 容器：镜像已内置 `./database/migrations`，compose 另做只读挂载（免重建即可更新增量 SQL）

启动日志确认迁移状态：

```
Migrating schema "public" to version "3 - audit log"
Successfully applied 1 migration to schema "public", now at version v3
# 二次启动：Schema "public" is up to date. No migration necessary.
```

### 知识库多库隔离迁移（V2.14.0，V15）

> V15 迁移幂等（`ADD COLUMN IF NOT EXISTS` + `WHERE NOT EXISTS` seed），升级自动生效，无需人工干预。
> 执行顺序（2026-12-08 冒烟修复）：**seed INSERT 先行 → 存量回填 `kb_id` → 再加 NOT NULL + FK**——seed 若晚于 FK 创建，全新库上存量文档回填 `default` 时 FK 校验必然失败（SQL State 23503）。

- 新表 `knowledge_library`（库实体，id 为 TEXT 业务键）+ `knowledge_document.kb_id`（NOT NULL + FK）
- **存量回填**：全部未删除文档 `kb_id='default'`；seed 两个固定库——默认库 `default`（is_default=1，删除保护）与评测库 `evals`
- **行为变更**：检索不再支持"全库检索"语义——未显式传库列表 = 不注入（空集）；`/api/knowledge/search` 缺省 `kbId=默认库`；评测语料经 `bootstrap_corpus.ps1` 上传至 `evals` 库（与业务文档物理分库）
- 工作流 `knowledgeRetrieval` 节点新增 `config.kbIds`（库业务键数组，缺省=默认库）；Agent `config.knowledgeBaseIds` 指向库业务键可多选，存量 `"default"` 零迁移兼容

### 向量存储分离与库级 embedding（V2.15.0，V16）

> V16 迁移幂等（`ADD COLUMN IF NOT EXISTS` + `NOT EXISTS` 搬移守卫 + `pg_indexes` 查重建索引），升级自动生效，无需人工干预。`gewu-init.sql` 双轨已同步。

- 新表 `document_chunk_vector`（独立向量表）：`chunk_id` FK ON DELETE CASCADE / `library_id` 冗余归属列 / `embedding vector`（**无固定维度**，多维度/多模型并存）/ `dimension` / `model_id`（生成该向量的模型标识，重嵌入断点依据）
- **存量搬移**：`document_chunk.embedding` 非空行逐行搬入向量表（`model_id='legacy-global'`）；旧列保留不删（双轨纪律，V17 清理），**双写期**：新写入向量统一走新表，1024 维额外冗余双写旧列（防 `vector(1024)` typmod 溢出）
- **索引（T1.3 关键，2026-12-08 Docker 冒烟两轮校准）**：分维度**表达式部分 HNSW 索引**——`(embedding::vector(N)) vector_cosine_ops WHERE dimension = N`，按库内实际维度动态生成。⚠️ 两个硬约束：① pgvector HNSW 裸列索引要求固定维度，无 typmod 列直接报错，故必须走表达式形式（typmod 写死在表达式中）；② 检索 SQL 必须携带**完全相同的表达式** `embedding::vector(N)` + `dimension = ?` 谓词，否则计划器无法证明蕴含、索引静默退化为顺序扫描。另注意迁移 DO 块不能在 FOR-IN 游标遍历目标表时同会话 CREATE INDEX 同表（须先收集数组再建）。验收：`EXPLAIN ANALYZE` 确认检索 SQL 可走表达式 HNSW 索引（小表时 Sort+Seq Scan 属正常，`SET enable_seqscan=off` 验证索引路径存在即可）
- `knowledge_library.embedding_provider_id`（可空 FK → llm_provider，ON DELETE SET NULL）：库级向量模型绑定，NULL=全局默认零行为变更；候选端点 `GET /api/knowledgeLibrary/embedding-providers`
- **换模型重嵌入**（T2.4 承诺降级）：`POST /api/knowledge/libraries/{kbId}/reembed`（仅 ADMIN）触发整库重嵌入，非原子切换、进度可查（`GET .../reembed/progress`）；期间旧模型向量照常可检索（model_id 行级共存）；维度失配前置拦截（T4.3）

### 检索评测与发布门禁（V2.12.0 R1）

> 检索质量评测集 + 回归门禁。语料/评测集/基线随仓维护在 `database/evals/`（详见 `database/evals/README.md`）。
> **V2.14.0 起语料一律导入评测库 `evals`**（bootstrap 脚本已内置 `-F kbId=evals`）；存量库升级时若语料仍挂默认库，需人工执行 `UPDATE knowledge_document SET kb_id='evals' WHERE file_name IN (语料文件名列表)` 后再跑门禁。

### 模型 maxTokens（V2.13.1）

| 项 | 默认 | 说明 |
|---|---|---|
| `langchain4j.models.<id>.maxTokens` | `4096` | 单次回答生成上限（同步+流式统一）。此前流式链路不传 maxTokens、默认 1024，中文长回答 ≈795 字即被上游接断且半截照常落库；调大可支持更长回答，调小可限成本 |
| 空回复埋点 | — | 流式完成时 reply 为空（上游偶发空流）会记 `llm_call_log`（`status=empty_reply`）并输出 WARN，不落 chat_message |

| 环境变量/配置 | 默认 | 说明 |
|---|---|---|
| `GEWU_EVALS_ENABLED` | 不设（关） | 置 `true` 时 `mvn test` 会执行 `RetrievalEvalGateTest`（test-profile runner，进程内调 Service 层，不起容器） |
| `GEWU_EVALS_UPDATE_BASELINE` | 不设（关） | 置 `true` 时把本次结果写入 `baseline.json` 同层基线（显式操作，防顺手刷基线） |
| `gewu.evals.recall-drop-threshold` | `0.05` | 门禁阈值：recall@4 相对同层基线绝对下降 > 5% 判失败 |
| `SPRING_DATASOURCE_URL` 等 | 见 `application-evals.yml` | runner 直连的目标库（默认本机 15432 的 gewu 库） |

**发布门禁步骤（每次发布前）**：

1. **新库一次性引导**（上传语料 → 等索引 → 跑评测）：
   `pwsh database/evals/bootstrap_corpus.ps1 -BaseUrl http://127.0.0.1:8081 -Username <admin> -Password <***>`；
   或用 test-profile runner（直插语料，免登录）：
   `GEWU_EVALS_ENABLED=true GEWU_EVALS_UPDATE_BASELINE=true mvn -o test -Dtest=RetrievalEvalGateTest`
2. **人工确认检索结果合理后**，用 `updateBaseline=true`（HTTP）或 `GEWU_EVALS_UPDATE_BASELINE=true`（runner）
   显式记录该层基线；基线快照 `database/evals/baseline.json` 随仓提交。
3. **此后每次发布前**跑门禁：`GEWU_EVALS_ENABLED=true mvn -o test -Dtest=RetrievalEvalGateTest`
   （或 `POST /api/evals/run`，仅 ADMIN）；门禁未通过时 mvn 退出码非 0。

**路径分层比对**：报告与门禁按本次实际生效检索路径分层（`vector` = 向量路可用 / `bm25-only` = 嵌入服务不可用降级），
各自只与 `baseline.json` 中同层基线比对——嵌入服务可用性翻转不会误报为检索质量回退。
某层首次运行无基线时门禁输出 NO_BASELINE（不判失败），人工确认后补录。基线更新必须显式参数触发。

### PII 出站脱敏（V2.12.0 R3）

> 可配置正则规则集脱敏，作用于回答出站与 `llm_call_log` 日志摘要写入；**默认关闭**（自部署信任边界内无害）。

| 环境变量/配置 | 默认 | 说明 |
|---|---|---|
| `GEWU_PII_REDACT_ENABLED` | `false` | 总开关；关闭时恒等返回零影响 |
| `GEWU_PII_REDACT_RULES` | `phone,idcard,email` | 逗号分隔：内置规则名（`phone`/`idcard`/`email`）或 `name=regex` 自定义规则；置空 = 全部内置规则 |

设计取舍：delta 流逐 token 传输，PII 可能跨 chunk 无法稳定命中，脱敏只作用于 done 事件终稿与会话留档（同源一致）；
自定义正则非法时启动日志告警并跳过该规则（不阻断启动）。

### 运行时加固（V2.12.1）

> 异步派发与调度的幂等/超时/重试三件（详见 ARCHITECTURE.md 对应节）。均默认向后兼容：幂等键 NULL 与既有调用零改变，重试默认关闭。

| 环境变量/配置 | 默认 | 说明 |
|---|---|---|
| `GEWU_TASK_EXEC_TIMEOUT_MS` | `600000` | 异步任务执行超时预算（毫秒）；`0`=关闭看门狗。超时任务标记 `failed('exec timeout')` + 审计 `agent.exec_timeout`；对执行线程尽力 interrupt **不强杀**；排队等待不计入执行时长 |
| `GEWU_SCHEDULE_RETRY_MAX` | `0`（关） | 调度触发失败额外重试次数；建议生产置 `1`。重试幂等键加 `:attempt-N` 后缀，重试次数经调度器日志留档 |
| `GEWU_SCHEDULE_RETRY_BACKOFF_MS` | `30000` | 重试指数退避基线毫秒（`×2^(attempt-1)`）；睡眠在调度器线程上执行，重试上限有界故阻塞有界 |

数据库：V12 迁移为 `task_runtime` 加 `idempotency_key VARCHAR(128)` + 唯一部分索引（`WHERE idempotency_key IS NOT NULL`），升级只跑增量 SQL（与 init.sql 双轨同步）。

### 日志路径与构建注意事项（V2.12.2）

> 背景：2026-11-13 某次带类落盘参数的运行把 CGLIB 代理类/AOT 产物写入 `target/classes`，被后续未 clean 的
> `mvn package` 原样携带进 jar，陈旧代理类导致运行期注入字段 NPE、检索静默降级（详见 FAQ Q11）。

| 环境变量/配置 | 默认 | 说明 |
|---|---|---|
| `GEWU_LOG_FILE` | `logs/gewu-web.log` | 日志落盘路径。相对路径按 JVM 工作目录解析：容器 WORKDIR=/app → `/app/logs`；仓库根 `java -jar` → `logs/`；模块内 `mvn test`/IDE → `gewu-web/logs/`。需统一落点时显式覆盖 |
| `GEWU_KNOWLEDGE_BM25_OR_FALLBACK` | `true` | BM25 路 AND 命中不足 topK 时以 OR 重查补足（AND 命中排前，按 chunkId 去重）；`false` 回到 V2.12.1 纯 AND 行为（V2.12.2 C2/R1） |
| `GEWU_EVALS_ANSWER_TEMPERATURE` | `0.0` | 评测生成温度（V2.13.0 R1：确定性优先，与对话链路 0.7 解耦；经 `_t` 后缀缓存键独立建模型实例，对话链路零影响） |
| `GEWU_EVALS_ABSOLUTE_FLOOR` | `0.7` | 回答门禁绝对水位：meanPointRecall 低于该值判失败（无基线时也生效，写基线模式同样判定）；`0`=关闭（V2.13.0 R1） |
| `GEWU_EVALS_JUDGE_ENABLED` | `true` | LLM-as-judge 双指标评审（faithfulness 忠实度 / relevance 答切题度，逐条额外一次 LLM 调用，temperature 0）；`false` 关闭，报告字段留空（V2.13.0 R3） |
| `GEWU_EVALS_JUDGE_MODEL` | 空（激活模型） | judge 独立模型 ID：置非空时评审与生成解耦，消除自我偏好偏差（如生成用火山、评审用 NewAPI 另一路）（收尾 #2） |
| `GEWU_EVALS_JUDGE_RECHECK_BELOW` | `0.8` | judge 低分复评阈值：低于该分自动复评 2 次取中位数，极差 >0.3 记「评审不稳定」告警；`0`=关闭（收尾 #4） |
| `GEWU_EVALS_ANSWER_RUNS` | `1` | 多跑方差：每条 case 生成 N 次报告透出 runRecalls 序列与 recallStdDev；>1 时 token 成本线性增加（收尾 #6） |
| `GEWU_KNOWLEDGE_BM25_OR_FALLBACK` | `true` | （同上表，已在 V2.12.2 节列出） |

打包纪律（详见 FAQ Q12）：模式 B 本地打包进镜像前**先 clean**（`mvn clean package` 或手动删 target），
防止 `target/classes` 中运行期残留物被携带进 jar。

### embedding 供应商配置（V2.13.0 R2，通用客户端）

> embedding 统一走通用 OpenAI 兼容客户端（`/v1/embeddings`），火山专用多模态客户端已移除。
> 任何暴露标准 embeddings 端点的供应商均可接入：硅基流动（`BAAI/bge-m3`，1024 维）、
> NewAPI 网关代理、OpenAI、智谱等。

| 项 | 说明 |
|---|---|
| 配置入口 | 网页「设置 → 模型配置」新增 providerType=`embedding` 行（baseUrl 到 `/v1` 层、modelName、API Key），保存即热生效 |
| 维度约束 | `document_chunk.embedding` 为 `vector(1024)`（对齐 bge-m3）；换模型维度不同时需 `ALTER TABLE ... TYPE vector(N)` + 清空 chunks 重灌 |
| 降级语义 | embedding 失败/不可用时文档降级 bm25-only 入库（status=2 但 errorMsg 记录降级原因），检索走 BM25 路 + RRF，不阻断业务；恢复后重索引补齐向量 |
| 部分索引 | HNSW 仅覆盖有向量的行（`WHERE embedding IS NOT NULL`），bm25-only 行不占索引空间 |

### 健康检查语义（V2.2.0）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `GEWU_HEALTH_REDIS_ENABLED` | `false` | Redis 是否参与整体健康判定 |

**为什么默认 false**：Redis 在本项目是**可选加速层**——不可达时业务自动降级走 DB/内存路径。
若让 Redis 参与整体 health，会让「缓存不可用 = 服务 DOWN」，容器编排将误杀健康实例。
如需监控 Redis，请用 Prometheus 指标（`/actuator/prometheus`）或单独探针。

### 容器探针建议

健康端点：`GET /actuator/health`（公开，返回 `{"status":"UP"}`；详情需 ADMIN）。

```yaml
# docker-compose 片段
healthcheck:
  test: ["CMD", "wget", "-qO-", "http://127.0.0.1:8081/actuator/health"]
  interval: 30s
  timeout: 5s
  retries: 3
  start_period: 60s
```

> 旧版本使用 `/api/chat/health` 亦可，但 `/actuator/health` 语义更完整（含 db / diskSpace / ping）。

### 可观测端点（V2.2.0）

| 端点 | 认证 | 用途 |
|---|---|---|
| `/actuator/health` | 公开 | 容器探针 |
| `/actuator/metrics` | ADMIN | Micrometer 指标（JSON） |
| `/actuator/prometheus` | ADMIN | Prometheus 抓取点 |

若接入 Prometheus，抓取配置示例：

```yaml
scrape_configs:
  - job_name: gewu
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["gewu-server:8081"]
    # 指标端点需 ADMIN，建议在网关层做鉴权或用只读服务账号
```

**traceId**：请求可带 `X-Trace-Id`，响应头回写；同日志格式已含 `%X{traceId}`，
排查时用该值即可串起一次请求的全部日志（含沙箱子进程）。
