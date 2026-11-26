| Measure | Median [min to max] | n |
|---|---|---|
| Status round trip, phone's curl (ms) | 2.3 [1.5 to 5.0] | 20 |
| Status round trip, through the library (ms) | 6 [5 to 16] | 20 |
| Loading the model into memory (ms) | 561 [558 to 577] | 3 |

Fresh prompts (nothing cached), streamed, greedy, thinking off:

| Prompt tokens | Reply tokens | First token, app (ms) | First token, server (ms) | Prefill (tok/s) | Decode (tok/s) | Whole reply, app (ms) | App-side overhead (ms) | Cached | Thermal status | Cooling wait (s) | Retries | n |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 32 [32 to 32] | 256 [256 to 256] | 40 [39 to 41] | 36 [35 to 37] | 888.9 [864.9 to 914.3] | 92.1 [91.8 to 93.2] | 2819 [2784 to 2828] | 3 [3 to 5] | 0 [0 to 0] | [0] | 0 [0 to 0] | 0 | 5 |
| 500 [493 to 515] | 256 [256 to 256] | 679 [582 to 702] | 674 [559 to 697] | 738.9 [731.5 to 890.9] | 50.8 [50.3 to 52.9] | 5722 [5419 to 5778] | 5 [4 to 22] | 0 [0 to 0] | [0, 1] | 0 [0 to 46] | 0 | 5 |
| 1434 [1422 to 1457] | 256 [256 to 256] | 2514 [2278 to 2612] | 2510 [2257 to 2608] | 571.0 [550.3 to 644.4] | 26.5 [26.5 to 27.2] | 12162 [11693 to 12272] | 4 [3 to 21] | 0 [0 to 0] | [0, 1] | 0 [0 to 62] | 0 | 5 |

A follow-up to a long first turn whose reply ended on its own (the second turn extends the first):

| Turn | Prompt tokens | Cached | New tokens read | First token, app (ms) | Whole reply, app (ms) | Replies | n |
|---|---|---|---|---|---|---|---|
| first | 1367 [1345 to 1406] | 0 [0 to 0] | 1367 [1345 to 1406] | 2488 [2460 to 2573] | 2764 [2695 to 2850] | France's capital is **Paris**., France's capital is Paris. | 5 |
| second | 1396 [1374 to 1435] | 1375 [1353 to 1414] | 21 [21 to 21] | 86 [84 to 88] | 398 [193 to 408] | Japan's capital is **Tokyo**., Japan's capital is Tokyo., Tokyo. | 5 |

Finish reasons seen: length, stop. Thermal status: 0 none, 1 light, 2 moderate, 3 severe.
