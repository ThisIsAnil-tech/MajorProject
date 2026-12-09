"""Retrain the GuardianTour scream / glass-break model so it stops firing in silence.

WHY THE OLD MODEL FAILED
    The old features were normalised per window (dB relative to the loudest point, then
    mean/std). That throws away loudness: a silent room, a fan or a charger whine is
    stretched to full contrast and looks to the model just like a scream. And because
    every false alarm starts a 60 s cooldown in the app, real screams were then missed.

WHAT THIS SCRIPT DOES DIFFERENTLY
    1. Absolute log-Mel features (dB relative to full scale, not to the window's peak),
       so the model can hear that silence is quiet. The app supports this with no code
       change: model_config.json gets  db_ref "1.0", top_db null, normalization "none".
    2. Thousands of generated "hard negative" background windows: silence, hiss, fan
       noise, mains hum, steady tones, beeps, ringtone-like melodies, sweeps and clicks,
       at many loudness levels. These are exactly the sounds that fooled the old model.
    3. Level augmentation: every scream / glass window is also trained at random volumes
       (as if 1 m or 10 m away) and mixed with background noise at 0-20 dB SNR.
    4. Only the loud part of a scream file is labelled "scream" (silence inside a scream
       recording is not a scream).
    5. Split by recording (no leakage), class-balanced batches, SpecAugment, best epoch by
       validation macro-F1.
    6. Before exporting, a "probe test" plays silence, noise, tones, beeps and hum to the
       model. If any of them scores as distress, the model is NOT exported (use --force
       to export anyway). It also simulates the app's 2-of-3 rule on whole test files.

DATASET LAYOUT  (one file = one recording; wav / mp3 / flac / ogg / m4a)
    dataset/
      background/    normal sounds: talking, traffic, wind, rain, birds, music, footsteps,
                     your own room / fan / street recorded ON YOUR PHONE (very helpful)
      screaming/     screams, shouts for help
      glass_break/   glass breaking   (optional; skip the folder if you have none)
    Tip: record 10-20 minutes of ordinary sounds with the phone you will demo on
    (quiet room, fan, classroom, street) and put them in background/. Nothing teaches the
    model "this is not a scream" better than the real microphone.

GOOGLE COLAB  (Runtime -> Change runtime type -> GPU)
    !pip install -q librosa soundfile scikit-learn
    from google.colab import drive; drive.mount('/content/drive')
    !python retrain_distress_model.py --data /content/drive/MyDrive/dataset --out /content/out --esc50
    # then download /content/out/distress_audio_model.tflite and /content/out/model_config.json

    Try the result on any recording, second by second, exactly like the app decides:
    !python retrain_distress_model.py --try /content/out my_test.wav

    --esc50 downloads the public ESC-50 dataset (about 600 MB, CC BY-NC 3.0, fine for
    academic use) and adds its 40 everyday-sound classes to background and its
    glass-breaking clips to glass_break. Crying babies are left out (too close to a scream).
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import re
import sys
import urllib.request
import zipfile
from collections import Counter
from pathlib import Path

import librosa
import numpy as np

# ---- The contract with the app (written to model_config.json) -------------------------------
SR = 16000
N_FFT = 1024
HOP = 256
N_MELS = 64
N_FRAMES = 130
WINDOW = (N_FRAMES - 1) * HOP  # 33 024 samples = 2.06 s (center=True gives exactly 130 frames)
AMIN = 1e-10  # power floor -> features never go below -100 dB (the app uses the same)
DB_FLOOR = 10 * np.log10(AMIN)  # -100
GATE_DBFS = -50.0  # the app skips the model when the loudest 100 ms is quieter than this
LABELS_DISTRESS = {"glass_break": "GLASS_BREAK", "screaming": "SCREAM"}
AUDIO_EXT = {".wav", ".mp3", ".flac", ".ogg", ".m4a"}
PREP_VERSION = 2
APP_THRESHOLDS = (0.75, 0.59, 0.35)  # app threshold at zone risk 0, 40 and 100


def features(y: np.ndarray) -> np.ndarray:
    """WINDOW float samples in [-1, 1] -> (N_MELS, N_FRAMES) log-Mel in dBFS-like units.

    Must match the app (MelSpectrogram.kt with db_ref "1.0", top_db null): Hann window,
    center=True with zero padding, Slaney Mel filters, power 2, 10*log10(max(1e-10, S)).
    """
    s = librosa.feature.melspectrogram(
        y=y, sr=SR, n_fft=N_FFT, hop_length=HOP, n_mels=N_MELS, fmin=0.0, fmax=None,
        htk=False, norm="slaney", power=2.0, center=True, pad_mode="constant",
    )  # fmt: skip
    return librosa.power_to_db(s, ref=1.0, amin=AMIN, top_db=None).astype(np.float32)


def peak_dbfs(y: np.ndarray, block_ms: int = 100) -> float:
    """Loudest 100 ms block in dBFS (same as peakLevelDbfs in the app)."""
    b = max(1, SR * block_ms // 1000)
    n = int(np.ceil(len(y) / b))
    pad = np.pad(y.astype(np.float64), (0, n * b - len(y)))
    ms = (pad.reshape(n, b) ** 2).sum(1) / np.array([min(b, len(y) - i * b) for i in range(n)])
    return float(10 * np.log10(max(ms.max(), 1e-12)))


def set_peak(y: np.ndarray, target_dbfs: float) -> np.ndarray:
    """Scale so the loudest 100 ms block sits at target_dbfs (clipped to [-1, 1])."""
    g = 10 ** ((target_dbfs - peak_dbfs(y)) / 20)
    return np.clip(y * g, -1, 1).astype(np.float32)


def model_config(labels: list[str]) -> dict:
    return {
        "_comment": "Written by ml/retrain_distress_model.py. Absolute log-Mel (dB re full scale); "
        "the model rescales internally. Do not change without retraining.",
        "model_file": "distress_audio_model.tflite",
        "sample_rate": SR,
        "n_fft": N_FFT,
        "hop_length": HOP,
        "n_mels": N_MELS,
        "n_frames": N_FRAMES,
        "fmin": 0.0,
        "fmax": None,
        "mel_norm": "slaney",
        "mel_htk": False,
        "power": 2.0,
        "center": True,
        "db_ref": "1.0",
        "top_db": None,
        "normalization": "none",
        "labels": labels,
        "distress_labels": {k: v for k, v in LABELS_DISTRESS.items() if k in labels},
        "unconfirmed": [],
        "min_level_dbfs": GATE_DBFS,
    }


# ---- Generated hard negatives ----------------------------------------------------------------
def _noise(rng, n, colour):
    w = rng.standard_normal(n)
    if colour == "white":
        return w
    f = np.fft.rfft(w)
    k = np.arange(len(f)) + 1.0
    f /= k ** (0.5 if colour == "pink" else 1.0)  # pink 1/f, brown 1/f^2 (power)
    out = np.fft.irfft(f, n)
    return out / (np.abs(out).max() + 1e-9)


def _tone(t, freq, harmonics=1):
    return sum(np.sin(2 * np.pi * freq * h * t) / h for h in range(1, harmonics + 1))


def synth_clip(rng: np.random.Generator, kind: str, seconds: float = 5.0) -> np.ndarray:
    n = int(SR * seconds)
    t = np.arange(n) / SR
    if kind == "silence":
        y = rng.standard_normal(n) * 1e-4
    elif kind in ("white", "pink", "brown"):
        y = _noise(rng, n, kind)
    elif kind == "fan":
        y = _noise(rng, n, "brown") + 0.3 * _tone(t, rng.uniform(80, 300), 3)
    elif kind == "hum":
        y = _tone(t, rng.choice([50, 60, 100, 120]), int(rng.integers(2, 8)))
    elif kind == "tone":
        y = _tone(t, rng.uniform(150, 6000), int(rng.integers(1, 4)))
    elif kind == "two_tones":
        y = _tone(t, rng.uniform(300, 3000)) + _tone(t, rng.uniform(300, 3000))
    elif kind == "beeps":
        f, period, duty = rng.uniform(500, 4000), rng.uniform(0.2, 1.2), rng.uniform(0.1, 0.6)
        y = _tone(t, f) * ((t % period) < period * duty)
    elif kind == "ringtone":
        notes = rng.uniform(400, 2000, size=int(rng.integers(3, 8)))
        step = rng.uniform(0.1, 0.35)
        y = _tone(t, 1.0) * 0
        for i in range(int(seconds / step)):
            a, b = int(i * step * SR), int((i + 0.85) * step * SR)
            y[a:b] = _tone(t[a:b], notes[i % len(notes)], 2)
    elif kind == "sweep":
        f0, f1 = rng.uniform(200, 1000), rng.uniform(1000, 5000)
        y = np.sin(2 * np.pi * (f0 * t + (f1 - f0) * t**2 / (2 * seconds)))
    elif kind == "clicks":
        y = np.zeros(n)
        for p in rng.integers(0, n - 200, size=int(rng.integers(3, 30))):
            y[p : p + 200] += rng.standard_normal(200) * np.exp(-np.arange(200) / 30)
    else:
        raise ValueError(kind)
    y = y / (np.abs(y).max() + 1e-9)
    if kind not in ("silence", "white", "pink", "brown") and rng.random() < 0.6:
        y = y + _noise(rng, n, rng.choice(["white", "pink", "brown"])) * rng.uniform(0.01, 0.3)
    return set_peak(y.astype(np.float32), rng.uniform(-95, -3) if kind == "silence" else rng.uniform(-85, -3))


SYNTH_KINDS = ["silence", "white", "pink", "brown", "fan", "hum", "tone", "two_tones", "beeps",
               "ringtone", "sweep", "clicks"]  # fmt: skip


# ---- Data ------------------------------------------------------------------------------------
def windows(y: np.ndarray, step: int, distress: bool) -> list[np.ndarray]:
    """Cut a clip into WINDOW-sample windows (short clips are zero-padded).
    For distress clips keep only windows within 15 dB of the clip's loudest window."""
    if len(y) < WINDOW:
        y = np.pad(y, (0, WINDOW - len(y)))
    starts = list(range(0, len(y) - WINDOW + 1, step)) or [0]
    ws = [y[s : s + WINDOW] for s in starts]
    if not distress or len(ws) == 1:
        return ws
    lv = np.array([peak_dbfs(w) for w in ws])
    return [w for w, v in zip(ws, lv, strict=True) if v > lv.max() - 15]


def fetch_esc50(cache: Path) -> Path:
    root = cache / "ESC-50-master"
    if not (root / "meta/esc50.csv").exists():
        print("downloading ESC-50 (about 600 MB) ...")
        url = "https://github.com/karolpiczak/ESC-50/archive/refs/heads/master.zip"
        with urllib.request.urlopen(url) as r:  # noqa: S310 - fixed public URL
            zipfile.ZipFile(io.BytesIO(r.read())).extractall(cache)
    return root


def load_clips(data: Path, use_esc50: bool, cache: Path):
    """Returns labels and a list of (source_id, label_index, samples)."""
    present = {d.name for d in data.iterdir() if d.is_dir()} if data else set()
    unknown = present - {"background", *LABELS_DISTRESS}
    if unknown:
        sys.exit(f"Unknown folders {sorted(unknown)}: use background/, screaming/, glass_break/")
    names = {"background"} | (present & set(LABELS_DISTRESS))
    if use_esc50:
        names.add("glass_break")
    labels = sorted(names)  # background, glass_break, screaming
    if "screaming" not in labels:
        sys.exit("No screaming/ folder found. The app needs scream recordings to detect screams.")
    clips = []

    def add(path: Path, label: str, sid: str):
        try:
            y, _ = librosa.load(path, sr=SR, mono=True)
        except Exception as e:  # noqa: BLE001 - a broken file should not stop training
            print(f"  skip {path.name}: {e}")
            return
        if len(y) > SR // 4 and peak_dbfs(y) > -80:
            clips.append((sid, labels.index(label), y.astype(np.float32)))

    for lbl in sorted(present):
        for f in sorted(p for p in (data / lbl).rglob("*") if p.suffix.lower() in AUDIO_EXT):
            add(f, lbl, f"own:{lbl}:{f.stem}")
    if use_esc50:
        root = fetch_esc50(cache)
        for line in (root / "meta/esc50.csv").read_text().splitlines()[1:]:
            fn, fold, target, cat = line.split(",")[:4]
            if cat == "crying_baby":
                continue
            src = re.match(r"^\d+-(\d+)-", fn)
            add(root / "audio" / fn, "glass_break" if cat == "glass_breaking" else "background",
                f"esc:{src.group(1) if src else fn}")  # fmt: skip
    return labels, clips


def add_synthetic(clips, labels, rng, per_kind: int):
    bg = labels.index("background")
    for k in SYNTH_KINDS:
        for i in range(per_kind):
            clips.append((f"synth:{k}:{i}", bg, synth_clip(rng, k)))


def split_by_source(clips, seed: int):
    """About 70 / 15 / 15 % of recordings; windows of one recording stay in one split."""
    from sklearn.model_selection import StratifiedGroupKFold

    y = np.array([c[1] for c in clips])
    g = np.array([c[0] for c in clips])
    idx = np.arange(len(clips))
    rest, test = next(StratifiedGroupKFold(7, shuffle=True, random_state=seed).split(idx, y, g))
    tr, va = next(StratifiedGroupKFold(6, shuffle=True, random_state=seed + 1).split(rest, y[rest], g[rest]))
    return rest[tr], rest[va], test


def mix(target, noise, snr_db):
    pt, pn = np.mean(target**2) + 1e-12, np.mean(noise**2) + 1e-12
    return np.clip(target + noise * np.sqrt(pt / (pn * 10 ** (snr_db / 10))), -1, 1).astype(np.float32)


def build(clips, idx, labels, train: bool, rng, copies: int):
    """Feature windows + labels. Training: 0.5 s hop, extra loudness / noise copies."""
    bg = labels.index("background")
    step = SR // 2 if train else SR
    pool = []
    if train:
        for i in idx:
            if clips[i][1] == bg:
                pool += windows(clips[i][2], SR * 2, False)
    xs, ys = [], []
    for n_done, i in enumerate(idx):
        if n_done % 500 == 0:
            print(f"  {'train' if train else 'eval'} features: {n_done}/{len(idx)} recordings, {len(xs)} windows", flush=True)
        _, lbl, y = clips[i]
        for w in windows(y, step, lbl != bg):
            if lbl != bg and peak_dbfs(w) < GATE_DBFS + 10:  # too quiet to be a real scream here
                w = set_peak(w, rng.uniform(-30, -6))
            xs.append(features(w).astype(np.float16))  # float16 halves memory; 0.06 dB steps
            ys.append(lbl)
            if not train:
                continue
            if lbl == bg:  # same background at another volume
                xs.append(features(set_peak(w, rng.uniform(-90, -3))).astype(np.float16))
                ys.append(lbl)
            else:  # distress at different distances, in noise
                for _ in range(copies):
                    v = set_peak(w, rng.uniform(-35, -3))
                    if pool and rng.random() < 0.8:
                        v = mix(v, pool[rng.integers(len(pool))], rng.uniform(0, 20))
                    xs.append(features(v).astype(np.float16))
                    ys.append(lbl)
    return np.stack(xs), np.array(ys, dtype=np.int64)  # (N, N_MELS, N_FRAMES) float16


# ---- Model -----------------------------------------------------------------------------------
def make_model(n_classes: int):
    import tensorflow as tf
    from tensorflow.keras import layers

    inp = layers.Input((N_MELS, N_FRAMES, 1))
    x = layers.Rescaling(1 / 25.0, offset=2.0)(inp)  # -100..0 dB -> -2..2, fixed (no per-window stats)
    for f in (32, 64, 96, 128):
        x = layers.Conv2D(f, 3, padding="same", use_bias=False)(x)
        x = layers.BatchNormalization()(x)
        x = layers.ReLU()(x)
        x = layers.Conv2D(f, 3, padding="same", use_bias=False)(x)
        x = layers.BatchNormalization()(x)
        x = layers.ReLU()(x)
        x = layers.MaxPooling2D(2)(x)
    x = layers.GlobalAveragePooling2D()(x)
    x = layers.Dropout(0.3)(x)
    return tf.keras.Model(inp, layers.Dense(n_classes, activation="softmax")(x))


def spec_augment_np(xb: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    """Random time / frequency masks filled with silence (-100 dB), plus a small level shift."""
    for k in range(len(xb)):
        f0, fw = rng.integers(0, N_MELS - 8), rng.integers(0, 8)
        t0, tw = rng.integers(0, N_FRAMES - 20), rng.integers(0, 20)
        xb[k, f0 : f0 + fw, :] = DB_FLOOR
        xb[k, :, t0 : t0 + tw] = DB_FLOOR
        xb[k] += rng.uniform(-3.0, 3.0)  # microphones differ by a few dB
    return np.maximum(xb, DB_FLOOR)


def balanced_batches(x, y, n_classes, batch, steps, seed):
    """Batches that draw every class equally often, built from the float16 array on the fly,
    so the training set is never copied (the old tf.data version ran Colab out of memory)."""
    import tensorflow as tf

    base = getattr(tf.keras.utils, "PyDataset", None) or tf.keras.utils.Sequence

    class Balanced(base):
        def __init__(self):
            super().__init__()
            self.idx = [np.where(y == c)[0] for c in range(n_classes)]
            self.rng = np.random.default_rng(seed)

        def __len__(self):
            return steps

        def __getitem__(self, _):
            cls = self.rng.integers(n_classes, size=batch)
            pick = np.array([self.idx[c][self.rng.integers(len(self.idx[c]))] for c in cls])
            xb = spec_augment_np(x[pick].astype(np.float32), self.rng)
            return xb[..., None], y[pick]

    return Balanced()


# ---- Checks ----------------------------------------------------------------------------------
class Runner:
    """Runs a .tflite file the way the app does (used for probes, file tests and --try)."""

    def __init__(self, tflite: bytes, labels: list[str]):
        import tensorflow as tf

        self.it = tf.lite.Interpreter(model_content=tflite)
        self.it.allocate_tensors()
        self.i = self.it.get_input_details()[0]["index"]
        self.o = self.it.get_output_details()[0]["index"]
        self.dist = [labels.index(k) for k in LABELS_DISTRESS if k in labels]

    def probs(self, feat: np.ndarray) -> np.ndarray:
        self.it.set_tensor(self.i, feat[None, ..., None].astype(np.float32))
        self.it.invoke()
        return self.it.get_tensor(self.o)[0]

    def distress(self, w: np.ndarray) -> tuple[float, float, bool]:
        """(distress score, level dBFS, gated) for one window, like the app."""
        lv = peak_dbfs(w)
        if lv < GATE_DBFS:
            return 0.0, lv, True
        return float(self.probs(features(w))[self.dist].max()), lv, False

    def alarms(self, y: np.ndarray, th: float) -> list[float]:
        """Seconds at which the app would raise an SOS (1 window per second, 2 of last 3 >= th,
        then it waits 3 s before the next alarm)."""
        if len(y) < WINDOW:
            y = np.pad(y, (0, WINDOW - len(y)))
        hits, out, quiet_until = [], [], -1
        for k, s in enumerate(range(0, len(y) - WINDOW + 1, SR)):
            hits = (hits + [self.distress(y[s : s + WINDOW])[0] >= th])[-3:]
            if sum(hits) >= 2 and k > quiet_until:
                out.append(k + WINDOW / SR)
                hits, quiet_until = [], k + 3
        return out


def probe_suite(run: Runner, rng) -> list[dict]:
    """Sounds that must never be called distress."""
    rows = []
    for kind in SYNTH_KINDS:
        for lv in (-80, -60, -45, -30, -15, -5):
            y = set_peak(synth_clip(rng, kind, 2.5)[:WINDOW], lv) if kind != "silence" else \
                (rng.standard_normal(WINDOW) * 10 ** (lv / 20) / 3).astype(np.float32)  # fmt: skip
            s, level, gated = run.distress(y)
            rows.append({"sound": kind, "level_dbfs": round(level, 1), "gated": gated, "distress": round(s, 3)})
    return rows


def file_test(run: Runner, test_clips, labels) -> dict:
    """App simulation on whole test recordings."""
    bg = labels.index("background")
    res = {}
    for th in APP_THRESHOLDS:
        bg_sec = bg_alarms = d_files = d_hit = 0
        for sid, lbl, y in test_clips:
            if sid.startswith("synth:"):
                continue
            a = run.alarms(y, th)
            if lbl == bg:
                bg_sec += max(1, len(y) // SR)
                bg_alarms += len(a)
            else:
                d_files += 1
                d_hit += bool(a)
        res[str(th)] = {
            "false_alarms_per_hour": round(bg_alarms / max(bg_sec, 1) * 3600, 2),
            "background_hours": round(bg_sec / 3600, 2),
            "distress_files_detected": f"{d_hit}/{d_files}",
            "detection_rate": round(d_hit / d_files, 3) if d_files else None,
        }
    return res


def window_metrics(p, y, labels) -> dict:
    from sklearn.metrics import confusion_matrix, f1_score, roc_auc_score

    dist = [labels.index(k) for k in LABELS_DISTRESS if k in labels]
    is_d = np.isin(y, dist)
    r = {
        "windows": int(len(y)),
        "accuracy": round(float((p.argmax(1) == y).mean()), 4),
        "macro_f1": round(float(f1_score(y, p.argmax(1), average="macro")), 4),
        "confusion_matrix(rows=true)": confusion_matrix(y, p.argmax(1), labels=range(len(labels))).tolist(),
    }
    if 0 < is_d.sum() < len(y):
        r["distress_roc_auc"] = round(float(roc_auc_score(is_d, p[:, dist].max(1))), 4)
    return r


# ---- Main ------------------------------------------------------------------------------------
def try_file(model_dir: Path, wav: Path) -> int:
    cfg = json.loads((model_dir / "model_config.json").read_text())
    run = Runner((model_dir / cfg["model_file"]).read_bytes(), cfg["labels"])
    y, _ = librosa.load(wav, sr=SR, mono=True)
    print(f"{wav.name}: {len(y) / SR:.1f} s   (gate {GATE_DBFS} dBFS)")
    print(" second  level_dBFS  distress  note")
    for k, s in enumerate(range(0, max(1, len(y) - WINDOW + 1), SR)):
        sc, lv, gated = run.distress(np.pad(y[s : s + WINDOW], (0, max(0, WINDOW - len(y[s:])))))
        print(f" {k:6d}  {lv:10.1f}  {sc:8.3f}  {'gated (too quiet)' if gated else ''}")
    for th in APP_THRESHOLDS:
        print(f"SOS at threshold {th}: {run.alarms(y, th) or 'none'}")
    return 0


def prepared_path(a) -> Path:
    """Cache file for the prepared features; the name changes when the data or settings change."""
    files = sorted(f"{p.relative_to(a.data)}:{p.stat().st_size}" for p in a.data.rglob("*") if p.suffix.lower() in AUDIO_EXT)
    key = json.dumps([files, a.esc50, a.synthetic, a.copies, a.seed, PREP_VERSION])
    return a.cache / f"prepared_{hashlib.sha1(key.encode()).hexdigest()[:12]}.npz"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Retrain the GuardianTour distress audio model.")
    ap.add_argument("--data", type=Path, help="folder with background/, screaming/, glass_break/")
    ap.add_argument("--out", type=Path, default=Path("out"))
    ap.add_argument("--esc50", action="store_true", help="add the public ESC-50 dataset")
    ap.add_argument("--cache", type=Path, default=Path("data_cache"))
    ap.add_argument("--synthetic", type=int, default=60, help="generated clips per hard-negative kind")
    ap.add_argument("--copies", type=int, default=3, help="extra loudness/noise copies per distress window")
    ap.add_argument("--epochs", type=int, default=40)
    ap.add_argument("--batch", type=int, default=64)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--force", action="store_true", help="export even if the probe test fails")
    ap.add_argument("--try", dest="try_", nargs=2, metavar=("MODEL_DIR", "AUDIO"), help="test a trained model on a file")
    a = ap.parse_args(argv)
    if a.try_:
        return try_file(Path(a.try_[0]), Path(a.try_[1]))
    if not a.data:
        ap.error("--data is required")

    import tensorflow as tf

    tf.keras.utils.set_random_seed(a.seed)
    rng = np.random.default_rng(a.seed)
    a.out.mkdir(parents=True, exist_ok=True)

    prep = prepared_path(a)
    if prep.exists():
        print(f"using prepared features from {prep} (delete it to rebuild)")
        z = np.load(prep, allow_pickle=True)
        x_tr, y_tr, x_va, y_va, x_te, y_te = (z[k] for k in ("x_tr", "y_tr", "x_va", "y_va", "x_te", "y_te"))
        labels, real, test_clips = z["meta"].item()["labels"], z["meta"].item()["real"], list(z["test_clips"])
    else:
        print("loading audio ...", flush=True)
        labels, clips = load_clips(a.data, a.esc50, a.cache)
        real = dict(Counter(labels[c[1]] for c in clips))
        add_synthetic(clips, labels, rng, a.synthetic)
        print("recordings per class:", real, f"+ {a.synthetic * len(SYNTH_KINDS)} generated background clips")
        tr, va, te = split_by_source(clips, a.seed)
        x_tr, y_tr = build(clips, tr, labels, True, rng, a.copies)
        x_va, y_va = build(clips, va, labels, False, rng, 0)
        x_te, y_te = build(clips, te, labels, False, rng, 0)
        test_clips = [clips[i] for i in te]
        del clips
        prep.parent.mkdir(parents=True, exist_ok=True)
        tc = np.empty(len(test_clips), dtype=object)
        tc[:] = test_clips
        np.savez(prep, x_tr=x_tr, y_tr=y_tr, x_va=x_va, y_va=y_va, x_te=x_te, y_te=y_te,
                 meta=np.array({"labels": labels, "real": real}, dtype=object), test_clips=tc)  # fmt: skip
        print(f"saved prepared features to {prep} (a rerun skips loading)")
    for lbl, n in real.items():
        if n < 40:
            print(f"WARNING: only {n} '{lbl}' recordings. Aim for 100+ per class; results will be shaky.")
    for name, yy in (("train", y_tr), ("val", y_va), ("test", y_te)):
        print(f"{name:5s} windows", dict(Counter(labels[v] for v in yy)))
    if any(not (y_tr == i).any() or not (y_te == i).any() for i in range(len(labels))):
        sys.exit("A class is missing from train or test: add more recordings.")
    x_va32 = x_va.astype(np.float32)[..., None]
    x_te32 = x_te.astype(np.float32)[..., None]
    print(f"training set: {x_tr.nbytes / 1e9:.1f} GB in memory", flush=True)

    model = make_model(len(labels))
    model.compile(optimizer=tf.keras.optimizers.Adam(1e-3), loss="sparse_categorical_crossentropy", metrics=["accuracy"])

    from sklearn.metrics import f1_score

    class Best(tf.keras.callbacks.Callback):
        def __init__(self):
            super().__init__()
            self.best, self.w, self.wait = -1.0, None, 0

        def on_epoch_end(self, epoch, logs=None):
            f1 = f1_score(y_va, self.model.predict(x_va32, verbose=0).argmax(1), average="macro")
            print(f"  val macro-F1 {f1:.3f}")
            if f1 > self.best:
                self.best, self.w, self.wait = f1, self.model.get_weights(), 0
            else:
                self.wait += 1
                self.model.stop_training = self.wait >= 8

        def on_train_end(self, logs=None):
            if self.w is not None:
                self.model.set_weights(self.w)

    model.fit(
        balanced_batches(x_tr, y_tr, len(labels), a.batch, min(1000, max(100, len(y_tr) // a.batch)), a.seed),
        epochs=a.epochs,
        validation_data=(x_va32, y_va),
        callbacks=[Best(), tf.keras.callbacks.ReduceLROnPlateau(monitor="val_loss", factor=0.5, patience=3, min_lr=1e-5)],
        verbose=2,
    )

    conv = tf.lite.TFLiteConverter.from_keras_model(model)
    conv.optimizations = [tf.lite.Optimize.DEFAULT]  # int8 weights, float in/out
    tfl = conv.convert()
    run = Runner(tfl, labels)

    p_te = np.stack([run.probs(x.astype(np.float32)) for x in x_te])
    agree = float((p_te.argmax(1) == model.predict(x_te32, verbose=0).argmax(1)).mean())
    report = {
        "labels": labels,
        "recordings": dict(real),
        "test_windows": window_metrics(p_te, y_te, labels),
        "tflite_vs_keras_agreement": round(agree, 4),
        "app_simulation_on_test_files": file_test(run, test_clips, labels),
        "probes": probe_suite(run, np.random.default_rng(1)),
    }
    bad = [p for p in report["probes"] if not p["gated"] and p["distress"] >= min(APP_THRESHOLDS)]
    report["probe_failures"] = bad
    (a.out / "report.json").write_text(json.dumps(report, indent=2))

    print(json.dumps({k: v for k, v in report.items() if k != "probes"}, indent=2))
    spread = float(np.ptp(p_te, axis=0).max())
    if spread < 0.05:
        print("FAIL: the model gives the same answer for every window. Not exported.")
        return 1
    if bad and not a.force:
        print(f"FAIL: {len(bad)} probe sounds (tones / noise / silence) score as distress. Not exported.")
        print("Add more background recordings (especially from your phone) and retrain, or use --force.")
        return 1
    det = report["app_simulation_on_test_files"]["0.59"]["detection_rate"]
    if (det is None or det < 0.6) and not a.force:
        print(f"FAIL: at threshold 0.59 the app would catch only {det} of the test scream/glass files. Not exported.")
        print("Add more distress recordings, train longer (--epochs), or use --force.")
        return 1
    (a.out / "distress_audio_model.tflite").write_bytes(tfl)
    (a.out / "model_config.json").write_text(json.dumps(model_config(labels), indent=2) + "\n")
    print(f"\nPASS. Saved {len(tfl) // 1024} KB model + config to {a.out}/ (report in report.json)")
    print("Send distress_audio_model.tflite, model_config.json and report.json.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
