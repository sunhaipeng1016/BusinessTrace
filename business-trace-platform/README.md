# Business Trace Platform

轻量级业务链路跟踪可视化平台，用于查看和分析 Business Trace SDK 收集的方法调用链路数据。

## 特性

- **轻量级**：Spring Boot + Thymeleaf，无需前后端分离
- **多维度筛选**：按服务名、方法名、Trace ID、时间范围筛选
- **实时刷新**：30 秒自动刷新
- **开箱即用**：直接运行即可使用

## 前置要求

- Elasticsearch 7.x/8.x（默认 `http://localhost:9200`），且 SDK 已写入数据
- JDK 1.8+，Maven 3.x

## 快速开始

```bash
# 构建并运行
mvn clean package -DskipTests
java -jar target/business-trace-platform-0.0.3-SNAPSHOT.jar

# 或使用 Maven 插件运行
mvn spring-boot:run
```

访问 http://localhost:8088 查看链路列表，页面展示 Trace ID、时间、服务、方法、入参、出参、错误信息、耗时和状态。

## 配置

在 `application.properties` 中配置：

```properties
spring.elasticsearch.uris=http://localhost:9200
business.trace.elasticsearch.index=otel-traces  # 需与 SDK 配置一致
server.port=8088
```

## 与 SDK 配合使用

1. 业务项目引入 `business-trace-sdk`，配置相同的 Elasticsearch 地址和索引
2. 使用 `@TraceMethod` 注解需要跟踪的方法
3. 运行本平台的页面查看链路数据

## 技术栈

Spring Boot 2.5.15 / Thymeleaf + Bootstrap 5 / Elasticsearch / Maven

## License

Apache License 2.0
