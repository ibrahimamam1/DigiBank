package com.digibank.risk.service;

import com.digibank.accounts.domain.CardStatus;
import com.digibank.accounts.domain.VirtualCard;
import com.digibank.accounts.repository.VirtualCardRepository;
import com.digibank.common.metrics.BankingMetrics;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountStatus;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.risk.domain.InferenceEngineType;
import com.digibank.risk.domain.RiskAssessment;
import com.digibank.risk.domain.RiskBand;
import com.digibank.risk.domain.RiskRule;
import com.digibank.risk.repository.RiskAssessmentRepository;
import com.digibank.risk.repository.RiskRuleRepository;
import com.digibank.risk.service.OnnxFraudScorer.OnnxPrediction;
import com.digibank.risk.service.VelocityService.VelocitySnapshot;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Orchestrates hard policy checks, 16-feature assembly, In-JVM ONNX inference,
 * deterministic fallback, reason-code attribution, and PSI drift monitoring.
 */
@Service
public class RiskScoringService {

    private static final Logger LOG = LoggerFactory.getLogger(RiskScoringService.class);
    private static final String ACTIVE_RULE_CACHE_KEY = "risk:active_rule";

    private static final Map<String, String> FEATURE_LABELS = Map.ofEntries(
            Map.entry("amount_usd", "Transfer Amount ($)"),
            Map.entry("amount_log", "Log Transfer Size"),
            Map.entry("amount_to_avg30d_ratio", "Ratio vs 30d Average"),
            Map.entry("amount_to_std30d_z", "Amount Z-Score vs 30d Baseline"),
            Map.entry("outflow_to_avail_ratio", "Share of Available Balance"),
            Map.entry("tx_count_10m", "10-Minute Velocity Count"),
            Map.entry("tx_count_1h", "1-Hour Velocity Count"),
            Map.entry("tx_count_24h", "24-Hour Velocity Count"),
            Map.entry("outflow_10m_usd", "10-Minute Cumulative Outflow"),
            Map.entry("outflow_1h_to_avail_ratio", "1-Hour Balance Drain Ratio"),
            Map.entry("is_new_beneficiary", "First-Time Beneficiary"),
            Map.entry("beneficiary_fanin_24h", "Beneficiary 24h Inbound Fan-In"),
            Map.entry("account_age_hours", "Account Tenure (Hours)"),
            Map.entry("hour_sin", "Time-of-Day Cyclical (Sin)"),
            Map.entry("hour_cos", "Nocturnal Window Indicator"),
            Map.entry("device_ip_mismatch", "New Device / IP Mismatch")
    );

    private final AccountRepository accountRepository;
    private final VirtualCardRepository virtualCardRepository;
    private final RiskRuleRepository riskRuleRepository;
    private final RiskAssessmentRepository riskAssessmentRepository;
    private final VelocityService velocityService;
    private final OnnxFraudScorer onnxScorer;
    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;
    private final BankingMetrics metrics;

    public RiskScoringService(
            AccountRepository accountRepository,
            VirtualCardRepository virtualCardRepository,
            RiskRuleRepository riskRuleRepository,
            RiskAssessmentRepository riskAssessmentRepository,
            VelocityService velocityService,
            OnnxFraudScorer onnxScorer,
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            JsonMapper jsonMapper,
            BankingMetrics metrics
    ) {
        this.accountRepository = accountRepository;
        this.virtualCardRepository = virtualCardRepository;
        this.riskRuleRepository = riskRuleRepository;
        this.riskAssessmentRepository = riskAssessmentRepository;
        this.velocityService = velocityService;
        this.onnxScorer = onnxScorer;
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
        this.metrics = metrics;
    }

    public record TransferRiskInput(
            UUID transferId,
            UUID sourceAccountId,
            UUID recipientAccountId,
            long amountMinor,
            String currency,
            Instant occurredAt,
            boolean deviceIpMismatch,
            boolean cardChannel,
            boolean onlineChannel,
            boolean internationalChannel
    ) {
    }

    public record ReasonContribution(
            String feature,
            String label,
            double impact,
            double value,
            double baselineMean
    ) {
    }

    public record RiskEvaluationResult(
            UUID assessmentId,
            double riskScore,
            RiskBand decisionBand,
            InferenceEngineType engine,
            long latencyMicros,
            int ruleVersion,
            String modelVersion,
            List<ReasonContribution> reasonCodes,
            Map<String, Double> featureSnapshot
    ) {
    }

    public record PsiStatus(
            String status,
            double psiValue,
            int sampleSize,
            List<Double> liveBins,
            List<Double> baselineBins
    ) {
    }

    public record PreLockRiskDecision(
            TransferRiskInput input,
            double riskScore,
            RiskBand decisionBand,
            InferenceEngineType engine,
            long latencyMicros,
            int ruleVersion,
            String modelVersion,
            List<ReasonContribution> reasonCodes,
            Map<String, Double> featureSnapshot
    ) {
    }

    /**
     * Evaluates hard policy rules, Redis velocity, and In-JVM ONNX inference BEFORE opening any DB lock.
     */
    public PreLockRiskDecision evaluatePreLock(TransferRiskInput input) {
        Account source = accountRepository.findById(input.sourceAccountId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source account not found"));
        Account recipient = accountRepository.findById(input.recipientAccountId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipient account not found"));

        enforceHardPolicyRules(source, recipient, input);

        RiskRule activeRule = getActiveRule();
        VelocitySnapshot velocity = velocityService.readVelocity(
                input.sourceAccountId(),
                input.recipientAccountId(),
                input.occurredAt().toEpochMilli()
        );
        BaselineStats baseline = queryBaselineStats(source);

        Map<String, Double> features = assembleFeatures(source, input, velocity, baseline);
        ModelManifest manifest = onnxScorer.getManifest();
        float[] vector = toFeatureVector(manifest, features);

        double score;
        RiskBand band;
        InferenceEngineType engine;
        long latencyMicros;

        try {
            OnnxPrediction pred = onnxScorer.score(vector);
            score = pred.probability();
            latencyMicros = pred.latencyMicros();
            engine = InferenceEngineType.ONNX_RUNTIME;
            band = mapProbabilityToBand(score, activeRule);
        } catch (Exception ex) {
            LOG.warn("ONNX scoring failed; engaging conservative rule fallback: {}", ex.getMessage());
            engine = InferenceEngineType.RULE_FALLBACK;
            latencyMicros = 0L;
            band = evaluateFallbackBand(input.amountMinor(), velocity, input.deviceIpMismatch(), activeRule);
            score = switch (band) {
                case LOW -> 0.15;
                case MEDIUM -> 0.55;
                case HIGH -> 0.90;
            };
        }

        metrics.recordOnnxScoring(latencyMicros, engine);
        List<ReasonContribution> topReasons = computeReasonCodes(manifest, features, engine);
        return new PreLockRiskDecision(
                input,
                score,
                band,
                engine,
                latencyMicros,
                activeRule.getRuleVersion(),
                manifest != null ? manifest.modelVersion() : activeRule.getModelVersion(),
                topReasons,
                features
        );
    }

    @Transactional
    public RiskEvaluationResult persistAssessment(PreLockRiskDecision decision) {
        List<Map<String, Object>> reasonPayload = decision.reasonCodes().stream()
                .map(rc -> Map.<String, Object>of(
                        "feature", rc.feature(),
                        "label", rc.label(),
                        "impact", rc.impact(),
                        "value", rc.value(),
                        "baselineMean", rc.baselineMean()
                ))
                .toList();

        RiskAssessment saved = riskAssessmentRepository.save(new RiskAssessment(
                UUID.randomUUID(),
                decision.input().transferId(),
                decision.input().sourceAccountId(),
                decision.modelVersion(),
                decision.ruleVersion(),
                decision.riskScore(),
                decision.decisionBand(),
                decision.engine(),
                decision.latencyMicros(),
                decision.featureSnapshot(),
                reasonPayload
        ));

        return new RiskEvaluationResult(
                saved.getId(),
                decision.riskScore(),
                decision.decisionBand(),
                decision.engine(),
                decision.latencyMicros(),
                decision.ruleVersion(),
                decision.modelVersion(),
                decision.reasonCodes(),
                decision.featureSnapshot()
        );
    }

    @Transactional
    public RiskEvaluationResult evaluateAndPersist(TransferRiskInput input) {
        return persistAssessment(evaluatePreLock(input));
    }

    @Transactional
    public RiskRule updateThresholds(UUID adminUserId, double mediumThreshold, double highThreshold) {
        if (mediumThreshold <= 0.0 || mediumThreshold >= highThreshold || highThreshold > 1.0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Thresholds must satisfy 0 < mediumThreshold < highThreshold <= 1"
            );
        }
        RiskRule current = riskRuleRepository.findFirstByActiveTrueOrderByRuleVersionDesc()
                .orElseThrow(() -> new IllegalStateException("Active risk rule missing"));
        current.deactivate();
        riskRuleRepository.saveAndFlush(current);

        RiskRule next = riskRuleRepository.save(new RiskRule(
                UUID.randomUUID(),
                current.getRuleVersion() + 1,
                current.getModelVersion(),
                mediumThreshold,
                highThreshold,
                current.getFallbackMfaAmountMinor(),
                current.getFallbackHoldAmountMinor(),
                true,
                adminUserId
        ));
        evictRuleCache();
        return next;
    }

    @Transactional(readOnly = true)
    public RiskRule getActiveRule() {
        try {
            String cached = redisTemplate.opsForValue().get(ACTIVE_RULE_CACHE_KEY);
            if (cached != null) {
                return jsonMapper.readValue(cached, RiskRule.class);
            }
        } catch (RuntimeException ignored) {
            // Fall through to DB
        }
        RiskRule rule = riskRuleRepository.findFirstByActiveTrueOrderByRuleVersionDesc()
                .orElseThrow(() -> new IllegalStateException("Active risk rule missing"));
        try {
            redisTemplate.opsForValue().set(
                    ACTIVE_RULE_CACHE_KEY,
                    jsonMapper.writeValueAsString(rule),
                    60,
                    TimeUnit.SECONDS
            );
        } catch (RuntimeException ignored) {
            // Best-effort cache warm
        }
        return rule;
    }

    @Transactional(readOnly = true)
    public PsiStatus computePsiStatus() {
        ModelManifest manifest = onnxScorer.getManifest();
        List<Double> baselineBins = manifest != null ? manifest.baselineScoreBins() : List.of();
        List<RiskAssessment> recent = riskAssessmentRepository.findTop500ByOrderByCreatedAtDesc();
        if (baselineBins.size() != 10 || recent.isEmpty()) {
            return new PsiStatus("INSUFFICIENT_DATA", 0.0, recent.size(), List.of(), baselineBins);
        }

        double[] counts = new double[10];
        for (RiskAssessment assessment : recent) {
            int bin = Math.min(9, Math.max(0, (int) Math.floor(assessment.getRiskScore() * 10.0)));
            counts[bin] += 1.0;
        }
        double total = recent.size() + 10.0;
        List<Double> liveBins = new ArrayList<>(10);
        double psi = 0.0;
        for (int i = 0; i < 10; i++) {
            double actual = (counts[i] + 1.0) / total;
            double expected = Math.max(baselineBins.get(i), 1e-6);
            liveBins.add(actual);
            psi += (actual - expected) * Math.log(actual / expected);
        }
        String status = psi >= 0.25 ? "DRIFT_ALERT" : (psi >= 0.10 ? "MODERATE_SHIFT" : "HEALTHY");
        return new PsiStatus(status, psi, recent.size(), liveBins, baselineBins);
    }

    private void evictRuleCache() {
        try {
            redisTemplate.delete(ACTIVE_RULE_CACHE_KEY);
        } catch (RuntimeException ignored) {
            // Non-fatal
        }
    }

    private void enforceHardPolicyRules(Account source, Account recipient, TransferRiskInput input) {
        if (source.getStatus() != AccountStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Source account is frozen or closed");
        }
        if (recipient.getStatus() != AccountStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Recipient account is inactive");
        }
        if (!source.getCurrency().equalsIgnoreCase(input.currency())
                || !recipient.getCurrency().equalsIgnoreCase(input.currency())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Currency mismatch on transfer");
        }
        if (input.cardChannel()) {
            List<VirtualCard> cards = virtualCardRepository.findByOwnerUserIdOrderByCreatedAtDesc(
                    source.getOwnerUserId()
            ).stream()
                    .filter(c -> c.getAccountId().equals(source.getId()))
                    .toList();
            VirtualCard card = cards.stream()
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.UNPROCESSABLE_CONTENT,
                            "No virtual card linked to source account"
                    ));
            if (card.getStatus() != CardStatus.ACTIVE) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Virtual card is frozen");
            }
            if (input.onlineChannel() && !card.isOnlineEnabled()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Online card channel disabled");
            }
            if (input.internationalChannel() && !card.isInternationalEnabled()) {
                throw new ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "International card channel disabled"
                );
            }
            if (input.amountMinor() > card.getDailyLimitMinor()) {
                throw new ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "Transfer exceeds virtual card daily spend limit"
                );
            }
        }
    }

    private BaselineStats queryBaselineStats(Account source) {
        return jdbcTemplate.query(
                """
                SELECT COALESCE(AVG(amount_minor), 15000.0) AS avg_minor,
                       COALESCE(STDDEV_POP(amount_minor), 5000.0) AS std_minor
                FROM ledger_lines
                WHERE account_id = ?
                  AND direction = 'DEBIT'
                  AND created_at >= NOW() - INTERVAL '30 days'
                """,
                rs -> {
                    if (rs.next()) {
                        return new BaselineStats(
                                rs.getDouble("avg_minor") / 100.0,
                                Math.max(rs.getDouble("std_minor") / 100.0, 25.0)
                        );
                    }
                    return new BaselineStats(150.0, 50.0);
                },
                source.getId()
        );
    }

    private Map<String, Double> assembleFeatures(
            Account source,
            TransferRiskInput input,
            VelocitySnapshot vel,
            BaselineStats baseline
    ) {
        double amountUsd = input.amountMinor() / 100.0;
        double availUsd = Math.max(source.getAvailableBalanceMinor() / 100.0, 1.0);
        double avg30d = Math.max(baseline.avg30dUsd(), 10.0);
        double std30d = Math.max(baseline.std30dUsd(), 25.0);
        double outflow10mUsd = vel.outflow10mMinor() / 100.0;
        double outflow1hUsd = vel.outflow1hMinor() / 100.0;

        double accountAgeHours = Math.max(
                1.0,
                Duration.between(source.getCreatedAt(), input.occurredAt()).toMinutes() / 60.0
        );
        int hourUtc = input.occurredAt().atOffset(ZoneOffset.UTC).getHour();
        double angle = 2.0 * Math.PI * hourUtc / 24.0;

        Map<String, Double> features = new LinkedHashMap<>();
        features.put("amount_usd", amountUsd);
        features.put("amount_log", Math.log1p(amountUsd));
        features.put("amount_to_avg30d_ratio", amountUsd / avg30d);
        features.put("amount_to_std30d_z", (amountUsd - avg30d) / std30d);
        features.put("outflow_to_avail_ratio", amountUsd / availUsd);
        features.put("tx_count_10m", (double) vel.txCount10m());
        features.put("tx_count_1h", (double) vel.txCount1h());
        features.put("tx_count_24h", (double) vel.txCount24h());
        features.put("outflow_10m_usd", outflow10mUsd);
        features.put("outflow_1h_to_avail_ratio", (outflow1hUsd + amountUsd) / availUsd);
        features.put("is_new_beneficiary", vel.newBeneficiary() ? 1.0 : 0.0);
        features.put("beneficiary_fanin_24h", (double) vel.beneficiaryFanIn24h());
        features.put("account_age_hours", accountAgeHours);
        features.put("hour_sin", Math.sin(angle));
        features.put("hour_cos", Math.cos(angle));
        features.put("device_ip_mismatch", input.deviceIpMismatch() ? 1.0 : 0.0);
        return features;
    }

    private static float[] toFeatureVector(ModelManifest manifest, Map<String, Double> features) {
        List<String> orderedNames = manifest.featureNames();
        float[] vector = new float[orderedNames.size()];
        for (int i = 0; i < orderedNames.size(); i++) {
            vector[i] = features.getOrDefault(orderedNames.get(i), 0.0).floatValue();
        }
        return vector;
    }

    private static RiskBand mapProbabilityToBand(double score, RiskRule rule) {
        if (score >= rule.getHighThreshold()) {
            return RiskBand.HIGH;
        }
        if (score >= rule.getMediumThreshold()) {
            return RiskBand.MEDIUM;
        }
        return RiskBand.LOW;
    }

    private static RiskBand evaluateFallbackBand(
            long amountMinor,
            VelocitySnapshot velocity,
            boolean deviceMismatch,
            RiskRule rule
    ) {
        if (amountMinor >= rule.getFallbackHoldAmountMinor()
                || (deviceMismatch && velocity.newBeneficiary())
                || velocity.txCount10m() >= 3) {
            return RiskBand.HIGH;
        }
        if (amountMinor >= rule.getFallbackMfaAmountMinor() || velocity.newBeneficiary() || deviceMismatch) {
            return RiskBand.MEDIUM;
        }
        return RiskBand.LOW;
    }

    private static List<ReasonContribution> computeReasonCodes(
            ModelManifest manifest,
            Map<String, Double> features,
            InferenceEngineType engine
    ) {
        if (manifest == null) {
            return List.of();
        }
        List<ReasonContribution> contributions = new ArrayList<>();
        for (String feature : manifest.featureNames()) {
            double val = features.getOrDefault(feature, 0.0);
            double mean = manifest.baselineMeans().getOrDefault(feature, 0.0);
            double std = Math.max(manifest.baselineStds().getOrDefault(feature, 1.0), 1e-4);
            double weight = manifest.featureImportanceWeights().getOrDefault(feature, 0.05);

            // For account_age_hours, newer accounts carry higher risk; reverse sign so younger accounts show positive impact
            double z = "account_age_hours".equals(feature) ? (mean - val) / std : (val - mean) / std;
            double impact = z * weight;
            if (engine == InferenceEngineType.RULE_FALLBACK && "amount_usd".equals(feature)) {
                impact += 0.25;
            }
            contributions.add(new ReasonContribution(
                    feature,
                    FEATURE_LABELS.getOrDefault(feature, feature),
                    Math.round(impact * 10_000.0) / 10_000.0,
                    Math.round(val * 1000.0) / 1000.0,
                    Math.round(mean * 1000.0) / 1000.0
            ));
        }
        return contributions.stream()
                .sorted(Comparator.comparingDouble((ReasonContribution r) -> Math.abs(r.impact())).reversed())
                .limit(6)
                .toList();
    }

    private record BaselineStats(double avg30dUsd, double std30dUsd) {
    }
}
