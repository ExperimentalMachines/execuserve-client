| Measure | Median [min to max] | n |
|---|---|---|
| Status round trip, phone's curl (ms) | 1.4 [1.1 to 2.2] | 20 |
| Status round trip, through the library (ms) | 3 [2 to 5] | 20 |
| Loading the model into memory (ms) | 556 [556 to 576] | 3 |

Fresh prompts (nothing cached), streamed, greedy, thinking off:

| Prompt tokens | Reply tokens | First token, app (ms) | First token, server (ms) | Prefill (tok/s) | Decode (tok/s) | Whole reply, app (ms) | App-side overhead (ms) | Cached | Thermal status | n |
|---|---|---|---|---|---|---|---|---|---|---|
| 32 [32 to 32] | 256 [256 to 256] | 38 [37 to 39] | 34 [33 to 34] | 941.2 [941.2 to 1000.0] | 94.3 [93.4 to 96.6] | 2752 [2687 to 2780] | 4 [3 to 5] | 0 [0 to 0] | [0] | 5 |
| 495 [487 to 508] | 256 [256 to 256] | 631 [617 to 639] | 626 [612 to 633] | 790.7 [781.6 to 830.1] | 52.4 [52.3 to 52.5] | 5511 [5495 to 5533] | 4 [4 to 6] | 0 [0 to 0] | [0] | 5 |
| 1391 [1342 to 1462] | 256 [256 to 256] | 2450 [2431 to 2523] | 2443 [2426 to 2519] | 573.8 [549.5 to 588.1] | 26.9 [26.8 to 27.0] | 11964 [11930 to 12052] | 4 [4 to 5] | 0 [0 to 0] | [0] | 5 |

A follow-up to the longest prompt (the second turn extends the first, so its prefix is cached):

| Turn | Prompt tokens | Cached | New tokens read | First token, app (ms) | Decode (tok/s) | n |
|---|---|---|---|---|---|---|
| first | 1429 [1395 to 1454] | 0 [0 to 0] | 1429 [1395 to 1454] | 2589 [2490 to 2655] | 26.6 [26.4 to 27.1] | 5 |
| second | 3023 [2901 to 3150] | 0 [0 to 0] | 3023 [2901 to 3150] | 3311 [3201 to 3375] | 22.7 [22.5 to 22.8] | 5 |

Finish reasons seen: length. Thermal status: 0 none, 1 light, 2 moderate, 3 severe.
