package com.digibank.common.web;

import java.time.Instant;
import java.util.Map;

/**
 * Standardized JSON error payload returned across all REST endpoints.
 */
public record ApiError(
        Instant timestamp,
        int status,
        String error,
        String message,
        String correlationId,
        Map<String, String> fieldErrors
) {
}
