# Audio model report

Clips and windows per split (split by clip, no leakage):

| split | background | glass_break | screaming |
|---|---|---|---|
| train clips | 2319 | 26 | 615 |
| train windows | 32362 | 222 | 27348 |
| val clips | 460 | 8 | 115 |
| val windows | 3262 | 14 | 863 |
| test clips | 452 | 6 | 131 |
| test windows | 3183 | 8 | 963 |

**Test windows:** 4154  
Accuracy 0.833, macro-F1 0.727, distress ROC-AUC 0.868, AP 0.711

| class | precision | recall | F1 | support |
|---|---|---|---|---|
| background | 0.908 | 0.872 | 0.889 | 3183 |
| glass_break | 0.625 | 0.625 | 0.625 | 8 |
| screaming | 0.627 | 0.709 | 0.665 | 963 |

Confusion matrix (rows = true, columns = predicted): background, glass_break, screaming

    [2774, 2, 407]
    [3, 5, 0]
    [279, 1, 683]

Single-window distress score vs the app's threshold (the app also needs 2 of 3 windows):

| threshold | recall | false-positive rate |
|---|---|---|
| 0.35 | 0.746 | 0.156 |
| 0.55 | 0.701 | 0.122 |
| 0.75 | 0.641 | 0.088 |

TFLite vs Keras: same predicted class on 99.9 % of test windows.
