# 自习室座位预约系统

一个单体分层的座位预约后端：座位 / 预约 / 候补 / 用户 四条业务线，14 个 REST 接口（含自然语言查座位），8 个自动化测试。

核心要解决的问题是**并发下的正确性**：同一座位同一时段绝不能被两个人同时占到；未签到的预约要自动释放并让给排队的人。

---

## 技术栈

| 组件 | 版本 | 用途 |
|---|---|---|
| JDK | 17+ | 运行环境（开发用 23，编译目标 17）|
| Spring Boot | 3.4.1 | Web / 拦截器 / 定时任务 |
| MyBatis-Plus | 3.5.9 | 数据访问 |
| MySQL | 8.0+ | 主数据存储，唯一索引承担并发控制 |
| Redis | 5.0+ | refresh token 白名单、延迟队列（ZSet）|
| JJWT | 0.12.6 | 双 token 签发与校验 |
| Maven | 3.9+ | 构建 |
| JUnit 5 / Testcontainers | — | 自动化测试（真实 MySQL / Redis 容器）|

---

## 快速开始

### 前置条件

- MySQL 8 已启动，且知道 root 密码
- Redis 已启动（默认 `127.0.0.1:6379`，无密码）
- JDK 17+、Maven 3.9+

> `mvn` 不在 PATH 里怎么办：可以直接用 IDE 运行 `StudyRoomApplication`（推荐新手），或把 Maven 的 `bin` 目录加入 PATH，再用完整路径调用 `mvn`。

### Docker 一键启动（推荐演示）

不想在本机装 MySQL / Redis，直接：

```bash
docker compose up --build
```

- 应用：http://127.0.0.1:8080
- MySQL：`13306`，Redis：`16379`（避开本机默认端口）
- 首次启动自动执行 `sql/schema.sql` 建表；数据在 `mysql-data` 卷里，`docker compose down -v` 可重置
- 构建阶段使用阿里云 Maven 镜像，并通过 BuildKit 缓存 `/root/.m2`，改源码不会重复下载依赖
- 默认关闭 LLM；需要时 `cp .env.example .env` 并填入 `LLM_API_KEY`，再重启

> 不用 Docker 的本机开发方式继续看下面的三步启动。

### 三步启动

```bash
# 1. 建库建表（注意：会 DROP 已有表，仅用于开发环境）
mysql -uroot -p < sql/schema.sql

# 2. 启动服务（数据库密码通过环境变量传入）
export MYSQL_PASSWORD='你的 MySQL 密码'
mvn spring-boot:run

# 3. 确认启动成功（另开一个终端）
curl -i "http://127.0.0.1:8080/api/seats?date=2026-12-10&slotCode=MORNING"
```

第 3 步返回 `HTTP/1.1 401` 且 Body 为 `{"code":40100,...}` 就是**成功**：服务活着，拦截器在正常工作，只是没带 token。

启动成功的日志标志：

```
Tomcat started on port 8080 (http) with context path '/'
Started StudyRoomApplication in X.XXX seconds
```

首次启动会自动插入 12 个座位（A101 / A102 各 6 个）和 6 个测试账号；表里已有数据时自动跳过。

### 已有数据库的升级

**不要为了加字段去重跑 `schema.sql`，它会 DROP 表。** 已有数据时执行增量脚本：

```bash
mysql -uroot -p --default-character-set=utf8mb4 < sql/migration/V1__add_cancel_time.sql
mysql -uroot -p --default-character-set=utf8mb4 < sql/migration/V2__waitlist_active_flag.sql
```

两个脚本都是幂等的，重复执行不会报错。V2 会把同一用户同一时段的多条历史排队收敛为最早一条。

### 配置项

| 配置 | 环境变量 | 默认值 | 说明 |
|---|---|---|---|
| 数据库用户 | `MYSQL_USER` | `root` | |
| 数据库密码 | `MYSQL_PASSWORD` | 见 `application.yml` | 生产必须用环境变量覆盖 |
| JWT 密钥 | `JWT_SECRET` | 见 `application.yml` | 生产必须用环境变量覆盖 |
| 初始账号密码 | — | 见 `application.yml` 的 `app.init.default-password` | 仅开发环境使用 |
| LLM 开关 | `LLM_ENABLED` | `false` | 关闭时自然语言查座位走本地关键词解析 |
| LLM 地址 | `LLM_BASE_URL` | `https://api.openai.com` | OpenAI 兼容的 `/v1/chat/completions` |
| LLM 密钥 | `LLM_API_KEY` | 空 | 生产必须用环境变量注入 |
| LLM 模型 | `LLM_MODEL` | `gpt-4o-mini` | |

初始账号：`demo`、`user1` ~ `user5`，密码取 `app.init.default-password` 的值。

---

## 接口清单

| 方法 | 路径 | 需登录 | 说明 |
|---|---|---|---|
| POST | `/api/auth/register` | 否 | 注册 |
| POST | `/api/auth/login` | 否 | 登录，返回 access + refresh 双 token |
| POST | `/api/auth/refresh` | 否 | 静默续签，返回全新一对 token |
| POST | `/api/auth/logout` | 否 | 登出，吊销 refresh token |
| GET | `/api/auth/me` | 是 | 当前登录用户 |
| GET | `/api/seats?date=&slotCode=` | 是 | 座位图（含该时段占用状态）|
| POST | `/api/seats/nl-search` | 是 | 自然语言查空位，模型不可用时自动降级 |
| POST | `/api/reservations` | 是 | 预约座位，冲突返回 `40901` |
| PUT | `/api/reservations/{id}/cancel` | 是 | 取消预约，受时间窗与月度配额约束，见下方说明 |
| PUT | `/api/reservations/{id}/checkin` | 是 | 签到 |
| GET | `/api/reservations/my` | 是 | 我的预约 |
| POST | `/api/waitlist` | 是 | 加入候补队列 |
| DELETE | `/api/waitlist/{id}` | 是 | 退出候补 |
| GET | `/api/waitlist/my` | 是 | 我的候补 |

时段编码固定三种：`MORNING` 08:00-12:00、`AFTERNOON` 13:00-17:00、`EVENING` 18:00-22:00。

鉴权方式：请求头 `Authorization: Bearer <accessToken>`。

**取消预约的约束**（配置项见 `app.booking.*`）：

| 规则 | 错误码 | 说明 |
|---|---|---|
| 距开课不足 15 分钟 | `40907` | 仅约束「未签到」的预约；已签到的可正常取消 |
| 自然月内已取消满 3 次 | `40906` | 按取消动作发生的月份统计，时区 `Asia/Shanghai`；超时释放（status=3）不计入 |

被拒时预约状态不变，不会出现“报错了但座位已释放”的情况。

### 自然语言查座位

```bash
curl -s -X POST http://127.0.0.1:8080/api/seats/nl-search \
  -H 'Authorization: Bearer <accessToken>' \
  -H 'Content-Type: application/json' \
  -d '{"query":"帮我找明天下午有电源的空位"}'
```

返回 `filter`（解析出的日期 / 时段 / 电源 / 房间）、`source`（`llm` 或 `fallback`）和仅含可用座位的 `seats`。未配置 `LLM_API_KEY`、模型超时或输出非法时，自动降级到本地关键词解析，接口不会失败。模型只做条件翻译，不接触数据库，库存仍由唯一索引决定。

### 调一次看看

```bash
# 登录，拿 access token
curl -s -X POST http://127.0.0.1:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"user1","password":"<初始密码>"}'

# 预约 5 号座位某天上午场（<accessToken> 换成上一步返回的值）
curl -s -X POST http://127.0.0.1:8080/api/reservations \
  -H 'Authorization: Bearer <accessToken>' \
  -H 'Content-Type: application/json' \
  -d '{"seatId":5,"reserveDate":"2026-12-10","slotCode":"MORNING"}'
```

---

## 验证

```bash
bash scripts/smoke-test.sh
```

覆盖 9 组场景、38 项断言：登录与续签、并发占座、候补递补、超时释放、取消时间窗与月度配额、候补唯一键、登录防爆破、候补超时。

脚本会自己做三件事，**不需要人工准备任何数据**：

1. **环境自检**：服务 / MySQL / Redis 任一不可用，直接说明缺什么并退出（不会刷一屏 curl 报错）。
2. **重置测试数据**：清空 `reservation` / `waitlist`，删除延迟队列键，并清理 `auth:login:*` 登录失败计数。**不清 `user` / `seat`**——它们由 `DataInitializer` 在空库时写入，服务不重启不会重建，清掉会导致后续全部 401。
3. **跑用例并汇总**：连续执行多次结果一致。

> 覆盖的路径可用环境变量调整（换机器时不用改脚本源码）：
> `MYSQL_CLI`、`REDIS_CLI`、`MYSQL_PASSWORD`、`DB_NAME`、`BASE`。

### 自动化测试

```bash
mvn test
```

共 8 个用例：1 个并发抢座集成测试（3 轮 × 6 线程，每轮断言 1 成功 / 5 个 `40901`）+ 7 个自然语言解析单元测试。

集成测试默认用 Testcontainers 启动真实 MySQL 8 / Redis 7。**本机没有 Docker 时，集成测试自动跳过、构建仍然成功**（7 个单元测试照常执行），不会因为容器起不来把整个 `mvn package` 判成失败。

若 Docker 版本过新导致 Testcontainers 无法识别，可手动启动容器后用 `IT_EXTERNAL=true` 运行：

```bash
docker run -d --name srb-mysql-it -e MYSQL_ROOT_PASSWORD=study \
  -e MYSQL_DATABASE=study_room -e "MYSQL_ROOT_HOST=%" -p 13306:3306 mysql:8.0
docker run -d --name srb-redis-it -p 16379:6379 redis:7-alpine

export IT_EXTERNAL=true
mvn test
```

### 持续集成

`.github/workflows/ci.yml` 在每次 push / PR 时执行 `mvn verify`：MySQL 8 与 Redis 7 作为 service 容器，设置 `IT_EXTERNAL=true` 复用同一套 8 个测试，不依赖 Testcontainers 的 Docker 兼容性。

---

## 目录结构

```
study-room-booking/
├── docker-compose.yml          MySQL + Redis + 应用一键启动
├── Dockerfile                  多阶段构建（Maven 构建 + JRE 运行）
├── .github/workflows/ci.yml    GitHub Actions：mvn verify
├── sql/schema.sql              四张表 + 索引（并发控制的核心在这里）
├── sql/migration/              增量 DDL，已建好的库升级时执行这里，不要重跑 schema.sql
├── scripts/smoke-test.sh       端到端冒烟测试
├── src/test/                   自动化测试（并发集成 + 自然语言单元测试）
└── src/main/java/com/example/studyroom/
    ├── controller/             REST 入口，只做参数校验与转交
    ├── service/                业务逻辑、事务边界
    ├── mapper/                 SQL（状态流转全部用 CAS UPDATE）
    ├── llm/                    自然语言解析与降级
    ├── entity/ vo/ dto/        数据模型
    ├── security/               JWT 签发校验、拦截器、当前用户上下文
    ├── job/                    超时释放的定时扫描
    ├── listener/               座位释放事件的递补监听
    ├── config/                 Web / MyBatis-Plus / 初始化数据
    └── common/                 统一返回体、错误码、全局异常处理
```

---

## 设计要点

- **并发占座不靠应用层判断**：`(seat_id, reserve_date, slot_code, active_flag)` 唯一索引兜底，直接 INSERT，捕获 `DuplicateKeyException` 转 `40901`。取消/过期时把 `active_flag` 置 `NULL`，历史记录得以共存，座位可再次被预约。
- **同一用户同时段只能占一个座位**：`(user_id, reserve_date, slot_code, active_flag)` 唯一索引，同样靠冲突判定。
- **未签到自动释放**：Redis ZSet 延迟队列（member = 预约 id，score = 到期时间戳），1 秒轮询，用 `ZREM` 抢占消费保证多实例安全；另设 60 秒 DB 兜底扫描防漏。
- **候补递补**：座位释放事件在事务提交后触发，按候补创建时间取队首，在单事务内完成"标记已递补 + 插入新预约"，单条失败只回滚自身。
- **双 token**：access 30 分钟、refresh 7 天且 jti 落 Redis 白名单，兼顾无状态与可吊销；续签带 30 秒宽限期，避免多标签页并发刷新互相踢下线。
- **取消限制**：取消事务第一条 SQL 锁用户行，串行化同一用户的请求；开课前 15 分钟时间窗与自然月 3 次配额都在锁后校验，配额从 `reservation` 明细派生，不单独存计数。
- **登录防爆破**：Redis 滑动窗口按用户名计数，5 次失败锁 15 分钟；锁定期内不再累加，防止恶意续锁；Redis 异常时 fail-open，只记 ERROR。
- **自然语言查座位**：LLM 只输出结构化筛选条件，服务端校验日期、时段与未来性；2 秒超时、非法输出重试一次后降级到本地关键词解析，模型没有写库权限。

---

## 已知限制

1. **`sql/schema.sql` 会 DROP 表**，只适用于开发环境，不要对生产库执行。
2. **冒烟脚本会把 `reservation` / `waitlist` 清空**：它面向开发库设计，别指向有真实数据的库。
3. **兜底扫描是单机 `@Scheduled`**：多实例部署会重复扫描，建议引入 ShedLock；延迟队列主链路已用 `ZREM` 抢占，本身是安全的。
4. **延迟释放精度为 1 秒**（轮询间隔），业务上签到截止按分钟级容忍，不承诺毫秒级。
5. **自然语言查座位还没有按用户限流和解析缓存**，模型调用有成本；下一步复用登录防爆破的 Redis 计数做 10 次/分钟，并缓存高频 query 的解析结果。
