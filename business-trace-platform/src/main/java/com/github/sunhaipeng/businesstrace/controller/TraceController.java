package com.github.sunhaipeng.businesstrace.controller;

import com.github.sunhaipeng.businesstrace.exception.TraceSearchException;
import com.github.sunhaipeng.businesstrace.model.Span;
import com.github.sunhaipeng.businesstrace.model.TraceSummary;
import com.github.sunhaipeng.businesstrace.service.TraceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

@Controller
@RequestMapping("/traces")
public class TraceController {

    private static final Logger log = LoggerFactory.getLogger(TraceController.class);
    private static final String ES_ERROR_MESSAGE = "无法连接 Elasticsearch，请稍后重试";

    private final TraceService traceService;

    public TraceController(TraceService traceService) {
        this.traceService = traceService;
    }

    @GetMapping
    public String listTraces(@RequestParam(required = false) String traceId,
                            @RequestParam(required = false) String serviceName,
                            @RequestParam(required = false) String operationName,
                            @RequestParam(required = false) Integer lastHours,
                            @RequestParam(defaultValue = "50") int limit,
                            Model model) {
        
        Instant endTime = Instant.now();
        Instant startTime = lastHours != null ? endTime.minusSeconds(lastHours * 3600L) : endTime.minusSeconds(3600L);
        
        List<TraceSummary> traces;
        List<String> serviceNames = Collections.emptyList();
        boolean searchFailed = false;
        try {
            if (traceId != null && !traceId.isEmpty()) {
                traces = traceService.searchTracesByTraceId(traceId);
            } else {
                traces = traceService.searchTraces(
                    serviceName, operationName, null, null,
                    startTime, endTime, limit
                );
            }
        } catch (TraceSearchException e) {
            // 完整异常（含内部 ES 地址）只进日志，页面只展示脱敏提示
            log.error("Failed to search traces", e);
            model.addAttribute("errorMessage", ES_ERROR_MESSAGE);
            traces = Collections.emptyList();
            searchFailed = true;
        }

        // 查询已失败时不再发起一次注定失败的 ES 调用
        if (!searchFailed) {
            serviceNames = traceService.getServiceNames();
        }
        
        model.addAttribute("traces", traces);
        model.addAttribute("serviceNames", serviceNames);
        model.addAttribute("traceId", traceId);
        model.addAttribute("serviceName", serviceName);
        model.addAttribute("operationName", operationName);
        model.addAttribute("lastHours", lastHours != null ? lastHours : 1);
        model.addAttribute("limit", limit);

        return "trace-list";
    }

    @GetMapping("/{traceId}")
    public String getTraceDetail(@PathVariable String traceId, Model model) {
        try {
            model.addAttribute("spans", traceService.getTraceById(traceId));
        } catch (TraceSearchException e) {
            // 完整异常（含内部 ES 地址）只进日志，页面只展示脱敏提示
            log.error("Failed to get trace detail: traceId={}", traceId, e);
            model.addAttribute("errorMessage", ES_ERROR_MESSAGE);
            model.addAttribute("spans", Collections.emptyList());
        }
        model.addAttribute("traceId", traceId);
        return "trace-detail";
    }
}