"""Compare GBDT (LightGBM) vs 1D-CNN/LSTM on held-out windows + 1-hour lagged legit stream, and export best ONNX."""

from __future__ import annotations

import argparse
import json
import shutil
from pathlib import Path

import lightgbm as lgb
import numpy as np
import onnx
import onnxruntime as ort
import onnxmltools
import torch
import torch.nn as nn
from onnxmltools.convert.common.data_types import FloatTensorType
from sklearn.metrics import precision_score, recall_score, roc_auc_score
from sklearn.model_selection import GroupShuffleSplit
from torch.utils.data import DataLoader, TensorDataset

from .features import (
    CONTRACT_VERSION,
    SEQUENCE_FEATURE_COUNT,
    WINDOW_FEATURE_COUNT,
    WINDOW_FEATURE_NAMES,
    WINDOW_SIZE,
    build_window_dataset,
    generate_one_hour_legit_benchmark,
    load_jsonl_sessions,
)


class CombatConvLstmNet(nn.Module):
    def __init__(self, in_features: int = SEQUENCE_FEATURE_COUNT) -> None:
        super().__init__()
        self.conv = nn.Sequential(
            nn.Conv1d(in_features, 32, kernel_size=3, padding=1),
            nn.GELU(),
            nn.Conv1d(32, 32, kernel_size=3, padding=1),
            nn.GELU(),
        )
        self.lstm = nn.LSTM(input_size=32, hidden_size=32, num_layers=1, batch_first=True)
        self.head = nn.Sequential(
            nn.Linear(64, 32),
            nn.GELU(),
            nn.Linear(32, 1),
            nn.Sigmoid(),
        )

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        # x: [B, T=20, F=10]
        c = self.conv(x.transpose(1, 2)).transpose(1, 2)
        lstm_out, (h_n, _) = self.lstm(c)
        pooled = lstm_out.mean(dim=1)
        combined = torch.cat([h_n[-1], pooled], dim=-1)
        return self.head(combined)


def _count_sustained_fp(probs: np.ndarray, threshold: float, streak: int = 3) -> tuple[int, int]:
    single_fp = int((probs >= threshold).sum())
    sustained_fp = 0
    cur = 0
    for p in probs:
        if p >= threshold:
            cur += 1
            if cur == streak:
                sustained_fp += 1
        else:
            cur = 0
    return single_fp, sustained_fp


def _select_threshold(y_true: np.ndarray, val_probs: np.ndarray, legit_1h_probs: np.ndarray) -> float:
    for thr in (0.78, 0.82, 0.86, 0.90, 0.94):
        single_fp, sustained_fp = _count_sustained_fp(legit_1h_probs, thr, streak=3)
        if sustained_fp == 0 and single_fp <= 5:
            return thr
    return 0.90


def _evaluate_model(
    name: str,
    y_test: np.ndarray,
    test_probs: np.ndarray,
    legit_1h_probs: np.ndarray,
    threshold: float,
) -> dict:
    preds = (test_probs >= threshold).astype(np.int64)
    precision = float(precision_score(y_test, preds, zero_division=0))
    recall = float(recall_score(y_test, preds, zero_division=0))
    roc_auc = float(roc_auc_score(y_test, test_probs))
    single_fp_1h, sustained_fp_1h = _count_sustained_fp(legit_1h_probs, threshold, streak=3)
    return {
        "model": name,
        "threshold": threshold,
        "precision": round(precision, 5),
        "recall": round(recall, 5),
        "roc_auc": round(roc_auc, 5),
        "fp_per_hour_single_window": single_fp_1h,
        "fp_per_hour_3win_sustained": sustained_fp_1h,
    }


def _train_conv_lstm(
    x_train: np.ndarray,
    y_train: np.ndarray,
    x_test: np.ndarray,
    legit_1h_seq: np.ndarray,
    seed: int = 42,
    epochs: int = 18,
) -> tuple[CombatConvLstmNet, np.ndarray, np.ndarray]:
    torch.manual_seed(seed)
    device = torch.device("cpu")
    model = CombatConvLstmNet().to(device)
    opt = torch.optim.AdamW(model.parameters(), lr=2.5e-3, weight_decay=1e-4)
    loss_fn = nn.BCELoss()

    ds = TensorDataset(torch.from_numpy(x_train), torch.from_numpy(y_train.astype(np.float32)))
    loader = DataLoader(ds, batch_size=128, shuffle=True)

    model.train()
    for _ in range(epochs):
        for bx, by in loader:
            opt.zero_grad()
            out = model(bx).squeeze(-1)
            loss = loss_fn(out, by)
            loss.backward()
            opt.step()

    model.eval()
    with torch.no_grad():
        test_probs = model(torch.from_numpy(x_test)).squeeze(-1).numpy()
        legit_probs = model(torch.from_numpy(legit_1h_seq)).squeeze(-1).numpy()
    return model, test_probs, legit_probs


def _export_lgbm_onnx(model: lgb.LGBMClassifier, out_onnx: Path, x_sample: np.ndarray, ref_probs: np.ndarray) -> tuple[str, str, float]:
    onnx_model = onnxmltools.convert_lightgbm(
        model,
        name="stride_combat_lgbm",
        initial_types=[("float_input", FloatTensorType([None, WINDOW_FEATURE_COUNT]))],
        target_opset=15,
        zipmap=False,
    )
    onnx.save_model(onnx_model, str(out_onnx))
    sess = ort.InferenceSession(str(out_onnx), providers=["CPUExecutionProvider"])
    in_name = sess.get_inputs()[0].name
    out_names = [o.name for o in sess.get_outputs()]
    ort_outs = sess.run(None, {in_name: x_sample.astype(np.float32)})
    prob_out = ort_outs[-1]
    if isinstance(prob_out, list):
        ort_probs = np.array([row[1] for row in prob_out], dtype=np.float32)
    else:
        ort_probs = np.asarray(prob_out, dtype=np.float32)[:, 1]
    max_diff = float(np.max(np.abs(ort_probs - ref_probs)))
    return in_name, out_names[-1], max_diff


def _export_torch_onnx(model: CombatConvLstmNet, out_onnx: Path, x_sample: np.ndarray, ref_probs: np.ndarray) -> tuple[str, str, float]:
    model.eval()
    dummy = torch.zeros((1, WINDOW_SIZE, SEQUENCE_FEATURE_COUNT), dtype=torch.float32)
    torch.onnx.export(
        model,
        dummy,
        str(out_onnx),
        input_names=["seq_input"],
        output_names=["probabilities"],
        dynamic_axes={"seq_input": {0: "batch"}, "probabilities": {0: "batch"}},
        opset_version=17,
        dynamo=False,
    )
    sess = ort.InferenceSession(str(out_onnx), providers=["CPUExecutionProvider"])
    ort_probs = np.asarray(sess.run(["probabilities"], {"seq_input": x_sample.astype(np.float32)})[0], dtype=np.float32).squeeze(-1)
    max_diff = float(np.max(np.abs(ort_probs - ref_probs)))
    return "seq_input", "probabilities", max_diff


def run_training(datasets_dir: Path, out_dir: Path, deploy_dir: Path | None) -> dict:
    out_dir.mkdir(parents=True, exist_ok=True)
    recorded = load_jsonl_sessions(datasets_dir)
    x_win, x_seq, y, groups = build_window_dataset(recorded, seed=42)
    legit_1h_win, legit_1h_seq = generate_one_hour_legit_benchmark(seed=2026)

    splitter = GroupShuffleSplit(n_splits=1, test_size=0.25, random_state=42)
    train_idx, test_idx = next(splitter.split(x_win, y, groups))

    # 1. LightGBM (GBDT on 18 aggregated window features)
    lgbm = lgb.LGBMClassifier(
        n_estimators=120,
        learning_rate=0.06,
        num_leaves=23,
        min_child_samples=25,
        subsample=0.85,
        colsample_bytree=0.85,
        random_state=42,
        verbose=-1,
    )
    lgbm.fit(x_win[train_idx], y[train_idx])
    lgbm_test_probs = lgbm.predict_proba(x_win[test_idx])[:, 1]
    lgbm_1h_probs = lgbm.predict_proba(legit_1h_win)[:, 1]
    lgbm_thr = _select_threshold(y[test_idx], lgbm_test_probs, lgbm_1h_probs)
    lgbm_metrics = _evaluate_model("LightGBM_GBDT", y[test_idx], lgbm_test_probs, lgbm_1h_probs, lgbm_thr)

    # 2. PyTorch 1D-CNN + LSTM on [20, 10] sequence windows
    conv_lstm, cnn_test_probs, cnn_1h_probs = _train_conv_lstm(
        x_seq[train_idx], y[train_idx], x_seq[test_idx], legit_1h_seq, seed=42, epochs=18
    )
    cnn_thr = _select_threshold(y[test_idx], cnn_test_probs, cnn_1h_probs)
    cnn_metrics = _evaluate_model("Conv1D_LSTM", y[test_idx], cnn_test_probs, cnn_1h_probs, cnn_thr)

    # Pick winner: higher ROC-AUC, tie-break by lower 3-window FP/hour then single-window FP/hour
    lgbm_score = (lgbm_metrics["roc_auc"], -lgbm_metrics["fp_per_hour_3win_sustained"], -lgbm_metrics["fp_per_hour_single_window"])
    cnn_score = (cnn_metrics["roc_auc"], -cnn_metrics["fp_per_hour_3win_sustained"], -cnn_metrics["fp_per_hour_single_window"])
    winner_is_lgbm = lgbm_score >= cnn_score
    winner_metrics = lgbm_metrics if winner_is_lgbm else cnn_metrics

    onnx_path = out_dir / "combat_detector.onnx"
    if winner_is_lgbm:
        input_name, output_name, max_diff = _export_lgbm_onnx(lgbm, onnx_path, x_win[test_idx], lgbm_test_probs)
        input_mode = "window_features"
        feat_count = WINDOW_FEATURE_COUNT
    else:
        input_name, output_name, max_diff = _export_torch_onnx(conv_lstm, onnx_path, x_seq[test_idx], cnn_test_probs)
        input_mode = "sequence_hits"
        feat_count = SEQUENCE_FEATURE_COUNT

    # Also export secondary artifact for offline inspection
    secondary_path = out_dir / ("combat_convlstm.onnx" if winner_is_lgbm else "combat_lgbm.onnx")
    if winner_is_lgbm:
        _export_torch_onnx(conv_lstm, secondary_path, x_seq[test_idx], cnn_test_probs)
    else:
        _export_lgbm_onnx(lgbm, secondary_path, x_win[test_idx], lgbm_test_probs)

    metadata = {
        "contractVersion": CONTRACT_VERSION,
        "modelName": winner_metrics["model"],
        "inputMode": input_mode,
        "inputName": input_name,
        "outputName": output_name,
        "windowSize": WINDOW_SIZE,
        "featureCount": feat_count,
        "alertThreshold": winner_metrics["threshold"],
        "consecutiveWindowsRequired": 3,
        "precision": winner_metrics["precision"],
        "recall": winner_metrics["recall"],
        "rocAuc": winner_metrics["roc_auc"],
        "fpPerHour": float(winner_metrics["fp_per_hour_3win_sustained"]),
    }
    meta_path = out_dir / "combat_detector.meta.json"
    meta_path.write_text(json.dumps(metadata, indent=2), encoding="utf-8")

    report = {
        "dataset": {
            "recorded_sessions": len(recorded),
            "total_windows": int(len(y)),
            "train_windows": int(len(train_idx)),
            "test_windows": int(len(test_idx)),
            "legit_1h_benchmark_windows": int(len(legit_1h_win)),
            "feature_names": WINDOW_FEATURE_NAMES,
        },
        "models": [lgbm_metrics, cnn_metrics],
        "selected_winner": winner_metrics["model"],
        "onnx_export": {
            "path": str(onnx_path),
            "input_mode": input_mode,
            "onnx_parity_max_abs_diff": round(max_diff, 7),
        },
    }
    (out_dir / "training_report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")

    md_lines = [
        "# Stride ML Training & Model Comparison Report",
        "",
        f"- **Dataset windows:** `{len(y)}` (train `{len(train_idx)}`, held-out test `{len(test_idx)}`, recorded JSONL sessions: `{len(recorded)}`)",
        f"- **1-hour legit lag benchmark:** `{len(legit_1h_win)}` sliding windows (`legit_lagged` 150-300 ms profile)",
        "",
        "| Model | Input Mode | Threshold | Precision | Recall | ROC-AUC | FP/hr (single win) | FP/hr (3-win sustained) |",
        "|---|---|---:|---:|---:|---:|---:|---:|",
        f"| LightGBM (GBDT) | `window_features (18)` | {lgbm_metrics['threshold']:.2f} | {lgbm_metrics['precision']:.5f} | {lgbm_metrics['recall']:.5f} | {lgbm_metrics['roc_auc']:.5f} | {lgbm_metrics['fp_per_hour_single_window']} | {lgbm_metrics['fp_per_hour_3win_sustained']} |",
        f"| PyTorch 1D-CNN+LSTM | `sequence_hits (20x10)` | {cnn_metrics['threshold']:.2f} | {cnn_metrics['precision']:.5f} | {cnn_metrics['recall']:.5f} | {cnn_metrics['roc_auc']:.5f} | {cnn_metrics['fp_per_hour_single_window']} | {cnn_metrics['fp_per_hour_3win_sustained']} |",
        "",
        f"- **Selected ONNX Export:** `{winner_metrics['model']}` (`inputMode={input_mode}`, parity `max_abs_diff={max_diff:.7g}`)",
    ]
    (out_dir / "REPORT.md").write_text("\n".join(md_lines) + "\n", encoding="utf-8")

    if deploy_dir is not None:
        deploy_dir.mkdir(parents=True, exist_ok=True)
        shutil.copy2(onnx_path, deploy_dir / "combat_detector.onnx")
        shutil.copy2(meta_path, deploy_dir / "combat_detector.meta.json")

    return report


def main() -> None:
    parser = argparse.ArgumentParser(description="Train Stride combat ML models and export ONNX")
    parser.add_argument("--datasets-dir", type=Path, default=Path("datasets"))
    parser.add_argument("--out-dir", type=Path, default=Path("artifacts"))
    parser.add_argument("--deploy-dir", type=Path, default=None)
    args = parser.parse_args()
    report = run_training(args.datasets_dir, args.out_dir, args.deploy_dir)
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
