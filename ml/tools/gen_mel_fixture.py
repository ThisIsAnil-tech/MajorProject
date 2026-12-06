"""Generate a librosa reference so the Kotlin MelSpectrogram can be verified.

Run:  python ml/tools/gen_mel_fixture.py
Writes mobile/app/src/test/resources/mel_fixture.json
"""

import json
from pathlib import Path

import librosa
import numpy as np

ROOT = Path(__file__).resolve().parents[2]
CASES = [
    dict(sr=16000, n_fft=1024, hop=256, n_mels=128, n_frames=130, fmin=0.0, fmax=None, htk=False, norm="slaney"),
    dict(sr=16000, n_fft=1024, hop=256, n_mels=64, n_frames=132, fmin=50.0, fmax=7600.0, htk=True, norm=None),
]


def signal(sr: int, n: int) -> np.ndarray:
    t = np.arange(n) / sr
    rng = np.random.default_rng(42)
    y = 0.4 * np.sin(2 * np.pi * (300 + 1500 * t) * t)  # chirp
    y += 0.2 * np.sin(2 * np.pi * 3000 * t) * (t > n / sr / 2)  # tone in second half
    y += 0.05 * rng.standard_normal(n)
    return y.astype(np.float32)


out = []
for c in CASES:
    n = (c["n_frames"] - 1) * c["hop"]
    y = signal(c["sr"], n)
    S = librosa.feature.melspectrogram(
        y=y, sr=c["sr"], n_fft=c["n_fft"], hop_length=c["hop"], n_mels=c["n_mels"],
        fmin=c["fmin"], fmax=c["fmax"], htk=c["htk"], norm=c["norm"], power=2.0, center=True, pad_mode="constant",
    )
    db = librosa.power_to_db(S, ref=np.max, top_db=80.0)
    assert db.shape == (c["n_mels"], c["n_frames"]), db.shape
    out.append({"config": c, "samples": y.tolist(), "db": np.round(db, 4).tolist()})

dest = ROOT / "mobile/app/src/test/resources/mel_fixture.json"
dest.parent.mkdir(parents=True, exist_ok=True)
dest.write_text(json.dumps({"librosa": librosa.__version__, "cases": out}))
print("wrote", dest, dest.stat().st_size // 1024, "KB")
