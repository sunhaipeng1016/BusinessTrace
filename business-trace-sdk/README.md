# Business Trace SDK

轻量级业务链路跟踪 SDK，基于 Spring Boot 和 AOP 实现，自动采集方法调用的入参、出参、错误信息和耗时，并直接上报到 Elasticsearch。

> 完整接入指南见[操作手册](../docs/操作手册.md)，架构与数据模型见[技术文档](../docs/技术文档.md)。

## 特性

- **零侵入**：`@TraceMethod` 注解即可自动跟踪
- **自动采集**：入参、出参、异常、耗时
- **分布式追踪**：HTTP、Dubbo、异步线程池场景自动传播 traceId
- **自定义上下文**：`TraceContext` 添加业务信息
- **兼容性**：Java 1.8+，Spring Boot 2.x

## 快速开始

### 1. 引入依赖

```xml
<dependency>
    <groupId>com.github.sunhaipeng</groupId>
    <artifactId>business-trace-sdk</artifactId>
    <version>0.0.3-SNAPSHOT</version>
</dependency>
```

### 2. 配置

```yaml
business:
  trace:
    enabled: true
    service-name: your-service-name
    elasticsearch:
      uri: http://localhost:9200
      index: otel-traces
```

各配置项的类型、默认值与说明见[操作手册 §2.2](../docs/操作手册.md#22-配置)。

### 3. 使用注解

```java
@Service
public class OrderService {

    @TraceMethod
    public Order createOrder(OrderRequest request) { ... }

    @TraceMethod(operationName = "custom-operation")   // 自定义操作名
    public void doSomething() { ... }

    @TraceMethod(captureParams = false, captureResult = false)  // 不捕获入参/出参
    public void skipCapture() { ... }
}
```

## 分布式追踪

traceId 在以下场景自动传播，无需额外编码：

- **HTTP**：调用方使用 SDK 提供的 `traceRestTemplate` Bean，traceId 自动注入 `X-Trace-Id` / `X-Parent-Span-Id` Header；服务端自动提取并关联链路
- **Dubbo**：Filter 已通过 SPI 自动注册（需 Dubbo 3.x，两端均引入 SDK）
- **异步线程池**：需为线程池配置 `TraceTaskDecorator`

```java
executor.setTaskDecorator(new TraceTaskDecorator());
```

### 自定义上下文与 TraceId

```java
TraceContext.put("userId", "12345");          // 自定义业务信息
String traceId = TraceContext.getTraceId();   // 获取当前 traceId
```

### 与其他系统兼容

手动设置 W3C `traceparent` 或 Zipkin `X-B3-*` Header 即可与 OpenTelemetry / Zipkin 集成。

## 数据格式

每次方法调用以 JSON 写入 Elasticsearch（索引默认 `otel-traces`），包含 trace_id、span_id、服务名、操作名、耗时、状态及入参/出参/异常/自定义属性等字段。

完整字段说明、示例文档与索引模板创建命令见[技术文档 §2](../docs/技术文档.md#2-数据模型)。

> SDK 不会自动创建索引，建议提前创建索引模板。

## 故障排查

见[操作手册 §6 故障排查](../docs/操作手册.md#6-故障排查)。排查日志为 `DEBUG` 级别，开启方式：

```yaml
logging:
  level:
    com.github.sunhaipeng.businesstrace: DEBUG
```

## License

Apache License 2.0
