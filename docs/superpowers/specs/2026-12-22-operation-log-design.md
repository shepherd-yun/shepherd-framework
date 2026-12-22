# 审计操作日志设计

状态：已确认（2026-12-22）

## 目的

下游后台项目都要记录「谁、何时、做了什么、关键字段从什么改成什么」。采集逻辑各项目基本一样，由 Starter 提供；
表结构、保存、查询、保留期限各项目不同，由下游实现。

## 目标

- `@OperationLog` 标在方法上即可采集一条日志。
- 只记录显式列出的字段的新旧值，支持可读文案与掩码。
- 数据变更提交了，就一定有对应的成功日志；业务回滚了，就不会留下成功日志。
- 用了注解却没有落库实现时，启动即报错。

## 不做

- 建表脚本、Mapper、查询接口与页面。
- 自动记录请求参数（可能含敏感信息）。
- 一条日志包含多个业务对象。批量操作逐条调用带注解的方法，且必须经过 Spring 代理（自调用不生效）。
- 防直接改库。这类合规要求应使用数据库触发器或 binlog CDC。
- 记录进入方法之前就被拒绝的请求（参数校验失败、无权限）。

## 方案取舍

| 方案 | 结论 |
|---|---|
| 注解 + 业务代码显式提供快照 | **采用**。字段白名单、编译期检查、不反射 |
| MyBatis 拦截器自动记录 | 不采用。解析失败只打日志会漏记，每次更新多查一次；MyBatis-Plus 的 `DataChangeRecorderInnerInterceptor` 已标 `@Deprecated`（「问题太多,计划移除」） |
| 实体字段加注解 | 不采用。同一实体在不同操作里要记的字段不同，且依赖反射 |

## 公开类型（`shepherd-common`，包 `com.shepherdyun.boot.audit`）

只依赖 JDK 与 JSpecify，且由下游业务代码直接 import，符合 common 的两条准入规则。

- `@OperationLog(module, action, bizId = "")`：`bizId` 为 SpEL，可用方法参数与 `#result`。
- `OperationLogRecord`：module、action、bizId、operatorId、occurredAt、duration、success、errorMessage、
  clientIp、requestMethod、requestUri、traceId、changes。非 Web 调用时请求相关字段为 null。
- `OperationLogRecorder`：`void record(OperationLogRecord record)`，由下游实现。
- `FieldChange`：field、label、oldValue、newValue。
- `FieldDiff<T>`：`builder().field(name, label, getter[, formatter]).masked(name, label, getter).build()`；
  `snapshot(@Nullable T)` 立即取值，返回的快照用 `compareTo(@Nullable T)` 得到 `List<FieldChange>`。
  - 不提供直接比较两个对象的方法：同一对象原地修改后再比较永远无变化，而 MyBatis 一级缓存会让两次查询返回同一实例。
  - `BigDecimal` 用 `compareTo` 判等（`1.0` 与 `1.00` 视为未变），其余用 `Objects.equals`。
  - 掩码字段只表明改过，非 null 值一律输出 `***`。
- `OperationLogContext.changes(List<FieldChange>)`：把变更交给当前日志，可多次调用、累加。
  没有正在采集的日志时忽略，保证单测与定时任务可以直接调用业务方法。
  基于 ThreadLocal 栈，嵌套的带注解方法各记各的；不跨线程。

## 写入时机

| 情况 | 处理 |
|---|---|
| 成功，且处于可写事务中 | 在该事务内写入；写入失败则异常上抛，业务一并回滚 |
| 成功，但无事务或为只读事务 | 方法结束后独立写入；写入失败打 error，不影响业务 |
| 业务抛异常、提交失败、日志写入失败导致回滚 | 回滚后用 `REQUIRES_NEW` 写一条失败日志；再失败打 error。始终抛出原异常 |

需要两层切面：外层在事务拦截器之外，负责建立上下文、计时、记录失败；内层在事务拦截器之内，负责同事务写入成功日志。
内层依赖「同为最低优先级时，事务 advisor 排在 `@Aspect` 之前」这一顺序，已用 Boot 4.2 实测成立（CGLIB 与 JDK 代理），仍须用真实事务代理的测试钉死。
下游自定义事务 advisor 顺序导致内层看不到事务时，退化为外层独立写入，不会漏记。

不做异步：进程崩溃会丢日志，出现改了数据却查不到操作人。下游要走 MQ 可在自己的 recorder 里实现并自担丢失风险。

## 其他行为

- 操作人在进入时取自 `AuditorProvider`；为空则结束时再取一次（登录接口进入时还没有登录态）。
- 失败原因：`BizException` 记其 message；其他异常只记类名，避免 SQL 等内部信息入库，细节凭 traceId 查日志。
- `bizId` 运行期求值失败：打 warn，bizId 记 null，不影响业务。

## 装配与缺依赖处置

- 新增 `ShepherdOperationLogAutoConfiguration`，并入 `starter-web`；非 Web 环境只要有 AOP 也装配。
- 启动时扫描 Bean：有方法标了 `@OperationLog` 但没有 `OperationLogRecorder` → 抛 `IllegalStateException`，
  列出方法与出路。没用注解的项目不受影响，因此不能用「兜底 Bean 直接抛异常」的写法。
- 同一次扫描校验 `bizId` 的 SpEL 语法。
- 没有事务管理器时直接写入。classpath 缺 AOP 或 spring-tx 时静默不装配，README 写明前提（starter-web 两者都带）。
- `@RateLimit` / `@RepeatSubmit` 的切面显式排到操作日志与事务之前：被拒绝的请求不产生日志，否则刷接口会变成刷库。
- `shepherd.operation-log.enabled=false` 整体关闭（默认 true）。

## 由实现者决定

内部类划分、报错文案、测试组织。README 需补：用法、配置项、recorder 与建表示例、已知取舍；CLAUDE.md 的自动配置表同步。
