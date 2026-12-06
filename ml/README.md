# ML — Audio distress classifier

Model file: `ml/models/distress_audio_model.tflite`, preprocessing config: `ml/models/model_config.json`.
Everything in `ml/models/` is bundled into the Android app at build time. After retraining, replace the
`.tflite`, update `model_config.json` to the exact training settings, and rebuild the app. The app runs a
self-test on start-up and refuses a model whose output does not depend on its input.

Check any model before using it:

```bash
pip install -r ml/requirements.txt
python ml/tools/check_model.py ml/models/distress_audio_model.tflite
```

## ⚠️ Status of the uploaded model (checked 2026-12-06): FAILS

| Property | Found in the file | Paper says |
|---|---|---|
| Input | `[1, 128, 130, 1]` float32 (128 Mel bins × 130 frames) | 64 Mel bins |
| Backbone | `mobilenetv2_1.00_128` (α = 1.0) | α = 0.35 |
| Output | `[1, 3]` softmax | 3 classes |
| Weights | int8 dynamic-range quantised, 2.5 MB | — |
| **Behaviour** | **Same output `[0.278, 0.003, 0.719]` for every input** (zeros, noise, ±1000, real glass-break, wind, rain, footsteps clips) | — |

Layer-by-layer tracing shows the input's influence shrinks block by block
until the final logits differ by < 0.002 between completely different
inputs. The quantised weights look normal, so the trained network itself has
collapsed (or the wrong file was exported). It cannot detect anything and must
be replaced before the Android audio detector is built.

## Retraining (use `train_audio_model.py`)

The earlier Colab notebook produced the collapsed model above. Its log shows why:
validation accuracy jumps between exactly 0.2080 (= 172/827, every window called
`background`) and 0.7823 (= 647/827, every window called `screaming`), so the saved
"best" epoch answers `screaming` for everything. Causes: MobileNetV2 trained from
scratch on raw dB values (BatchNorm statistics never settle), only 40 glass-break
windows with a 34× class weight, an extra array dimension (`(4132, 128, 130, 1, 1)`),
windows of one recording in both train and validation, and early stopping on
accuracy/loss, which hides a one-class model.

`train_audio_model.py` fixes these: split by recording, per-window standardisation
(the app does the same), a small CNN, class-balanced batches, background-noise mixing
and SpecAugment, best epoch chosen by validation macro-F1, a refusal to export a
one-answer model, a TFLite-vs-Keras check, and it writes `model_config.json` itself.

```bash
# Colab
!pip install -q librosa soundfile scikit-learn
!python train_audio_model.py --data /content/dataset --out /content/out
```

Then copy `out/distress_audio_model.tflite` and `out/model_config.json` to
`ml/models/`, run `python ml/tools/check_model.py ml/models/distress_audio_model.tflite`,
and rebuild the app. `out/report.md` has the test numbers (by recording, no leakage)
for the paper.

Data matters more than the model: aim for **≥ 100 recordings per distress class**
from different sources, and **much more background** than distress (street, traffic,
wind, rain, crowds, talking, music, temple bells, vehicles) - real life is mostly
background, so too little of it means false alarms. Public sets with suitable
classes include ESC-50 (`glass_breaking`, `crying_baby`, ambient classes) and
UrbanSound8K (ambient classes); check each dataset's licence before using it.

## Preprocessing spec (MUST match training exactly)

The Android app recomputes these features on-device. Any mismatch makes the
model silently give wrong answers. Values below are from the paper (§IV-A);
**confirm each against the training code** and fill in the unknowns.

| Parameter | Value | Confirmed? |
|---|---|---|
| Sample rate | 16 000 Hz, mono | paper |
| Window length | 2.1 s (= 33 600 samples) | paper |
| FFT size | 1024 | paper |
| Hop length | 256 samples | paper |
| Window function | ? (Hann?) | ❓ |
| Mel bins | 64 | paper |
| Mel fmin / fmax | ? | ❓ |
| Mel scale / norm | ? (HTK or Slaney) | ❓ |
| Power → dB | ? (`10·log10(S + eps)`, `ref`, `top_db`?) | ❓ |
| Normalisation | ? (per-window mean/std, fixed stats, none?) | ❓ |
| Input tensor shape / dtype | ? | ❓ |
| Output class order | ? (e.g. `[background, glass_break, screaming]`) | ❓ |
| Quantisation | ? (float16 / int8-dynamic / int8-full) | ❓ |

## Reported results (grouped, leakage-free split)

Window accuracy 86.8 %, macro-F1 0.746, ROC-AUC 0.856, AP 0.669.
Glass-break has only 6 test clips — treat that class as preliminary.
