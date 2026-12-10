"""Offline LightGBM fraud model training, SHAP attribution export, and ONNX artifact generator."""

from __future__ import annotations

import json
from pathlib import Path

import lightgbm as lgb
import numpy as np
import onnxruntime as ort
import pandas as pd
import shap
from onnxmltools import convert_lightgbm
from onnxmltools.convert.common.data_types import FloatTensorType
from sklearn.metrics import average_precision_score, brier_score_loss, roc_auc_score, roc_curve
from sklearn.model_selection import train_test_split

from features import FEATURE_NAMES, encode_hour_cyclical

MODEL_VERSION = "fraud-lgbm-v1"
RANDOM_SEED = 42


def generate_synthetic_transactions(n_samples: int = 32_000, seed: int = RANDOM_SEED) -> pd.DataFrame:
    """Generates calibrated tabular banking transfers with realistic fraud patterns."""
    rng = np.random.default_rng(seed)
    n_fraud = int(n_samples * 0.045)
    n_legit = n_samples - n_fraud

    def sample_block(count: int, is_fraud: bool) -> pd.DataFrame:
        avg30d = rng.lognormal(mean=5.1, sigma=0.65, size=count).clip(25.0, 8_000.0)
        std30d = (avg30d * rng.uniform(0.18, 0.45, size=count)).clip(15.0, 2_500.0)
        avail = (avg30d * rng.uniform(1.8, 12.0, size=count)).clip(150.0, 80_000.0)

        if not is_fraud:
            # Mix normal day-to-day transfers with occasional high-value legitimate spikes / travel / new payees
            is_gray_legit = rng.random(count) < 0.14
            amount = (avg30d * rng.lognormal(mean=-0.05, sigma=0.55, size=count)).clip(5.0, avail * 0.85)
            amount = np.where(is_gray_legit, (avg30d * rng.uniform(1.8, 4.2, size=count)).clip(150.0, avail * 0.88), amount)
            tx_10m = rng.poisson(0.18, size=count).clip(0, 4)
            tx_1h = tx_10m + rng.poisson(0.45, size=count).clip(0, 5)
            tx_24h = tx_1h + rng.poisson(1.4, size=count).clip(0, 10)
            outflow_10m = tx_10m * rng.uniform(25.0, 300.0, size=count)
            outflow_1h = outflow_10m + (tx_1h - tx_10m) * rng.uniform(25.0, 320.0, size=count)
            is_new_bene = np.where(is_gray_legit, rng.binomial(1, 0.55, size=count), rng.binomial(1, 0.18, size=count))
            fanin_24h = rng.poisson(0.8, size=count).clip(0, 6)
            age_hours = np.where(rng.random(count) < 0.08, rng.uniform(12.0, 96.0, size=count), rng.uniform(120.0, 18_000.0, size=count))
            hours = rng.choice(np.arange(24), size=count, p=_daytime_hour_probs())
            device_mismatch = np.where(is_gray_legit, rng.binomial(1, 0.22, size=count), rng.binomial(1, 0.05, size=count))
        else:
            archetype = rng.choice(["ato_burst", "structuring_mule", "nocturnal_drain", "low_and_slow"], size=count, p=[0.35, 0.30, 0.20, 0.15])
            amount = np.empty(count)
            tx_10m = np.zeros(count, dtype=int)
            tx_1h = np.zeros(count, dtype=int)
            tx_24h = np.zeros(count, dtype=int)
            outflow_10m = np.zeros(count)
            outflow_1h = np.zeros(count)
            is_new_bene = np.ones(count, dtype=int)
            fanin_24h = np.zeros(count, dtype=int)
            age_hours = np.empty(count)
            hours = np.zeros(count, dtype=int)
            device_mismatch = np.zeros(count, dtype=int)

            for i, kind in enumerate(archetype):
                if kind == "ato_burst":
                    amount[i] = min(avail[i] * rng.uniform(0.40, 0.95), max(avg30d[i] * rng.uniform(2.2, 7.0), 550.0))
                    tx_10m[i] = int(rng.integers(2, 7))
                    tx_1h[i] = tx_10m[i] + int(rng.integers(1, 6))
                    tx_24h[i] = tx_1h[i] + int(rng.integers(0, 6))
                    outflow_10m[i] = tx_10m[i] * rng.uniform(250.0, 1100.0)
                    outflow_1h[i] = outflow_10m[i] + rng.uniform(250.0, 2200.0)
                    is_new_bene[i] = int(rng.random() < 0.88)
                    fanin_24h[i] = int(rng.integers(1, 7))
                    age_hours[i] = float(rng.uniform(24.0, 5_000.0))
                    hours[i] = int(rng.integers(0, 24))
                    device_mismatch[i] = int(rng.random() < 0.82)
                elif kind == "structuring_mule":
                    amount[i] = float(rng.choice([950.0, 1450.0, 1950.0, 2450.0, 2950.0]) + rng.normal(0.0, 25.0))
                    amount[i] = min(amount[i], max(avail[i] * 0.9, 350.0))
                    tx_10m[i] = int(rng.integers(1, 4))
                    tx_1h[i] = tx_10m[i] + int(rng.integers(1, 5))
                    tx_24h[i] = tx_1h[i] + int(rng.integers(1, 5))
                    outflow_10m[i] = tx_10m[i] * rng.uniform(250.0, 900.0)
                    outflow_1h[i] = outflow_10m[i] + rng.uniform(200.0, 1400.0)
                    is_new_bene[i] = int(rng.random() < 0.92)
                    fanin_24h[i] = int(rng.integers(2, 12))
                    age_hours[i] = float(rng.uniform(4.0, 2_000.0))
                    hours[i] = int(rng.integers(0, 24))
                    device_mismatch[i] = int(rng.random() < 0.40)
                elif kind == "nocturnal_drain":
                    amount[i] = min(avail[i] * rng.uniform(0.55, 0.98), max(avg30d[i] * rng.uniform(2.5, 8.5), 650.0))
                    tx_10m[i] = int(rng.integers(0, 3))
                    tx_1h[i] = tx_10m[i] + int(rng.integers(0, 3))
                    tx_24h[i] = tx_1h[i] + int(rng.integers(0, 3))
                    outflow_10m[i] = tx_10m[i] * rng.uniform(150.0, 700.0)
                    outflow_1h[i] = outflow_10m[i] + rng.uniform(100.0, 1100.0)
                    is_new_bene[i] = int(rng.random() < 0.80)
                    fanin_24h[i] = int(rng.integers(0, 5))
                    age_hours[i] = float(rng.uniform(1.0, 120.0))
                    hours[i] = int(rng.choice([0, 1, 2, 3, 4, 23]))
                    device_mismatch[i] = int(rng.random() < 0.55)
                else:
                    # Low-and-slow probe fraud overlapping legitimate distributions
                    amount[i] = min(avail[i] * rng.uniform(0.25, 0.55), avg30d[i] * rng.uniform(1.5, 3.0))
                    tx_10m[i] = int(rng.integers(0, 2))
                    tx_1h[i] = tx_10m[i] + int(rng.integers(0, 3))
                    tx_24h[i] = tx_1h[i] + int(rng.integers(1, 4))
                    outflow_10m[i] = tx_10m[i] * rng.uniform(80.0, 350.0)
                    outflow_1h[i] = outflow_10m[i] + rng.uniform(50.0, 500.0)
                    is_new_bene[i] = int(rng.random() < 0.72)
                    fanin_24h[i] = int(rng.integers(1, 4))
                    age_hours[i] = float(rng.uniform(48.0, 4_000.0))
                    hours[i] = int(rng.integers(0, 24))
                    device_mismatch[i] = int(rng.random() < 0.35)

        amount = np.clip(amount, 5.0, 50_000.0)
        hour_sin = np.array([encode_hour_cyclical(int(h))[0] for h in hours])
        hour_cos = np.array([encode_hour_cyclical(int(h))[1] for h in hours])

        return pd.DataFrame(
            {
                "amount_usd": amount,
                "amount_log": np.log1p(amount),
                "amount_to_avg30d_ratio": amount / np.maximum(avg30d, 10.0),
                "amount_to_std30d_z": (amount - avg30d) / np.maximum(std30d, 25.0),
                "outflow_to_avail_ratio": amount / np.maximum(avail, 1.0),
                "tx_count_10m": tx_10m.astype(float),
                "tx_count_1h": tx_1h.astype(float),
                "tx_count_24h": tx_24h.astype(float),
                "outflow_10m_usd": outflow_10m,
                "outflow_1h_to_avail_ratio": (outflow_1h + amount) / np.maximum(avail, 1.0),
                "is_new_beneficiary": is_new_bene.astype(float),
                "beneficiary_fanin_24h": fanin_24h.astype(float),
                "account_age_hours": age_hours,
                "hour_sin": hour_sin,
                "hour_cos": hour_cos,
                "device_ip_mismatch": device_mismatch.astype(float),
                "label": int(is_fraud),
            }
        )

    df = pd.concat([sample_block(n_legit, False), sample_block(n_fraud, True)], ignore_index=True)
    return df.sample(frac=1.0, random_state=seed).reset_index(drop=True)


def _daytime_hour_probs() -> np.ndarray:
    weights = np.array([0.01, 0.01, 0.01, 0.01, 0.01, 0.02, 0.03, 0.05, 0.06, 0.07, 0.07, 0.07,
                        0.07, 0.07, 0.07, 0.07, 0.07, 0.06, 0.05, 0.04, 0.03, 0.02, 0.02, 0.02])
    return weights / weights.sum()


def train_and_export(output_dir: Path, backend_ml_dir: Path | None = None) -> dict:
    output_dir.mkdir(parents=True, exist_ok=True)
    df = generate_synthetic_transactions()

    X = df[FEATURE_NAMES].astype(np.float32)
    y = df["label"].astype(np.int64)

    X_train, X_test, y_train, y_test = train_test_split(
        X, y, test_size=0.25, stratify=y, random_state=RANDOM_SEED
    )

    model = lgb.LGBMClassifier(
        objective="binary",
        n_estimators=160,
        learning_rate=0.06,
        num_leaves=31,
        subsample=0.85,
        colsample_bytree=0.85,
        min_child_samples=30,
        random_state=RANDOM_SEED,
        verbose=-1,
    )
    model.fit(X_train, y_train)

    test_probs = model.predict_proba(X_test)[:, 1]
    pr_auc = float(average_precision_score(y_test, test_probs))
    roc_auc = float(roc_auc_score(y_test, test_probs))
    brier = float(brier_score_loss(y_test, test_probs))

    fpr, tpr, _ = roc_curve(y_test, test_probs)
    mask_1pct = fpr <= 0.01
    recall_at_1pct_fpr = float(tpr[mask_1pct].max()) if np.any(mask_1pct) else 0.0

    # Export ONNX without ZipMap so output[1] is a flat float32[N, 2] probability tensor
    onnx_model = convert_lightgbm(
        model,
        initial_types=[("float_input", FloatTensorType([None, len(FEATURE_NAMES)]))],
        target_opset=15,
        zipmap=False,
    )
    onnx_path = output_dir / "fraud_model.onnx"
    onnx_path.write_bytes(onnx_model.SerializeToString())

    # Verify ONNX parity against LightGBM
    sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    input_name = sess.get_inputs()[0].name
    ort_outputs = sess.run(None, {input_name: X_test.to_numpy(dtype=np.float32)})
    ort_probs = np.asarray(ort_outputs[1])[:, 1]
    max_parity_diff = float(np.max(np.abs(ort_probs - test_probs)))
    if max_parity_diff > 1e-4:
        raise RuntimeError(f"ONNX parity check failed: max diff={max_parity_diff}")

    # Compute SHAP global feature importances for lightweight JVM reason attribution
    explainer = shap.TreeExplainer(model)
    shap_sample = X_test.iloc[:500]
    shap_vals = explainer.shap_values(shap_sample)
    if isinstance(shap_vals, list):
        shap_matrix = np.asarray(shap_vals[1])
    else:
        shap_matrix = np.asarray(shap_vals)
    mean_abs_shap = np.mean(np.abs(shap_matrix), axis=0)
    norm_weights = mean_abs_shap / max(float(np.sum(mean_abs_shap)), 1e-9)

    # Baseline score histogram (10 equal-width bins [0, 1]) for PSI drift tracking
    score_hist, _ = np.histogram(test_probs, bins=np.linspace(0.0, 1.0, 11))
    score_bin_props = ((score_hist + 1.0) / (len(test_probs) + 10.0)).tolist()

    manifest = {
        "modelVersion": MODEL_VERSION,
        "featureNames": FEATURE_NAMES,
        "baselineMeans": {col: float(X_train[col].mean()) for col in FEATURE_NAMES},
        "baselineStds": {col: float(max(X_train[col].std(), 1e-4)) for col in FEATURE_NAMES},
        "featureImportanceWeights": {
            col: float(norm_weights[idx]) for idx, col in enumerate(FEATURE_NAMES)
        },
        "baselineScoreBins": score_bin_props,
        "recommendedThresholds": {"medium": 0.35, "high": 0.75},
        "evaluation": {
            "trainRows": int(len(X_train)),
            "testRows": int(len(X_test)),
            "fraudRate": float(y.mean()),
            "prAuc": pr_auc,
            "rocAuc": roc_auc,
            "brierScore": brier,
            "recallAt1PctFpr": recall_at_1pct_fpr,
            "onnxMaxParityDiff": max_parity_diff,
        },
    }

    manifest_path = output_dir / "model-manifest.json"
    manifest_path.write_text(json.dumps(manifest, indent=2), encoding="utf-8")

    if backend_ml_dir is not None:
        backend_ml_dir.mkdir(parents=True, exist_ok=True)
        (backend_ml_dir / "fraud_model.onnx").write_bytes(onnx_path.read_bytes())
        (backend_ml_dir / "model-manifest.json").write_text(
            manifest_path.read_text(encoding="utf-8"), encoding="utf-8"
        )

    return manifest


if __name__ == "__main__":
    root = Path(__file__).resolve().parent
    result = train_and_export(
        output_dir=root / "artifacts",
        backend_ml_dir=root.parent / "backend" / "src" / "main" / "resources" / "ml",
    )
    print(json.dumps(result["evaluation"], indent=2))
