# Showcase: another app, the model ExecuServe serves

[![The showcase: the client sample on a Snapdragon 8 Elite phone, a streamed answer with its code](media/execuserve-client-showcase-poster.png)](media/execuserve-client-showcase.mp4)

**[Watch the showcase (MP4, 1080p, 64 s, 1.9 MB)](media/execuserve-client-showcase.mp4)**

A one-minute walk through what this library is for, filmed on a real phone: an ordinary app,
with no model inside, asks ExecuServe to start and streams answers from the model ExecuServe
keeps on the same phone, with airplane mode on. Each step sits beside the few lines of client
code that do it.

![Preview: the streamed answer in real time, then slowed down](media/execuserve-client-showcase-preview.gif)

## What it shows

| Step | On the phone | Beside it |
|---|---|---|
| 1. Find | The home screen with airplane mode on, then the client sample: "ExecuServe is installed" | `implementation(project(":client"))`, `ExecuServe.isInstalled(context)` |
| 2. Ask to start | The sample taps Start ExecuServe; ExecuServe's own confirmation names the app that asked | `registerForActivityResult(StartExecuServe())` |
| 3. Approved | Start is tapped; the sample shows `Running: http://127.0.0.1:8080/v1` | `StartResult.Running` hands back the address |
| 4. Ask | "What is the capital of France? Answer in one word." → "Paris", first token 53 ms | `client.chatStream(...)` |
| 5. Stream | A 120-word story prompt; 84 tokens arrive in under a second (first token 57 ms, 97.7 tok/s), then the same seconds replayed 5× slower | `ChatEvent.Completed` with usage and timings |
| 6. Served | ExecuServe's Requests screen: both requests, their prefill and decode speed, the key the app used | |

It closes on the measured speed from [the latency study](results/2026-11-27-sm8750-latency.md).

## How it was made

**Footage.** `scripts/showcase/record.sh` drives the phone over adb and records its screen with
`screenrecord`. It turns airplane mode on, stops ExecuServe (so the confirmation appears),
opens the sample, taps through the steps above, then opens ExecuServe's request log, and logs
when each step happened ([take 2's log](../scripts/showcase/take2-events.json)). Every tap is a
real tap on the phone; no screen was mocked or composited into the phone.

| | |
|---|---|
| Phone | Qualcomm Device Cloud unit `f3b4a4c5`, SM8750 (Snapdragon 8 Elite), Android 16, on AC power |
| ExecuServe | 0.1.2, loopback, port 8080 |
| Model | `Qwen3-0.6B-8da4w-2k.pte` ([export](results/2026-11-26-model/)): CPU (XNNPACK), 4-bit weights, fp32 KV cache |
| App | the client sample from this repository, debug build (its key handed in by adb, shown masked) |
| Recorded | 27 November 2026, take 2 of 2 (take 1 stopped when the sample crashed at launch; the fix is in the sample) |

**Edit.** `scripts/showcase/compose.py` turns the vertical footage into the landscape video:
Pillow draws the phone frame, captions, code, title and end cards in ExecuServe's brand colours
(paper, ink, ember) with its mark, and ffmpeg cuts, retimes and joins the scenes.
[`edit.json`](../scripts/showcase/edit.json) lists which seconds of the footage each scene
uses. Reproduce it with:

```
scripts/showcase/record.sh --serial <adb serial>          # writes test-model/showcase/raw.mp4
scripts/showcase/compose.py test-model/showcase --out docs/media
```

A new take needs new times in `edit.json`; they come from scene detection on the footage
(`ffmpeg ... select='gt(scene,0.01)',showinfo`).

## What was changed from the recording

- **Waiting was cut.** The script finds each button by dumping the screen's layout through a
  device-cloud tunnel, which took several seconds per step; those seconds of an unchanging
  screen are left out. Each scene is a continuous stretch of the recording.
- **Typing the second prompt runs at 3× speed**, and is marked so.
- **The streamed answer is shown twice:** in real time (marked "Real time"), then the same
  1.3 seconds at one fifth of the speed (marked "Replay, 5× slower"), because 84 tokens in
  0.9 seconds is too fast to read.
- Everything else plays at the speed it happened. The numbers in the captions are the ones on
  the phone's screen in the same scene: the sample's own stats line and ExecuServe's log.

## Limits

- One phone, one model, one take. The phone is a reference handset in a device cloud, on AC
  power; the model is a small test export, not a published one.
- The answers are the test model's: it answered these prompts well, and it gets other easy
  questions wrong (see [the test results](results/2026-11-26-sm8750.md), "Venetia").
- The sample's first-token time is measured by the app, from tapping Ask to the first piece of
  the answer; ExecuServe's log shows its own times.
