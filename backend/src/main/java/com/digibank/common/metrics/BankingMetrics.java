package com.digibank.common.metrics;

import com.digibank.risk.domain.InferenceEngineType;
import com.digibank.risk.domain.RiskBand;
import com.digibank.transfers.domain.TransferStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Publishes domain-level financial, ONNX inference, DB lock settlement, and reconciliation metrics.
 */
@Component
public class BankingMetrics {

    private final MeterRegistry registry;
    private final Timer onnxDurationTimer;
    private final Timer dbSettlementTimer;
    private final Counter onnxFallbackCounter;
    private final AtomicLong reconciliationDiscrepancies = new AtomicLong(0);

    public BankingMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.onnxDurationTimer = Timer.builder("digibank.onnx.inference.duration")
                .description("In-JVM ONNX Runtime inference duration")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);
        this.dbSettlementTimer = Timer.builder("digibank.transfers.db_lock_settlement.duration")
                .description("Database lock and double-entry settlement transaction duration")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);
        this.onnxFallbackCounter = Counter.builder("digibank.onnx.fallback.total")
                .description("Count of transfers scored via rule-based fallback")
                .register(registry);
        Gauge.builder("digibank.reconciliation.discrepancies", reconciliationDiscrepancies, AtomicLong::get)
                .description("Discrepancies detected by the latest three-tier ledger reconciliation sweep")
                .register(registry);
    }

    public void recordOnnxScoring(long latencyMicros, InferenceEngineType engine) {
        onnxDurationTimer.record(latencyMicros, TimeUnit.MICROSECONDS);
        if (engine == InferenceEngineType.RULE_FALLBACK) {
            onnxFallbackCounter.increment();
        }
    }

    public void recordTransferOutcome(TransferStatus status, RiskBand band) {
        Counter.builder("digibank.transfers.total")
                .tag("status", status.name())
                .tag("risk_band", band.name())
                .register(registry)
                .increment();
    }

    public <T> T timeDbSettlement(Supplier<T> action) {
        long startNs = System.nanoTime();
        try {
            return action.get();
        } finally {
            dbSettlementTimer.record(System.nanoTime() - startNs, TimeUnit.NANOSECONDS);
        }
    }

    public void updateReconciliationDiscrepancies(long discrepancyCount) {
        reconciliationDiscrepancies.set(discrepancyCount);
    }
}
