# shepherd-framework

[![Maven Central](https://img.shields.io/maven-central/v/com.shepherdyun/shepherd-parent)](https://central.sonatype.com/namespace/com.shepherdyun)

后端工程地基：统一响应契约与自动包装、全局异常、TraceId（含 @Async 透传）、CORS、访问日志、防重复提交与限流、MyBatis-Plus 审计填充、JWT 认证链、OpenAPI 自动配置、对象存储（S3 协议 + 阿里云 OSS 原生）、单号生成、Excel 导入导出。

**基线要求：Spring Boot 4.2.x / Java 21。** 所有类都是对着 Spring Framework 7 / Jackson 3（`tools.jackson.*`）编译的，低于此基线不保证可用（见下文「方式 B」的版本风险说明）。

多模块 Maven 工程，groupId 与基础包分别为 `com.shepherdyun` / `com.shepherdyun.boot`，所有制品版本号统一（当前最新版本见顶部徽章），发布在 [Maven Central](https://central.sonatype.com/namespace/com.shepherdyun)：

| 制品 | 用途 |
|---|---|
| `shepherd-parent` | 业务项目的父 pom（推荐）：版本收敛 + 构建约定 |
| `shepherd-dependencies` | BOM，甲方已有自家 parent 时 import 它 |
| `shepherd-spring-boot-starter-web` | Web 地基（含限流/防重，硬依赖 Redis；**非 optional 硬带 springdoc + Swagger UI**，见下文「覆盖方式」） |
| `shepherd-spring-boot-starter-mybatis` | MyBatis-Plus 地基 |
| `shepherd-spring-boot-starter-security` | JWT 认证链（硬依赖 Redis） |
| `shepherd-spring-boot-starter-oss` | 对象存储（S3 兼容；阿里云原生 SDK 需额外声明一行） |
| `shepherd-spring-boot-starter-excel` | Excel 导入导出 |
| `shepherd-common` | 契约与公共类型，通常由 starter 传递带入，不需显式声明；**例外**：甲方用自己的 web 层、完全不接 autoconfigure，但仍想复用 `Result`/`ErrorCode`/`BizException` 这套前后端契约时，单独显式声明 `shepherd-common` |
| `shepherd-spring-boot-autoconfigure` | 自动装配实现，由 starter 带入，不直接引用 |

不含用户体系（登录/角色/租户等业务模型留在使用方项目里）；引入后写几行 `shepherd.*` 配置即具备基础能力，直接开发业务逻辑。

## 使用方式

> **从 0.4.x 升级**：0.5.0 起 groupId 由 `com.shepherd` 改为 `com.shepherdyun`，Java 包由 `com.shepherd.boot` 改为 `com.shepherdyun.boot`。下游需要同时改 pom 坐标与 import（`com.shepherd.boot.` 全局替换为 `com.shepherdyun.boot.` 即可），并删掉原先为 GitHub Packages 声明的 `<repository>` 与 settings.xml 里的 `github` server。0.4.x 及更早版本仍留在 GitHub Packages，不会迁到 Central。另外，`shepherd-parent` 不再声明 `distributionManagement`：以前继承它的业务项目会顺带拿到一个指向本框架 GitHub Packages 的发布地址，现在业务项目要 `mvn deploy` 需自行声明。

> **从 0.7.0 及更早版本升级**：`shepherd-common-mybatis` 已并入 `shepherd-spring-boot-autoconfigure`，包名不变。使用 `shepherd-spring-boot-starter-mybatis` 的项目无需改动；直接声明过该制品的，改为引用这个 starter。
>
> **Excel 底层从 FastExcel 1.3.0 换成 Apache Fesod 2.1.0**（FastExcel 捐给 Apache 后的新名字，旧坐标已不再更新），用到 Excel 的项目需要改代码：
> - import 前缀 `cn.idev.excel` 改为 `org.apache.fesod.sheet`，例如 `org.apache.fesod.sheet.annotation.ExcelProperty`；直接用过 `FastExcel` 入口类的改为 `FesodSheet`。官方提供 [OpenRewrite 脚本](https://fesod.apache.org/docs/migration/from-fastexcel/)批量替换。
> - 导出 DTO 里有 `java.net.URL` 图片字段的注意：为修复 SSRF 漏洞，2.1.0 默认不再抓取远程图片，需要时显式配置域名白名单。
> - 异步导入导出改用专用线程池，不再占用 `applicationTaskExecutor`；任务过多时提交会抛 `42901`。

制品在 Maven Central，**不需要声明仓库、不需要任何凭证**；国内的阿里云等公共镜像也会同步 Central。
然后二选一：

**方式 A：继承 `shepherd-parent`（推荐）**——版本收敛、编译器/Lombok/MapStruct 注解处理器顺序、source jar 等构建约定一次性拿到：

```xml
<parent>
  <groupId>com.shepherdyun</groupId>
  <artifactId>shepherd-parent</artifactId>
  <version>x.y.z</version> <!-- 填顶部徽章显示的版本；<parent> 的版本不能用属性，只能写字面量 -->
  <relativePath/>
</parent>

<dependencies>
  <dependency>
    <groupId>com.shepherdyun</groupId>
    <artifactId>shepherd-spring-boot-starter-web</artifactId>
  </dependency>
  <dependency>
    <groupId>com.shepherdyun</groupId>
    <artifactId>shepherd-spring-boot-starter-mybatis</artifactId>
  </dependency>
  <dependency>
    <groupId>com.shepherdyun</groupId>
    <artifactId>shepherd-spring-boot-starter-security</artifactId>
  </dependency>
</dependencies>
```

**方式 B：import `shepherd-dependencies`（甲方已有自家 parent 时）**——只拿版本清单，不改变下游的 parent：

> **版本风险**：`shepherd-dependencies` **不** import `spring-boot-dependencies`。若甲方 parent 钉在 Spring Boot 3.x，甲方自己的 dependencyManagement 会把 starter 传递进来的 `spring-boot-starter-webmvc` 等强降到 3.x——**依赖解析不会报错，编译也可能通过，但运行期会炸 `NoClassDefFoundError` / `NoSuchMethodError`**（本框架是对着 Spring Framework 7 / Jackson 3 编译的）。方式 B 接入前务必确认甲方 parent 的 Spring Boot 基线就是 4.2.x。

```xml
<properties>
  <shepherd.version>x.y.z</shepherd.version> <!-- 填顶部徽章显示的版本 -->
</properties>

<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>com.shepherdyun</groupId>
      <artifactId>shepherd-dependencies</artifactId>
      <version>${shepherd.version}</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>com.shepherdyun</groupId>
    <artifactId>shepherd-spring-boot-starter-web</artifactId>
  </dependency>
  <dependency>
    <groupId>com.shepherdyun</groupId>
    <artifactId>shepherd-spring-boot-starter-mybatis</artifactId>
  </dependency>
  <dependency>
    <groupId>com.shepherdyun</groupId>
    <artifactId>shepherd-spring-boot-starter-security</artifactId>
  </dependency>
</dependencies>
```

两种方式下，`<dependencies>` 里都**不写任何第三方版本号**——按需要的能力挑选 starter（对象存储用 `shepherd-spring-boot-starter-oss`，Excel 用 `shepherd-spring-boot-starter-excel`），每个 starter 已经把自己需要的重型依赖（含 Redis、jjwt、MyBatis-Plus、AWS SDK、Fesod 等）作为**非 optional 的普通依赖**传递给下游，版本由 BOM 统一钉住，下游 pom 里唯一出现的 `<version>` 就是自身的版本号与继承/import 的 shepherd 版本号。

## 配置项

jar 内带 `META-INF/spring-configuration-metadata.json`（由 `spring-boot-configuration-processor` 编译期生成），下游在 `application.yaml` 里写 `shepherd.*` 时 IDE 有补全、默认值与类型校验，字段上的 javadoc 会作为提示文案显示。

### `shepherd.web.*`（需 `spring-boot-starter-webmvc` 在 classpath）

**所有 `List` 类型的绑定都是整体替换而非追加**——下游一旦在 yaml 中写了某一项，必须把需要保留的默认值一并抄进去（与 `permit-urls` 同理）。

| 属性 | 默认值 | 说明 |
|---|---|---|
| `shepherd.web.wrap-result.enabled` | `true` | controller 返回值自动包装成 `Result`，见下文「自动包装」 |
| `shepherd.web.wrap-result.base-packages` | 空 | 空 = 除硬排除外全部包装；非空则只包装这些包下的 controller |
| `shepherd.web.async-mdc.enabled` | `true` | 把 MDC（含 traceId）透传进 `@Async` 线程池与虚拟线程 |
| `shepherd.web.cors.enabled` | `false` | CORS 必须显式开启（前端 dev 走 vite proxy 同源、生产多为同域部署）。有安全链时由 `.cors()` 生效，只用 starter-web 时由框架注册的 `CorsFilter` 生效。要完全自定义就声明名为 `corsConfigurationSource` 的 Bean；自己写 `SecurityFilterChain` 时要调用 `.cors()` |
| `shepherd.web.cors.allowed-origins` | 空 | 具体域名列表；与 `allow-credentials=true` 组合时不得含 `*`，否则**启动 fail-fast** |
| `shepherd.web.cors.allowed-methods` | `GET,POST,PUT,DELETE,PATCH,OPTIONS` | |
| `shepherd.web.cors.allowed-headers` | `*` | |
| `shepherd.web.cors.exposed-headers` | `X-Trace-Id` | |
| `shepherd.web.cors.allow-credentials` | `false` | |
| `shepherd.web.cors.max-age` | `1h` | 预检结果缓存时长 |
| `shepherd.web.access-log.enabled` | `false` | 访问日志：method · uri · 状态码 · 耗时 · 客户端 IP |
| `shepherd.web.access-log.slow-threshold` | `1s` | 超过则 WARN，否则 INFO |
| `shepherd.web.access-log.include-body` | `false` | **开启会把整个请求/响应体缓冲进内存**，大响应与文件下载接口慎开 |
| `shepherd.web.access-log.max-body-length` | `2048` | 同时是请求体缓存上限，超出截断 |
| `shepherd.web.access-log.sensitive-keys` | `password,oldPassword,newPassword,token,accessToken,refreshToken,secret,idCard,phone` | JSON 中按 key 就地替换为 `***` |
| `shepherd.web.access-log.exclude-paths` | `/actuator/**`、`/v3/api-docs/**`、`/swagger-ui/**` | Ant 风格 |

### `shepherd.rate-limit.*`（需 `starter-web` 与 Redis）

用法见下文「全局限流」。

| 属性 | 默认值 | 说明 |
|---|---|---|
| `shepherd.rate-limit.global.enabled` | `false` | 开启全局限流。开启后容器里没有 `RateLimiter`（缺 Redis 或 AOP）则**启动失败** |
| `shepherd.rate-limit.global.count` | `300` | 窗口内允许的最大请求数，所有接口合计 |
| `shepherd.rate-limit.global.period` | `1m` | 时间窗长度 |
| `shepherd.rate-limit.global.dimension` | `user` | `user`（未登录回落 IP）\| `ip` \| `global`（所有人共用）；不支持 `key` |
| `shepherd.rate-limit.global.exclude-paths` | `/actuator/**`、`/v3/api-docs/**`、`/swagger-ui/**` | 不参与全局限流的路径。**List 绑定是整体替换**，要保留的默认项须一并抄进去 |
| `shepherd.rate-limit.global.key-prefix` | `shepherd:rate:global:` | 多个应用共用一个 Redis 时要各自设置，否则计数会合并 |

### `shepherd.openapi.*`（需 `springdoc-openapi-starter-webmvc-ui` 在 classpath）

| 属性 | 默认值 | 说明 |
|---|---|---|
| `shepherd.openapi.enabled` | `true` | 关闭则不注册 `OpenAPI` Bean 与 schema 修正 |
| `shepherd.openapi.title` | `API` | |
| `shepherd.openapi.version` | `v1` | |
| `shepherd.openapi.description` | 空 | |

内置 JWT `bearer` securityScheme 与全局 `SecurityRequirement`。下游自己声明 `OpenAPI` Bean 即完全接管。

### `shepherd.security.*`（需 `spring-boot-starter-security` + jjwt 在 classpath）

| 属性 | 默认值 | 说明 |
|---|---|---|
| `shepherd.security.enabled` | `true` | 关闭后不注册 Starter 的 JWT 安全链，也不再要求 Redis；**不等于关闭鉴权**——只要 classpath 上仍有 spring-security，Spring Boot 会回落到其默认的 basic/form 登录链并生成随机密码，若要完全放行所有请求需自行声明 `SecurityFilterChain` Bean |
| `shepherd.security.permit-urls` | `/swagger-ui/**`、`/swagger-ui.html`、`/v3/api-docs/**`、`/actuator/health` | 免认证路径列表。**List 绑定是整体替换，不是追加**——下游一旦在 yaml 中写了这项，必须把需要保留的默认项一并抄进去 |
| `shepherd.security.jwt.secret` | 无默认值 | 缺失或短于 32 字节，启动直接失败（Starter 不再向外分发弱默认密钥） |
| `shepherd.security.jwt.access-ttl-seconds` | `7200` | access token 有效期（秒） |
| `shepherd.security.jwt.refresh-ttl-seconds` | `1209600` | refresh token 有效期（秒） |

#### 在登录用户上携带业务身份字段

`LoginUser` 带一个 `attributes`（`Map<String, Object>`），用来放下游自己的身份字段，比如用户类型、所属组织、可见事业部。Starter 不定义这些字段的含义，只负责让它们随 access token 一起进出：

```java
// 登录签发
LoginUser user = new LoginUser(id, username, roles, jti,
        Map.of("userType", "FORWARDER", "orgId", forwarderId));
String token = jwtTokenProvider.generateAccessToken(user);

// 请求内读取（principal 就是 LoginUser）
LoginUser u = (LoginUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
Long orgId = u.attributeLong("orgId");
```

建议在业务代码里包一层强类型对象（如 `TmsUser.from(loginUser)`），不要让 `attribute("xxx")` 散落在各处。约束：

- 整个 Map 放在 JWT 的 `attrs` 这一个 claim 里，不平铺到顶层，所以键名不会覆盖 `sub`/`roles`/`type` 等安全字段。
- **值要经过一次 JSON 往返**：`Long` 回来可能是 `Integer`，自定义对象会变成 `Map`。读数值用 `attributeLong`，不要直接强转。
- 不允许 `null` 值（构造时就抛异常），因为往返之后 `null` 和「没有这个键」分不出来。
- JWT 只是 Base64 编码、没有加密：**不要放敏感信息，也不要放大列表**。
- token 过期之前值不会刷新。权限变了要么等过期，要么通过 `LoginTokenStore` 把用户踢下线。
- 原来的四参构造器保留，attributes 为空时签出的 token 与之前完全一样。

#### 认证失败的错误码与排查

访问需要登录的接口时（`permit-urls` 里的接口不受影响，带着坏 token 也照常访问）：

| 场景 | `code` | 日志 |
|---|---|---|
| 没带 token，或不是 `Bearer ` 开头 | `40100` | `debug` |
| 已登出 / 被踢（`LoginTokenStore` 里没有） | `40100` | `info` 一行，带 userId 与 jti |
| token 伪造、格式错误、密钥不一致、误用 refresh token | `40101` | `warn` 一行，带底层异常的类名与消息（`cause=null` 表示 token 类型不对，如误用 refresh token） |
| token 过期 | `40102` | `info` 一行 |
| `LoginTokenStore` 故障（如 Redis 不可用） | `50000` | `error` 带完整栈 |

- 排查时拿响应里的 `traceId` 搜日志（日志格式需输出 MDC 的 `traceId`）。搜不到拒绝原因，基本就是没带 token。
- 没带 token 的请求会被扫描器大量触发，所以只记 `debug`，需要时设 `logging.level.com.shepherdyun.boot.security=debug`。
- Redis 故障不返回 `401xx`，否则前端会把在线用户全部登出。
- 前端要做静默刷新时，可以在收到 `40102` 后先尝试刷新，失败再清登录态。
- 这些错误码由 `JwtAuthenticationFilter` 与 `RestAuthEntryPoint` 配合给出，自定义 `AuthenticationEntryPoint` 后由你自己决定返回什么。

#### 刷新 access token

Starter 只提供 `JwtTokenProvider.parseRefresh`（验签 + 校验 `type=refresh`），刷新接口本身写在下游——它要按 userId 重新加载用户，这属于用户体系。推荐写法（每次刷新都换一个新 jti，旧 refresh token 只能用一次）：

```java
@PostMapping("/auth/refresh")
public TokenPair refresh(@RequestBody @Valid RefreshRequest req) {
    RefreshClaims rc = jwtTokenProvider.parseRefresh(req.refreshToken()); // 过期 40102；伪造、拿 access token 来换 40101
    if (!loginTokenStore.isValid(rc.userId(), rc.jti())) {               // 已登出 / 被踢 / 已被用过
        throw new BizException(CommonResultCode.TOKEN_INVALID);
    }
    loginTokenStore.revoke(rc.userId(), rc.jti());

    LoginUser user = userService.loadLoginUser(rc.userId(), UUID.randomUUID().toString()); // 重新加载 roles/attributes
    loginTokenStore.save(user.userId(), user.jti(), refreshTtlSeconds);
    return new TokenPair(jwtTokenProvider.generateAccessToken(user),
            jwtTokenProvider.generateRefreshToken(user.userId(), user.jti()));
}
```

- **`RefreshClaims` 只有 `userId` 和 `jti`**，不带 roles/attributes。刷新时要从库里重新加载这些字段，权限变更才能在刷新时生效。
- **`parseRefresh` 不查 `LoginTokenStore`**，登出、踢人、重复使用都要靠上面那次 `isValid` 拦住，不能省。
- **登录和刷新时，`save` 的 TTL 要用 refresh token 的有效期**（`shepherd.security.jwt.refresh-ttl-seconds`）。如果用 access token 的有效期，登录记录会比 refresh token 先过期，刷新必然失败。
- 刷新接口要加进 `shepherd.security.permit-urls`：走到刷新这一步时，access token 通常已经过期了。
- 失败码 `40101` / `40102` 都落在「凭证失效需登出」区间，前端刷新失败后直接清登录态即可。
- `isValid` 与 `revoke` 不是原子操作，同一个 refresh token 并发请求两次可能都成功。需要严格一次性时，下游自己实现 `LoginTokenStore`，提供「校验并删除」的原子操作（比如用 Lua 脚本）。

### `shepherd.mybatis.*`（需 `mybatis-plus-spring-boot4-starter` 在 classpath）

| 属性 | 默认值 | 说明 |
|---|---|---|
| `shepherd.mybatis.db-type` | `postgre_sql` | 分页插件方言，绑定到 MyBatis-Plus 的 `DbType`（宽松绑定，`postgre_sql`/`postgre-sql`/`POSTGRE_SQL` 均可） |

#### 追加 MyBatis-Plus 插件（数据权限、乐观锁等）

直接声明 `InnerInterceptor` Bean 就行，不需要整体替换 `MybatisPlusInterceptor`：

```java
@Bean
@Order(1)
DataPermissionInterceptor dataPermissionInterceptor(MyDataPermissionHandler handler) {
    return new DataPermissionInterceptor(handler);
}

@Bean
@Order(2)
OptimisticLockerInnerInterceptor optimisticLockerInnerInterceptor() {
    return new OptimisticLockerInnerInterceptor();
}
```

Starter 会把这些 Bean 按 `@Order` 排好，**分页插件固定放在最后**。分页插件拼 COUNT 语句时用的是它执行那一刻的 SQL：如果数据权限排在它后面，COUNT 就不带过滤条件，结果是列表只显示本公司数据，总数却是全表的。

- 需要调整分页插件本身（比如设 `maxLimit`）时，声明一个 `PaginationInnerInterceptor` Bean，它会替换掉默认的那个，位置仍然在最后。声明两个会启动失败。
- 仍然可以整体接管：声明自己的 `MybatisPlusInterceptor` 之后，上面的收集和排序都不生效，分页插件要自己加。

### `shepherd.storage.*`（需 `shepherd.storage.enabled=true` 才装配）

| 属性 | 默认值 | 说明 |
|---|---|---|
| `shepherd.storage.enabled` | `false` | 显式开启才装配存储 Bean |
| `shepherd.storage.provider` | `s3` | `s3`（S3 协议）\| `aliyun`（阿里云原生 SDK） |
| `shepherd.storage.preset` | `aws` | 仅 `provider=s3` 时生效：`aliyun` \| `r2` \| `minio` \| `aws` |
| `shepherd.storage.endpoint` | 无默认值，`enabled=true` 时必填 | |
| `shepherd.storage.region` | 无 | R2 填 `auto`；AWS 填真实 region |
| `shepherd.storage.bucket` | 无默认值，`enabled=true` 时必填 | |
| `shepherd.storage.access-key` | 无默认值，`enabled=true` 时必填 | |
| `shepherd.storage.secret-key` | 无默认值，`enabled=true` 时必填 | |
| `shepherd.storage.public-base-url` | 无 | 可选 CDN 域名；不填则 `publicUrl()` 回落到预签名 URL |
| `shepherd.storage.presign-default-ttl` | `15m` | |
| `shepherd.storage.path-style-access` / `chunked-encoding` / `checksum-compat-mode` | 无（取 preset 值） | 显式设置时覆盖 preset |

### `shepherd.operation-log.*`

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `shepherd.operation-log.enabled` | `true` | 关闭则 `@OperationLog` 不产生日志，也不再检查是否实现了 `OperationLogRecorder` |
| `shepherd.operation-log.store` | 无 | 填 `jdbc` 使用内置存储，写入 `sys_operation_log` 表（需先建表）；不填则由项目实现 `OperationLogRecorder` |

用法见下文「操作日志」。

### `shepherd.excel.*`（需 `shepherd.excel.enabled=true` 才装配）

| 属性 | 默认值 | 说明 |
|---|---|---|
| `shepherd.excel.enabled` | `false` | 显式开启才装配——会拖进 POI + xmlbeans 约 18 个 jar |
| `shepherd.excel.max-rows` | `100000` | 导入行数硬上限，超出抛 `41301` |
| `shepherd.excel.batch-size` | `500` | 分批回调大小 |
| `shepherd.excel.async-threshold-rows` | `5000` | **仅作建议值暴露**，Starter 自身不据此分叉；同步/异步由业务方显式选 |
| `shepherd.excel.inline-error-limit` | `200` | 导入结果 `errors` 的条数上限，超过则截断；异步导入的错误文件不受此限，始终是全量 |
| `shepherd.excel.export-key-prefix` | `excel/export/` | 异步导出结果的对象存储路径前缀 |
| `shepherd.excel.error-key-prefix` | `excel/error/` | 错误行 Excel 的路径前缀 |
| `shepherd.excel.template.default-rows` | `500` | 模板下拉生效行数。不对整列加有效性——会明显拖累文件体积与 Excel 打开速度 |
| `shepherd.excel.template.hidden-sheet-name` | `__options` | 超长/含逗号选项的承载 sheet |
| `shepherd.excel.task.ttl` | `24h` | 任务记录在 Redis 的存活时长 |
| `shepherd.excel.task.concurrency` | `4` | 单实例同时执行的导入导出任务数 |
| `shepherd.excel.task.queue-capacity` | `100` | 排队任务数上限，超出时提交抛 `42901`；`0` 表示不排队 |
| `shepherd.excel.task.shutdown-timeout` | `20s` | 停机时等待执行中任务收尾的时长，不要超过 `spring.lifecycle.timeout-per-shutdown-phase`（默认 30s） |
| `shepherd.excel.task.heartbeat-timeout` | `60s` | 任务心跳有效期，执行实例失联超过它，任务按已中断返回 |
| `shepherd.excel.task.endpoint-enabled` | `true` | 是否注册内置的任务查询端点 |
| `shepherd.excel.task.endpoint-path` | `/excel/tasks` | 任务查询端点路径 |

## 限流

`@RateLimit` 标在 controller 方法上，`period` 时间窗内最多放行 `count` 次，超出抛 `42900`。前提是 AOP 与 Redis 同时在场（见「已知取舍」）。

| `dimension` | 按什么计数 |
|---|---|
| `IP`（默认） | 客户端 IP（可伪造，见「已知取舍」） |
| `USER` | 登录用户；取不到登录态时回落 IP |
| `GLOBAL` | 全接口共用一个计数器 |
| `KEY` | `key` 表达式的值，如手机号；值为 null 或空白时回落 IP |

`KEY` 用于按业务参数限流，`key` 是 SpEL，对方法参数求值。同一方法可以叠加多个 `@RateLimit`，各自独立计数，全部满足才放行：

```java
@PostMapping("/auth/sms-code")
@RateLimit(count = 1, period = 60, dimension = Dimension.KEY, key = "#req.phone", message = "发送太频繁，请 1 分钟后再试")
@RateLimit(count = 10, period = 1, unit = TimeUnit.DAYS, dimension = Dimension.KEY, key = "#req.phone")
@RateLimit(count = 30, period = 1, unit = TimeUnit.HOURS)   // 再按 IP 兜一层，防止换着手机号刷
public void sendSmsCode(@RequestBody @Valid SmsCodeRequest req) { ... }
```

- **参数名依赖编译参数 `-parameters`**。继承 `shepherd-parent`（或 `spring-boot-starter-parent`）时已经开启；用方式 B 接入且自家 parent 没开时，改用下标写法 `#p0.phone`。
- **表达式的值先取 SHA-256 再放进 Redis key**，手机号不会明文存在 Redis 里，超长输入也不会变成超长 key。
- **写错会直接报错**：`dimension = KEY` 但没写 `key`，或者写了 `key` 但 `dimension` 不是 `KEY`，调用时都抛 `IllegalStateException`。第二种如果静默按 IP 计数，「每个手机号 1 次」就会悄悄变成「每个 IP 1 次」。
- 叠加的多个限流里，前面的一个已经拒绝时，后面的不再计数。被拒绝的那次调用本身仍然计入拒绝它的那个窗口，这和单个 `@RateLimit` 的行为一致。
- Redis key 形如 `shepherd:rate:{类名#方法}:{次数}/{窗口}:{维度值}`。key 里带「次数/窗口」，是为了让叠加的限流各自计数。

### 全局限流

`@RateLimit` 按方法各自计数，换着接口刷就能绕开。想给所有接口设一个总量上限，不用逐个加注解，开启全局限流即可：

```yaml
shepherd:
  rate-limit:
    global:
      enabled: true
      count: 300
      period: 1m
      exclude-paths:          # 整体替换默认值
        - /actuator/**
        - /v3/api-docs/**
        - /swagger-ui/**
        - /api/worker/**      # 机器间调用、高频轮询的接口要排除
```

- 同一用户（未登录则同一 IP）访问所有 controller 接口合计计数，超出返回 `42900`。静态资源不计，SSE 等异步接口只计一次。
- **与 `@RateLimit` 叠加生效**：短信、登录等需要更严格限制的接口仍要单独加注解。
- **Redis 故障时放行**并记 WARN 日志，避免所有接口一起不可用；`@RateLimit` 则会报错，不放行。
- **被安全链拒绝的请求（`401xx`）不计数**：限流在 Spring MVC 拦截器里执行，晚于安全链。DDoS 这类大流量攻击要在 CDN 或网关层防。

## 操作日志

`@OperationLog` 标在业务方法上，每次调用产生一条日志：谁、何时、对哪个对象做了什么、成败、指定字段的新旧值。
Starter 负责采集；保存可用内置的 `sys_operation_log` 表，也可由项目自己实现。

```java
private static final FieldDiff<Order> DIFF = FieldDiff.<Order>builder()
        .field("status", "状态", Order::getStatus, OrderStatus::getLabel) // 转成可读文案
        .field("amount", "金额", Order::getAmount)
        .masked("phone", "手机号", Order::getPhone)                       // 只记「改过」，值显示为 ***
        .build();

@Transactional
@OperationLog(module = "订单", action = "修改", bizId = "#req.id")
public void update(OrderUpdateRequest req) {
    Order order = orderMapper.selectById(req.id());
    var before = DIFF.snapshot(order);                    // 必须在修改之前
    order.setStatus(req.status());
    orderMapper.updateById(order);
    OperationLogContext.changes(before.compareTo(order)); // 没有变化的字段不会记录
}
```

- **只记录列出的字段**，没列出的不会进日志。
- **新增**：`DIFF.snapshot(null).compareTo(order)`，`bizId` 用 `#result` 取返回值；**删除**：`before.compareTo(null)`。
- `compareTo` 要传完整对象。只填了部分字段的更新对象，没填的字段会被当成「改成了空」。
- `bizId` 是 SpEL，参数名依赖编译参数 `-parameters`（继承 `shepherd-parent` 即已开启），否则用 `#p0`。语法错误在启动时报出；运行时求值失败只打 WARN，`bizId` 记为 null。
- 注解要标在**实现类**的 public 方法上，标在接口方法或 `final` 方法上不生效；同类内部自调用也不生效。这几种情况都没有报错。批量操作请逐条调用另一个 Bean 上带注解的方法。

### 保存日志

二选一。**用了 `@OperationLog` 却两者都没有，启动直接失败**；没用注解则不要求。

**方式 A：内置存储**（PostgreSQL、MySQL 5.7+）

1. 建表。脚本在 `shepherd-spring-boot-autoconfigure` 的 jar 内，复制到项目的 Flyway 等迁移脚本里执行，Starter 不会自动建表：
   [schema-postgresql.sql](shepherd-spring-boot-autoconfigure/src/main/resources/com/shepherdyun/boot/operationlog/schema-postgresql.sql)、[schema-mysql.sql](shepherd-spring-boot-autoconfigure/src/main/resources/com/shepherdyun/boot/operationlog/schema-mysql.sql)
2. 开启：

```yaml
shepherd:
  operation-log:
    store: jdbc
```

- 需要 `JdbcTemplate`，`starter-mybatis` 已带；没用它的项目引入 `spring-boot-starter-jdbc`。多数据源时使用标了 `@Primary` 的那个。
- 启动时会查一次表结构，表不存在、缺列或账号没有 `SELECT` 权限都会启动失败。
- 所有业务共用这一张表，用 `module` + `biz_id` 区分。`changes` 存 JSON 数组：`[{"field","label","oldValue","newValue"}]`。PostgreSQL 下需要按字段查时用 `changes::jsonb @> '[{"field":"amount"}]'`。
- 超过列宽的值会被截断，不会报错。
- 可以给表加列（须可空或有默认值）和索引，但内置存储不会写入新加的列；要写入请改用方式 B。
- 不提供查询接口，也不清理历史数据，由项目自行处理。

**方式 B：自己实现**

需要其他列、存 ES 或发 MQ 时，实现 `OperationLogRecorder` 并声明为 Bean，它优先于内置存储：

```java
@Component
@RequiredArgsConstructor
public class DbOperationLogRecorder implements OperationLogRecorder {
    private final MyOperationLogMapper mapper;
    private final JsonMapper jsonMapper;

    @Override
    public void record(OperationLogRecord r) {
        MyOperationLog row = new MyOperationLog();
        row.setModule(r.module());
        row.setAction(r.action());
        row.setBizId(r.bizId());
        row.setOperatorId(r.operatorId());
        row.setOccurredAt(r.occurredAt());   // Instant
        row.setSuccess(r.success());
        row.setChanges(jsonMapper.writeValueAsString(r.changes()));
        // 其余可用字段：duration、errorMessage、clientIp、requestMethod、requestUri、traceId
        mapper.insert(row);
    }
}
```

成功日志与业务同一事务，字段超长会让业务回滚，列宽要留足或在 recorder 里截断。
recorder 执行期间调用到的 `@OperationLog` 方法不再产生日志，避免无限递归。

操作人 id 来自 `AuditorProvider`。要冗余操作人姓名，可在 recorder 里从 `SecurityContextHolder` 取，它与业务方法在同一线程执行。
失败原因只有业务异常（`BizException`）记文案，其他异常只记类名，避免 SQL 等内部信息入库，细节凭 `traceId` 查日志。

### 写入时机

| 情况 | 处理 |
|---|---|
| 成功，方法处于可写事务中 | 与业务**同一事务**写入；日志写失败，业务一并回滚 |
| 成功，但没有事务或为只读事务 | 方法结束后独立写入；写失败打 ERROR，不影响业务 |
| 业务抛异常或提交失败 | 用新事务写一条失败日志，再抛出原异常 |

所以请把注解标在带 `@Transactional` 的 service 方法上。标在 controller 上时业务事务已经提交，日志写失败就会漏记。

## 单号生成

注入 `SerialNoGenerator` 即可发号，单号形如 `BL202609110001` = 前缀 + 日期段 + 补零序号。
计数器在 Redis，自增与首次设过期在同一段 Lua 脚本内完成。

```java
// 建议存成常量，避免同一单号在多处调用时写出不一致的规则
private static final SerialNoRule ORDER = SerialNoRule.builder()
        .prefix("BL")
        .datePattern("yyyyMMdd")
        .seqLength(4)
        .build();

String no = serialNo.next(ORDER);                 // BL202609110001
List<String> nos = serialNo.nextBatch(ORDER, 3);  // 一次 Redis 往返取 3 个连续单号
```

简写：`SerialNoRule.of("BL", "yyyyMMdd", 4)`；无日期段 `SerialNoRule.of("BL", 4)`。

### 规则字段

| 字段 | 约束 | 说明 |
|---|---|---|
| `prefix` | 非空白 | 单号前缀，也是 Redis key 的一段 |
| `datePattern` | 可为 null；非 null 时必须能格式化 `LocalDateTime` | 日期段格式，**它同时决定序号的重置粒度** |
| `seqLength` | `1~18` | 序号补零位数 |

规则非法一律在构造期抛 `IllegalArgumentException`（程序员错误，不占错误码）。

### 日期段与重置粒度

Redis 计数器 key 就是 `前缀 + 格式化结果`，日期段一变即换 key，序号自然从 1 开始：

| `datePattern` | 单号示例 | 重置粒度 |
|---|---|---|
| `yyyyMMdd` | `BL202609110001` | 每日 |
| `yyMM` | `BL26090001` | 每月 |
| `yyyy` | `BL20260001` | 每年 |
| `null` | `BL0001` | 永不重置（key 常驻，不设过期） |

日期段按 **JVM 系统时区**计算（容器内时区问题请在部署侧设 `TZ`）。计数器 key 的 TTL 由 Starter
自动推导，只会偏长不会偏短——偏短会让 key 中途过期、序号回到 1。

### `shepherd.serial-no.*`

| 属性 | 默认值 | 说明 |
|---|---|---|
| `shepherd.serial-no.enabled` | `true` | 关闭则不装配 `SerialNoGenerator` |
| `shepherd.serial-no.key-prefix` | `shepherd:serialno:` | 多应用共享同一 Redis 时改它做隔离 |

Redis 不在 classpath 或没有 `StringRedisTemplate` Bean 时**静默不装配**；下游自己声明
`SerialNoGenerator` Bean 即完全接管。

> **⚠️ 唯一性前提**：唯一性以 **Redis 持久化**为前提（建议 AOF `everysec`）。Redis 丢掉当天计数器
> （重启无持久化 / `FLUSHDB` / 主从切换丢写）会让序号从 1 重数、发出**重复单号**。
> **业务表必须对单号建唯一索引**——这是最后一道防线。

> **⚠️ 序号连续 ≠ 无空洞**：`nextBatch` 没用完的号、以及「脚本已执行成功但响应丢失」后的重试，
> 都会留下空洞。不要把单号序号当成业务计数。

> **⚠️ 序号位数用尽会让单号变长**：`seqLength=4` 的第 10000 个单号是 `BL2026091110000`（自动加宽，
> 同时打一条 WARN）。唯一性不破、业务不中断，但定长解析单号的下游会不适用——按业务量把
> `seqLength` 给足。

## Excel 导入导出

> **三条必读限制**
>
> 1. **下拉框是填写体验，不是数据保证。** 用户从别处粘贴值时 Excel 不拦截，
>    因此导入侧的逐行校验一条都不能省。
> 2. **分批入库的事务边界是「每批一个事务」。** Starter 不在回调外层开事务，
>    失败批次不回滚已提交的批次。要求「全量原子导入」的场景不适用本能力。
> 3. **大导出一旦开始 flush 就无法回落成 JSON 错误。** `response.reset()` 只在
>    尚未 flush 时有效——这是流式导出的固有代价。

DTO 直接用 Fesod 的 `@ExcelProperty`，Starter 不另造一套注解。

同步与异步是两套独立 API，**Starter 不做自动分叉**：自动分叉会让同一接口有时返回
xlsx 流、有时返回 `Result<taskId>` JSON，与「响应恒为 `Result`、HTTP 恒 200」的契约冲突。
`shepherd.excel.async-threshold-rows` 只是给业务方判断用的建议值。

### 同步导出

```java
@GetMapping("/users/export")
public void export(HttpServletResponse response) {
    ExcelResponses.write(response, "用户列表.xlsx", UserExportVo.class, service.listAll());
}

// 分页流式，内存恒定；pageFetcher 入参是 1-based 页码，返回空 List 即终止
@GetMapping("/orders/export")
public void exportOrders(HttpServletResponse response) {
    ExcelResponses.writeStream(response, "订单.xlsx", OrderVo.class,
            pageNo -> service.page(pageNo, 1000));
}
```

数据量大（几万行以上）时别用页码，改用游标：`LIMIT offset, size` 越往后越慢，导出期间有增删还会漏行或重行。

```java
// last 是上一页最后一行，首页为 null；同步、异步导出都能用
ExcelPages.byCursor(last -> mapper.selectList(Wrappers.<Order>lambdaQuery()
        .gt(last != null, Order::getId, last == null ? null : last.getId())
        .orderByAsc(Order::getId).last("LIMIT 1000")))
```

`byCursor` 的返回值记着读到哪一行，每次导出都要新建，不能存成常量共用。游标列必须唯一且与排序一致；
不想导出这一列就在 DTO 上标 `@ExcelIgnore`。

导出方法签名是 `void` + `HttpServletResponse`，Spring 会置 `requestHandled=true`，
根本不进入 `ResponseBodyAdvice`——因此**不需要**标 `@NoResultWrap`。
该隐式行为由 `ExcelResponsesWrapBypassTest` 钉死，advice 日后改动会立刻变红。

取数中途抛异常时整份放弃，返回 `50006` 错误，不会把只写了一半的 xlsx 发给用户。

### 导入模板（运行时下拉）

```java
private final ExcelTemplateWriter excelTemplateWriter;   // 注入

@GetMapping("/users/import-template")
public void template(HttpServletResponse response) {
    excelTemplateWriter.write(response, "用户导入模板.xlsx", UserImportDto.class,
            ExcelTemplateOptions.builder()
                    .dropdown("deptName", deptService.listNames())   // 按 DTO 字段名，不是列索引
                    .dropdown("status", List.of("启用", "停用"))
                    .rows(500)                                       // 下拉生效行数
                    .build());
}
```

- **按字段名定位**：在 DTO 中间插一列时，列索引写法会静默错位；字段名写错则在生成模板时
  立即抛 `40007`，不会产出一个下拉莫名失效的文件。
- **约束类型自动切换**：选项拼接后 ≤255 字符且不含逗号时走内联约束；否则自动写入隐藏 sheet
  并改用公式约束。这两个坑（超 255 字符 / 选项含逗号）的表现都是「文件能下载，Excel 打开报已损坏
  或选项被拆开」，所以由 Starter 兜住，业务方无感。
- `shepherd.excel.template.*` 只对注入的 `ExcelTemplateWriter` 生效。静态的 `ExcelResponses.writeTemplate`
  读不到配置，未显式传参时固定用内置默认值（500 行 / `__options`）。
- `rows` 未设时回落到 `shepherd.excel.template.default-rows`；超出该行数的行仍可填写，只是没有下拉约束。
  不对整列（1048575 行）加有效性——会明显拖累文件体积与 Excel 打开速度。

### 同步导入

```java
ExcelImportResult<UserImportDto> r =
        excelImporter.read(file, UserImportDto.class, batch -> service.saveBatch(batch));
```

逐行流程：Fesod 解析成 DTO → jakarta validation 校验 → 通过的进批次缓冲，
满 `batch-size` 触发一次 `Consumer<List<T>>`；不通过的记 `ExcelRowError(rowNum, column, message)`，
**不进批次**。`rowNum` 是 1-based 的 Excel 行号（表头第 1 行，首条数据第 2 行），
直接对应用户在 Excel 里看到的行号；空行会被跳过，但仍计入行号，多行表头同理。
例外是 CSV：什么都没有的空行在解析时就被丢弃，不计入行号，其后的行号会相应偏小。

**先整份检查，再入库。** 文件会被解析两遍：第一遍只检查表头、行数上限和单元格类型，任何一项不过就整份拒绝，
一行都不会进回调；第二遍才分批回调。批次是边读边提交的，若读到超限那一行才报错，前面的批次已经入库，
用户拆分重传就会重复导入。代价是解析耗时约翻倍，通常仍远小于写库耗时。

回调自身抛异常时，**该批全部计入失败并记录原因，解析继续**——单批写库失败不该让用户
丢掉整个文件的解析结果。

**表头先校验，不一致就整份拒绝**（`40004`，任何一行都不会进回调），报错会列出具体差异，
例如 `表头与模板不一致（缺少列：中文名称；多出列：中文名），请下载最新模板`。之所以必须校验：
Fesod 对只写了表头名的列是按文字找列的，找不到就把这个字段**静默丢掉**，整列读成 null，
用户拿旧模板导入看到的是「导入成功」加一整列空值。规则与 Fesod 的列映射方式对齐：

| DTO 写法 | 校验方式 |
|---|---|
| `@ExcelProperty("名称")` | 按名字找，**列顺序不限**；缺了就拒绝 |
| `@ExcelProperty(value = "名称", index = 2)` | 第 3 列的表头必须是「名称」 |
| `@ExcelProperty(index = 2)`（不写名字） | 不校验 |

多出来的非空表头列只在 DTO 所有列都写了名字时才算不一致；有列只写 index 时，DTO 本来就只描述文件的一部分。
表头前后的空白会先去掉再比较；多行表头以最后一行为准。表头错误优先于「无数据行」（`40006`）报出。

```java
record ExcelImportResult<T>(
        long total,                        // 解析到的数据行数（不含表头）
        long succeeded,
        long failed,                       // 失败行数；一行可能有多条错误，不等于 errors 条数
        List<ExcelRowError> errors,        // 超过 inline-error-limit 时截断
        boolean errorsTruncated,
        @Nullable String errorFileKey)     // 错误行 Excel 的 object key（同步导入恒为 null）
```

需要中间进度或未截断的全部错误时，用带 `ExcelImportObserver` 的重载
`excelImporter.read(inputStream, head, consumer, observer)`。

不提供「一行代码把整表读成 List」的便捷方法——那是 OOM 诱饵。

### 异步导入导出

异步相关类型（`AsyncExcelService`、`ExcelExportRequest`、`ExcelTaskStore`、`ExcelTaskVo` 等）在
`com.shepherdyun.boot.excel.task` 包，0.7.0 及以前在 `com.shepherdyun.boot.excel`，升级时需改 import。

```java
String taskId = asyncExcel.submitExport(ExcelExportRequest.<OrderVo>builder()
        .fileName("订单.xlsx").head(OrderVo.class)
        .pageFetcher(pageNo -> service.page(pageNo, 1000)).build(), currentUserId());

String taskId = asyncExcel.submitImport(file, UserImportDto.class,
        batch -> service.saveBatch(batch), currentUserId());

// 前端轮询：GET /excel/tasks/{taskId} → Result<ExcelTaskVo>
```

`ExcelTaskVo` 含 `status`（`PENDING` / `RUNNING` / `SUCCEEDED` / `FAILED`）、`processed` / `total`
进度，以及完成后的 `downloadUrl`——导出任务指向结果文件，导入任务指向错误行 Excel
（无错误行时为 `null`），形成「下载错误行 → 改完重传」的闭环。错误行 Excel 是全量的，不受 `inline-error-limit` 截断。
导入开始执行即转为 `RUNNING`，每读满 `batch-size` 行更新一次 `processed`；流式解析读完才知道总数，
因此执行中 `total` 为 `-1`。进度写入失败只记日志，不中断导入。
`ownerId` 与 `resultKey` 刻意不在 VO 里：前者泄露他人标识，后者泄露存储布局。

`submitImport` 在返回前就把 `MultipartFile` 转存到临时文件——请求结束后原文件会被清理，
异步线程再读就是空的。导出结果同样先写临时文件再上传，文件内容不进堆；临时文件在任务结束时删除，
因此 `java.io.tmpdir` 要留够空间（排队中的导入文件也在里面）。

任务查询按 `ownerId`（提交时的 Spring Security principal name）判定归属，
**不匹配时返回 `40402 任务不存在` 而非 403**：403 等于确认「该 id 存在但不属于你」，
给了枚举探测的确认信号。

任务跑在专用线程池 `ExcelTaskExecutor` 上，不占用业务 `@Async` 的线程；其上挂着 `MdcTaskDecorator`，
因此日志带得上 traceId。队列满时提交抛 `42901`，任务同时记为 `FAILED`。

**服务重启时任务不会续跑**（取数和入库逻辑是内存里的 lambda，没法恢复）。停机会等执行中的任务收尾，
放弃排队中的。没跑完的任务在心跳过期后按 `FAILED` 返回，`errorMessage` 说明已中断；
导入若已开始执行，前面的批次可能已入库，**入库逻辑应靠唯一键保证重复导入不出错**。

### 异步的前置与 fail-fast

异步能力以「容器中有 `StringRedisTemplate`」为启用信号——任务态存 Redis，没有 Redis 就谈不上异步。
启用后缺 `ObjectStorage`（承载结果文件）或 `SerialNoGenerator`（发任务号）会在**启动时 fail-fast
并指明缺什么**，不同于 `@RepeatSubmit` 缺依赖时的静默失效。只用同步导入导出则不受影响。

任务记录存 Redis（key `shepherd:excel:task:{id}`，TTL 取 `shepherd.excel.task.ttl`），
到期即清理——Redis 丢数时重导一次即可。要持久化就声明自己的 `ExcelTaskStore` Bean 覆盖默认实现；
其中 `heartbeat` / `isAlive` 有默认实现，不覆盖则不做中断判定，任务会一直停在重启前的状态。

内置的任务查询端点是 Starter 首个内置 controller，属基础设施端点、不含业务模型；
设 `shepherd.excel.task.endpoint-enabled=false` 可完全关闭，由下游自行实现。

## 错误码约定

编码规则：`<3 位 HTTP 状态><2 位序号>`，共 5 位；成功码恒为 `0`。

**HTTP 响应状态恒为 200**——码里的 `4xx`/`5xx` 只是语义前缀，不是真实响应状态。前端一律读 body 里的 `code`。

### 分段约定

每段内低两位 **`00~49` 归 Starter、`50~99` 归下游业务**。两侧各有一个值域守卫单测（Starter 的 `CommonResultCodeTest` / `StorageErrorCodeTest`，业务侧对称的 `ResultCodeTest`），合起来保证永不撞码。

`40100~40149` 是「凭证失效需登出」区间，前端据此清登录态并跳登录页。业务侧登录流程内的失败（如密码错误）必须落在 `40150+`，否则会被前端误判成登出。

### 抛业务异常与 cause

`BizException` 提供四个构造器：`(code)`、`(code, message)`、`(code, cause)`、`(code, message, cause)`。**包装底层异常（SDK、解析器、三方库）时务必传 cause**，否则线上只剩一个错误码，无从判断底层哪里出错。

- 响应体的 `message` 只取异常自身的 message；`(code, cause)` 取错误码默认文案，**cause 的任何信息都不会透给调用方**。
- 全局异常处理的日志策略：无 cause → `warn` 一行；有 cause 且为 `4xx` 语义码 → `warn` 一行并附 cause 的类名与 message，不打栈（如伪造 token 可被外部批量触发，打栈会刷屏）；有 cause 且为 `5xx` 语义码 → `error` 带完整栈。

### 码表

| 码 | 含义 | 归属 |
|---|---|---|
| `0` | 成功 | — |
| `40000` | 请求参数错误 | Starter |
| `40001` | 请求体格式错误 | Starter |
| `40002` | 请求参数类型不匹配 | Starter |
| `40003` | 对象存储 key 非法 | Starter |
| `40004` | Excel 表头与模板不匹配 | Starter |
| `40005` | 不支持的文件格式（非 xlsx/xls/csv） | Starter |
| `40006` | 文件为空或无数据行 | Starter |
| `40007` | 模板下拉指定的字段名在 DTO 中不存在 | Starter |
| `40100` | 未认证或登录已失效 | Starter |
| `40101` | 登录凭证无效 | Starter |
| `40102` | 登录已过期 | Starter |
| `40300` | 无权限访问 | Starter |
| `40400` | 资源不存在 | Starter |
| `40401` | 对象不存在 | Starter |
| `40402` | 导入/导出任务不存在（归属不匹配复用此码，不返回 403） | Starter |
| `40500` | 请求方法不支持 | Starter |
| `40900` | 请勿重复提交 | Starter |
| `41300` | 上传文件过大 | Starter |
| `41301` | 导入行数超出 `shepherd.excel.max-rows` | Starter |
| `42900` | 请求过于频繁 | Starter |
| `42901` | 导入导出任务过多（队列已满） | Starter |
| `50000` | 系统繁忙，请稍后再试 | Starter |
| `50001~50004` | 存储上传 / 下载 / 删除 / 预签名失败 | Starter |
| `50005` | Excel 解析失败 | Starter |
| `50006` | Excel 生成失败 | Starter |
| 各段 `50~99` | 下游业务自定义 | 业务 |

## 自动包装

`shepherd.web.wrap-result.enabled=true`（默认）时，controller 直接返回 VO 即可，`ResultBodyAdvice` 自动套上 `Result` 信封：

```java
@GetMapping
public PageData<UserVO> page(UserPageQuery query) {
    return userService.page(query);   // 响应仍是 {"code":0,"message":"ok","data":{...},"traceId":"..."}
}
```

放行规则（任一命中即不包装）：

- 返回类型已是 `Result`（`GlobalExceptionHandler` 的返回值走这条，不会二次包装）；
- 返回类型是 `byte[]` / `Resource` / `StreamingResponseBody`（文件下载）；
- 方法或其声明类标了 `@NoResultWrap`（显式逃生口，用于第三方回调、裸 JSON 导出等）；
- 声明类在 `org.springdoc.*` / `org.springframework.boot.actuate.*` / `org.springframework.boot.webmvc.actuate.*` 下（硬排除，不可配置——包装后 Swagger UI 与 actuator 端点都会失效。Boot 4 的 actuator MVC 端点在 `webmvc.actuate` 包下，0.4.0 及以前漏了这一项，`/actuator/health` 会被包装）；
- `wrap-result.base-packages` 非空且声明类不在其中。

`String` 返回值会被手工序列化成 JSON 并把 `Content-Type` 改为 `application/json`（否则 `StringHttpMessageConverter` 拿到 `Result` 对象会 `ClassCastException`）。`null` / `void` 包成 `data` 为 `null` 的成功响应。

启用 springdoc 时，`ResultSchemaOperationCustomizer` 会把 2xx 响应的 schema 补回一层 `Result`，避免文档失真。

## 覆盖方式

Starter 的每个 Bean 均挂 `@ConditionalOnMissingBean`：下游声明同类型 Bean 即接管，Starter 自动退让，其余零件（`JwtTokenProvider`、`RestAuthEntryPoint` 等）仍可注入复用。

特别地，`SecurityFilterChain` 是**整体接管**——下游一旦声明自己的 `SecurityFilterChain` Bean，Starter 默认链完全不生效，`permit-urls` 等配置项对下游自定义链不再有任何作用（因为它们本来就只是 Starter 默认链读取的输入）。同理，`shepherd.security.permit-urls` 相对其默认值是**整体替换**，不是追加。

默认链对 `ASYNC` / `ERROR` 分发一律放行（`dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()`）：它们是同一请求的再次分发，原始请求已鉴过权，而 JWT 过滤器不在这两种分发上重跑、无状态链也不保存 `SecurityContext`。少了这一行，`SseEmitter` / `Callable` / `DeferredResult` 的结果会在异步分发时被当成未登录拒掉，流式响应被掐断。**下游自定义 `SecurityFilterChain` 时请保留这一行。**

### 排除 springdoc + Swagger UI

`shepherd-spring-boot-starter-web` 把 `springdoc-openapi-starter-webmvc-ui`（含 `org.webjars:swagger-ui`）作为**非 optional** 依赖带入，会进生产 fat jar。生产环境不需要 API 文档时，两件事都要做：

```xml
<dependency>
  <groupId>com.shepherdyun</groupId>
  <artifactId>shepherd-spring-boot-starter-web</artifactId>
  <exclusions>
    <exclusion>
      <groupId>org.springdoc</groupId>
      <artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
    </exclusion>
  </exclusions>
</dependency>
```

```yaml
shepherd:
  security:
    permit-urls: [ ] # 默认放行 /swagger-ui/**、/swagger-ui.html、/v3/api-docs/**；不需要文档时一并清空或改写（List 是整体替换，见上文）
```

只排除依赖不改 `permit-urls`，这三个路径仍在免认证名单里（虽然此时 controller 已经不存在了，实际风险有限，但配置与依赖应当一致）。

## 对象存储 preset 表

三个布尔开关无人记得住，故用预设承载；`shepherd.storage.path-style-access` / `chunked-encoding` / `checksum-compat-mode` 三项显式设置时覆盖预设。

| preset | path-style-access | chunked-encoding | checksum-compat-mode |
|---|---|---|---|
| `aliyun` | false | **false** | true（WHEN_REQUIRED） |
| `r2` | false | true | true（WHEN_REQUIRED） |
| `minio` | **true** | true | true（WHEN_REQUIRED） |
| `aws` | false | true | false（WHEN_SUPPORTED） |

依据（已核对官方文档与 SDK 源码）：

- **阿里云 OSS 不支持 chunked encoding**，而 AWS SDK 默认开启；官方对 Java SDK 2.x 明确要求 `chunkedEncodingEnabled(false)` + `pathStyleAccessEnabled(false)`。
- AWS SDK 的 `requestChecksumCalculation` / `responseChecksumValidation` 默认 `WHEN_SUPPORTED`，会附加 CRC32 校验头，**这是 R2 / MinIO / OSS 等 S3 兼容服务的经典报错来源**；非 AWS 端点一律降为 `WHEN_REQUIRED`。
- `software.amazon.awssdk:s3` **不传递任何同步 HTTP client**（`apache-client` 与 `url-connection-client` 在其 pom 中均为 test scope），必须显式引入 `apache-client`，否则运行时报 "Unable to load an HTTP implementation"。

`endpoint` 前缀与 `provider` 不匹配时启动即 fail fast：`provider=s3` 访问阿里云需要带 `s3.` 前缀的端点（如 `https://s3.oss-cn-hangzhou.aliyuncs.com`），`provider=aliyun` 原生 SDK 则不带前缀（如 `https://oss-cn-hangzhou.aliyuncs.com`）——填反后报出的是 `SignatureDoesNotMatch` 或连接失败，看不出真因，故启动时拦下。

## 阿里云运维前提（非代码可解决，需使用方知悉）

1. AccessKey 必须来自阿里云 RAM，与 AWS 凭证是完全独立的两套体系。`SignatureDoesNotMatch` 最常见的原因即用错凭证体系。
2. **自 2025-03-20 起，新开通 OSS 服务的账号，其中国内地 Bucket 无法通过默认外网域名调用数据操作类 API，必须绑定自定义域名（CNAME）。** 新开账号需先在控制台配置。
3. 服务器时间与标准时间偏差超过 15 分钟，签名请求会被全部拒绝。

## 已知取舍

- **不写容器化集成测试**：Starter 的 `S3ClientsTest` 断言均为 `isNotNull()`，只验证「`aliyun`/`r2`/`minio`/`aws` 四种 preset 都能成功构建 `S3Client`/`S3Presigner`」这条接线，**不验证真实连通性**（未起 MinIO/真实端点）。不要误以为 S3 实现有集成测试覆盖真实读写。
- **阿里云原生实现（`AliyunObjectStorage`）仅有 Mockito 单测覆盖**，无集成测试——阿里云 OSS 没有本地模拟器，真实凭证 IT 需要使用方按需自行验证。
- backend 保留了几个 Testcontainers `*IT`（随本次迁移更新到编译通过），但不纳入本 Starter 的验收门槛，由使用方按需手动 `mvn verify` 运行。
- **存储错误码按 HTTP 语义分散在 `400`/`404`/`500` 三段**，不再是模块连续段。这是有意的取舍：错误码首要服务于「前端该怎么处理」，模块归属由 message + traceId 在日志里追。
- **`ClientIps` 依赖的 `X-Forwarded-For` / `X-Real-IP` 是客户端可伪造的请求头**。没有可信反向代理覆写它们时，`IP` 维度限流（包括 `USER`、`KEY` 取不到值时回落到的 IP）只是「防误触」量级的措施，不具备对抗恶意流量的安全强度。
- **Starter 的 `TaskDecorator` 标了 `@ConditionalOnMissingBean(TaskDecorator.class)`**：下游一旦自定义 `TaskDecorator`，Starter 让位，traceId 透传需下游自行实现。这是必须的——Boot 用 `ObjectProvider` 取唯一 `TaskDecorator`，两个并存会被**静默跳过**，透传双双失效且无任何报错。
- **`@RepeatSubmit` / `@RateLimit` 需要 AOP 与 Redis 同时在场**（`spring-boot-starter-aspectj` + `spring-boot-starter-data-redis`）。缺任一则两个 Aspect 静默不装配——它们是可选增强能力，没有 fail-fast 的理由，但后果是注解写了却不生效，需自行确认依赖到位。
- **全局限流缺 Redis 时启动失败**，与上一条不同：它是使用方显式开启的，静默跳过会让人误以为有防护。
- **限流与防重先于事务和操作日志执行**：被 `@RateLimit` / `@RepeatSubmit` 拒绝的请求不会开启事务，也不产生操作日志，否则刷接口会变成刷库。参数校验失败、无权限等在进入方法前就被拒绝的请求同样不产生操作日志。
- **操作日志不自动拦截 SQL，字段变更由业务代码显式提交**：自动拦截要解析 SQL，解析失败就会漏记，还会给每次更新加一次查询；MyBatis-Plus 自带的 `DataChangeRecorderInnerInterceptor` 也已废弃。绕过应用直接改库的操作记录不到，这类合规要求应使用数据库触发器或 binlog 订阅。
- **操作日志的内置存储不默认开启**：成功日志写失败会让业务回滚，没建表就自动启用会使所有带注解的操作失败。表名和列固定，不可配置；要定制就自己实现 `OperationLogRecorder`。
- **`changes` 列在 PostgreSQL 上用 `TEXT` 而不是 `JSONB`**：主要用法是按 `module` + `biz_id` 查出后整体展示；`JSONB` 拒收 `\u0000`，字段值里混进一个空字符就会让业务回滚。需要按字段查时可在查询里转换。
- **操作日志默认同步写入**：异步写入在进程崩溃时会丢日志，出现改了数据却查不到操作人。要走 MQ 可在自己的 `OperationLogRecorder` 里做，并自行承担丢失风险。
- **操作日志的失败记录使用 `REQUIRES_NEW`**：带注解的方法在外层事务里失败时，会临时多占一个数据库连接，连接池不要配得过小。容器里有多个事务管理器且没有 `@Primary` 时，Starter 无法判断用哪个，会改为直接写入，此时失败日志会随外层事务一起回滚，请给日志表所在的那个标上 `@Primary`。
- **`@OperationLog` 需要 AOP 与 spring-tx 在 classpath 上**（`starter-web` 两者都带），缺任一则静默不装配，注解写了不生效。
- 明确不做：分片上传（由预签名直传绕过）、桶管理、图片处理（厂商特有能力，进 SPI 会撑爆接口）；Starter 不提供上传 REST 接口——鉴权、限流、落库需求各项目不同，那是业务方的事。

## 开发与发布

本仓库是 root 聚合 pom + 9 个子模块的多模块工程，以下命令均在仓库根目录执行，覆盖全部模块：

```bash
mvn test                     # 全量单测，验收门槛
mvn -DskipTests install      # 装进本地仓库 10 个制品（9 子模块 + root 聚合 pom），供本机下游项目联调
mvn deploy -P central        # 签名并发布到 Maven Central（附带 sources + javadoc jar）
```

`central` profile 在 root 聚合 pom、`shepherd-dependencies`、`shepherd-parent` 里**各有一份**：三者继承链互不相通，而 `central-publishing-maven-plugin` 要求 reactor 里每个模块的 deploy 都由它接管，漏一处那个模块就会回落到 `maven-deploy-plugin` 并因没有 `distributionManagement` 失败。插件会把 10 个制品打成一个 bundle 一次性上传，`autoPublish=true` + `waitUntil=published`，命令返回成功即已发布。

Central 要求非 pom 打包的制品必须带 `-sources.jar` 与 `-javadoc.jar`。5 个薄 starter 没有源码，source/javadoc 插件不会产出 jar，因此它们把 `shepherd.empty-docs-jar.phase` 置为 `package`，由 `shepherd-parent` 的 `central` profile 补两个空 jar（Spring Boot 官方薄 starter 同此）。

### 本机发布的一次性准备

1. **命名空间**：在 [central.sonatype.com](https://central.sonatype.com) 的 Namespaces 里添加 `com.shepherdyun`，按提示在 `shepherdyun.com` 的 DNS（Cloudflare）加一条 TXT 记录完成验证。
2. **Central 凭证**：View Account → Generate User Token，写进 `~/.m2/settings.xml`：
   ```xml
   <server>
     <id>central</id>
     <username>token 用户名</username>
     <password>token 密码</password>
   </server>
   ```
3. **GPG 密钥**：`gpg --full-generate-key` 生成后，把公钥发到 keyserver，Central 用它校验签名：
   ```bash
   gpg --keyserver keyserver.ubuntu.com --send-keys <KEY_ID>
   ```
   私钥与口令务必备份，丢了就无法再以同一身份签名。

### CI 发布

打 `v*` tag 会触发 `.github/workflows/publish.yml` 跑单测并发布。需要先在仓库 Secrets 里配置 `CENTRAL_TOKEN_USERNAME`、`CENTRAL_TOKEN_PASSWORD`、`GPG_PRIVATE_KEY`（`gpg --armor --export-secret-keys <KEY_ID>` 的完整输出）、`GPG_PASSPHRASE`。

```bash
V=x.y.z   # 填新版本号
OLD=$(mvn -q help:evaluate -Dexpression=project.version -DforceStdout)   # 读出当前版本号
mvn versions:set -DnewVersion=$V -DprocessAllModules=true
grep -rnF "$OLD" --include=pom.xml . | grep -v target   # 应为空，确认无漏改
mvn versions:commit                                      # 删除 *.versionsBackup
git commit -am "chore(release): 版本号升级至 $V" && git tag v$V && git push --follow-tags
```

一次升版共 10 个 pom、11 处版本号：root、`shepherd-dependencies`、`shepherd-parent` 各自的 `<version>`，`shepherd-parent` 里 import BOM 的字面量版本，以及 7 个子模块的 `<parent><version>`。

**`-DprocessAllModules=true` 不能省。** `versions:set` 默认只改「坐标与当前项目相同」的项目，以及 `<parent>` 指向它的模块。而本仓库的三个顶层 pom 互不继承：root 只是 `<modules>` 聚合器（parent 是 `spring-boot-starter-parent`），子模块的 parent 是 `shepherd-parent`，`shepherd-dependencies` 没有 parent。不加这个参数，在根目录执行只会改 root 一个文件，其余模块全部 `SKIPPED`，构建照样显示 `BUILD SUCCESS`，很容易误以为改完了。加上后插件会处理 reactor 里所有模块，import BOM 那处字面量（`processDependencyManagement` 默认开启）也会一并更新；手改时这处必须与 `shepherd-parent` 自身的 `<version>` 同动。

**Central 上的版本发布后不可删除、不可覆盖**。发错只能递增版本号，所以第一次走流程建议先发 `-RC1` 之类的预发布版本。用本机 Maven 配置的阿里云镜像时带上 `-P home`。
