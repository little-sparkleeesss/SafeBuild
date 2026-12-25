package com.safety.platform.alarm;

import com.safety.platform.auth.CurrentUser;
import com.safety.platform.common.ApiResponse;
import com.safety.platform.common.PageResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/alarms")
public class AlarmController {
    private final AlarmService alarmService;

    public AlarmController(AlarmService alarmService) {
        this.alarmService = alarmService;
    }

    @GetMapping
    public ApiResponse<PageResult<AlarmDto>> list(@RequestParam(required = false) String level,
                                                  @RequestParam(required = false) String type,
                                                  @RequestParam(required = false) String source,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String pointId,
                                                  @RequestParam(required = false) Long from,
                                                  @RequestParam(required = false) Long to,
                                                  @RequestParam(required = false) Integer page,
                                                  @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(alarmService.list(level, type, source, status, pointId, from, to, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<AlarmDto> get(@PathVariable String id) {
        return ApiResponse.ok(alarmService.get(id));
    }

    @PostMapping("/{id}/acknowledge")
    public ApiResponse<AlarmDto> acknowledge(@PathVariable String id,
                                             @RequestBody(required = false) NoteRequest request) {
        return ApiResponse.ok(alarmService.acknowledge(id, CurrentUser.principal().username()));
    }

    @PostMapping("/{id}/resolve")
    public ApiResponse<AlarmDto> resolve(@PathVariable String id,
                                         @RequestBody(required = false) NoteRequest request) {
        String note = request == null ? null : request.note();
        return ApiResponse.ok(alarmService.resolve(id, note, CurrentUser.principal().username()));
    }

    public record NoteRequest(String note) {}
}
