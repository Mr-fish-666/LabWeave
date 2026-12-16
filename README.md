# Reservation Backend

Reservation Backend 是面向光学实验室的 Java 后端项目，提供团队仪器预约、可选设施分配，以及个人参观预约。当前发布基线为 **V3.6.1**。项目仅提供后端 HTTP API，目前没有前端。

## 技术栈

| 组件 | 版本 |
| --- | --- |
| Java | JDK 21，验收使用 21.0.13 |
| Spring Boot / Spring Security | 4.1.3 / 7.1.3 |
| MyBatis | Starter 4.1.0 / MyBatis 3.5.19 |
| MySQL / Connector/J | MySQL 8.4，验收使用 8.4.13 / Connector/J 26.10.0 |
| Redis 客户端 | Spring Data Redis 4.1.3 / Lettuce 7.5.2.RELEASE |
| Redis 验收服务 | Memurai 8.2.3，兼容 Redis 8.2.13 |
| 构建与测试 | Maven 3.9.16 / JUnit Jupiter 6.0.3 |

## 核心功能

- **团队仪器预约**：成员创建团队、加入、退出或重新加入。创建者自动成为首位成员。默认日期窗口为数据库当天至第 7 天（含边界）。默认加入截止时间为目标时段开始前 1 小时（`PT1H`），创建和加入须在截止前完成。仪器竞争要求团队人数与仪器容量快照相等，且达到该容量的成员均为 `ACTIVE`。`PENDING_REVIEW` 占用团队人数和用户时段，竞争只计算 `ACTIVE`。
- **可选设施自动分配**：组队时按类别和数量申请。团队取得仪器后，按申请 ID 和设施 ID 处理；数量不足时记录部分满足或不可用。设施释放保留历史，已处理申请不自动补齐。
- **个人参观预约**：管理员创建场次，登录用户为本人报名。场次满员时加入 FIFO 候补队列。释放正式名额后按序递补，支持取消、重约及历史保留。
- **权限与维护**：管理员授予或撤销实验、参观权限，处理待审核成员，管理仪器和设施维护及实验室关闭。维护与关闭按现有规则取消相关实验团队或释放资源。

## 项目结构

| 目录 | 职责 |
| --- | --- |
| `controller`、`dto` | HTTP 接口、参数校验、请求与响应 |
| `service`、`domain` | 业务流程、事务边界、预约状态和日期时段模型 |
| `mapper`、`resources/mapper` | MyBatis SQL、数据库状态读写与聚合 |
| `security`、`config` | Spring Security、Session、CSRF 和 Redis 缓存配置 |
| `database`、`docs` | 完整数据库结构、固定数据与技术文档 |

Java 源码位于 `src/main/java/com/example/reservation`，集成测试位于 `src/test`。

## 数据库与并发

MySQL 8.4 使用 InnoDB，完整结构包含 25 张表。账号、凭据、权限和角色分别存储。团队、成员、设施申请及分配表保留业务历史，仪器与设施当前占用有独立表。参观记录包含场次、报名、正式参加和候补。

- **日期时段锁**：`reservation_slot_locks` 以 `(reservation_date, time_slot)` 为联合主键，事务内按条件创建锁行并获取排他锁。同一日期时段的竞争写入依次执行。团队和参观操作继续使用相应业务行锁。
- **仪器竞争**：同仪器、日期和时段由 `uk_instrument_slot` 保证唯一占用。赢家确认和其他组队团队转为 `LOST` 处于同一事务。设施实际占用由 `uk_facility_slot` 约束。
- **团队成员冲突**：`ACTIVE`、`PENDING_REVIEW` 成员在 `FORMING`、`CONFIRMED` 团队内占用时段。创建、加入、重新加入及管理员恢复在日期时段锁内校验有效身份。退出为 `LEFT`，或团队进入终态后，原身份不再占用时段。
- **参观防重与递补**：生成列唯一索引限制同场次的有效正式报名和有效候补。候补按 `queue_position` 从队首处理，跳过失去资格的用户。权限撤销、未来场次有效记录清理与递补在同一事务提交。

## 认证与授权

Spring Security 使用服务端 Session 和 BCrypt。注册默认授予业务权限 `VISIT`。实验预约需要 `EXPERIMENT`，`/admin/**` 需要管理员角色，服务层也会复核相关业务权限。

调用 API 时先请求 `GET /auth/csrf`。客户端保存 Session Cookie，并用响应中的 `headerName` 和 `token` 提交 `POST /users`、`POST /auth/login` 或其他写请求。登录后重新获取 CSRF Token。参观报名使用当前登录身份，请求体留空或传 `{}`。

## Redis 查询缓存

`GET /visit-sessions` 和 `GET /visit-sessions/{sessionId}` 对登录用户返回共享统计。Spring Cache 通过 Lettuce 读写 Redis，仅缓存列表和详情的 JSON 响应 DTO，TTL 为 20 秒。

Cache Aside 在命中时返回缓存，未命中时查询 MySQL 后回填。影响统计的写入提交后，通过 `AFTER_COMMIT` 清理列表和详情缓存。Redis 读取失败时回退 MySQL，写入失败时仍返回查询结果，删除失败会记录警告。预约写入、资格、容量、防重与 FIFO 始终由 MySQL 判断。

## 初始化数据库

使用 MySQL 8.4 和具备初始化权限的账号，在项目根目录启动 MySQL 客户端，确保连接字符集为 UTF-8。

```bash
mysql --default-character-set=utf8mb4 -u root -p
```

在 MySQL 客户端中创建空库，先导入结构，再执行固定数据脚本一次。

```sql
CREATE DATABASE reservation CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE reservation;
SOURCE database/schema.sql
SOURCE database/seed.sql
```

[完整结构](database/schema.sql)包含所有表和约束。[固定数据](database/seed.sql)仅写入上午、下午和晚间三个时段。新库无需执行历史迁移。初始化脚本不会创建应用账号、管理员或资源样例。

为应用配置具有目标库读写权限的 MySQL 账号。以下示例沿用项目默认用户名及本机地址，数据库生成的口令应妥善保存。

```sql
CREATE USER 'reservation_app'@'127.0.0.1' IDENTIFIED BY RANDOM PASSWORD;
GRANT SELECT, INSERT, UPDATE, DELETE ON reservation.* TO 'reservation_app'@'127.0.0.1';
```

### 初始化首个管理员

先启动应用并按下文的 HTTP 验证步骤注册预定的管理员账号。记录注册响应中该用户的 ID，由可信 DBA 在目标库核对 ID 和用户名，再插入有效角色。把下面的示例 ID 替换为本次实际注册返回的 ID。

```sql
SELECT id, username FROM users WHERE id = 123;
INSERT INTO user_roles (user_id, role_code, role_status)
VALUES (123, 'ADMIN', 'ACTIVE');
```

`(user_id, role_code)` 是唯一键。如果角色已有记录，先核对状态及授权历史。完成授权后让该用户重新登录，以刷新 Session 中的管理员角色，并按下文验证管理接口。

体验团队预约前，还需配置有效仪器类别及仪器，并由管理员给测试用户授予 `EXPERIMENT`。体验可选设施分配时，再配置适用于该仪器的设施类别及设施。

## 配置与启动

| 环境变量 | 用途 |
| --- | --- |
| `DB_PASSWORD` | 本机默认 MySQL 应用账号口令，启动前设置 |
| `SPRING_DATASOURCE_URL` / `SPRING_DATASOURCE_USERNAME` / `SPRING_DATASOURCE_PASSWORD` | 可覆盖默认 JDBC 地址、用户名和口令，默认地址为 `127.0.0.1:3306/reservation` |
| `SPRING_DATA_REDIS_HOST` / `SPRING_DATA_REDIS_PORT` | 默认 `localhost:6379` |
| `SPRING_DATA_REDIS_USERNAME` / `SPRING_DATA_REDIS_PASSWORD` | Redis 启用认证时配置 |
| `SESSION_COOKIE_SECURE` | 默认 `false`，在 HTTPS 环境配置为 `true` |

安装 JDK 21 和 Maven 后，在项目根目录启动。项目使用本机 `mvn` 命令。以下示例使用 PowerShell 7，先编译打包再启动。

```powershell
$env:DB_PASSWORD = Read-Host 'MySQL application password' -MaskInput
mvn -DskipTests package
mvn spring-boot:run
```

服务默认监听 `8080`。Redis 不可用时，参观查询仍可回退至 MySQL。

### HTTP 启动验证

用能保存 Cookie 的 HTTP 客户端访问 `http://localhost:8080`，沿用同一客户端的 Session。

1. 请求 `GET /auth/csrf`，保存 Cookie，记录响应中的 `headerName` 和 `token`。
2. 以 `application/json` 调用 `POST /users`，请求体包含自选的 `username` 和 `password`（至少 8 个字符，UTF-8 编码后最多 72 字节），添加步骤 1 返回的 CSRF Header。预期返回 `201` 和用户 ID。
3. 用该用户名和口令发送 `POST /auth/login`，携带 Session Cookie 和当前 CSRF Header。保存登录返回的新 Cookie。调用 `GET /auth/me` 核对用户 ID，随后重新获取 CSRF Token 供后续写请求使用。
4. 首次设置管理员时，按上文由 DBA 授权。该用户重新登录并获取新 CSRF Token 后，`GET /auth/me` 的 `roles` 应包含 `ADMIN`。在验证环境可用 `POST /admin/visit-sessions` 创建一个未来场次，请求体含 `visitDate`（数据库当前时间之后的日期）、`timeSlot`（如 `MORNING`）和正数 `maxVisitors`，预期返回 `201`。

## 运行测试

只运行无外部依赖的单元测试时，执行 `mvn "-Dtest=TimeSlotTest" test`。启用 MySQL 集成测试时，使用独立实例和可丢弃的 `reservation_p1_test` 空库，依次导入相同的结构与固定数据，为 `reservation_p1_app` 配置该库的查询、插入、更新和删除权限。测试会写入夹具，部分记录会保留。测试端口默认 `33316`，集成测试拒绝使用 `3306`。

完整回归另需本机独立 Redis 实例和非默认端口（测试拒绝 `6379`）。该实例须能通过本机端口直接连接，并支持逻辑库 `14`、`15`。两处配置用途如下。

- `RESERVATION_TEST_REDIS_URL` 供一般测试上下文使用，示例指向逻辑库 `14`。
- `VisitSessionCacheIntegrationTest` 从 `RESERVATION_REDIS_TEST_PORT` 取端口，固定使用逻辑库 `15`。它会清理参观缓存区域；故障用例还需要 `ACL SETUSER` 与 `ACL DELUSER` 权限，以创建和删除临时测试用户。

下例端口应与实际独立服务一致。

```powershell
$env:RESERVATION_P1_TEST_PORT = '33316'
$env:RESERVATION_P1_TEST_PASSWORD = Read-Host 'MySQL test password' -MaskInput
$env:RESERVATION_REDIS_TEST_PORT = '36379'
$env:RESERVATION_TEST_REDIS_URL = 'redis://127.0.0.1:36379/14'
mvn test
```

V3.6.1 最近一次完整回归在独立 MySQL 8.4.13 和兼容 Redis 8.2.13 的服务上通过 61 项，0 失败、0 错误、0 跳过。未配置集成测试环境变量时，对应测试会跳过。

## 技术文档

- [V3.6.1 正式技术设计（Word）](docs/reservation_backend_v3.6.1_technical_design.docx)
- [V3.6.1 变更记录与历史核对 SQL](docs/reservation_backend_v3.6.1.md)
- [参观预约取消与重约验收记录](docs/visit-active-registration-validation.md)

## License

本项目采用 [MIT License](LICENSE)。Copyright (c) 2026 Mr-fish-666。
