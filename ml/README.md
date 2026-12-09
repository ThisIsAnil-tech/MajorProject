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

## Status of the current model (retrained 2026-12-06): PASSES

Trained with `train_audio_model.py`; full numbers in [`models/report.md`](models/report.md).

| Property | Value |
|---|---|
| Input | `[1, 64, 130, 1]` float32: 64 log-Mel bins × 130 frames (2.06 s at 16 kHz), standardised per window |
| Network | small 4-block CNN, int8 dynamic-range weights, 588 KB |
| Output | `[1, 3]` softmax: background, glass_break, screaming |
| Self-test | output depends on input (`tools/check_model.py` PASS) |
| Phone = training features | `ModelFeaturesTest` checks the app's Kotlin features against the training code: max difference ≈ 5·10⁻⁵ |

Held-out test (split by source recording, 589 recordings, 4154 windows):
accuracy 0.833, macro-F1 0.727, distress ROC-AUC 0.868, AP 0.711.
Screaming: precision 0.627, recall 0.709. Glass-break: only **6 test recordings
(8 windows)**, so its numbers (0.625) are not reliable. 407 of 3183 background
windows (12.8 %) were called "screaming" by a single window; the app's 2-of-3 rule and
threshold reduce this, but false alarms in the field are the main risk to measure.

The previous model (MobileNetV2, 128 Mel bins) collapsed: it gave the same output
for every input. Its notebook is analysed below.

### Known weakness and the loudness gate (2026-12-08)

Features are standardised per window with `ref=max`, so the model never sees how loud
a window is. A quiet room with a faint steady tone is blown up to full contrast:
pink noise at -70 dBFS plus a 1 kHz tone at -75 dBFS scores 0.90 "screaming", and a
plain 1 kHz tone scores 1.00. On a phone this made almost every quiet window a false
alarm, and each false alarm then blocked detection for the 60 s cooldown.

The app now skips the model when the loudest 100 ms of a window is below
`min_level_dbfs` (default -50 dBFS, in `model_config.json`) and counts the window as
background. It also records with `VOICE_RECOGNITION` (no automatic gain on most
phones) instead of `MIC`. Every inference line in the field log has `level_dbfs` and
`gated`: use them to tune the gate per phone. The lasting fix is to retrain with
quiet and tonal background windows (fans, chargers, beeps, ringtones) in the
background class.

## Retraining (use `retrain_distress_model.py`, 2026-12-09)

`retrain_distress_model.py` replaces the per-window standardised features with absolute
log-Mel (dB re full scale), so the model can hear that silence is quiet. It adds thousands of
generated hard negatives (silence, hiss, fan, hum, tones, beeps, ringtone melodies, sweeps,
clicks) at many levels, trains screams at random volumes and in noise, and refuses to export
a model that calls any of those probe sounds distress or that misses most test screams.
The app needs no code change: the config it writes says `db_ref "1.0"`, `top_db null`,
`normalization "none"`, and the model rescales its input itself.

Colab: open `retrain_colab.ipynb`, or

```bash
!pip install -q librosa soundfile scikit-learn
!python retrain_distress_model.py --data /content/drive/MyDrive/dataset --out /content/out --esc50
!python retrain_distress_model.py --try /content/out my_recording.wav   # second-by-second check
```

Copy `distress_audio_model.tflite` and `model_config.json` into `ml/models/`, then run
`python ml/tools/gen_model_fixture.py` and rebuild the app.

## Older script (`train_audio_model.py`, per-window standardised features)

After retraining, also run `python ml/tools/gen_model_fixture.py` so the app test checks the new config.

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

## Preprocessing spec (confirmed; written to `models/model_config.json`)

The app recomputes these on the phone; `train_audio_model.py` defines them.

| Parameter | Value |
|---|---|
| Sample rate | 16 000 Hz, mono |
| Window | 33 024 samples (2.06 s), one window per second on the phone |
| STFT | n_fft 1024, hop 256, Hann, centred, zero padding |
| Mel | 64 bins, 0 Hz – 8 kHz, Slaney scale and norm (librosa defaults) |
| dB | `power_to_db(ref=max, top_db=80)` |
| Normalisation | per window: (x − mean) / (std + 1e-6) |
| Input / output | `[1, 64, 130, 1]` float32 → `[1, 3]` softmax |
| Class order | background, glass_break, screaming |
| Quantisation | int8 dynamic-range weights |
