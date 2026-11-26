# Showcase: another app, the model ExecuServe serves

[![The showcase: the client sample on a Snapdragon 8 Elite phone, a streamed answer with its code](media/execuserve-client-showcase-poster.png)](media/execuserve-client-showcase.mp4)

**[Watch the showcase (MP4, 1080p, 40 s)](media/execuserve-client-showcase.mp4)**

A 40-second walk through what this library is for, filmed on a real phone: an ordinary app,
with no model inside, asks ExecuServe to start and streams answers from the model ExecuServe
keeps on the same phone, with airplane mode on. Each step sits beside the few lines of client
code that do it.

![Preview: the streamed answer at its recorded speed](media/execuserve-client-showcase-preview.gif)

## What it shows

| Step | On the phone | Beside it |
|---|---|---|
| 1. Find | The client sample says "ExecuServe is installed", with airplane mode on | `implementation(project(":client"))`, `ExecuServe.isInstalled(context)` |
| 2. Ask to start | The sample taps Start ExecuServe; ExecuServe's own confirmation names the app that asked | `registerForActivityResult(StartExecuServe())` |
| 3. Approved | Start is tapped; the sample shows `Running: http://127.0.0.1:8080/v1` | `StartResult.Running` hands back the address |
| 4. Ask | "What is the capital of France? Answer in one word." → "Paris", first token 53 ms | `client.chatStream(...)` |
| 5. Stream | A 120-word story prompt; 84 tokens arrive in under a second (first token 57 ms, 97.7 tok/s), shown once at its recorded speed | `ChatEvent.Completed` with usage and timings |
| 6. Served | ExecuServe's Requests screen: both requests, their prefill and decode speed, the key the app used | |

It closes on the plain results table from [the separate latency study](results/2026-11-27-sm8750-latency.md):
32-, ~500- and ~1,430-token prompts, plus an unboxed cached-follow-up summary. These are five-run medians, separate from
the individual requests shown in the footage. Code cards are abbreviated API examples,
with surrounding Activity and `when` blocks omitted; the full implementation is in the sample.

## How it was made

**Footage.** `scripts/showcase/record.sh` drives the phone over adb and records its screen with
`screenrecord`. It turns airplane mode on, stops ExecuServe (so the confirmation appears),
opens the sample, taps through the steps above, then opens ExecuServe's request log, and logs
when each step happened ([take 2's log](../scripts/showcase/take2-events.json)). Every tap is a
real tap on the phone; the phone UI is genuine recorded footage, shown inside the phone frame.

| | |
|---|---|
| Phone | Qualcomm Device Cloud unit `f3b4a4c5`, SM8750 (Snapdragon 8 Elite), Android 16, on AC power |
| ExecuServe | 0.1.2, loopback, port 8080 |
| Model | `Qwen3-0.6B-8da4w-2k.pte` ([export](results/2026-11-26-model/)): CPU (XNNPACK), 4-bit weights, fp32 KV cache |
| App | the client sample from this repository, debug build (its key handed in by adb, shown masked) |
| Recorded | 27 November 2026, take 2 of 2 (take 1 stopped when the sample crashed at launch; the fix is in the sample) |

**Edit.** `scripts/showcase/compose.py` turns the vertical footage into the landscape video:
Pillow draws the phone frame, captions and highlighted Kotlin in ExecuServe's brand colours
(paper, ink, ember). The opening title and mark move into the stage header over 0.8 seconds
as the phone rises. The supporting facts settle into the footer. The phone rise begins after
the moving title has cleared its path.

Between demo steps, the phone frame, header and background stay anchored. The complete
caption/code group and the contents of the phone cross-dissolve over eight frames (about
0.27 seconds), while the tracker marker glides to the next step. Both footage streams keep
advancing through the overlap. There are no separate entrances for each caption component.
The results and closing retain the whole-card push used for larger chapter changes.

The product-led opening lasts 3.2 seconds including its transition into the demo. The plain
"What an app gets" table has three complete 256-token-reply rows and an unboxed summary for
the shorter cached follow-up. A brief product closing follows the results and settles before
the video ends. ffmpeg decodes and encodes the footage.
[`edit.json`](../scripts/showcase/edit.json) lists which seconds of the footage each scene
uses. Rendering needs Python 3 with Pillow and Pygments, ffmpeg/ffprobe on PATH, and the
macOS Helvetica Neue and Menlo system fonts. The bundled cuts target the original 1440×3200
recording. The original take remains local in the gitignored `test-model/showcase/take2/`;
it is required to reproduce this exact video.

Render the saved take:

```sh
python3 scripts/showcase/compose.py test-model/showcase/take2 --out docs/media
```

To record a new take instead:

```sh
scripts/showcase/record.sh --serial <adb serial>          # writes test-model/showcase/raw.mp4
python3 scripts/showcase/compose.py test-model/showcase --out docs/media
```

A new take needs new times in `edit.json`; they come from scene detection on the footage
(`ffmpeg ... select='gt(scene,0.01)',showinfo`).

## What was changed from the recording

- **Waiting, typing and navigation gaps were cut.** Each selected interval is a continuous
  stretch of the recording, played once at its original speed. The story is not replayed.
- **Transitions overlap adjacent clips.** The intro morph spans 0.8 seconds, demo step
  dissolves span eight frames, and the results/closing pushes span 0.6 seconds. Footage
  continues at 1× through each overlap; the transition does not change inference speed.
- **No added reading holds.** The recording itself contains moments when the completed
  answer remains on screen; no frames are frozen or duplicated to lengthen those moments.
- **Captions quote recorded measurements.** The sample's stats and ExecuServe's log measure
  different intervals. The closing table reports medians from a separate benchmark, not
  timings inferred from edited video.

## Limits

- One phone, one model, one take. The phone is a reference handset in a device cloud, on AC
  power; the model is a small test export, not a published one.
- The answers are the test model's: it answered these prompts well, and it gets other easy
  questions wrong (see [the test results](results/2026-11-26-sm8750.md), "Venetia").
- The sample's first-token time is measured by the app, from starting `chatStream` to the first piece of
  answer content (after the availability and model-list requests); ExecuServe's log shows its own times.

## Revision checks

The edit uses six unique, non-overlapping source intervals, all at 1×. The renderer rejects
retiming and added reading holds and advances both scene decoders through each overlap.
Code-card layout checks reject text overflow. This editing revision reuses the recorded
phone take; it is not a new on-device test.

Final export: 40.37 seconds, 1,211 frames, 1920×1080, H.264 at 30 fps, approximately 2.3 MB,
without audio. A full decode passed. Adjacent transition frames were inspected, including
large header crops throughout the title-to-header motion. Geometry sampling checks that the
moving title, mark and rising phone do not collide. Pixel comparisons across a step change
confirm that the shared header, bezel and backdrop stay anchored (mean channel differences
below 0.03 on a 0–255 scale). The tracker glides and the clip contents keep advancing.
