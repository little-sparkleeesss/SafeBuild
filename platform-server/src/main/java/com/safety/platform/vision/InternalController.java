package com.safety.platform.vision;

import com.fasterxml.jackson.databind.JsonNode;
import com.safety.platform.common.ApiException;
import com.safety.platform.config.AppProperties;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/internal/v1")
public class InternalController {
    private final AppProperties properties;
    private final VisionService visionService;
    private final DeviceService deviceService;

    public InternalController(AppProperties properties, VisionService visionService, DeviceService deviceService) {
        this.properties = properties;
        this.visionService = visionService;
        this.deviceService = deviceService;
    }

    @PostMapping("/vision-events")
    public Map<String, Object> visionEvent(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody JsonNode body) {
        checkToken(token, HttpStatus.UNAUTHORIZED);
        return visionService.submit(body);
    }

    @GetMapping("/cameras")
    public Map<String, Object> cameras(
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        checkToken(token, HttpStatus.UNAUTHORIZED);
        var items = visionService.listInternalCameras();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", items);
        data.put("total", items.size());
        return data;
    }

    @PostMapping("/rtmp/publish")
    public Map<String, Object> publish(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam(required = false) String app,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String addr,
            @RequestParam(required = false) String args,
            @RequestParam(required = false) String key,
            HttpServletRequest request) {
        checkToken(token, HttpStatus.FORBIDDEN);
        if (!"live".equals(app) || name == null || name.isBlank()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "不允许推流");
        }
        // nginx-rtmp 1.2.2 把推流 URL 的查询参数直接展开为表单字段（如 key=...），
        // 部分调用方则通过 args=key=... 传入，两种形式都兼容。
        String streamKey = extractKey(args);
        if (streamKey == null || streamKey.isBlank()) {
            streamKey = key;
        }
        if (streamKey == null || !deviceService.verifyStreamKey(name, streamKey)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "推流密钥无效");
        }
        deviceService.updateRuntimeStatus(name, DeviceService.STATUS_ONLINE);
        deviceService.touchLastActive(name, System.currentTimeMillis());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("cameraId", name);
        return data;
    }

    @PostMapping("/rtmp/publish-done")
    public Map<String, Object> publishDone(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam(required = false) String app,
            @RequestParam(required = false) String name) {
        checkToken(token, HttpStatus.FORBIDDEN);
        if (name != null && !name.isBlank()) {
            DeviceEntity device = deviceService.findEntity(name);
            if (device != null && DeviceService.TYPE_CAMERA.equals(device.getType())) {
                deviceService.updateRuntimeStatus(name, DeviceService.STATUS_OFFLINE);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("cameraId", name);
        return data;
    }

    private String extractKey(String args) {
        if (args == null || args.isBlank()) return null;
        String clean = args.startsWith("?") ? args.substring(1) : args;
        for (String pair : clean.split("&")) {
            int idx = pair.indexOf('=');
            if (idx <= 0) continue;
            String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
            if ("key".equals(k)) {
                return URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private void checkToken(String token, HttpStatus failureStatus) {
        String expected = properties.getInternal().getToken();
        boolean ok = token != null && expected != null && !expected.isBlank()
                && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            throw new ApiException(failureStatus, "内部令牌无效");
        }
    }
}
