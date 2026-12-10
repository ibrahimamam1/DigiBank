package com.digibank.risk.service;

import java.util.List;
import java.util.Map;

/**
 * Typed representation of {@code classpath:ml/model-manifest.json}.
 */
public record ModelManifest(
        String modelVersion,
        List<String> featureNames,
        Map<String, Double> baselineMeans,
        Map<String, Double> baselineStds,
        Map<String, Double> featureImportanceWeights,
        List<Double> baselineScoreBins,
        Map<String, Double> recommendedThresholds,
        Map<String, Object> evaluation
) {
}
