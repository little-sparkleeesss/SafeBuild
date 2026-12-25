package com.safety.platform.device;

import com.safety.platform.common.ApiResponse;
import com.safety.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/devices")
public class DeviceController {
    private final DeviceService deviceService;

    public DeviceController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    @GetMapping
    public ApiResponse<PageResult<DeviceDto>> list(@RequestParam(required = false) String pointId,
                                                   @RequestParam(required = false) String type,
                                                   @RequestParam(required = false) Boolean enabled,
                                                   @RequestParam(required = false) String status,
                                                   @RequestParam(required = false) Integer page,
                                                   @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(deviceService.list(pointId, type, enabled, status, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<DeviceDto> get(@PathVariable String id) {
        return ApiResponse.ok(deviceService.get(id));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody CreateDeviceRequest request) {
        return ApiResponse.ok(deviceService.create(request.name(), request.type(), request.pointId(), request.enabled()));
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<DeviceDto> update(@PathVariable String id, @Valid @RequestBody UpdateDeviceRequest request) {
        return ApiResponse.ok(deviceService.update(id, request.name(), request.pointId(), request.enabled()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Void> delete(@PathVariable String id) {
        deviceService.delete(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/credentials/reset")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Map<String, Object>> resetCredentials(@PathVariable String id) {
        return ApiResponse.ok(deviceService.resetCredentials(id));
    }

    public record CreateDeviceRequest(@NotBlank @Size(max = 100) String name,
                                      @NotBlank String type,
                                      @NotBlank String pointId,
                                      Boolean enabled) {}

    public record UpdateDeviceRequest(@Size(max = 100) String name, String pointId, Boolean enabled) {}
}
