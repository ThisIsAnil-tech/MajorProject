"""Reference features from the training code, so the app's on-device features can be checked.

Run after every retrain:  python ml/tools/gen_model_fixture.py
Writes mobile/app/src/test/resources/model_fixture.json, used by ModelFeaturesTest: it
computes the same windows with the app's Kotlin code and the shipped model_config.json
and fails if the phone would feed the model anything different from training.
"""

import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "ml"))
import train_audio_model as t

cfg = json.loads((ROOT / "ml/models/model_config.json").read_text())
for key, val in (("sample_rate", t.SR), ("n_fft", t.N_FFT), ("hop_length", t.HOP), ("n_mels", t.N_MELS),
                 ("n_frames", t.N_FRAMES), ("normalization", t.NORMALIZATION)):  # fmt: skip
    if cfg[key] != val:
        sys.exit(f"model_config.json {key}={cfg[key]} but train_audio_model.py uses {val}")

n = t.WINDOW
sr = t.SR
x = np.arange(n) / sr
rng = np.random.default_rng(7)
signals = {
    "chirp": 0.4 * np.sin(2 * np.pi * (300 + 1500 * x) * x) + 0.02 * rng.standard_normal(n),
    "noise_burst": 0.05 * rng.standard_normal(n) + (x > 1.0) * 0.6 * rng.standard_normal(n) * np.exp(-(x - 1.0) * 8),
    "quiet_tone": 0.01 * np.sin(2 * np.pi * 1000 * x) + 0.001 * rng.standard_normal(n),
}
cases = []
for name, y in signals.items():
    y64 = np.round(y.astype(np.float64), 4)  # short JSON; parses to the same float32 values
    y = y64.astype(np.float32)
    cases.append({"name": name, "samples": y64.tolist(), "features": np.round(t.features(y), 4).tolist()})

dest = ROOT / "mobile/app/src/test/resources/model_fixture.json"
dest.write_text(json.dumps({"config": cfg, "cases": cases}))
print("wrote", dest, dest.stat().st_size // 1024, "KB")
