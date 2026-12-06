package com.github.sunhaipeng.businesstrace.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.sunhaipeng.businesstrace.exception.TraceSearchException;
import com.github.sunhaipeng.businesstrace.model.TraceSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
