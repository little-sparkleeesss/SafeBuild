package com.safety.vision;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/** Response body of Flask POST /v1/infer: {"detections":[...]}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InferResponse(List<Detection> detections) {
}
