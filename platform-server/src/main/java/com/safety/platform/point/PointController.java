package com.safety.platform.point;

import com.safety.platform.common.ApiResponse;
import com.safety.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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

@RestController
@RequestMapping("/api/v1/monitoring-points")
public class PointController {
    private final PointService pointService;

    public PointController(PointService pointService) {
        this.pointService = pointService;
    }

    @GetMapping
    public ApiResponse<PageResult<PointDto>> list(@RequestParam(required = false) Integer page,
                                                   @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(pointService.list(page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<PointDto> get(@PathVariable String id) {
        return ApiResponse.ok(pointService.get(id));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<PointDto> create(@Valid @RequestBody CreatePointRequest request) {
        return ApiResponse.ok(pointService.create(request.name(), request.description(),
                request.x(), request.y(), request.z()));
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<PointDto> update(@PathVariable String id, @Valid @RequestBody UpdatePointRequest request) {
        return ApiResponse.ok(pointService.update(id, request.name(), request.description(),
                request.x(), request.y(), request.z()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Void> delete(@PathVariable String id) {
        pointService.delete(id);
        return ApiResponse.ok(null);
    }

    public record CreatePointRequest(@NotBlank @Size(max = 100) String name,
                                     @Size(max = 255) String description,
                                     @NotNull Double x, @NotNull Double y, @NotNull Double z) {}

    public record UpdatePointRequest(@Size(max = 100) String name,
                                     @Size(max = 255) String description,
                                     Double x, Double y, Double z) {}
}
