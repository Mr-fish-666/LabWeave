# 参观预约取消与重约验收

## 当前数据库结构

本次变更针对 MySQL 8.4。两个唯一索引分别只约束 `CONFIRMED` 和 `WAITING`。生成列对其他状态返回 `NULL`，因此同一场次和用户可以保留多条已结束的历史记录。原有场次外键、候补队位唯一键以及 FIFO 索引继续用于原来的查询和校验。 [MySQL 生成列](https://dev.mysql.com/doc/refman/8.4/en/create-table-generated-columns.html) · [MySQL 索引](https://dev.mysql.com/doc/refman/8.4/en/create-index.html)

本版[完整结构 SQL](../database/schema.sql)已包含 `uk_visit_attendees_session_active_user` 与 `uk_visit_waitlist_session_active_user`，以及候补队位唯一键 `uk_visit_waitlist_position` 和 FIFO 索引 `idx_visit_waitlist_fifo`。新库直接导入完整结构。已完成迁移的库可用两张表的 `SHOW CREATE TABLE` 核对。

## 独立库集成测试

在独立 MySQL 8.4 实例的 `reservation_p1_test` 中导入完整结构，再执行 [seed.sql](../database/seed.sql) 初始化三个固定时段，并配置测试账号 `reservation_p1_app`。用本地运行配置设置 `RESERVATION_P1_TEST_PASSWORD` 和 `RESERVATION_P1_TEST_PORT`，端口默认 `33316`。测试拒绝使用正式库端口 `3306`。

```powershell
mvn "-Dtest=VisitCancellationMySqlIntegrationTest,P1MySqlIntegrationTest" test
```

测试通过 HTTP 调用真实服务，并用 SQL 核对结果。

| 场景 | 预期 |
|---|---|
| 正式预约、重复提交、取消、重复取消、重约 | 新预约返回 `201`，有效预约重复返回 `409`，取消返回 `204`。重约后同时保留 `CANCELLED` 和 `CONFIRMED` 记录 |
| 满员后候补、通过通用接口取消、重排 | `DELETE /visit-sessions/{sessionId}/attendees/me` 可取消 `WAITING`。原正式名额和其他候补保持原状态。重新候补排在队尾，有效候补重复返回 `409` |
| 专用候补取消接口 | 多条历史时只取消当前 `WAITING`。重复取消成功。最新队位已转正时返回 `409`，通过正式取消接口释放名额 |
| FIFO 与历史取消后的转正 | 正式预约取消后，正常候补按原队位依次转正。曾经正式取消的人仍可转正，候补历史标为 `PROMOTED` |
| 数据库防重 | 直接插入第二条有效正式预约或有效候补均因对应唯一键失败 |
| 原有 P1 集成流程 | 回归场次容量竞争、失去资格的候补跳过、正式取消触发后续递补，同时覆盖既有团队与资源流程 |

通用取消对开放场次中无有效预约的用户返回 `204`，便于客户端重试。通用取消和原候补接口均使用原有事务与场次锁。
