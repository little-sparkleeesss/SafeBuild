package com.safety.platform.command;

import com.safety.platform.common.ApiResponse;
import com.safety.platform.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CommandController {
    private final CommandService commandService;

    public CommandController(CommandService commandService) {
        this.commandService = commandService;
    }

    @PostMapping("/devices/{deviceId}/commands")
    public ApiResponse<CommandDto> create(@PathVariable String deviceId, @Valid @RequestBody CommandRequest request) {
        return ApiResponse.ok(commandService.createManual(deviceId, request.action(), request.durationSec()));
    }

    @GetMapping("/commands/{id}")
    public ApiResponse<CommandDto> get(@PathVariable String id) {
        return ApiResponse.ok(commandService.get(id));
    }

    @GetMapping("/devices/{deviceId}/commands")
    public ApiResponse<PageResult<CommandDto>> list(@PathVariable String deviceId,
                                                    @RequestParam(required = false) Integer page,
                                                    @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(commandService.listByDevice(deviceId, page, size));
    }

    public record CommandRequest(@NotBlank String action, Integer durationSec) {}
}
