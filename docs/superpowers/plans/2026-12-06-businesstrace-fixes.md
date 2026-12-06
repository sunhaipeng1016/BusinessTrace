# BusinessTrace 问题修复 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 修复 BusinessTrace 实测确认的正确性 bug、可观测性缺陷、UI 体验问题，并补齐文档与工程整改，使项目在 JDK 8 下可构建、可运行、可交接。

**Architecture:** 保持 Spring Boot 2.5.15 + Thymeleaf 单体架构，SDK 与 Platform 双模块。Platform 用 RestTemplate 查 ES，解析为 TraceSummary/Span 模型渲染。修复集中在 TraceService 的查询/解析逻辑、TraceController 路由、trace-list.html 前端、以及文档。

**Tech Stack:** Java 8, Spring Boot 2.5.15, Maven (mvnw), Thymeleaf, Bootstrap 5, Elasticsearch 7.x/8.x (REST), JUnit 5 + MockMvc

**Spec:** `docs/superpowers/specs/2026-12-06-businesstrace-fixes-design.md`

## Global Constraints

- 系统 JDK 8 下 `./mvnw clean package -DskipTests` 必须成功；源码不得包含 `List.of` / `Map.of` / `Set.of` 等 Java 9+ API
- 保持 `@TraceMethod` 注解、配置项、ES 文档结构不变，新老数据兼容
- 不引入前后端分离、不引入 ES 官方 Java Client 等新重依赖
- ES 查询字段（`trace_id`、`service.name.keyword`、`name.keyword`、`start_time_unix_nano`、`duration`、`status.code`、`attributes.*`）保持不变
- 所有日志用 slf4j，禁止 `System.err.println` / `printStackTrace`

## Review Focus

- ES 不可达（Connection refused）：页面应显示明确错误横幅，不能误报"暂无链路数据" → Task 3 加 `searchTraces_whenEsDown_throwsEsException` 测试
- 根 span 缺失（一批 span 全带 parent_span_id）：应退回最早开始的 span 作 root → Task 2 加 `parseTraceSummaries_fallsBackToEarliestSpan`
- status 字段混用 `OK`/`0`/`ERROR`：判断逻辑应统一 → Task 2 加 `parseTraceSummaries_statusFromRootSpan`
- 时间边界（lastHours=24、空 traceId）：查询参数不应越界或误命中 → Task 2 加 `buildSearchQuery_*` 测试
- 详情页 traceId 不存在：应返回空列表并显示"未找到"而非 500 → Task 4 加 controller 测试

---

### Task 1: Java 8 兼容

**Files:**
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/service/TraceService.java:40-213`
- Modify: `business-trace-platform/pom.xml:36-42`
- Modify: `README.md:110`, `business-trace-sdk/README.md:68-70`, `business-trace-platform/README.md:83`

**Interfaces:**
- Consumes: 无（第一个任务）
- Produces: `TraceService` 在 Java 8 下可编译；所有 public 方法签名不变

- [ ] **Step 1: 替换 TraceService 中所有 Java 9 集合工厂**
  - `List.of(MediaType.APPLICATION_JSON)` → `Collections.singletonList(MediaType.APPLICATION_JSON)`
  - `Map.of(k,v)` → `Collections.singletonMap(k,v)`（多 kv 用 `LinkedHashMap` + put）
  - 嵌套 `Map.of("term", Map.of("trace_id", traceId))` 等，逐层替换为 `singletonMap`
  - `Map.of("match_all", Map.of())` → `singletonMap("match_all", Collections.emptyMap())`
  - 外层 `Map.of("query", query, "size", limit, "sort", ...)` → `LinkedHashMap` put 三次

- [ ] **Step 2: 移除 platform pom 的 java 9 覆盖**
  删除 `<plugin>maven-compiler-plugin` 整段（含 `<source>9</source><target>9</target>`），由父 pom 的 `<java.version>1.8</java.version>` 统一管理

- [ ] **Step 3: 修文档中的 Java 版本声明**
  三处 README 的"编译目标 Java 9"全部改为"Java 1.8"

- [ ] **Step 4: 用系统 JDK 8 验证全量构建**
  ```bash
  export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-1.8.jdk/Contents/Home
  ~/project/Java/BusinessTrace/mvnw -f ~/project/Java/BusinessTrace/pom.xml clean package -DskipTests
  ```
  Expected: `BUILD SUCCESS`，platform 与 sdk 两个模块均编译通过

- [ ] **Step 5: Commit**
  `git commit -m "fix: 降级 Java 9 API 至 Java 8，统一 pom 与文档版本声明"`

---

### Task 2: 修 root span 取值 + 单测

**Files:**
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/service/TraceService.java:216-270` (parseTraceSummaries)
- Test: `business-trace-platform/src/test/java/com/github/sunhaipeng/businesstrace/service/TraceServiceTest.java`

**Interfaces:**
- Consumes: Task 1 的 Java 8 兼容 `TraceService`
- Produces: `parseTraceSummaries(JsonNode)` 私有方法（通过 `searchTraces` 间接测试）；修复后 root 信息来自根 span

- [ ] **Step 1: 写失败测试 - 根 span 优先**
  在 `TraceServiceTest` 中构造 mock ES 响应（用 MockRestServiceServer 或 mock RestTemplate）：
  - traceId=T1，两个 span：子 span (parent_span_id=SP1, service=payment, name=Pay, start=200, duration=50, status=OK)；根 span (parent_span_id="", service=order, name=CreateOrder, start=100, duration=120, status=ERROR, error.message=库存不足)
  - 调用 `searchTraces(null,null,null,null,null,Instant.now(),Instant.now(),10)`
  - assert `result.get(0).getRootServiceName()=="order"`，`getRootOperationName()=="CreateOrder"`，`getStatus()=="ERROR"`，`getErrorMessage()=="库存不足"`，`getSpanCount()==2`

- [ ] **Step 2: 写失败测试 - 无根 span 时回退最早**
  构造两个 span 都带非空 parent_span_id（start=200 和 start=100），assert root 取 start=100 那条

- [ ] **Step 3: 写失败测试 - status 统一**
  根 span status.code="0" 时，assert summary.status=="OK"（走统一映射）

- [ ] **Step 4: 运行测试确认失败**
  ```bash
  export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-1.8.jdk/Contents/Home
  ~/project/Java/BusinessTrace/mvnw -f ~/project/Java/BusinessTrace/pom.xml -pl business-trace-platform test -Dtest=TraceServiceTest
  ```
  Expected: FAIL（当前实现取最新子 span）

- [ ] **Step 5: 实现 parseTraceSummaries 修复**
  两遍扫描：第一遍按 traceId 分组，记录每个 span 的 JsonNode；第二遍对每组选根 span（parent_span_id 为空/缺失/""/null）作 root 信息 source；若无根 span 则选 `start_time_unix_nano` 最小者。status 映射：`OK`/`0` → `OK`，其余 → `ERROR`。spanCount = 组内 span 总数。入参/出参/错误从 root span 提取。

- [ ] **Step 6: 运行测试确认通过**
  同 Step 4 命令，Expected: PASS（3 个测试全过）

- [ ] **Step 7: Commit**
  `git commit -m "fix: 正确选取根 span 作为链路摘要，兼容 status 0/OK/ERROR"`

---

### Task 3: 错误处理、超时与错误横幅

**Files:**
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/service/TraceService.java:15-171` (4 methods)
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/controller/TraceController.java:27-60`
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/config/AppConfig.java`
- Modify: `business-trace-platform/src/main/resources/templates/trace-list.html:24-31`

**Interfaces:**
- Consumes: Task 2 的 TraceService
- Produces: `TraceService` 抛 `TraceSearchException`（自定义 RuntimeException）；controller 捕获后向 model 加 `errorMessage`

- [ ] **Step 1: 写失败测试 - ES 故障抛异常**
  在 `TraceServiceTest` 中 mock RestTemplate 抛 `ResourceAccessException`，assert `assertThrows(TraceSearchException.class, () -> service.searchTraces(...))`

- [ ] **Step 2: 创建 TraceSearchException**
  在 `com.github.sunhaipeng.businesstrace.exception` 包新建 `TraceSearchException extends RuntimeException`，构造器 `(String message, Throwable cause)`

- [ ] **Step 3: 抽取公共查询方法 + 超时**
  在 `TraceService` 中：
  - 新建 `private String postSearch(Map<String,Object> query)`：构建 headers、`HttpEntity`，用带超时配置的 `RestTemplate` 发 POST，返回 body 或抛 `TraceSearchException`
  - `RestTemplate` 用 `RestTemplateBuilder` 设置 `setConnectTimeout(2000)` 和 `setReadTimeout(5000)`（在 AppConfig 的 bean 中统一配置）
  - 删除 4 个方法里重复的 headers/try-catch 代码，改为调用 `postSearch`
  - 4 个 public 方法签名不变，内部不再吞异常（getServiceNames 除外，它失败时返回空列表但用 log.warn 记录，避免整页崩）

- [ ] **Step 4: Controller 捕获异常**
  `TraceController.listTraces` 用 try-catch 包住 service 调用，catch `TraceSearchException` 后 `model.addAttribute("errorMessage", e.getMessage())`，traces 设为空列表

- [ ] **Step 5: 页面错误横幅**
  在 `trace-list.html` 筛选卡片上方加：
  ```html
  <div class="alert alert-danger" th:if="${errorMessage}" th:text="${errorMessage}"></div>
  ```

- [ ] **Step 6: AppConfig 移除自定义 ObjectMapper，配置超时 RestTemplate**
  删除 `@Bean ObjectMapper objectMapper()`（让 Spring Boot 自动配置生效）；在 `restTemplate()` bean 中用 `RestTemplateBuilder` 设超时（注入 `RestTemplateBuilder`）

- [ ] **Step 7: 运行测试确认通过**
  ```bash
  ~/project/Java/BusinessTrace/mvnw -f ~/project/Java/BusinessTrace/pom.xml -pl business-trace-platform test
  ```
  Expected: PASS

- [ ] **Step 8: 端到端验证 ES 故障场景**
  停掉 mock ES（若在运行），启动平台，`curl http://localhost:8088/traces`，确认 HTML 含 `无法连接` 错误横幅且不含"暂无链路数据"误导文案

- [ ] **Step 9: Commit**
  `git commit -m "fix: ES 故障显式报错，统一超时与日志，移除 ObjectMapper 覆盖"`

---

### Task 4: 链路详情页 + 列表链接

**Files:**
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/controller/TraceController.java`
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/service/TraceService.java` (parseSpans 补 parentSpanId/status)
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/model/Span.java` (加 parentSpanId, status, spanCount)
- Create: `business-trace-platform/src/main/resources/templates/trace-detail.html`
- Modify: `business-trace-platform/src/main/resources/templates/trace-list.html:96`
- Test: `business-trace-platform/src/test/java/com/github/sunhaipeng/businesstrace/controller/TraceControllerTest.java`

**Interfaces:**
- Consumes: Task 3 的 TraceService（getTraceById 已存在）
- Produces: `GET /traces/{traceId}` 路由；model 属性 `traceId`（String）、`spans`（List\<Span\>，按 parentSpanId 建树）、`errorMessage`（可选）

- [ ] **Step 1: Span 模型加字段**
  加 `private String parentSpanId;` 和 `private String status;` 及 getter/setter

- [ ] **Step 2: parseSpans 补字段**
  从 `_source` 读 `parent_span_id` 和 `status.code` 填到 Span

- [ ] **Step 3: 写失败测试 - 详情页路由**
  MockMvc GET `/traces/T1`，mock service 返回两个 span（根+子），assert view name `trace-detail`，model 含 `spans` 且 size=2

- [ ] **Step 4: 写失败测试 - traceId 不存在**
  MockMvc GET `/traces/NOTFOUND`，mock service 返回空列表，assert view `trace-detail` 且 model.spans 为空（页面显示"未找到"）

- [ ] **Step 5: 运行测试确认失败**
  `mvnw -pl business-trace-platform test -Dtest=TraceControllerTest`，Expected: FAIL（路由不存在）

- [ ] **Step 6: 实现 controller 路由**
  ```java
  @GetMapping("/{traceId}")
  public String getTraceDetail(@PathVariable String traceId, Model model) {
      try {
          model.addAttribute("spans", traceService.getTraceById(traceId));
      } catch (TraceSearchException e) {
          model.addAttribute("errorMessage", e.getMessage());
          model.addAttribute("spans", Collections.emptyList());
      }
      model.addAttribute("traceId", traceId);
      return "trace-detail";
  }
  ```

- [ ] **Step 7: 创建 trace-detail.html**
  复用 trace-list.html 的 nav 与 Bootstrap 引入；展示 traceId、错误横幅；表格每行按 parentSpanId 缩进（`th:style="'padding-left:' + (${span.parentSpanId} ? 2rem : 0)`），列：Span ID/父 Span/服务/方法/开始时间/耗时/状态/入参/出参/错误；JSON 用 `<pre>` 折叠；空 span 时显示"未找到该 Trace ID 的链路数据"

- [ ] **Step 8: 列表页 Trace ID 改为链接**
  `trace-list.html:96` `<td th:text="${trace.traceId}">` → `<td><a th:href="@{/traces/{id}(id=${trace.traceId})}" th:text="${trace.traceId}"></a></td>`

- [ ] **Step 9: 运行测试确认通过**
  `mvnw -pl business-trace-platform test -Dtest=TraceControllerTest`，Expected: PASS

- [ ] **Step 10: Commit**
  `git commit -m "feat: 新增链路详情页与调用树展示，列表 Trace ID 可点击"`

---

### Task 5: UI 体验增强

**Files:**
- Modify: `business-trace-platform/src/main/resources/templates/trace-list.html`
- Modify: `business-trace-platform/src/main/resources/templates/trace-detail.html`

**Interfaces:**
- Consumes: Task 4 的两个页面
- Produces: 局部刷新脚本、JSON 折叠组件、状态 badge、limit 控件

- [ ] **Step 1: 去掉整页 reload，改局部刷新**
  把 `setInterval(() => location.reload(), 5000)` 改为 `setInterval(refreshList, 30000)`；`refreshList()` 用 `fetch('/traces' + location.search, {headers:{'X-Requested-With':'fetch'}})` 取回 HTML，用 DOMParser 提取 `<tbody>` 内容替换当前 tbody，保留滚动位置与筛选表单值

- [ ] **Step 2: 统一刷新间隔文案**
  UI 标签保持"自动刷新(30s)"，与 30000ms 一致

- [ ] **Step 3: JSON 入参/出参/错误折叠展示**
  在两页中把 `<span th:text>` 改为 `<pre class="json-block" style="max-height:6rem;overflow:auto">`，配 CSS `white-space:pre-wrap;word-break:break-all;font-size:0.8em`

- [ ] **Step 4: 状态 badge**
  `trace-list.html:114-116` 改为 `<span class="badge bg-success" th:if="${trace.status=='OK'||trace.status=='0'}">成功</span>` / `<span class="badge bg-danger" th:unless>失败</span>`，避免换行挤压

- [ ] **Step 5: 暴露 limit 控件**
  筛选表单加 `<select name="limit">`（10/20/50/100），默认 50，与 controller 的 `limit` 参数对应

- [ ] **Step 6: 本地 Bootstrap + SRI**
  保留 CDN 但加 `integrity` 与 `crossorigin` 属性；或下载 bootstrap.min.css/js 到 `src/main/resources/static/` 并改本地引用（二选一，推荐本地以保证离线可用）

- [ ] **Step 7: 截图验证**
  启动平台 + mock ES，`/Applications/Google Chrome.app/Contents/MacOS/Google Chrome --headless --screenshot=/tmp/bt-ui-fixed.png --window-size=1440,900 http://localhost:8088/traces`，查看截图确认无挤压、状态 badge 单行、Trace ID 可点

- [ ] **Step 8: Commit**
  `git commit -m "feat: 局部刷新、JSON 折叠、状态 badge、limit 控件，优化列表体验"`

---

### Task 6: 操作手册与技术文档

**Files:**
- Create: `docs/操作手册.md`
- Create: `docs/技术文档.md`
- Modify: `README.md`, `business-trace-platform/README.md`

**Interfaces:**
- Consumes: Task 1-5 的最终实现
- Produces: 面向使用者的操作手册与面向开发者的技术文档

- [ ] **Step 1: 写 docs/操作手册.md**
  内容：环境准备（JDK 8、Maven、ES）、SDK 接入（依赖/配置/注解）、Platform 启动、日常查询（按 Trace ID/服务/方法/时间/limit）、查看链路详情、故障排查（连不上 ES、无数据、traceId 不传播）、FAQ

- [ ] **Step 2: 写 docs/技术文档.md**
  内容：架构图（mermaid）、数据流、模块职责（SDK/Platform）、数据模型（ES 字段表含 parent_span_id/status.code）、ES 索引模板（完整 curl）、查询逻辑说明（root span 选取）、扩展点（自定义 Reporter、传播协议）

- [ ] **Step 3: 修 README 三处不一致**
  - 根 README:102 自动刷新"30秒"与实际一致（已一致，确认）
  - 根 README:26 ES 前置要求保留
  - Platform README:45-56 补 `business.trace.elasticsearch.index` 默认值说明（application.properties 中未显式配置时用默认 otel-traces）
  - 根 README:113 文档段落加两个新文档链接

- [ ] **Step 4: 清理无效配置**
  删除 `business-trace-platform/src/main/resources/application.properties:7-10` 的 `management.otlp.*`（无依赖支撑）；删除 `business-trace-sdk/src/main/resources/application.properties.back`

- [ ] **Step 5: Commit**
  `git commit -m "docs: 新增操作手册与技术文档，清理无效配置"`

---

### Task 7: 工程清理与最终验证

**Files:**
- Modify: `business-trace-platform/src/main/java/com/github/sunhaipeng/businesstrace/controller/TraceController.java`
- Modify: `business-trace-sdk/src/main/java/com/github/sunhaipeng/businesstrace/sdk/autoconfigure/TraceAutoConfiguration.java`
- Modify: README files (补充 traceRestTemplate 注入说明)

**Interfaces:**
- Consumes: Task 1-6 全部
- Produces: 干净的 controller、完整文档、全量验证通过

- [ ] **Step 1: Controller 清理**
  删除 `TraceController.java:9` 未使用的 `PathVariable` import；删除 `model.addAttribute("currentTime", ...)`（模板未用）；确认 `limit` 属性模板已用（Task 5 加了 limit 控件）

- [ ] **Step 2: 文档补 traceRestTemplate 注入说明**
  SDK README 的"注意事项"补：多个 RestTemplate bean 时须用 `@Qualifier("traceRestTemplate")` 注入

- [ ] **Step 3: 全量构建（JDK 8）**
  ```bash
  export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-1.8.jdk/Contents/Home
  ~/project/Java/BusinessTrace/mvnw -f ~/project/Java/BusinessTrace/pom.xml clean package
  ```
  Expected: BUILD SUCCESS，所有测试通过

- [ ] **Step 4: 端到端验证（mock ES）**
  启动 mock ES（造根+子 span）、启动平台、访问列表页与详情页、截图，确认：
  - 列表显示根服务/方法/错误状态（不是子 span）
  - 详情页显示调用树
  - ES 断开时显示错误横幅
  - 自动刷新 30s 且页面不跳顶

- [ ] **Step 5: 最终 Commit**
  `git commit -m "chore: 工程清理与全量验证"`
