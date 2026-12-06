"""Sanity-check a distress-classifier .tflite before it goes into the app.

Usage:  python tools/check_model.py models/distress_audio_model.tflite [audio_dir]

1. Prints input/output shapes, dtypes and quantisation.
2. INPUT-SENSITIVITY TEST: feeds very different inputs. A working classifier
   must give clearly different outputs; if every input gives (nearly) the same
   probabilities, the model is collapsed and cannot detect anything.
3. Optional: if audio_dir has sub-folders named after classes containing .wav
   files, runs them through PREPROCESSING below and prints per-class accuracy.
   Edit PREPROCESSING to match the training code exactly.
"""

import sys
from pathlib import Path

import numpy as np
from ai_edge_litert.interpreter import Interpreter

PREPROCESSING = dict(sr=16000, n_fft=1024, hop=256, n_mels=128, frames=130)  # <-- set from training code


def load(path):
    m = Interpreter(model_path=str(path))
    m.allocate_tensors()
    return m, m.get_input_details()[0], m.get_output_details()[0]


def predict(m, inp, out, x):
    m.set_tensor(inp["index"], x.astype(inp["dtype"]))
    m.invoke()
    return m.get_tensor(out["index"])[0]


def main():
    m, inp, out = load(sys.argv[1])
    print("input ", inp["shape_signature"], inp["dtype"].__name__, "quant", inp["quantization"])
    print("output", out["shape_signature"], out["dtype"].__name__)
    shape = [1 if s == -1 else int(s) for s in inp["shape_signature"]]

    rng = np.random.default_rng(0)
    probes = {
        "zeros": np.zeros(shape, np.float32),
        "uniform -80..0": rng.uniform(-80, 0, shape).astype(np.float32),
        "normal(0,1)": rng.normal(0, 1, shape).astype(np.float32),
        "uniform +-1000": rng.uniform(-1000, 1000, shape).astype(np.float32),
    }
    outs = {k: predict(m, inp, out, v) for k, v in probes.items()}
    for k, v in outs.items():
        print(f"  {k:16s} -> {np.round(v, 4)}")
    spread = float(np.ptp(np.stack(list(outs.values())), axis=0).max())
    print(f"max spread across probes: {spread:.4f}")
    if spread < 0.05:
        print("FAIL: output barely depends on the input -> collapsed/broken model. Do not ship.")
        sys.exit(1)
    print("PASS: output depends on the input.")

    if len(sys.argv) > 2:
        import librosa

        p = PREPROCESSING
        n = int((p["frames"] - 1) * p["hop"])
        for cls_dir in sorted(d for d in Path(sys.argv[2]).iterdir() if d.is_dir()):
            preds = []
            for wav in sorted(cls_dir.glob("*.wav")):
                y, _ = librosa.load(wav, sr=p["sr"], mono=True)
                y = np.pad(y, (0, max(0, n - len(y))))[:n]
                S = librosa.power_to_db(
                    librosa.feature.melspectrogram(y=y, sr=p["sr"], n_fft=p["n_fft"], hop_length=p["hop"], n_mels=p["n_mels"]),
                    ref=np.max,
                )[:, : p["frames"]]
                preds.append(int(np.argmax(predict(m, inp, out, S[None, :, :, None]))))
            print(f"  {cls_dir.name:15s} n={len(preds):3d} predicted-class counts {np.bincount(preds, minlength=out['shape'][-1]).tolist()}")


if __name__ == "__main__":
    main()
