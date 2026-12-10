package com.digibank.risk.service;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * In-JVM ONNX Runtime CPU scoring engine with startup warm-up and fail-safe degradation hook.
 */
@Component
public class OnnxFraudScorer {

    private static final Logger LOG = LoggerFactory.getLogger(OnnxFraudScorer.class);

    private final JsonMapper jsonMapper;
    private final AtomicBoolean forceFailure = new AtomicBoolean(false);

    private ModelManifest manifest;
    private OrtEnvironment environment;
    private OrtSession session;
    private String inputName;

    public OnnxFraudScorer(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public record OnnxPrediction(double probability, long latencyMicros) {
    }

    @PostConstruct
    public void initialize() {
        try {
            ClassPathResource manifestResource = new ClassPathResource("ml/model-manifest.json");
            try (InputStream is = manifestResource.getInputStream()) {
                this.manifest = jsonMapper.readValue(is, ModelManifest.class);
            }

            ClassPathResource modelResource = new ClassPathResource("ml/fraud_model.onnx");
            byte[] modelBytes;
            try (InputStream is = modelResource.getInputStream()) {
                modelBytes = is.readAllBytes();
            }

            this.environment = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions options = new OrtSession.SessionOptions();
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            this.session = environment.createSession(modelBytes, options);
            this.inputName = session.getInputNames().iterator().next();

            // Warm up native ORT buffers so the first live transfer stays sub-15ms
            float[] warmup = new float[manifest.featureNames().size()];
            OnnxPrediction warm = runInference(warmup);
            LOG.info(
                    "ONNX fraud model [{}] loaded and warmed up in {} us ({} features)",
                    manifest.modelVersion(),
                    warm.latencyMicros(),
                    warmup.length
            );
        } catch (IOException | OrtException | LinkageError ex) {
            LOG.error("Failed to initialize ONNX Runtime fraud model; falling back to rules", ex);
            this.session = null;
        }
    }

    @PreDestroy
    public void shutdown() {
        try {
            if (session != null) {
                session.close();
            }
        } catch (OrtException ignored) {
            // Shutdown cleanup
        }
    }

    public ModelManifest getManifest() {
        return manifest;
    }

    public boolean isHealthy() {
        return session != null && !forceFailure.get();
    }

    public void setForceFailureForTesting(boolean forceFailure) {
        this.forceFailure.set(forceFailure);
    }

    public OnnxPrediction score(float[] featureVector) throws OrtException {
        if (forceFailure.get() || session == null) {
            throw new IllegalStateException("ONNX Runtime session unavailable");
        }
        return runInference(featureVector);
    }

    private OnnxPrediction runInference(float[] featureVector) throws OrtException {
        long startNs = System.nanoTime();
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, new float[][]{featureVector});
                OrtSession.Result result = session.run(Map.of(inputName, tensor))) {
            Object rawProbs = result.get(1).getValue();
            float[][] probabilities = (float[][]) rawProbs;
            double fraudProb = Math.clamp(probabilities[0][1], 0.0, 1.0);
            long latencyMicros = Math.max(1L, (System.nanoTime() - startNs) / 1_000L);
            return new OnnxPrediction(fraudProb, latencyMicros);
        }
    }
}
