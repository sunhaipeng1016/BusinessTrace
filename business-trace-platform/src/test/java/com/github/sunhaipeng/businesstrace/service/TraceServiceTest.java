package com.github.sunhaipeng.businesstrace.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.sunhaipeng.businesstrace.exception.TraceSearchException;
import com.github.sunhaipeng.businesstrace.model.TraceSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TraceServiceTest {

    private static final String ES_SEARCH_URL = "http://localhost:9200/otel-traces/_search";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private MockRestServiceServer server;
    private TraceService traceService;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        traceService = new TraceService(restTemplate, objectMapper);
        ReflectionTestUtils.setField(traceService, "esUri", "http://localhost:9200");
        ReflectionTestUtils.setField(traceService, "traceIndex", "otel-traces");
    }

    @Test
    void selectsRootSpanEvenWhenLatestChildIsReturnedFirst() {
        // ES returns hits sorted by start_time_unix_nano desc: child (200) precedes root (100)
        ObjectNode child = span("T1", "SP2", "SP1", "payment", "Pay",
                200_000_000L, 50_000_000L, "OK", null);
        ObjectNode root = span("T1", "SP1", "", "order", "CreateOrder",
                100_000_000L, 120_000_000L, "ERROR", "库存不足");
        setAttribute(root, "request.params", "{\"orderId\":1}");
        setAttribute(root, "response.params", "{\"ok\":true}");
        setAttribute(child, "request.params", "{\"payment\":2}");
        setAttribute(child, "response.params", "{\"paymentResult\":3}");
        expectSearch(child, root);

        List<TraceSummary> result = search();

        assertEquals(1, result.size());
        TraceSummary summary = result.get(0);
        assertEquals("T1", summary.getTraceId());
        assertEquals("order", summary.getRootServiceName());
        assertEquals("CreateOrder", summary.getRootOperationName());
        assertEquals("ERROR", summary.getStatus());
        assertEquals("库存不足", summary.getErrorMessage());
        assertEquals(Integer.valueOf(2), summary.getSpanCount());
        // 入参/出参必须取自根 span，而非最新返回的子 span
        assertEquals("{\"orderId\":1}", summary.getRequestParams());
        assertEquals("{\"ok\":true}", summary.getResponseParams());
        server.verify();
    }

    @Test
    void fallsBackToEarliestSpanWhenNoRootExists() {
        ObjectNode later = span("T2", "SP-A", "PARENT-X", "late-service", "LateOp",
                200_000_000L, 10_000_000L, "OK", null);
        ObjectNode earliest = span("T2", "SP-B", "PARENT-Y", "early-service", "EarlyOp",
                100_000_000L, 20_000_000L, "OK", null);
        expectSearch(later, earliest);

        List<TraceSummary> result = search();

        assertEquals(1, result.size());
        TraceSummary summary = result.get(0);
        assertEquals("early-service", summary.getRootServiceName());
        assertEquals("EarlyOp", summary.getRootOperationName());
        assertEquals(Integer.valueOf(2), summary.getSpanCount());
        server.verify();
    }

    @Test
    void mapsNumericOkStatusToOk() {
        ObjectNode root = span("T3", "SP-R", null, "order", "CreateOrder",
                100_000_000L, 30_000_000L, "0", null);
        expectSearch(root);

        List<TraceSummary> result = search();

        assertEquals(1, result.size());
        assertEquals("OK", result.get(0).getStatus());
        server.verify();
    }

    @Test
    void picksEarliestSpanWhenSeveralParentlessSpansExist() {
        ObjectNode laterRoot = span("T4", "SP-L", null, "late-service", "LateRoot",
                200_000_000L, 10_000_000L, "OK", null);
        ObjectNode earlierRoot = span("T4", "SP-E", "", "early-service", "EarlyRoot",
                100_000_000L, 20_000_000L, "OK", null);
        expectSearch(laterRoot, earlierRoot);

        List<TraceSummary> result = search();

        assertEquals(1, result.size());
        assertEquals("early-service", result.get(0).getRootServiceName());
        assertEquals("EarlyRoot", result.get(0).getRootOperationName());
        server.verify();
    }

    @Test
    void searchQueryUses24HourStartTimeBoundary() throws Exception {
        Instant end = Instant.parse("2026-12-06T00:00:00Z");
        Instant start = end.minusSeconds(24 * 3600L);
        AtomicReference<String> bodyRef = new AtomicReference<>();
        expectSearchWithBodyCapture(bodyRef);

        assertTrue(traceService.searchTraces(null, null, null, null, start, end, 10).isEmpty());

        JsonNode body = objectMapper.readTree(bodyRef.get());
        JsonNode must = body.path("query").path("bool").path("must");
        assertTrue(must.isArray(), bodyRef.get());
        JsonNode gte = null;
        JsonNode lte = null;
        for (JsonNode clause : must) {
            JsonNode range = clause.path("range").path("start_time_unix_nano");
            if (!range.isMissingNode()) {
                if (range.has("gte")) {
                    gte = range.get("gte");
                }
                if (range.has("lte")) {
                    lte = range.get("lte");
                }
            }
        }
        assertNotNull(gte, bodyRef.get());
        assertNotNull(lte, bodyRef.get());
        assertEquals(start.toEpochMilli() * 1000000.0, gte.asDouble(), 0.0);
        assertEquals(24 * 3600.0 * 1e9, lte.asDouble() - gte.asDouble(), 1.0);
        server.verify();
    }

    @Test
    void searchQueryIsMatchAllWhenAllFiltersAreEmpty() throws Exception {
        AtomicReference<String> bodyRef = new AtomicReference<>();
        expectSearchWithBodyCapture(bodyRef);

        assertTrue(traceService.searchTraces(null, null, null, null, null, null, 10).isEmpty());

        JsonNode body = objectMapper.readTree(bodyRef.get());
        assertTrue(body.path("query").has("match_all"), bodyRef.get());
        assertFalse(body.path("query").has("bool"), bodyRef.get());
        assertEquals(10, body.path("size").asInt());
        assertEquals("desc", body.path("sort").get(0).path("start_time_unix_nano").asText());
        server.verify();
    }

    @Test
    void esFailureThrowsTraceSearchException() {
        server.expect(requestTo(ES_SEARCH_URL))
                .andRespond(withException(new IOException("Connection refused")));

        TraceSearchException ex = assertThrows(TraceSearchException.class, this::search);
        assertTrue(ex.getMessage().contains("无法连接"), ex.getMessage());
        server.verify();
    }

    private List<TraceSummary> search() {
        Instant now = Instant.now();
        return traceService.searchTraces(null, null, null, null, now, now, 10);
    }

    private ObjectNode span(String traceId, String spanId, String parentSpanId, String service,
                            String name, long startNano, long durationNano,
                            String statusCode, String errorMessage) {
        ObjectNode source = objectMapper.createObjectNode();
        source.put("trace_id", traceId);
        source.put("span_id", spanId);
        if (parentSpanId == null) {
            source.putNull("parent_span_id");
        } else {
            source.put("parent_span_id", parentSpanId);
        }
        source.put("service.name", service);
        source.put("name", name);
        source.put("start_time_unix_nano", startNano);
        source.put("duration", durationNano);
        source.put("status.code", statusCode);
        if (errorMessage != null) {
            ObjectNode attributes = objectMapper.createObjectNode();
            attributes.put("error.message", errorMessage);
            source.set("attributes", attributes);
        }
        return source;
    }

    private void expectSearch(ObjectNode... sources) {
        ArrayNode hits = objectMapper.createArrayNode();
        for (ObjectNode source : sources) {
            ObjectNode hit = objectMapper.createObjectNode();
            hit.set("_source", source);
            hits.add(hit);
        }
        ObjectNode hitsWrapper = objectMapper.createObjectNode();
        hitsWrapper.set("hits", hits);
        ObjectNode response = objectMapper.createObjectNode();
        response.set("hits", hitsWrapper);

        server.expect(requestTo(ES_SEARCH_URL))
                .andRespond(withSuccess(response.toString(), MediaType.APPLICATION_JSON));
    }

    private void expectSearchWithBodyCapture(AtomicReference<String> bodyRef) {
        ArrayNode hits = objectMapper.createArrayNode();
        ObjectNode hitsWrapper = objectMapper.createObjectNode();
        hitsWrapper.set("hits", hits);
        ObjectNode response = objectMapper.createObjectNode();
        response.set("hits", hitsWrapper);

        server.expect(requestTo(ES_SEARCH_URL))
                .andExpect(request -> bodyRef.set(new String(
                        ((MockClientHttpRequest) request).getBodyAsBytes(), StandardCharsets.UTF_8)))
                .andRespond(withSuccess(response.toString(), MediaType.APPLICATION_JSON));
    }

    private void setAttribute(ObjectNode source, String key, String value) {
        JsonNode attributes = source.get("attributes");
        ObjectNode attrs;
        if (attributes instanceof ObjectNode) {
            attrs = (ObjectNode) attributes;
        } else {
            attrs = objectMapper.createObjectNode();
            source.set("attributes", attrs);
        }
        attrs.put(key, value);
    }
}
