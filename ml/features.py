"""Canonical feature definition shared between offline ML training and online ONNX scoring."""

import math
from typing import Final

FEATURE_NAMES: Final[list[str]] = [
    "amount_usd",
    "amount_log",
    "amount_to_avg30d_ratio",
    "amount_to_std30d_z",
    "outflow_to_avail_ratio",
    "tx_count_10m",
    "tx_count_1h",
    "tx_count_24h",
    "outflow_10m_usd",
    "outflow_1h_to_avail_ratio",
    "is_new_beneficiary",
    "beneficiary_fanin_24h",
    "account_age_hours",
    "hour_sin",
    "hour_cos",
    "device_ip_mismatch",
]


def encode_hour_cyclical(hour_utc: int) -> tuple[float, float]:
    angle = 2.0 * math.pi * (hour_utc % 24) / 24.0
    return math.sin(angle), math.cos(angle)
