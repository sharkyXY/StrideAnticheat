# Stride ML Training & Model Comparison Report

- **Dataset windows:** `4320` (train `3240`, held-out test `1080`, recorded JSONL sessions: `0`)
- **1-hour legit lag benchmark:** `1801` sliding windows (`legit_lagged` 150-300 ms profile)

| Model | Input Mode | Threshold | Precision | Recall | ROC-AUC | FP/hr (single win) | FP/hr (3-win sustained) |
|---|---|---:|---:|---:|---:|---:|---:|
| LightGBM (GBDT) | `window_features (18)` | 0.78 | 1.00000 | 1.00000 | 1.00000 | 0 | 0 |
| PyTorch 1D-CNN+LSTM | `sequence_hits (20x10)` | 0.78 | 1.00000 | 0.97849 | 1.00000 | 0 | 0 |

- **Selected ONNX Export:** `LightGBM_GBDT` (`inputMode=window_features`, parity `max_abs_diff=8.575162e-08`)
