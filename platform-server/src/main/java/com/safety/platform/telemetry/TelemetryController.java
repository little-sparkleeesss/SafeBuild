package com.safety.platform.telemetry;

import com.safety.platform.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class TelemetryController {
    private final TelemetryQueryService queryService;

    public TelemetryController(TelemetryQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/telemetry/latest")
    public ApiResponse<Map<String, Object>> latest(@RequestParam(required = false) String pointId) {
        return ApiResponse.ok(queryService.latest(pointId));
    }

    @GetMapping("/devices/{id}/telemetry")
    public ApiResponse<Map<String, Object>> history(@PathVariable String id,
                                                    @RequestParam(required = false) String metric,
                                                    @RequestParam(required = false) Long from,
                                                    @RequestParam(required = false) Long to,
                                                    @RequestParam(required = false) String interval) {
        return ApiResponse.ok(queryService.history(id, metric, from, to, interval));
    }
}
