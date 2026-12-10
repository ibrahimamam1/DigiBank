"""Automated verification of synthetic training, ONNX export parity, and manifest quality."""

from pathlib import Path
import sys

ML_ROOT = Path(__file__).resolve().parents[1]
if str(ML_ROOT) not in sys.path:
    sys.path.insert(0, str(ML_ROOT))

from features import FEATURE_NAMES  # noqa: E402
from train_fraud_model import train_and_export  # noqa: E402


def test_training_and_onnx_parity(tmp_path: Path) -> None:
    manifest = train_and_export(output_dir=tmp_path)
    assert (tmp_path / "fraud_model.onnx").exists()
    assert (tmp_path / "model-manifest.json").exists()
    assert manifest["featureNames"] == FEATURE_NAMES
    assert manifest["evaluation"]["prAuc"] >= 0.90
    assert manifest["evaluation"]["recallAt1PctFpr"] >= 0.85
    assert manifest["evaluation"]["onnxMaxParityDiff"] < 1e-4
    assert abs(sum(manifest["baselineScoreBins"]) - 1.0) < 1e-6
