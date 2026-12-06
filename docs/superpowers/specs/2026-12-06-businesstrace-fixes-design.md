# BusinessTrace 问题修复设计

日期：2026-12-06
状态：待批准

## 意图与原因

项目经实测存在三类问题：正确性 bug（root span 取错、链路详情页缺失）、可观测性缺陷（ES 故障被吞、页面误报"暂无数据"）、工程与文档缺失（Java 版本矛盾、UI 体验差、无操作手册与技术文档）。目标是让这个"轻量级链路跟踪平台"真正可用、可维护、可交接。

## 目标

- 修复实测确认的 P0 问题（root span、详情页、错误处理、Java 版本）
- 改善平台 UI 体验（局部刷新、JSON 展示、状态列、分页/筛选）
- 补齐操作手册与技术文档
- 工程整改：超时、日志、配置一致性、重复代码

## 非目标 / 反目标

- **不**改成前后端分离架构（保持 Thymeleaf 单体、"轻量级"定位）
- **不**引入 Elasticsearch Java Client 等新重依赖（继续用 RestTemplate）
- **不**追求生产级高可用（如 ES 熔断降级、异步批量上报仅做最小改动）
- 不破坏现有对外 API（`@TraceMethod`、配置项、ES 文档结构保持不变）

## 约束

- 必须能在系统 JDK 8 下编译通过（用户选 A：真 Java 8 兼容）
- 代码中的 `List.of` / `Map.of` 全部替换为 Java 8 等价写法
- ES 文档结构与查询字段保持不变，确保新旧数据兼容

## 方案（Approaches）

### 方案 A：真 Java 8 兼容（用户已选）

把所有 Java 9+ API 降级为 Java 8 写法，pom 与文档统一为 1.8。

- **取舍**：改动文件多（SDK + Platform 全部源码），但换来"README 承诺的 Java 1.8+ 是真的"，系统默认 JDK 即可构建。
- 为什么不选 B（要求 Java 11+）：机器默认 JDK 8 将永远无法构建，且 README 长期声称 1.8+，属于虚假承诺。

### UI 方案：保留 Thymeleaf，前端增强

在 `trace-list.html` 内用少量原生 JS + Bootstrap 实现局部刷新、JSON 折叠、详情抽屉，不引入前端构建工具。

- **取舍**：体验提升有限于 SPA，但符合"轻量级、零构建"定位，改动可控。
- 为什么不前后端分离：违背项目核心定位，引入 node 工具链，维护成本翻倍。

### 详情页方案：Thymeleaf 新页面 + 调用树

新增 `/traces/{traceId}` 路由与 `trace-detail.html`，用现有 `getTraceById()` 数据渲染层级调用树（按 parentSpanId 构建）。

- **取舍**：需要新增模板与少量 JS，但把已有死代码接上，成本最低、价值最大。

## 设计

### 1. Java 8 兼容

- `List.of(...)` → `Arrays.asList(...)`；单元素用 `Collections.singletonList(...)`
- `Map.of(k,v)` → 用 `LinkedHashMap` 构造或 `Collections.singletonMap(...)`（多 kv 时手写 put）
- `Instant` 等 Java 8 API 保留
- platform pom 移除 `<source>9</source><target>9</target>`，由父 pom `<java.version>1.8</java.version>` 统一管理
- 根 README、SDK README、Platform README 中"编译目标 Java 9"全部改为 1.8

### 2. 修 root span 取值（TraceService.parseTraceSummaries）

当前：按开始时间倒序去重，取第一条（最新开始的子 span）当 root。
改为：对每个 traceId，优先取 `parent_span_id` 为空或缺失的 span 作为 root 信息；若整批都没有根 span，则退回按开始时间最早的一条。spanCount 仍累加所有 span。status 以根 span 为准。

### 3. 链路详情页

- TraceController 新增 `@GetMapping("/{traceId}")` 返回 `trace-detail`
- 调用 `getTraceById()` 拿全部 span，按 parentSpanId 构建树形结构传给模板
- `trace-detail.html`：展示 span 层级（缩进 + 连线）、服务/方法/耗时/状态/入参/出参/错误，支持折叠
- 列表页 Trace ID 改为可点击链接

### 4. 错误处理与超时

- `TraceService` 的 4 个方法：抽取公共 `postSearch(query)` 方法，统一 RestTemplate 调用
- 用 `RestTemplateBuilder` 或手动设置连接/读取超时（如 connect 2s / read 5s）
- 异常用 slf4j 记录，不 `printStackTrace`；抛给 controller 或返回带错误标记的结果
- 页面增加错误横幅：当 ES 不可达时显示"无法连接 Elasticsearch"而非"暂无链路数据"

### 5. UI 体验

- 自动刷新：改 `setInterval` 用 fetch 拉取 `/traces` 的片段（或重新渲染 tbody），不整页 reload；保留筛选条件与滚动位置
- 刷新间隔统一为 30s（与 UI 文案一致）
- JSON 入参/出参：用 `<pre>` + 折叠，限制高度，避免撑爆行高
- 状态列：用 badge，避免换行挤压
- 暴露 `limit` 为分页/每页条数控件；增加按错误信息/耗时筛选入口
- 引入本地 Bootstrap（或保留 CDN 但加 SRI），离线可用

### 6. 文档

- `docs/操作手册.md`：面向使用者，含安装、配置、SDK 接入、日常查询、故障排查、截图占位
- `docs/技术文档.md`：面向开发者，含架构、数据流、数据模型（ES 字段表）、索引模板、模块说明、扩展点
- 修 README 三处不一致：30s、index 配置、Java 1.8
- 清理无效配置：`management.otlp.*`（无依赖支撑）、`application.properties.back`

### 7. 其他工程整改

- `AppConfig`：移除自定义 ObjectMapper bean（用 Spring Boot 自动配置），避免覆盖问题
- `TraceController`：删未使用的 `PathVariable` import 与无用 model 属性
- SDK `TraceAutoConfiguration`：`traceRestTemplate` 的命名与注入说明补进文档
- 补单元测试：`TraceService` 解析逻辑、`TraceController` 路由（用 mock ES / MockMvc）

## 实施顺序（供 writing-plans 细化）

1. Java 8 兼容（编译通过是前提）
2. root span 修复 + 测试
3. 错误处理与超时 + 测试
4. 详情页 + 列表链接
5. UI 增强
6. 文档
7. 工程清理 + 最终验证（JDK 8 构建、启动、截图、端到端链路）

## 验证标准

- `JAVA_HOME=系统JDK8 ./mvnw clean package -DskipTests` 成功
- 系统 JDK 8 下 java -jar 能启动，访问 /traces 返回 200
- mock ES 造根+子 span，列表显示根服务/方法/错误状态
- ES 不可达时页面显示明确错误横幅，日志无 printStackTrace
- 详情页可访问，显示调用树
- 截图确认 UI 无挤压、可折叠、刷新不跳顶
