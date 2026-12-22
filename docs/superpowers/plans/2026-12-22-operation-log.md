# 审计操作日志 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 提供 `@OperationLog` 注解采集操作日志，支持指定字段的新旧值，由下游实现 `OperationLogRecorder` 落库。

**Architecture:** 契约类型与 diff 工具放 `shepherd-common`（只依赖 JDK/JSpecify）。`shepherd-spring-boot-autoconfigure` 里用两层切面：外层在事务之外，建上下文、记失败；内层在事务之内，同事务写成功日志。启动时扫描注解，缺 recorder 即失败。

**Tech Stack:** Java 21、Spring Boot 4.2 / Framework 7.1、AspectJ 注解切面、JUnit 5 + AssertJ + Mockito。

**Spec:** `docs/superpowers/specs/2026-12-22-operation-log-design.md`

## Global Constraints

- 不新增 starter、不新增第三方依赖，不改版本号；pom 中的 `optional=true` 一律保留。
- 契约类型包名 `com.shepherdyun.boot.audit`（common）；实现包名 `com.shepherdyun.boot.operationlog`（autoconfigure）。
- 不建 `package-info.java`，只在可空处标 `@Nullable`（JSpecify）。
- 每个 Bean 挂 `@ConditionalOnMissingBean`；自动配置必须注册进 `AutoConfiguration.imports`。
- 测试方法名用 snake_case 描述行为；装配测试用 `ApplicationContextRunner`；不起容器。javadoc 用中文解释「为什么」。
- 验收：`mvn -P home test` 全绿。

## Review Focus

- 被 `@RateLimit` / `@RepeatSubmit` 拒绝的请求：不产生日志，否则刷接口会变成刷库（Task 3）。
- 带注解的方法嵌套调用：变更各归各的日志，不串（Task 1、2）。
- 方法抛异常后线程被复用：下一次调用不带上一次的变更（Task 2）。
- recorder 注入了 Mapper 或自身带 `@Transactional`：不能因切面过早初始化而失去代理（Task 3）。
- 业务调用 `setRollbackOnly()` 后正常返回：不残留成功日志（Task 2）。

## File Structure

| 文件 | 职责 |
|---|---|
| common `audit/OperationLog.java` | 注解 |
| common `audit/OperationLogRecord.java`、`FieldChange.java` | 数据 record |
| common `audit/OperationLogRecorder.java` | 落库 SPI |
| common `audit/FieldDiff.java` | 字段白名单、快照、比较 |
| common `audit/OperationLogContext.java` | ThreadLocal 栈，收集变更 |
| autoconfigure `operationlog/OperationLogSupport.java` | 单次调用的状态、组装 record、两种写入方式 |
| autoconfigure `operationlog/OperationLogExpressions.java` | `bizId` 的解析与求值 |
| autoconfigure `operationlog/OperationLogOuterAspect.java`、`OperationLogInnerAspect.java` | 两层切面 |
| autoconfigure `operationlog/OperationLogStartupValidator.java` | 启动检查 |
| autoconfigure `operationlog/ShepherdOperationLogProperties.java` | 配置项 |
| autoconfigure `autoconfigure/ShepherdOperationLogAutoConfiguration.java` | 装配 |

---

### Task 1: 契约类型与字段比较（shepherd-common）

**Files:**
- Create: 上表中 6 个 common 文件
- Test: `shepherd-common/src/test/java/com/shepherdyun/boot/audit/FieldDiffTest.java`、`OperationLogContextTest.java`

**Interfaces — Produces:**

```java
@Target(METHOD) @Retention(RUNTIME) @Documented
public @interface OperationLog { String module(); String action(); String bizId() default ""; }

public record FieldChange(String field, String label, @Nullable String oldValue, @Nullable String newValue) {}

public record OperationLogRecord(String module, String action, @Nullable String bizId,
        @Nullable Long operatorId, Instant occurredAt, Duration duration,
        boolean success, @Nullable String errorMessage,
        @Nullable String clientIp, @Nullable String requestMethod, @Nullable String requestUri,
        @Nullable String traceId, List<FieldChange> changes) {}   // 紧凑构造器里 List.copyOf(changes)

@FunctionalInterface
public interface OperationLogRecorder { void record(OperationLogRecord record); }

public final class FieldDiff<T> {
    public static <T> Builder<T> builder();
    public Snapshot<T> snapshot(@Nullable T source);
    public static final class Builder<T> {
        public Builder<T> field(String name, String label, Function<? super T, ?> getter);
        public <V> Builder<T> field(String name, String label, Function<? super T, ? extends V> getter,
                                    Function<? super V, String> formatter);
        public Builder<T> masked(String name, String label, Function<? super T, ?> getter);
        public FieldDiff<T> build();   // 没有字段或 name 重复 → IllegalArgumentException
    }
    public static final class Snapshot<T> { public List<FieldChange> compareTo(@Nullable T after); }
}

public final class OperationLogContext {
    public static void changes(List<FieldChange> changes);   // 无作用域时忽略
    public static Scope open();                              // 供切面使用，javadoc 注明业务代码不要调用
    public static final class Scope implements AutoCloseable {
        public List<FieldChange> changes();                  // 不可变副本
        @Override public void close();                       // 弹栈；栈空时 ThreadLocal.remove()
    }
}
```

- [ ] **Step 1: 建分支** `git switch -c feat/operation-log`
- [ ] **Step 2: 写 `FieldDiffTest`**，用可变的测试类 `Order { Integer status; BigDecimal amount; String phone; String secret; }`：
  - `only_listed_fields_are_reported`：改 status 1→2 且改 secret，结果恰为 `new FieldChange("status","状态","1","2")`
  - `mutating_the_same_instance_after_snapshot_is_detected`
  - `formatter_turns_values_into_readable_text`：`"待审核"` → `"已通过"`；判等用原始值，null 不进 formatter、输出 null
  - `masked_field_reports_the_change_without_values`：两侧 `"***"`；null → 有值时旧值为 null、新值 `"***"`
  - `big_decimal_scale_difference_is_not_a_change`：`1.0` 与 `1.00` 返回空
  - `null_before_means_created_and_null_after_means_deleted`：另一侧值为 null；两侧都 null 返回空
  - `empty_or_duplicate_fields_are_rejected`：`IllegalArgumentException`
- [ ] **Step 3: 写 `OperationLogContextTest`**：
  - `changes_outside_a_scope_are_ignored`：不抛异常，随后 `open()` 的 changes 为空
  - `changes_accumulate_within_a_scope`：两次调用后按序为 2 条
  - `nested_scopes_keep_their_own_changes`：内层关闭后，再加的变更归外层
  - `closing_a_scope_leaves_nothing_behind`
- [ ] **Step 4: 确认失败** `mvn -P home test -pl shepherd-common`，预期编译失败（类型不存在）
- [ ] **Step 5: 实现** 6 个文件，签名如上。快照在 `snapshot()` 时就调用全部 getter
- [ ] **Step 6: 确认通过** 同一命令，BUILD SUCCESS
- [ ] **Step 7: 提交** `git add shepherd-common docs && git commit -m "feat(audit): 新增操作日志契约类型与字段比较工具"`

### Task 2: 两层切面与写入时机

**Files:**
- Create: `operationlog/` 下的 `OperationLogSupport`、`OperationLogExpressions`、`OperationLogOuterAspect`、`OperationLogInnerAspect`
- Test: `shepherd-spring-boot-autoconfigure/src/test/java/com/shepherdyun/boot/operationlog/OperationLogTransactionTest.java`、`OperationLogRecordContentTest.java`

**Interfaces:**
- Consumes: Task 1 全部类型；`AuditorProvider`、`BizException`、`ClientIps.resolve(HttpServletRequest)`
- Produces:

```java
public class OperationLogSupport {
    public OperationLogSupport(ObjectProvider<OperationLogRecorder> recorder,
                               ObjectProvider<AuditorProvider> auditorProvider,
                               ObjectProvider<PlatformTransactionManager> transactionManager,
                               OperationLogExpressions expressions);
}
public class OperationLogExpressions {
    public void validate(String expression);   // 语法错误抛 ParseException；空白串直接返回
    public @Nullable String evaluate(String expression, Method method, Object[] args, @Nullable Object result);
}
@Aspect @Order(Ordered.LOWEST_PRECEDENCE - 1)
public class OperationLogOuterAspect { public OperationLogOuterAspect(OperationLogSupport support); }
@Aspect @Order(Ordered.LOWEST_PRECEDENCE)
public class OperationLogInnerAspect { public OperationLogInnerAspect(OperationLogSupport support); }
```

实现要点：
- 三个依赖都经 `ObjectProvider` 在调用时才取。切面创建得很早，直接注入会让 recorder 及其 Mapper 错过代理。
- 内层：`proceed()` 成功后，若 `isActualTransactionActive() && !isCurrentTransactionReadOnly()`，直接调 recorder 并标记「已写」；异常上抛。
- 外层：正常返回且未标记「已写」→ 独立写成功日志；抛异常 → 独立写失败日志后抛出原异常。
- 独立写：`transactionManager.getIfUnique()` 有值时用 `REQUIRES_NEW` 的 `TransactionTemplate`，否则直接写；异常 catch 后 `log.error`，内容含完整 record。
- 每次调用的状态放在 ThreadLocal 栈里供内层读取，外层在 `finally` 中清理。
- 方法解析沿用 `RateLimitAspect.resolveMethod` 的写法（取实现类方法）。
- 请求信息只在 `ServletRequestAttributes` 存在于 classpath 时读取，相关代码放独立类，避免非 Web 环境加载失败。
- `errorMessage`：`BizException` 取 message，其余取 `getClass().getName()`。

- [ ] **Step 1: 写 `OperationLogTransactionTest`**。用 `ApplicationContextRunner` + `TransactionAutoConfiguration`（`org.springframework.boot.transaction.autoconfigure`）+ `AopAutoConfiguration`，手工注册切面；事务管理器用继承 `AbstractPlatformTransactionManager` 的测试类，把 `BEGIN/COMMIT/ROLLBACK` 与 recorder 的写入按序记进同一个 `List<String>` events，并支持挂起/恢复与「提交时抛异常」：
  - `success_is_recorded_inside_the_business_transaction`：`[BEGIN, record:success, COMMIT]`
  - `failure_is_recorded_in_a_new_transaction_after_rollback`：`[BEGIN, ROLLBACK, BEGIN, record:failure, COMMIT]`，且抛出的是原异常实例
  - `recorder_failure_rolls_the_business_back`：调用方收到 recorder 的异常，events 含 `ROLLBACK`
  - `commit_failure_is_recorded_as_failure`
  - `read_only_transaction_is_recorded_independently`：`[BEGIN, COMMIT, BEGIN, record:success, COMMIT]`
  - `without_a_transaction_recorder_failure_does_not_break_the_business`：方法正常返回
  - `without_a_transaction_manager_the_record_is_written_directly`
  - `failure_inside_a_callers_transaction_survives_the_callers_rollback`
  - `rollback_only_leaves_no_independent_success_record`：唯一一次写入发生在 `ROLLBACK` 之前
  - `jdk_proxied_service_is_recorded_too`：`spring.aop.proxy-target-class=false`，注解标在实现类上
- [ ] **Step 2: 写 `OperationLogRecordContentTest`**：
  - `record_carries_module_action_biz_id_operator_and_changes`：`bizId="#req.id"`
  - `biz_id_can_come_from_the_return_value`：`#result`
  - `biz_id_evaluation_failure_does_not_break_the_business`：bizId 为 null
  - `request_details_and_trace_id_are_captured`：`MockHttpServletRequest` + MDC `traceId`
  - `request_details_are_null_outside_a_request`
  - `operator_is_resolved_again_at_the_end_when_absent_at_the_start`
  - `biz_exception_keeps_its_message_and_others_only_their_class_name`
  - `nested_calls_produce_separate_records`
  - `changes_from_a_failed_call_do_not_leak_into_the_next_one`
- [ ] **Step 3: 确认失败** `mvn -P home test -pl shepherd-spring-boot-autoconfigure -am -Dtest='OperationLog*Test' -Dsurefire.failIfNoSpecifiedTests=false`，预期编译失败
- [ ] **Step 4: 实现**，满足签名与要点。失败路径上 `bizId` 求值出错不打 warn（此时 `#result` 本就为空）
- [ ] **Step 5: 确认通过** 同一命令，BUILD SUCCESS
- [ ] **Step 6: 提交** `git add shepherd-spring-boot-autoconfigure && git commit -m "feat(audit): 新增操作日志切面，成功日志与业务同事务写入"`

### Task 3: 自动配置、启动检查与文档

**Files:**
- Create: `OperationLogStartupValidator`、`ShepherdOperationLogProperties`、`ShepherdOperationLogAutoConfiguration`
- Modify: `META-INF/spring/...AutoConfiguration.imports`、`web/ratelimit/RateLimitAspect.java`、`web/ratelimit/RepeatSubmitAspect.java`、`README.md`、`CLAUDE.md`
- Test: `shepherd-spring-boot-autoconfigure/src/test/java/com/shepherdyun/boot/autoconfigure/ShepherdOperationLogAutoConfigurationTest.java`

**Interfaces:**
- Consumes: Task 2 的四个类
- Produces: 配置项 `shepherd.operation-log.enabled`（默认 `true`）；
  `OperationLogStartupValidator implements SmartInitializingSingleton`

装配条件：`@ConditionalOnClass({Aspect.class, TransactionTemplate.class})` + 上述开关，不要求 Web 环境。

- [ ] **Step 1: 写装配测试**：
  - `annotated_method_without_a_recorder_fails_startup`：`getFailure()` 根因为 `IllegalStateException`，文案含方法名、`OperationLogRecorder`、`shepherd.operation-log.enabled=false`
  - `application_without_annotated_methods_starts_without_a_recorder`
  - `annotated_method_with_a_recorder_starts`
  - `invalid_biz_id_expression_fails_startup`：`bizId="#req."`，文案含方法名
  - `lazy_bean_is_checked_without_being_instantiated`
  - `disabled_property_registers_nothing`：两个切面与 validator 都不存在，缺 recorder 也能启动
  - `works_outside_a_web_application`：用 `ApplicationContextRunner`
  - `downstream_aspect_takes_over`：自定义 `OperationLogOuterAspect` Bean 后仍为 single bean
  - `recorder_is_still_eligible_for_proxying`：recorder 的 `record` 标 `@Transactional`，断言 `AopUtils.isAopProxy(ctx.getBean(OperationLogRecorder.class))`
  - `rate_limited_call_is_not_recorded`：同时标 `@RateLimit` 与 `@OperationLog`，`RateLimiter` mock 返回超限值，recorder 从未被调用
- [ ] **Step 2: 确认失败** `mvn -P home test -pl shepherd-spring-boot-autoconfigure -am -Dtest=ShepherdOperationLogAutoConfigurationTest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] **Step 3: 实现装配与检查**。扫描方式参照 Spring 的 `EventListenerMethodProcessor`：遍历 bean 名，用 `AutoProxyUtils.determineTargetClass` 取类型，用 `MethodIntrospector.selectMethods` 找注解，不实例化 Bean；取不到类型的跳过
- [ ] **Step 4: 注册** 把 `com.shepherdyun.boot.autoconfigure.ShepherdOperationLogAutoConfiguration` 加进 imports 文件
- [ ] **Step 5: 调整限流与防重切面** 两个类都加 `@Order(Ordered.LOWEST_PRECEDENCE - 100)`，javadoc 写明：拒绝发生在操作日志与事务之前
- [ ] **Step 6: 确认通过** Step 2 的命令，BUILD SUCCESS
- [ ] **Step 7: 更新 README**：
  - 配置项新增 `shepherd.operation-log.*` 小节
  - 在「单号生成」之前新增「操作日志」一节：设计文档里的用法示例、写入时机表、`OperationLogRecorder` 实现示例（MyBatis-Plus 单表，changes 存 JSON，并注明建表由项目负责）
  - 「已知取舍」补：自调用不生效；不自动拦截 SQL；失败日志用 `REQUIRES_NEW`，在外层事务中失败时会额外占一个连接；缺 AOP 或 spring-tx 时静默不装配；限流与防重现在先于事务执行
- [ ] **Step 8: 更新 CLAUDE.md**：「8 个 `@AutoConfiguration`」改 9 个，表格加一行，fail-fast 范例补「扫描到注解才失败」，单测数量改为实际值
- [ ] **Step 9: 全量验证** `mvn -P home test`，BUILD SUCCESS，0 失败
- [ ] **Step 10: 提交** `git add shepherd-spring-boot-autoconfigure README.md CLAUDE.md && git commit -m "feat(audit): 装配操作日志并在缺少 recorder 时启动失败"`
