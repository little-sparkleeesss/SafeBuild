package com.safety.vision;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Backend acknowledgement: {"result":"CREATED|DUPLICATE|SUPPRESSED","alarmId":"...|null"}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record VisionEventResponse(String result, String alarmId) {
}
