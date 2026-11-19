# AGENT.md —— 给 AI coding 工具的项目约定

> 本文件是给任何在本仓库写代码的 AI agent 的守则。人在 `每日计划.md` 第 0 节定了验收标准，这里是你执行时的技术约定。

## 真源（改之前先读）

- **接口契约**：`frontend/docs/api.md` 是唯一真源。路径、字段、错误码、HTTP 状态码以它为准；改契约先改它。
- **设计决策**：`Day11-标签系统设计决策.md` 等文档记录了已定的取舍，不要推翻已确认的决策（如：删除标签返回 2004 拒绝而非级联删除）。
- **二期 AI 模块**：`docs/CodeMark-AI模块计划.md` 是唯一真源（2026-11-15 按最终需求整体重写）；
  `每日工程/ADR-019-MCP接入方式选型.md` **已被取代，仅留档**，不得据此实现。

## 二期 AI 模块 · 三条不可违反的不变式

（计划见 `docs/CodeMark-AI模块计划.md` §0；未开始实施时也适用 —— 任何涉及 AI / 管线的改动都要先过这三条）

1. **AI 无 DB 直连、无文件直连**。所有读写经唯一 `ToolExecutor` → 网关 / 存储接口 → 目标服务；
   Python 不解析 JWT，只原样透传 `Authorization`。出现 `DataSource` / `JdbcTemplate` / 第二处出站 HTTP = 红灯。
2. **AI 的能力边界 = 业务的权限边界**。身份由网关裁决，不接受模型自报 `userId`；
   manifest 里的权限标签只过滤可见性、**不是授权**；**唯一例外**是审核的系统动作
   （Java 内部入口 + `operator_id=0`），它不对外暴露、不携带用户 JWT 越权。
3. **依据缺失转人工，绝不静默放行**；所有不可逆写由 Java 控制面执行，AI 只出判定与建议。
   创作者采纳类写操作经确认门（`dryRun` → 签名确认 token）；系统动作必须可撤销、带证据、留审计。

**红线**：不得为了接入 AI 框架升级 Spring Boot / Spring Cloud 版本（版本约束仍成立，见计划 §2.1）。

## 异常与错误码（2026-09-21 起，强制）

**抛业务异常只准用 ErrorCode 枚举，禁止手写魔法数字：**

```java
// ✅ 正确：code / 文案 / HTTP 状态全部来自枚举，单一事实源
throw new BusinessException(ErrorCode.TAG_DUPLICATE);

// ❌ 禁止：数字和文案在抛出点各抄一遍，必然漂移
throw new BusinessException(2003, "标签已存在");
```

- 新增错误码：在 `common/.../exception/ErrorCode.java` 加一行（code + 文案 + HttpStatus），并同步 `api.md 0.5` 错误码表。
- 枚举缺失某个 code 时，禁止临时用数字构造绕过——先补枚举。

## 公开路径（2026-09-21 起，强制）

**新增/调整匿名可访问的接口：只去 `common/.../auth/PublicPaths.java` 加一行规则，不碰任何 yml。**

```java
// PublicPaths 的 RULES 清单：method 为 null = 任意方法公开；"GET" = 只读公开
new Rule("GET", "/api/content/comments"),
```

- 网关放行和各服务内拦截器都从这一份规则取值，**任何服务 yml 里不得再出现白名单/放行路径配置**。
- 放行前想清楚方法语义：只读公开用 `"GET"`，登录注册类才用 `null`。

## 代码红线（来自 每日计划.md 第 0 节，验收时逐条检查）

1. 主流程方法体不超过 5 行，超出的拆私有方法，方法名要能当注释读。
2. 不许出现超过 1 层的 `if` 嵌套；异常一律卫语句先 `throw`，不用 `else`。
3. 正确性不许依赖应用层单条 `if`：唯一性/并发冲突必须有数据库唯一索引兜底，应用层只做「快速失败 + catch `DuplicateKeyException` 翻译」。
4. 每个 if / try / for 都要能回答「去掉它会出什么事」，答不出来就是冗余，删掉。
5. Controller 不写业务；DTO 字段清单就是白名单，不许拿 Entity 接请求体。

## 必错必查（MyBatis / Spring 实战坑）

- `IN` 条件传空集合会生成 `IN ()`（SQL 语法错误），必须卫语句拦掉。
- 更新多对多用差集增量（`TagBindingDiff`），不要全删全插。
- 列表带关联数据用两段式 + 内存 `groupingBy`，禁止在 for 循环里查库（N+1）。
- 联表 COUNT 过滤 `content.status = 1` 时写在 LEFT JOIN 的 ON 子句，不能写 WHERE。
- Mapper XML 放 `src/main/resources` 下与接口同包名的目录，**绝不放 `src/main/java`**（Maven 不打包，且会与正式 XML 同 namespace 冲突）。
- 雪花 ID 是 19 位 Long：实体用 `Long`，序列化交给 common 的 `JacksonConfig`（ToStringSerializer），前端拿到的必须是 string。

## Git 提交规范（2026-09-21 起，强制）

**用 Conventional Commits 格式，描述用中文：**

```
<type>(<scope>): <中文描述，一行说清做了什么>

[可选 body：动机、要点、影响面]
```

- 常用 type：`feat`（新功能）、`fix`（修 bug）、`refactor`（重构，不改行为）、`docs`（文档）、`chore`（构建/工具）、`test`（测试）。
- scope 用模块名：`common` / `gateway` / `user` / `content` / `interaction` / `build`。
- 示例：`feat(content): 实现 Day11 标签系统（CRUD + 差集绑定）`、`refactor(common): 错误码收敛为 ErrorCode 单一事实源`。
- 一个提交只装一个逻辑变更；文档与代码分开提交。提交前全量构建必须绿。

## 构建与测试

```bash
# 全量构建（含测试），产物在 codemark-parent/
sh .workbuddy/bin/mvn17.sh clean install
# 只跑某个模块
sh .workbuddy/bin/mvn17.sh -pl content-service test
```

- common 改动后必须先 `install`，否则单模块测试会解析到本地仓库的旧 common jar。
- 交付前红灯清单：全量构建绿 + 不引入新的魔法数字 code + 不新增 yml 白名单。
