package com.github.sunhaipeng.businesstrace.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.sunhaipeng.businesstrace.model.Span;
import com.github.sunhaipeng.businesstrace.model.TraceSummary;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.util.*;

@Service
public class TraceService {

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    
    @Value("${spring.elasticsearch.uris:http://localhost:9200}")
    private String esUri;
    
    @Value("${business.trace.elasticsearch.index:otel-traces}")
    private String traceIndex;

    public TraceService(RestTemplate restTemplate, ObjectMapper objectMapper) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    public List<TraceSummary> searchTraces(String serviceName, String operationName, 
                                           Long minDurationMs, Long maxDurationMs,
                                           Instant startTime, Instant endTime, int limit) {
        
        Map<String, Object> query = buildSearchQuery(serviceName, operationName, minDurationMs, maxDurationMs, startTime, endTime, limit);
        
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(query, headers);
        
        try {
            ResponseEntity<String> response = restTemplate.postForEntity(
                esUri + "/" + traceIndex + "/_search",
                request,
                String.class
            );
            
            if (response.getBody() == null) {
                return Collections.emptyList();
            }
            
            JsonNode jsonNode = objectMapper.readTree(response.getBody());
            return parseTraceSummaries(jsonNode);
        } catch (Exception e) {
            System.err.println("Failed to search traces: " + e.getMessage());
            e.printStackTrace();
            return Collections.emptyList();
        }
    }

    public List<TraceSummary> searchTracesByTraceId(String traceId) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("query", Collections.singletonMap("term", Collections.singletonMap("trace_id", traceId)));
        query.put("size", 1000);
        query.put("sort", Collections.singletonList(Collections.singletonMap("start_time_unix_nano", "desc")));
        
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(query, headers);
        
        try {
            ResponseEntity<String> response = restTemplate.postForEntity(
                esUri + "/" + traceIndex + "/_search",
                request,
                String.class
            );
            
            if (response.getBody() == null) {
                return Collections.emptyList();
            }
            
            JsonNode jsonNode = objectMapper.readTree(response.getBody());
            return parseTraceSummaries(jsonNode);
        } catch (Exception e) {
            System.err.println("Failed to search by traceId: " + e.getMessage());
            e.printStackTrace();
            return Collections.emptyList();
        }
    }

    public List<Span> getTraceById(String traceId) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("query", Collections.singletonMap("term", Collections.singletonMap("trace_id", traceId)));
        query.put("size", 1000);
        query.put("sort", Collections.singletonList(Collections.singletonMap("start_time_unix_nano", "asc")));
        
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(query, headers);
        
        try {
            ResponseEntity<String> response = restTemplate.postForEntity(
                esUri + "/" + traceIndex + "/_search",
                request,
                String.class
            );
            
            if (response.getBody() == null) {
                return Collections.emptyList();
            }
            
            JsonNode jsonNode = objectMapper.readTree(response.getBody());
            return parseSpans(jsonNode);
        } catch (Exception e) {
            System.err.println("Failed to get trace by id: " + e.getMessage());
            e.printStackTrace();
            return Collections.emptyList();
        }
    }

    public List<String> getServiceNames() {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("size", 0);
        Map<String, Object> terms = new LinkedHashMap<>();
        terms.put("field", "service.name.keyword");
        terms.put("size", 100);
        Map<String, Object> servicesAgg = new LinkedHashMap<>();
        servicesAgg.put("terms", terms);
        query.put("aggs", Collections.singletonMap("services", servicesAgg));
        
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(query, headers);
        
        try {
            ResponseEntity<String> response = restTemplate.postForEntity(
                esUri + "/" + traceIndex + "/_search",
                request,
                String.class
            );
            
            if (response.getBody() == null) {
                return Collections.emptyList();
            }
            
            JsonNode jsonNode = objectMapper.readTree(response.getBody());
            
            List<String> services = new ArrayList<>();
            JsonNode buckets = jsonNode.path("aggregations").path("services").path("buckets");
            if (buckets.isArray()) {
                for (JsonNode bucket : buckets) {
                    services.add(bucket.path("key").asText());
                }
            }
            
            return services;
        } catch (Exception e) {
            System.err.println("Failed to get service names: " + e.getMessage());
            e.printStackTrace();
            return Collections.emptyList();
        }
    }

    private Map<String, Object> buildSearchQuery(String serviceName, String operationName, 
                                                  Long minDurationMs, Long maxDurationMs,
                                                  Instant startTime, Instant endTime, int limit) {
        List<Map<String, Object>> mustClauses = new ArrayList<>();
        
        if (serviceName != null && !serviceName.isEmpty()) {
            mustClauses.add(Collections.singletonMap("term", Collections.singletonMap("service.name.keyword", serviceName)));
        }
        
        if (operationName != null && !operationName.isEmpty()) {
            mustClauses.add(Collections.singletonMap("wildcard", Collections.singletonMap("name.keyword", "*" + operationName + "*")));
        }
        
        if (minDurationMs != null) {
            mustClauses.add(Collections.singletonMap("range", Collections.singletonMap("duration", Collections.singletonMap("gte", minDurationMs * 1000000.0))));
        }
        
        if (maxDurationMs != null) {
            mustClauses.add(Collections.singletonMap("range", Collections.singletonMap("duration", Collections.singletonMap("lte", maxDurationMs * 1000000.0))));
        }
        
        if (startTime != null) {
            mustClauses.add(Collections.singletonMap("range", Collections.singletonMap("start_time_unix_nano", Collections.singletonMap("gte", startTime.toEpochMilli() * 1000000.0))));
        }
        
        if (endTime != null) {
            mustClauses.add(Collections.singletonMap("range", Collections.singletonMap("start_time_unix_nano", Collections.singletonMap("lte", endTime.toEpochMilli() * 1000000.0))));
        }
        
        Map<String, Object> query;
        if (mustClauses.isEmpty()) {
            query = Collections.singletonMap("match_all", Collections.emptyMap());
        } else {
            query = Collections.singletonMap("bool", Collections.singletonMap("must", mustClauses));
        }
        
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", query);
        result.put("size", limit);
        result.put("sort", Collections.singletonList(Collections.singletonMap("start_time_unix_nano", "desc")));
        return result;
    }

    private List<TraceSummary> parseTraceSummaries(JsonNode response) {
        Map<String, List<JsonNode>> spansByTraceId = new LinkedHashMap<>();

        JsonNode hits = response.path("hits").path("hits");
        if (!hits.isArray()) {
            return Collections.emptyList();
        }

        for (JsonNode hit : hits) {
            JsonNode source = hit.path("_source");
            if (source.isMissingNode()) {
                continue;
            }

            String traceId = source.path("trace_id").asText();
            if (traceId.isEmpty()) {
                continue;
            }

            List<JsonNode> spans = spansByTraceId.get(traceId);
            if (spans == null) {
                spans = new ArrayList<>();
                spansByTraceId.put(traceId, spans);
            }
            spans.add(source);
        }

        List<TraceSummary> summaries = new ArrayList<>();
        for (Map.Entry<String, List<JsonNode>> entry : spansByTraceId.entrySet()) {
            List<JsonNode> spans = entry.getValue();
            summaries.add(toTraceSummary(entry.getKey(), selectRootSpan(spans), spans.size()));
        }

        return summaries;
    }

    /**
     * 优先选择没有 parent_span_id 的根 span；没有根 span 时回退到开始时间最早的 span。
     */
    private JsonNode selectRootSpan(List<JsonNode> spans) {
        JsonNode rootSpan = null;
        JsonNode earliestSpan = null;
        long earliestStart = Long.MAX_VALUE;

        for (JsonNode span : spans) {
            if (rootSpan == null && isRootSpan(span)) {
                rootSpan = span;
            }
            long start = span.path("start_time_unix_nano").asLong();
            if (start < earliestStart) {
                earliestStart = start;
                earliestSpan = span;
            }
        }

        return rootSpan != null ? rootSpan : earliestSpan;
    }

    private boolean isRootSpan(JsonNode span) {
        JsonNode parent = span.get("parent_span_id");
        if (parent == null || parent.isNull()) {
            return true;
        }
        String parentId = parent.asText();
        return parentId.isEmpty() || "null".equalsIgnoreCase(parentId);
    }

    private TraceSummary toTraceSummary(String traceId, JsonNode root, int spanCount) {
        TraceSummary summary = new TraceSummary();
        summary.setTraceId(traceId);
        summary.setRootServiceName(root.path("service.name").asText());
        summary.setRootOperationName(root.path("name").asText());

        long startTimeNano = root.path("start_time_unix_nano").asLong();
        if (startTimeNano > 0) {
            summary.setStartTime(Instant.ofEpochMilli(startTimeNano / 1000000));
        }

        long duration = root.path("duration").asLong();
        if (duration > 0) {
            summary.setDurationMs(duration / 1000000);
        }

        summary.setStatus(mapStatus(root.path("status.code").asText("OK")));
        summary.setSpanCount(spanCount);

        // 入参、出参、错误信息均取自根 span
        JsonNode attributes = root.path("attributes");
        if (attributes.isObject()) {
            summary.setRequestParams(getNestedAttributeValue(attributes, "request.params"));
            summary.setResponseParams(getNestedAttributeValue(attributes, "response.params"));
            summary.setErrorMessage(getNestedAttributeValue(attributes, "error.message"));
        }

        return summary;
    }

    private String mapStatus(String statusCode) {
        return "OK".equals(statusCode) || "0".equals(statusCode) ? "OK" : "ERROR";
    }

    private List<Span> parseSpans(JsonNode response) {
        List<Span> spans = new ArrayList<>();
        
        JsonNode hits = response.path("hits").path("hits");
        if (!hits.isArray()) {
            return spans;
        }
        
        for (JsonNode hit : hits) {
            JsonNode source = hit.path("_source");
            if (source.isMissingNode()) {
                continue;
            }
            
            Span span = new Span();
            span.setTraceId(source.path("trace_id").asText());
            span.setSpanId(source.path("span_id").asText());
            span.setServiceName(source.path("service.name").asText());
            span.setMethodName(source.path("name").asText());
            
            long startTimeNano = source.path("start_time_unix_nano").asLong();
            if (startTimeNano > 0) {
                span.setStartTime(Instant.ofEpochMilli(startTimeNano / 1000000));
            }
            
            long duration = source.path("duration").asLong();
            if (duration > 0) {
                span.setDurationMs(duration / 1000000);
            }
            
            JsonNode attributes = source.path("attributes");
            if (attributes.isObject()) {
                // 处理嵌套字段名（带点号的键名）
                span.setRequestParams(getNestedAttributeValue(attributes, "request.params"));
                span.setResponseParams(getNestedAttributeValue(attributes, "response.params"));
                span.setErrorMessage(getNestedAttributeValue(attributes, "error.message"));
            }
            
            spans.add(span);
        }
        
        return spans;
    }
    
    /**
     * 获取 attributes 中的嵌套属性值（支持带点号的键名）
     */
    private String getNestedAttributeValue(JsonNode attributes, String key) {
        // 先尝试直接获取（点号作为键名的一部分）
        JsonNode node = attributes.get(key);
        if (node != null && !node.isNull()) {
            return node.asText();
        }
        
        // 如果直接获取失败，尝试按点号分割获取
        String[] parts = key.split("\\.");
        JsonNode current = attributes;
        for (String part : parts) {
            current = current.path(part);
            if (current.isMissingNode()) {
                return null;
            }
        }
        
        return current.isTextual() ? current.asText() : null;
    }
}