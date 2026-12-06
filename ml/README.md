# ML — Audio distress classifier

Place the trained model at `ml/models/distress_classifier.tflite`.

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
