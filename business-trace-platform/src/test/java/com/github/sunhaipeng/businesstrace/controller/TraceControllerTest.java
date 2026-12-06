package com.github.sunhaipeng.businesstrace.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.sunhaipeng.businesstrace.exception.TraceSearchException;
import com.github.sunhaipeng.businesstrace.model.Span;
import com.github.sunhaipeng.businesstrace.service.TraceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.extras.java8time.dialect.Java8TimeDialect;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.spring5.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

class TraceControllerTest {

    private static final String ES_SEARCH_URL = "http://localhost:9200/otel-traces/_search";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private TraceService traceService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        traceService = mock(TraceService.class);
        // TraceController has a constructor dependency; supply the mock explicitly
        // so MockMvc needs no Spring application context.
        mockMvc = MockMvcBuilders.standaloneSetup(new TraceController(traceService)).build();
    }

    @Test
    void listRouteShowsSanitizedBannerAndSkipsServiceNamesWhenSearchFails() throws Exception {
        TraceSearchException esDown = new TraceSearchException(
                "无法连接 Elasticsearch: I/O error on POST request for " +
                        "\"http://localhost:9200/otel-traces/_search\": Connection refused", null);
        when(traceService.searchTraces(any(), any(), any(), any(), any(), any(), anyInt()))
                .thenThrow(esDown);
        when(traceService.getServiceNames())
                .thenThrow(new TraceSearchException("getServiceNames should not be called", null));

        mockMvc.perform(get("/traces"))
                .andExpect(status().isOk())
                .andExpect(view().name("trace-list"))
                .andExpect(model().attribute("errorMessage", "无法连接 Elasticsearch，请稍后重试"))
                .andExpect(model().attribute("traces", hasSize(0)))
                .andExpect(model().attribute("serviceNames", hasSize(0)));

        verify(traceService, never()).getServiceNames();
    }

    @Test
    void detailRouteReturnsTraceDetailViewWithSpans() throws Exception {
        Span root = span("T1", "SP1", "order", "CreateOrder");
        Span child = span("T1", "SP2", "payment", "Pay");
        child.setParentSpanId("SP1");
        when(traceService.getTraceById("T1")).thenReturn(Arrays.asList(root, child));

        MvcResult result = mockMvc.perform(get("/traces/T1"))
                .andExpect(status().isOk())
                .andExpect(view().name("trace-detail"))
                .andExpect(model().attribute("traceId", "T1"))
                .andExpect(model().attribute("spans", hasSize(2)))
                .andReturn();

        @SuppressWarnings("unchecked")
        List<Span> spans = (List<Span>) result.getModelAndView().getModel().get("spans");
        assertEquals("SP1", spans.get(0).getSpanId());
        assertNull(spans.get(0).getParentSpanId());
        assertEquals("SP2", spans.get(1).getSpanId());
        assertEquals("SP1", spans.get(1).getParentSpanId());
    }

    @Test
    void detailRouteReturnsEmptySpansWhenTraceNotFound() throws Exception {
        when(traceService.getTraceById("NOTFOUND")).thenReturn(Collections.<Span>emptyList());

        mockMvc.perform(get("/traces/NOTFOUND"))
                .andExpect(status().isOk())
                .andExpect(view().name("trace-detail"))
                .andExpect(model().attribute("traceId", "NOTFOUND"))
                .andExpect(model().attribute("spans", hasSize(0)))
                .andExpect(model().attributeDoesNotExist("errorMessage"));
    }

    @Test
    void detailRouteShowsErrorMessageWhenSearchFails() throws Exception {
        when(traceService.getTraceById("ERR"))
                .thenThrow(new TraceSearchException("ES 不可用", null));

        mockMvc.perform(get("/traces/ERR"))
                .andExpect(status().isOk())
                .andExpect(view().name("trace-detail"))
                .andExpect(model().attribute("traceId", "ERR"))
                .andExpect(model().attribute("errorMessage", "无法连接 Elasticsearch，请稍后重试"))
                .andExpect(model().attribute("spans", hasSize(0)));
    }

    @Test
    void getTraceByIdParsesParentSpanIdAndStatus() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        TraceService realService = new TraceService(restTemplate, objectMapper);
        ReflectionTestUtils.setField(realService, "esUri", "http://localhost:9200");
        ReflectionTestUtils.setField(realService, "traceIndex", "otel-traces");

        ObjectNode root = objectMapper.createObjectNode();
        root.put("trace_id", "T1");
        root.put("span_id", "SP1");
        root.putNull("parent_span_id");
        root.put("name", "CreateOrder");
        root.put("service.name", "order");
        root.put("status.code", "ERROR");

        ObjectNode child = objectMapper.createObjectNode();
        child.put("trace_id", "T1");
        child.put("span_id", "SP2");
        child.put("parent_span_id", "SP1");
        child.put("name", "Pay");
        child.put("service.name", "payment");
        child.put("status.code", "OK");

        ArrayNode hits = objectMapper.createArrayNode();
        hits.add(hit(root));
        hits.add(hit(child));
        ObjectNode hitsWrapper = objectMapper.createObjectNode();
        hitsWrapper.set("hits", hits);
        ObjectNode response = objectMapper.createObjectNode();
        response.set("hits", hitsWrapper);
        server.expect(requestTo(ES_SEARCH_URL))
                .andRespond(withSuccess(response.toString(), MediaType.APPLICATION_JSON));

        List<Span> spans = realService.getTraceById("T1");

        assertEquals(2, spans.size());
        assertNull(spans.get(0).getParentSpanId());
        assertEquals("SP1", spans.get(1).getParentSpanId());
        assertEquals("ERROR", spans.get(0).getStatus());
        assertEquals("OK", spans.get(1).getStatus());
        server.verify();
    }

    @Test
    void detailTemplateRendersCallTreeAndEmptyState() {
        SpringTemplateEngine engine = new SpringTemplateEngine();
        // Spring Boot auto-registers this dialect; a standalone engine needs it for #temporals
        engine.addDialect(new Java8TimeDialect());
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCacheable(false);
        engine.setTemplateResolver(resolver);

        Span root = span("T1", "SP1", "order", "CreateOrder");
        Span child = span("T1", "SP2", "payment", "Pay");
        child.setParentSpanId("SP1");
        String html = engine.process("trace-detail",
                templateContext("T1", Arrays.asList(root, child)));
        assertTrue(html.contains("SP1"), html);
        assertTrue(html.contains("SP2"), html);
        assertTrue(html.contains("padding-left:0"), html);
        assertTrue(html.contains("padding-left:2rem"), html);
        assertTrue(html.indexOf("padding-left:0") < html.indexOf("padding-left:2rem"), html);
        // 父 Span 列是唯一输出原始 span ID 文本 <span> 的位置
        assertTrue(html.contains("<span>SP1</span>"), html);
        assertTrue(html.contains("href=\"/traces\""), html);

        String emptyHtml = engine.process("trace-detail",
                templateContext("NOTFOUND", Collections.<Span>emptyList()));
        assertTrue(emptyHtml.contains("未找到该 Trace ID 的链路数据"), emptyHtml);
    }

    private WebContext templateContext(String traceId, List<Span> spans) {
        MockServletContext servletContext = new MockServletContext();
        MockHttpServletRequest request = new MockHttpServletRequest(servletContext);
        MockHttpServletResponse response = new MockHttpServletResponse();
        WebContext context = new WebContext(request, response, servletContext, Locale.CHINA);
        context.setVariable("traceId", traceId);
        context.setVariable("spans", spans);
        return context;
    }

    private ObjectNode hit(ObjectNode source) {
        ObjectNode hit = objectMapper.createObjectNode();
        hit.set("_source", source);
        return hit;
    }

    private Span span(String traceId, String spanId, String service, String method) {
        Span span = new Span();
        span.setTraceId(traceId);
        span.setSpanId(spanId);
        span.setServiceName(service);
        span.setMethodName(method);
        span.setStartTime(Instant.ofEpochMilli(1000L));
        span.setDurationMs(10L);
        return span;
    }
}
