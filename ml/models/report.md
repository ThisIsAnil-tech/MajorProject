# Audio model report

Model trained with `ml/retrain_distress_model.py` (absolute log-Mel input, hard negatives,
level augmentation). Full numbers: [`report.json`](report.json).

Recordings: background 3,231 · glass_break 40 · screaming 861 (plus 720 generated hard-negative clips in training).

**Test windows:** 4,437 — accuracy 0.845, macro-F1 0.795, distress ROC-AUC 0.890.
TFLite vs Keras: same predicted class on 99.8 % of test windows.

Confusion matrix (rows = true, columns = predicted): background, glass_break, screaming

    [3098, 1, 447]
    [1, 5, 0]
    [241, 0, 644]

App simulation on whole test files (2-of-3 rule):

| threshold | distress files detected | false alarms per hour of test background |
|---|---|---|
| 0.75 | 104/128 (81 %) | 72 |
| 0.59 | 109/128 (85 %) | 95 |
| 0.35 | 113/128 (88 %) | 149 |

The background test set (1.15 h) is mostly loud, busy clips; silence, steady noise, fans,
hum, tones, beeps, ringtones, sweeps and clicks all scored below 0.14 in the probe test,
and anything quieter than -50 dBFS is gated before the model runs.
