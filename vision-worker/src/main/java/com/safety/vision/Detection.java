package com.safety.vision;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** One detection from Flask: normalized label (HELMET|NO_HELMET), score and frame-pixel bbox. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Detection(String label, double score, double[] bbox) {
}
