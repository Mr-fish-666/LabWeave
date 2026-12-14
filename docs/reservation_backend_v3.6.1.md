# Reservation Backend V3.6.1 团队成员时段冲突修复

## 业务规则

同一个用户在同一预约日期和固定时段最多拥有一个有效团队成员身份。仪器 ID 不参与判断。不同日期或不同时段可分别加入团队。

| 对象 | 占用用户时段 | 不占用用户时段 |
| --- | --- | --- |
| 成员状态 | `ACTIVE`、`PENDING_REVIEW` | `LEFT` |
| 团队状态 | `FORMING`、`CONFIRMED` | `LOST`、`CANCELLED`、`EXPIRED`、`COMPLETED` |

只有成员和团队同时满足占用条件，成员身份才占用该用户的时段。已有 `ACTIVE` 成员重复加入当前团队仍返回原结果。普通加入不能恢复 `PENDING_REVIEW`。权限撤销使成员进入待审核，时段仍被占用。管理员移除待审核成员或成员主动退出时，`LEFT` 释放时段。恢复实验权限只恢复权限。

## 实现与并发

创建团队先共享锁定创建者的 `EXPERIMENT` 权限，再锁定日期时段，在写入团队及首位成员前校验。加入、重新加入和管理员恢复先按原顺序取得权限共享锁、日期时段锁和团队行锁。校验只针对实际新增或恢复身份，查询排除目标团队。若存在其他有效成员身份，抛出 `ReservationConflict`，不写入成员、人数和操作日志。原有仪器占用竞争及 `LOST` 状态处理延续。

查询通过 `team_members` 联接 `team_bookings`，使用 `READ COMMITTED` 普通读。已有 `reservation_slot_locks` 行以日期和时段为联合主键。两个连接即使同时持有权限共享锁，同一日期时段的成员写入也会串行。后拿到时段锁的事务查询时，可看到先提交的身份，因此也能拒绝不同仪器上的重复加入。

退出继续按日期时段锁和团队行锁修改成员。撤销继续对权限行加排他锁，再按已有顺序锁相关日期时段并更新成员。新的查询不获取其他团队或成员行锁，也不改变原有加锁顺序。现有锁与索引已经覆盖这一写入路径，完整结构继续由 [database/schema.sql](../database/schema.sql) 定义，本次无需数据库迁移或回填。新建空库先导入 [schema.sql](../database/schema.sql)，再执行 [seed.sql](../database/seed.sql) 初始化三个固定时段。连接账号与首个管理员的准备步骤见 [README](../README.md#初始化数据库)。

## 历史重复记录只读核对

以下查询为每个涉及的团队返回一行，列出用户 ID、日期、时段、团队 ID。

```sql
WITH effective_members AS (
    SELECT m.user_id, b.reservation_date, b.time_slot, b.id AS team_id
    FROM team_members m
    JOIN team_bookings b ON b.id = m.team_booking_id
    WHERE m.member_status IN ('ACTIVE', 'PENDING_REVIEW')
      AND b.booking_status IN ('FORMING', 'CONFIRMED')
), duplicates AS (
    SELECT user_id, reservation_date, time_slot
    FROM effective_members
    GROUP BY user_id, reservation_date, time_slot
    HAVING COUNT(DISTINCT team_id) > 1
)
SELECT e.user_id, e.reservation_date, e.time_slot, e.team_id
FROM effective_members e
JOIN duplicates d USING (user_id, reservation_date, time_slot)
ORDER BY e.user_id, e.reservation_date, e.time_slot, e.team_id;
```

2026-12-14 在本机 MySQL 8.4.13 的 `reservation` 用只读事务执行。重复用户日期时段组合 **0 组**，涉及成员身份 **0 条**。历史数据未修改。若其他库查出重复，保留查询结果供人工确认。

## 回归验收

JDK 21、隔离 MySQL 8.4.13 和隔离 Memurai（Redis 8.2.13 兼容服务）上执行完整 `mvn test`，**61 项通过，0 失败、0 错误、0 跳过**。

新增 9 项集成测试，覆盖创建和加入冲突、不同日期时段、同团队重复加入、退出后换队和重新加入、终态释放、待审核成员占用、管理员移除与恢复，以及两个 MySQL 连接同时加入不同团队。已调整团队生命周期、设施分配和 P1 测试的同日同时段成员安排。原日期时段锁测试中的跨日期或跨时段场景合法，继续通过。
