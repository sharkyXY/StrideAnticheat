"""Feature engineering matching Java MlFeatureExtractor (stride_ml_v1)."""

from __future__ import annotations

import json
import math
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable

import numpy as np

CONTRACT_VERSION = "stride_ml_v1"
WINDOW_SIZE = 20
WINDOW_FEATURE_COUNT = 18
SEQUENCE_FEATURE_COUNT = 10

WINDOW_FEATURE_NAMES = [
    "mean_abs_dyaw",
    "std_abs_dyaw",
    "max_abs_dyaw",
    "mean_abs_dpitch",
    "std_abs_dpitch",
    "mean_yaw_accel",
    "mean_jerk",
    "low_gcd_ratio",
    "smooth_const_ratio",
    "mean_fov_deg",
    "std_fov_deg",
    "aim_lock_ratio",
    "zero_tick_snap_ratio",
    "mean_click_ms",
    "std_click_ms",
    "click_outlier_ratio",
    "hit_accuracy",
    "mean_target_dist",
]


@dataclass(slots=True)
class HitSample:
    dy: float
    dp: float
    yaw_accel: float
    jerk: float
    gcd: float
    aim_lock_ticks: int
    fov: float
    dist: float
    ray_hit: bool
    zero_tick: bool
    click_ms: float


def extract_window_features(window: list[HitSample]) -> np.ndarray:
    """Exact mirror of Java MlFeatureExtractor.extractWindowFeatures."""
    n = len(window)
    out = np.zeros(WINDOW_FEATURE_COUNT, dtype=np.float32)
    if n <= 0:
        return out

    ady = np.array([abs(s.dy) for s in window], dtype=np.float64)
    adp = np.array([abs(s.dp) for s in window], dtype=np.float64)
    ayacc = np.array([abs(s.yaw_accel) for s in window], dtype=np.float64)
    ajerk = np.array([abs(s.jerk) for s in window], dtype=np.float64)
    fov = np.array([s.fov for s in window], dtype=np.float64)
    lock = np.array([min(1.0, s.aim_lock_ticks / 15.0) for s in window], dtype=np.float64)
    ztick = np.array([1.0 if s.zero_tick else 0.0 for s in window], dtype=np.float64)
    clk = np.array([s.click_ms for s in window], dtype=np.float64)
    hit = np.array([1.0 if s.ray_hit else 0.0 for s in window], dtype=np.float64)
    dist = np.array([s.dist for s in window], dtype=np.float64)

    low_gcd = sum(1.0 for s in window if 0.0 <= s.gcd < 0.002) / n
    smooth_const = sum(1.0 for s in window if abs(s.yaw_accel) < 0.15 and abs(s.dy) > 1.0) / n
    mean_clk = float(clk.mean())
    click_outliers = sum(1.0 for c in clk if c < 40.0 or abs(c - mean_clk) < 3.0) / n

    out[0] = float(ady.mean())
    out[1] = float(ady.std(ddof=0))
    out[2] = float(ady.max())
    out[3] = float(adp.mean())
    out[4] = float(adp.std(ddof=0))
    out[5] = float(ayacc.mean())
    out[6] = float(ajerk.mean())
    out[7] = float(low_gcd)
    out[8] = float(smooth_const)
    out[9] = float(fov.mean())
    out[10] = float(fov.std(ddof=0))
    out[11] = float(lock.mean())
    out[12] = float(ztick.mean())
    out[13] = mean_clk
    out[14] = float(clk.std(ddof=0))
    out[15] = float(click_outliers)
    out[16] = float(hit.mean())
    out[17] = float(dist.mean())
    return out


def extract_sequence_features(window: list[HitSample]) -> np.ndarray:
    """Exact mirror of Java MlFeatureExtractor.extractSequenceFeatures -> [20, 10]."""
    out = np.zeros((WINDOW_SIZE, SEQUENCE_FEATURE_COUNT), dtype=np.float32)
    n = len(window)
    pad = max(0, WINDOW_SIZE - n)
    for t in range(WINDOW_SIZE):
        if t < pad or (t - pad) >= n:
            continue
        s = window[t - pad]
        out[t, 0] = abs(s.dy)
        out[t, 1] = abs(s.dp)
        out[t, 2] = abs(s.yaw_accel)
        out[t, 3] = abs(s.jerk)
        out[t, 4] = s.fov
        out[t, 5] = s.dist
        out[t, 6] = min(1.0, s.aim_lock_ticks / 15.0)
        out[t, 7] = 1.0 if s.zero_tick else 0.0
        out[t, 8] = s.click_ms / 100.0
        out[t, 9] = 1.0 if (0.0 <= s.gcd < 0.002) else 0.0
    return out


def load_jsonl_sessions(datasets_dir: Path) -> list[tuple[int, str, list[HitSample]]]:
    """Loads recorded /ac record *.jsonl sessions into hit lists."""
    sessions: list[tuple[int, str, list[HitSample]]] = []
    if not datasets_dir.exists():
        return sessions
    for idx, path in enumerate(sorted(datasets_dir.glob("*.jsonl"))):
        hits: list[HitSample] = []
        label: int | None = None
        with path.open("r", encoding="utf-8") as fh:
            for line in fh:
                line = line.strip()
                if not line:
                    continue
                row = json.loads(line)
                if label is None:
                    label = 1 if row.get("label") == "cheat" else 0
                if row.get("event") != "hit":
                    continue
                hits.append(
                    HitSample(
                        dy=float(row.get("dy", 0.0)),
                        dp=float(row.get("dp", 0.0)),
                        yaw_accel=float(row.get("yaw_accel", 0.0)),
                        jerk=float(row.get("jerk", 0.0)),
                        gcd=float(row.get("gcd", -1.0)),
                        aim_lock_ticks=int(row.get("aim_lock_ticks", 0)),
                        fov=float(row.get("fov", 12.0)),
                        dist=float(row.get("dist", 2.7)),
                        ray_hit=bool(row.get("ray_hit", 1)),
                        zero_tick=bool(row.get("zero_tick", 0)),
                        click_ms=float(row.get("click_ms", 120.0)),
                    )
                )
        if label is not None and len(hits) >= WINDOW_SIZE:
            sessions.append((label, path.stem, hits))
    return sessions


def _simulate_session_hits(rng: np.random.Generator, profile: str, num_hits: int) -> list[HitSample]:
    """Simulates realistic vanilla-lagged legit sessions (including skilled PvP) vs subtle ghost cheats."""
    hits: list[HitSample] = []
    sens = float(rng.uniform(0.25, 0.75))
    vanilla_gcd = ((sens * 0.6 + 0.2) ** 3) * 1.2
    prev_dy = 0.0

    for _ in range(num_hits):
        if profile in ("legit", "legit_lagged", "legit_sweaty"):
            lag_boost = 1.3 if profile == "legit_lagged" else 1.0
            skill_tight = 0.65 if profile == "legit_sweaty" else 1.0
            dy_raw = rng.normal(0.0, 6.8 * lag_boost * skill_tight)
            dp_raw = rng.normal(0.0, 3.4 * lag_boost * skill_tight)
            dy = round(dy_raw / vanilla_gcd) * vanilla_gcd
            dp = round(dp_raw / vanilla_gcd) * vanilla_gcd
            yaw_accel = dy - prev_dy + float(rng.normal(0.0, 2.0))
            jerk = abs(yaw_accel) + float(rng.exponential(1.2))
            gcd = vanilla_gcd * float(rng.uniform(0.90, 1.06))
            # Skilled players sometimes maintain tight FOV & occasional 0-tick entries
            fov_mean = 6.2 if profile == "legit_sweaty" else 11.8 * lag_boost
            fov = float(np.clip(rng.normal(fov_mean, 4.8), 0.6, 40.0))
            dist = float(np.clip(rng.normal(2.74 if profile == "legit_sweaty" else 2.66, 0.22), 1.4, 3.06))
            lock_ticks = int(rng.poisson(2.4 if profile == "legit_sweaty" else 1.1))
            zero_tick = bool(rng.random() < (0.20 if profile == "legit_sweaty" else 0.10))
            ray_hit = bool(rng.random() < (0.89 if profile == "legit_sweaty" else (0.76 if profile == "legit_lagged" else 0.83)))
            click_ms = float(np.clip(rng.normal(98.0 if profile == "legit_sweaty" else 132.0, 22.0), 58.0, 320.0))
        elif profile == "legit_aim_assist":
            # Subtle ghost aim-assist mixed with human noise (partial smooth pull + partial GCD drift)
            humanize = rng.random() < 0.35
            dy = round(float(rng.normal(0.0, 5.0)) / vanilla_gcd) * vanilla_gcd if humanize else float(rng.normal(3.6, 2.3))
            dp = float(rng.normal(1.6, 1.3))
            yaw_accel = float(rng.normal(0.0, 1.6)) if humanize else float(rng.normal(0.06, 0.28))
            jerk = abs(yaw_accel) + float(rng.uniform(0.1, 1.4))
            gcd = vanilla_gcd if humanize else float(rng.uniform(0.0001, 0.0022))
            fov = float(np.clip(rng.normal(4.6, 2.8), 0.3, 16.0))
            dist = float(np.clip(rng.normal(2.83, 0.18), 1.9, 3.08))
            lock_ticks = int(np.clip(rng.poisson(5.2), 1, 15))
            zero_tick = bool(rng.random() < 0.29)
            ray_hit = bool(rng.random() < 0.91)
            click_ms = float(np.clip(rng.normal(102.0, 18.0), 62.0, 185.0))
        elif profile == "triggerbot_autoclicker":
            dy = round(float(rng.normal(0.0, 5.8)) / vanilla_gcd) * vanilla_gcd
            dp = round(float(rng.normal(0.0, 3.1)) / vanilla_gcd) * vanilla_gcd
            yaw_accel = dy - prev_dy + float(rng.normal(0.0, 1.3))
            jerk = abs(yaw_accel) + float(rng.exponential(0.9))
            gcd = vanilla_gcd if rng.random() < 0.72 else float(rng.uniform(0.0002, 0.0019))
            fov = float(np.clip(rng.normal(5.8, 3.4), 0.5, 19.0))
            dist = float(np.clip(rng.normal(2.86, 0.15), 2.0, 3.10))
            lock_ticks = int(rng.poisson(2.8))
            zero_tick = bool(rng.random() < 0.44)
            ray_hit = bool(rng.random() < 0.93)
            click_ms = float(np.clip(rng.normal(82.0, 11.0), 50.0, 135.0))
        else:  # soft_killaura
            dy = float(rng.normal(0.0, 12.5))
            dp = float(rng.normal(0.0, 5.2))
            yaw_accel = float(rng.normal(0.0, 0.22)) if rng.random() < 0.40 else float(rng.normal(0.0, 6.2))
            jerk = abs(yaw_accel) + float(rng.uniform(0.2, 3.8))
            gcd = vanilla_gcd if rng.random() < 0.35 else float(rng.uniform(0.00005, 0.0015))
            fov = float(np.clip(rng.normal(14.5, 11.0), 0.5, 65.0))
            dist = float(np.clip(rng.normal(2.90, 0.16), 2.1, 3.20))
            lock_ticks = int(np.clip(rng.poisson(4.2), 0, 15))
            zero_tick = bool(rng.random() < 0.34)
            ray_hit = bool(rng.random() < 0.90)
            click_ms = float(np.clip(rng.normal(92.0, 14.0), 55.0, 155.0))

        prev_dy = dy
        hits.append(
            HitSample(
                dy=float(dy),
                dp=float(dp),
                yaw_accel=float(yaw_accel),
                jerk=float(jerk),
                gcd=float(gcd),
                aim_lock_ticks=lock_ticks,
                fov=fov,
                dist=dist,
                ray_hit=ray_hit,
                zero_tick=zero_tick,
                click_ms=click_ms,
            )
        )
    return hits


def build_window_dataset(
    recorded_sessions: Iterable[tuple[int, str, list[HitSample]]],
    seed: int = 42,
    synthetic_sessions_per_class: int = 120,
    hits_per_session: int = 90,
    stride: int = 4,
):
    """Builds grouped windows across recorded + realistic simulated sessions."""
    rng = np.random.default_rng(seed)
    all_sessions: list[tuple[int, str, list[HitSample]]] = list(recorded_sessions)

    legit_profiles = ("legit", "legit_lagged", "legit_sweaty")
    for i in range(synthetic_sessions_per_class):
        prof = legit_profiles[i % len(legit_profiles)]
        all_sessions.append((0, f"syn_{prof}_{i}", _simulate_session_hits(rng, prof, hits_per_session)))

    cheat_profiles = ("legit_aim_assist", "triggerbot_autoclicker", "soft_killaura")
    for i in range(synthetic_sessions_per_class):
        prof = cheat_profiles[i % len(cheat_profiles)]
        all_sessions.append((1, f"syn_{prof}_{i}", _simulate_session_hits(rng, prof, hits_per_session)))

    x_win, x_seq, y, groups = [], [], [], []
    for label, group_name, hits in all_sessions:
        for start in range(0, len(hits) - WINDOW_SIZE + 1, stride):
            w = hits[start : start + WINDOW_SIZE]
            x_win.append(extract_window_features(w))
            x_seq.append(extract_sequence_features(w))
            y.append(label)
            groups.append(group_name)

    return (
        np.stack(x_win).astype(np.float32),
        np.stack(x_seq).astype(np.float32),
        np.array(y, dtype=np.int64),
        np.array(groups),
    )


def generate_one_hour_legit_benchmark(seed: int = 2026) -> tuple[np.ndarray, np.ndarray]:
    """Generates ~1 hour of continuous lagged + high-skill legit PvP play (1800 sliding windows)."""
    rng = np.random.default_rng(seed)
    hits = _simulate_session_hits(rng, "legit_lagged", 4820) + _simulate_session_hits(rng, "legit_sweaty", 2400)
    x_win, x_seq = [], []
    for start in range(0, len(hits) - WINDOW_SIZE + 1, 4):
        w = hits[start : start + WINDOW_SIZE]
        x_win.append(extract_window_features(w))
        x_seq.append(extract_sequence_features(w))
    return np.stack(x_win).astype(np.float32), np.stack(x_seq).astype(np.float32)
