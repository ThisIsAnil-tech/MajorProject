"""Train the GuardianTour audio distress classifier and export it for the Android app.

Colab:
    !pip install -q librosa soundfile scikit-learn
    !python train_audio_model.py --data /content/dataset --out /content/out

`--data` holds one folder per class with audio clips (wav/mp3/flac/ogg), e.g.
    dataset/background/*.wav   dataset/glass_break/*.wav   dataset/screaming/*.wav
One file = one recording. Windows cut from the same file never end up in both the
training and the test split, so the reported numbers are not inflated by leakage.

Writes to --out:
    distress_audio_model.tflite   model_config.json   (copy both to ml/models/)
    report.md / metrics.json       (numbers for the paper)

The features are computed exactly the way the app computes them on the phone
(MelSpectrogram.kt is checked against librosa), and the exported config tells the
app every setting. Do not change the feature code without rebuilding the app.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter
from pathlib import Path

import librosa
import numpy as np

# ---- Features: the contract with the app (written to model_config.json) --------------------
SR = 16000
N_FFT = 1024
HOP = 256
N_MELS = 64  # paper §IV-A
N_FRAMES = 130
WINDOW = (N_FRAMES - 1) * HOP  # 33 024 samples = 2.06 s; center=True gives exactly N_FRAMES frames
TOP_DB = 80.0
MIN_LEVEL_DBFS = -50.0  # app skips the model for windows whose loudest 100 ms is quieter
NORMALIZATION = "standardize"  # per-window mean/std; the app implements the same
DISTRESS = {"glass_break": "GLASS_BREAK", "screaming": "SCREAM"}  # folder name -> app trigger
AUDIO_EXT = {".wav", ".mp3", ".flac", ".ogg", ".m4a"}


def features(y: np.ndarray) -> np.ndarray:
    """One WINDOW-sample float32 window -> (N_MELS, N_FRAMES) standardised log-Mel."""
    s = librosa.feature.melspectrogram(
        y=y, sr=SR, n_fft=N_FFT, hop_length=HOP, n_mels=N_MELS, fmin=0.0, fmax=None,
        htk=False, norm="slaney", power=2.0, center=True, pad_mode="constant",
    )  # fmt: skip
    db = librosa.power_to_db(s, ref=np.max, top_db=TOP_DB)
    return ((db - db.mean()) / (db.std() + 1e-6)).astype(np.float32)


def model_config(labels: list[str]) -> dict:
    return {
        "_comment": "Written by ml/train_audio_model.py. Preprocessing the app applies before the model.",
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
        "db_ref": "max",
        "top_db": TOP_DB,
        "normalization": NORMALIZATION,
        "labels": labels,
        "distress_labels": {k: v for k, v in DISTRESS.items() if k in labels},
        "unconfirmed": [],
        # Loudness gate applied by the app before the model: per-window standardisation
        # hides absolute level, so quiet windows (below this dBFS) count as background.
        "min_level_dbfs": MIN_LEVEL_DBFS,
    }


# ---- Data -----------------------------------------------------------------------------------
def windows(y: np.ndarray, step: int, keep_quiet: bool) -> list[np.ndarray]:
    """Cut a clip into WINDOW-sample windows. Short clips are zero-padded.

    For distress clips, windows much quieter than the loudest one are dropped: a 5 s
    "scream" file usually contains silence too, and labelling that silence "scream"
    teaches the model the wrong thing.
    """
    if len(y) < WINDOW:
        y = np.pad(y, (0, WINDOW - len(y)))
    starts = list(range(0, len(y) - WINDOW + 1, step)) or [0]
    ws = [y[s : s + WINDOW] for s in starts]
    if keep_quiet or len(ws) == 1:
        return ws
    rms = np.array([np.sqrt(np.mean(w**2)) + 1e-9 for w in ws])
    loud = 20 * np.log10(rms / rms.max()) > -20
    return [w for w, k in zip(ws, loud, strict=True) if k]


def load_dataset(root: Path) -> tuple[list[str], list[tuple[str, int, np.ndarray]]]:
    labels = sorted(d.name for d in root.iterdir() if d.is_dir())
    if "background" not in labels:
        sys.exit(f"{root} needs a 'background' folder (normal sounds) next to the distress classes")
    unknown = [lbl for lbl in labels if lbl != "background" and lbl not in DISTRESS]
    if unknown:
        sys.exit(f"Unknown class folders {unknown}. Map them in DISTRESS or remove them.")
    clips = []
    for idx, lbl in enumerate(labels):
        files = sorted(p for p in (root / lbl).rglob("*") if p.suffix.lower() in AUDIO_EXT)
        for f in files:
            try:
                y, _ = librosa.load(f, sr=SR, mono=True)
            except Exception as e:  # noqa: BLE001 - a broken file should not stop training
                print(f"  skip {f}: {e}")
                continue
            if len(y) > SR // 4:
                clips.append((str(f), idx, y.astype(np.float32)))
    return labels, clips


def mix(target: np.ndarray, noise: np.ndarray, snr_db: float) -> np.ndarray:
    pt = np.mean(target**2) + 1e-12
    pn = np.mean(noise**2) + 1e-12
    out = target + noise * np.sqrt(pt / (pn * 10 ** (snr_db / 10)))
    return (out / max(1.0, np.abs(out).max())).astype(np.float32)


def build(clips, idx, bg_idx: int, train: bool, rng: np.random.Generator, augment_copies: int):
    """Windows + labels for the clips in idx. Training windows overlap and distress
    windows are also mixed into background windows at 0-20 dB SNR."""
    step = SR // 2 if train else SR  # 0.5 s overlap for training, 1 s like the app otherwise
    xs, ys = [], []
    bg_pool = []
    if train and augment_copies:
        for i in idx:
            if clips[i][1] == bg_idx:
                bg_pool += windows(clips[i][2], SR, keep_quiet=True)
    for i in idx:
        _, lbl, y = clips[i]
        for w in windows(y, step, keep_quiet=(lbl == bg_idx)):
            xs.append(features(w))
            ys.append(lbl)
            if lbl != bg_idx and bg_pool:
                for _ in range(augment_copies):
                    noise = bg_pool[rng.integers(len(bg_pool))]
                    gain = 10 ** (rng.uniform(-12, 0) / 20)
                    xs.append(features(mix(w * gain, noise, rng.uniform(0, 20))))
                    ys.append(lbl)
    return np.stack(xs)[..., None], np.array(ys)


def source_id(path: str) -> str:
    """Clips cut from the same original recording must stay in one split.
    ESC-50 names are fold-source-take-class (1-155858-A-25 ... 1-155858-F-25)."""
    stem = Path(path).stem
    m = re.match(r"^(\d+-\d+)-[A-Z]-\d+$", stem)
    return m.group(1) if m else stem


def split_by_clip(clips, seed: int):
    """Train / val / test = about 70 / 15 / 15 % of recordings, stratified by class."""
    from sklearn.model_selection import StratifiedGroupKFold

    y = np.array([c[1] for c in clips])
    groups = np.array([source_id(c[0]) for c in clips])
    idx = np.arange(len(clips))
    outer = StratifiedGroupKFold(n_splits=7, shuffle=True, random_state=seed)
    rest, test = next(outer.split(idx, y, groups))
    inner = StratifiedGroupKFold(n_splits=6, shuffle=True, random_state=seed + 1)
    tr, va = next(inner.split(rest, y[rest], groups[rest]))
    return rest[tr], rest[va], test


# ---- Model ----------------------------------------------------------------------------------
def make_model(n_classes: int):
    import tensorflow as tf
    from tensorflow.keras import layers

    inp = layers.Input((N_MELS, N_FRAMES, 1))
    x = inp
    for f in (32, 64, 128, 128):
        x = layers.Conv2D(f, 3, padding="same", use_bias=False)(x)
        x = layers.BatchNormalization()(x)
        x = layers.ReLU()(x)
        x = layers.Conv2D(f, 3, padding="same", use_bias=False)(x)
        x = layers.BatchNormalization()(x)
        x = layers.ReLU()(x)
        x = layers.MaxPooling2D(2)(x)
    x = layers.GlobalAveragePooling2D()(x)
    x = layers.Dropout(0.3)(x)
    out = layers.Dense(n_classes, activation="softmax")(x)
    return tf.keras.Model(inp, out)


def spec_augment(x, y):
    """Random time and frequency masks (training only)."""
    import tensorflow as tf

    f0 = tf.random.uniform([], 0, N_MELS - 8, tf.int32)
    t0 = tf.random.uniform([], 0, N_FRAMES - 20, tf.int32)
    fmask = tf.logical_or(tf.range(N_MELS) < f0, tf.range(N_MELS) >= f0 + tf.random.uniform([], 0, 8, tf.int32))
    tmask = tf.logical_or(tf.range(N_FRAMES) < t0, tf.range(N_FRAMES) >= t0 + tf.random.uniform([], 0, 20, tf.int32))
    m = tf.cast(fmask[:, None] & tmask[None, :], x.dtype)[..., None]
    return x * m, y


def balanced_dataset(x, y, n_classes: int, batch: int, seed: int):
    """Each batch draws classes equally often (oversampling), instead of huge class weights."""
    import tensorflow as tf

    per_class = [
        tf.data.Dataset.from_tensor_slices((x[y == c], y[y == c])).shuffle(4096, seed=seed).repeat()
        for c in range(n_classes)
    ]
    ds = tf.data.Dataset.sample_from_datasets(per_class, weights=[1 / n_classes] * n_classes, seed=seed)
    return ds.map(spec_augment, num_parallel_calls=tf.data.AUTOTUNE).batch(batch).prefetch(tf.data.AUTOTUNE)


# ---- Evaluation -----------------------------------------------------------------------------
def evaluate(probs: np.ndarray, y: np.ndarray, labels: list[str]) -> dict:
    from sklearn.metrics import (
        average_precision_score,
        classification_report,
        confusion_matrix,
        f1_score,
        roc_auc_score,
    )

    pred = probs.argmax(1)
    distress_idx = [labels.index(k) for k in DISTRESS if k in labels]
    dscore = probs[:, distress_idx].max(1)  # what the app compares with its threshold
    is_distress = np.isin(y, distress_idx)
    r = {
        "n_windows": len(y),
        "accuracy": float((pred == y).mean()),
        "macro_f1": float(f1_score(y, pred, average="macro")),
        "confusion_matrix": confusion_matrix(y, pred, labels=range(len(labels))).tolist(),
        "per_class": classification_report(
            y, pred, labels=range(len(labels)), target_names=labels, output_dict=True, zero_division=0
        ),
        "output_spread": float(np.ptp(probs, axis=0).max()),
        "thresholds": {},
    }
    if 0 < is_distress.sum() < len(y):
        r["distress_roc_auc"] = float(roc_auc_score(is_distress, dscore))
        r["distress_ap"] = float(average_precision_score(is_distress, dscore))
    # The app's threshold moves between 0.75 (risk 0) and 0.35 (risk 100).
    for th in (0.35, 0.55, 0.75):
        hit = dscore >= th
        r["thresholds"][str(th)] = {
            "recall": float(hit[is_distress].mean()) if is_distress.any() else None,
            "false_positive_rate": float(hit[~is_distress].mean()) if (~is_distress).any() else None,
        }
    return r


def render(test: dict, labels: list[str], counts: dict, tflite_agree: float) -> str:
    lines = ["# Audio model report", "", "Clips and windows per split (split by clip, no leakage):", ""]
    lines += ["| split | " + " | ".join(labels) + " |", "|---|" + "---|" * len(labels)]
    for k, v in counts.items():
        lines.append(f"| {k} | " + " | ".join(str(v.get(lbl, 0)) for lbl in labels) + " |")
    lines += [
        "",
        f"**Test windows:** {test['n_windows']}  ",
        f"Accuracy {test['accuracy']:.3f}, macro-F1 {test['macro_f1']:.3f}",
    ]
    if "distress_roc_auc" in test:
        lines[-1] += f", distress ROC-AUC {test['distress_roc_auc']:.3f}, AP {test['distress_ap']:.3f}"
    lines += ["", "| class | precision | recall | F1 | support |", "|---|---|---|---|---|"]
    for lbl in labels:
        c = test["per_class"][lbl]
        lines.append(
            f"| {lbl} | {c['precision']:.3f} | {c['recall']:.3f} | {c['f1-score']:.3f} | {int(c['support'])} |"
        )
    lines += ["", "Confusion matrix (rows = true, columns = predicted): " + ", ".join(labels), ""]
    lines += ["    " + str(row) for row in test["confusion_matrix"]]
    lines += ["", "Single-window distress score vs the app's threshold (the app also needs 2 of 3 windows):", ""]
    lines += ["| threshold | recall | false-positive rate |", "|---|---|---|"]
    for th, v in test["thresholds"].items():
        rec = "-" if v["recall"] is None else f"{v['recall']:.3f}"
        fpr = "-" if v["false_positive_rate"] is None else f"{v['false_positive_rate']:.3f}"
        lines.append(f"| {th} | {rec} | {fpr} |")
    lines += ["", f"TFLite vs Keras: same predicted class on {tflite_agree * 100:.1f} % of test windows."]
    return "\n".join(lines) + "\n"


# ---- Main -----------------------------------------------------------------------------------
def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--data", type=Path, required=True)
    ap.add_argument("--out", type=Path, default=Path("out"))
    ap.add_argument("--epochs", type=int, default=60)
    ap.add_argument("--batch", type=int, default=32)
    ap.add_argument("--augment", type=int, default=2, help="noisy copies per distress window")
    ap.add_argument("--seed", type=int, default=42)
    a = ap.parse_args(argv)

    import tensorflow as tf

    tf.keras.utils.set_random_seed(a.seed)
    rng = np.random.default_rng(a.seed)
    a.out.mkdir(parents=True, exist_ok=True)

    print("loading audio ...")
    labels, clips = load_dataset(a.data)
    per_class = Counter(labels[c[1]] for c in clips)
    print("clips per class:", dict(per_class))
    few = [lbl for lbl, n in per_class.items() if n < 30]
    if few:
        print(f"WARNING: fewer than 30 recordings for {few}. Results for those classes will be unreliable; add more.")
    bg = labels.index("background")

    tr, va, te = split_by_clip(clips, a.seed)
    x_tr, y_tr = build(clips, tr, bg, True, rng, a.augment)
    x_va, y_va = build(clips, va, bg, False, rng, 0)
    x_te, y_te = build(clips, te, bg, False, rng, 0)
    counts = {}
    for name, idx, yy in (("train", tr, y_tr), ("val", va, y_va), ("test", te, y_te)):
        cc = Counter(labels[clips[i][1]] for i in idx)
        wc = Counter(labels[v] for v in yy)
        counts[f"{name} clips"] = dict(cc)
        counts[f"{name} windows"] = dict(wc)
        print(f"{name:5s} clips {dict(cc)}  windows {dict(wc)}")
    missing = [lbl for i, lbl in enumerate(labels) if not (y_tr == i).any() or not (y_te == i).any()]
    if missing:
        sys.exit(f"Not enough recordings of {missing} to put some in both training and test. Add more.")

    model = make_model(len(labels))
    model.compile(
        optimizer=tf.keras.optimizers.Adam(1e-3),
        loss="sparse_categorical_crossentropy",
        metrics=["accuracy"],
    )
    steps = max(50, len(y_tr) // a.batch)

    from sklearn.metrics import f1_score

    class BestMacroF1(tf.keras.callbacks.Callback):
        """Keep the weights with the best validation macro-F1 (accuracy hides a model
        that always answers the biggest class)."""

        def __init__(self):
            super().__init__()
            self.best, self.weights, self.wait = -1.0, None, 0

        def on_epoch_end(self, epoch, logs=None):
            p = self.model.predict(x_va, verbose=0)
            f1 = f1_score(y_va, p.argmax(1), average="macro")
            spread = float(np.ptp(p, axis=0).max())
            print(f"  val macro-F1 {f1:.3f}  output spread {spread:.3f}")
            if f1 > self.best:
                self.best, self.weights, self.wait = f1, self.model.get_weights(), 0
            else:
                self.wait += 1
                if self.wait >= 10:
                    self.model.stop_training = True

        def on_train_end(self, logs=None):
            if self.weights is not None:
                self.model.set_weights(self.weights)

    model.fit(
        balanced_dataset(x_tr, y_tr, len(labels), a.batch, a.seed),
        steps_per_epoch=steps,
        epochs=a.epochs,
        validation_data=(x_va, y_va),
        callbacks=[
            BestMacroF1(),
            tf.keras.callbacks.ReduceLROnPlateau(monitor="val_loss", factor=0.5, patience=4, min_lr=1e-5),
        ],
        verbose=2,
    )

    test = evaluate(model.predict(x_te, verbose=0), y_te, labels)
    if test["output_spread"] < 0.05 or len(set(np.array(test["confusion_matrix"]).argmax(1))) < 2:
        print("FAIL: the model gives (almost) the same answer for every window. Not exporting.")
        print(json.dumps(test["confusion_matrix"]))
        return 1

    conv = tf.lite.TFLiteConverter.from_keras_model(model)
    conv.optimizations = [tf.lite.Optimize.DEFAULT]  # int8 weights, float input/output
    tfl = conv.convert()
    (a.out / "distress_audio_model.tflite").write_bytes(tfl)
    (a.out / "model_config.json").write_text(json.dumps(model_config(labels), indent=2) + "\n")

    # The exported file must behave like the Keras model.
    interp = tf.lite.Interpreter(model_content=tfl)
    interp.allocate_tensors()
    i_d, o_d = interp.get_input_details()[0], interp.get_output_details()[0]
    tfl_pred = []
    for xx in x_te:
        interp.set_tensor(i_d["index"], xx[None])
        interp.invoke()
        tfl_pred.append(interp.get_tensor(o_d["index"])[0].argmax())
    agree = float((np.array(tfl_pred) == model.predict(x_te, verbose=0).argmax(1)).mean())

    report = render(test, labels, counts, agree)
    (a.out / "report.md").write_text(report)
    (a.out / "metrics.json").write_text(
        json.dumps({"test": test, "counts": counts, "tflite_agreement": agree}, indent=2)
    )
    print(report)
    print(f"model {len(tfl) / 1024:.0f} KB -> {a.out}/distress_audio_model.tflite + model_config.json")
    print("Copy both files to ml/models/ and rebuild the app.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
