#!/usr/bin/env python3
"""Turns the raw phone footage into the landscape showcase video.

    scripts/showcase/compose.py TAKE_DIR [--edit scripts/showcase/edit.json] [--out docs/media]

TAKE_DIR holds raw.mp4 from record.sh. The edit list says which seconds of it each scene uses,
at what speed and under which caption. Everything drawn (frame, captions, code, cards) is
rendered here with Pillow in ExecuServe's brand colours, and ffmpeg cuts, retimes and joins the
scenes into a 1920x1080, 30 fps H.264 file, a poster frame and a short GIF preview.
"""
import argparse
import json
import re
import shutil
import subprocess
import tempfile
import textwrap
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[2]
W, H, FPS = 1920, 1080, 30

# ExecuServe's brand: paper and ink, ember for the mark only, the darker ember for interface accents.
PAPER = (243, 244, 247)
PANEL = (236, 237, 241)
INK = (38, 38, 38)
MUTED = (91, 95, 103)
ACCENT = (184, 48, 18)
ACCENT_SOFT = (252, 228, 222)
CODE_TEXT = (236, 237, 241)
CODE_DIM = (150, 156, 166)
CODE_KEY = (255, 160, 122)
CODE_STR = (170, 214, 160)

HELVETICA = "/System/Library/Fonts/HelveticaNeue.ttc"
MENLO = "/System/Library/Fonts/Menlo.ttc"


def font(size, weight="regular"):
    index = {"regular": 0, "bold": 1, "medium": 10, "light": 7}[weight]
    return ImageFont.truetype(HELVETICA, size, index=index)


def mono(size):
    return ImageFont.truetype(MENLO, size, index=0)


# Phone: the footage is 1440x3200; the screen is scaled to 438x972 (even, for H.264) inside an ink body.
BODY = (150, 40, 150 + 466, 40 + 1000)
BEZEL = 14
SCREEN = (BODY[0] + BEZEL, BODY[1] + BEZEL, BODY[2] - BEZEL, BODY[3] - BEZEL)
SCREEN_W, SCREEN_H = SCREEN[2] - SCREEN[0], SCREEN[3] - SCREEN[1]
PANEL_X = 700
PANEL_W = W - PANEL_X - 90

STEPS = ["Find", "Ask to start", "Approved", "Ask", "Stream", "Served"]

CAPTIONS = {
    1: (
        "An ordinary app. No model inside.",
        "The client sample is a regular Android app. Airplane mode is on: everything that follows "
        "happens on this phone.",
        [
            ("// build.gradle.kts", "dim"),
            ('implementation(project(":client"))', "code"),
            ("", "code"),
            ("ExecuServe.isInstalled(context)  // true", "code"),
        ],
    ),
    2: (
        "It asks ExecuServe to start.",
        "ExecuServe never starts on another app's say-so. It asks the person holding the phone, "
        "and names the app that asked.",
        [
            ("val start = registerForActivityResult(", "code"),
            ("    StartExecuServe()) { result -> ... }", "code"),
            ("", "code"),
            ("start.launch(null)", "code"),
        ],
    ),
    3: (
        "The person approves.",
        "ExecuServe starts serving on 127.0.0.1 and hands its address back to the app.",
        [
            ("is StartResult.Running ->", "code"),
            ("    client = ExecuServeClient(", "code"),
            ("        result.openAiBaseUrl ?: oldUrl, key)", "code"),
            ("// http://127.0.0.1:8080/v1", "dim"),
        ],
    ),
    4: (
        "A question, answered on the phone.",
        "Qwen3 0.6B on the phone's CPU, served by ExecuServe. The first token reached the app "
        "in 53 ms.",
        [
            ("client.chatStream(ChatRequest(model.id,", "code"),
            ("    listOf(ChatMessage.user(prompt))))", "code"),
            ("  .collect { event ->", "code"),
            ("    if (event is ChatEvent.Content)", "code"),
            ("        output.append(event.text) }", "code"),
        ],
    ),
    5: (
        "A longer answer, streamed.",
        "84 tokens in under a second: the first after 57 ms, then 97.7 tokens a second, "
        "with airplane mode on.",
        [
            ("is ChatEvent.Completed -> stats.text =", "code"),
            ('    "${usage.completionTokens} tokens · " +', "code"),
            ('    "%.1f tok/s".format(', "code"),
            ("        timings.predictedPerSecond)", "code"),
        ],
    ),
    6: (
        "Served by ExecuServe.",
        "ExecuServe's own log lists both requests, with their prefill and decode speed and the "
        "key the app used.",
        [
            ("ExecuServe · Requests", "dim"),
            ("Story   911 ms  prefill 640  decode 96.5 tok/s", "plain"),
            ("Paris    51 ms  prefill 600  decode  100 tok/s", "plain"),
            ("Both under the key the app was given", "dim"),
        ],
    ),
}


def wrap(draw, text, fnt, width):
    words, lines, line = text.split(), [], ""
    for word in words:
        trial = (line + " " + word).strip()
        if draw.textlength(trial, font=fnt) <= width:
            line = trial
        else:
            lines.append(line)
            line = word
    if line:
        lines.append(line)
    return lines


def mark(size):
    # ExecuServe's mark, from its brand kit (docs/brand/mark.png in the ExecuServe repository).
    m = Image.open(ROOT / "scripts/showcase/assets/execuserve-mark.png").convert("RGBA")
    return m.resize((size, size), Image.LANCZOS)


def background():
    img = Image.new("RGB", (W, H), PAPER)
    d = ImageDraw.Draw(img)
    for y in range(H):  # a faint top-to-bottom wash
        t = y / H
        c = tuple(int(PAPER[i] * (1 - t) + PANEL[i] * t) for i in range(3))
        d.line([(0, y), (W, y)], fill=c)
    # The phone's shadow, soft.
    shadow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((BODY[0] + 10, BODY[1] + 24, BODY[2] + 10, BODY[3] + 24), 70, fill=(0, 0, 0, 70))
    shadow = shadow.filter(ImageFilter.GaussianBlur(28))
    img.paste(shadow, (0, 0), shadow)
    return img


def bezel():
    """The phone body, with a transparent screen whose corners are rounded."""
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle(BODY, 64, fill=INK + (255,))
    hole = Image.new("L", (W, H), 0)
    ImageDraw.Draw(hole).rounded_rectangle(SCREEN, 50, fill=255)
    alpha = img.getchannel("A")
    alpha.paste(0, mask=hole)
    img.putalpha(alpha)
    return img


def header(d, img):
    m = mark(44)
    img.paste(m, (PANEL_X, 60), m)
    d.text((PANEL_X + 58, 66), "ExecuServe client for Android", font=font(28, "medium"), fill=INK)


def footer(d):
    d.text(
        (PANEL_X, H - 62),
        "Recorded on a Snapdragon 8 Elite reference phone · Qwen3 0.6B on the CPU · airplane mode on",
        font=font(22),
        fill=MUTED,
    )


TOKEN = re.compile(r'("[^"]*")|\b(val|is|if)\b')


def code_card(d, top, lines):
    f = mono(25)
    line_h = 38
    height = 44 + line_h * len(lines)
    d.rounded_rectangle((PANEL_X, top, PANEL_X + PANEL_W, top + height), 22, fill=INK)
    y = top + 24
    for text, kind in lines:
        x = PANEL_X + 34
        if kind != "code":
            # Comments dimmed; plain rows (a log, not code) in paper, with no highlighting.
            d.text((x, y), text, font=f, fill=CODE_DIM if kind == "dim" else CODE_TEXT)
            y += line_h
            continue
        position = 0
        for match in TOKEN.finditer(text):
            before = text[position:match.start()]
            d.text((x, y), before, font=f, fill=CODE_TEXT)
            x += d.textlength(before, font=f)
            piece = match.group(0)
            d.text((x, y), piece, font=f, fill=CODE_STR if match.group(1) else CODE_KEY)
            x += d.textlength(piece, font=f)
            position = match.end()
        d.text((x, y), text[position:], font=f, fill=CODE_TEXT)
        y += line_h
    return top + height


def tracker(d, step):
    y = H - 150
    x = PANEL_X
    f = font(22, "medium")
    for i, name in enumerate(STEPS, start=1):
        current = i == step
        done = i < step
        r = 11
        fill = ACCENT if current else (INK if done else (200, 202, 208))
        d.ellipse((x, y, x + 2 * r, y + 2 * r), fill=fill)
        d.text((x + 2 * r + 10, y - 2), name, font=f, fill=INK if (current or done) else MUTED)
        x += 2 * r + 10 + d.textlength(name, font=f) + 34


def scene_frame(step):
    img = background()
    d = ImageDraw.Draw(img)
    header(d, img)
    title, body, code = CAPTIONS[step]
    d.text((PANEL_X, 160), f"Step {step} of {len(STEPS)}", font=font(26, "bold"), fill=ACCENT)
    tf = font(60, "bold")
    y = 202
    for line in wrap(d, title, tf, PANEL_W):
        d.text((PANEL_X, y), line, font=tf, fill=INK)
        y += 72
    bf = font(33)
    y += 14
    for line in wrap(d, body, bf, PANEL_W - 40):
        d.text((PANEL_X, y), line, font=bf, fill=MUTED)
        y += 46
    code_card(d, y + 34, code)
    tracker(d, step)
    footer(d)
    return img


def badge(text):
    f = font(28, "bold")
    tmp = ImageDraw.Draw(Image.new("RGB", (1, 1)))
    w = int(tmp.textlength(text, font=f)) + 48
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    cx = (BODY[0] + BODY[2]) // 2
    box = (cx - w // 2, BODY[3] - 120, cx + w // 2, BODY[3] - 64)
    d.rounded_rectangle(box, 28, fill=ACCENT + (240,))
    d.text((box[0] + 24, box[1] + 12), text, font=f, fill=(255, 255, 255))
    return img


def title_card():
    img = Image.new("RGB", (W, H), PAPER)
    d = ImageDraw.Draw(img)
    m = mark(150)
    img.paste(m, (W // 2 - 75, 220), m)
    tf = font(76, "bold")
    t = "ExecuServe client for Android"
    d.text(((W - d.textlength(t, font=tf)) / 2, 420), t, font=tf, fill=INK)
    sf = font(38)
    s = "Your app uses the model ExecuServe serves on the same phone."
    d.text(((W - d.textlength(s, font=sf)) / 2, 530), s, font=sf, fill=MUTED)
    ff = font(26, "medium")
    facts = "Snapdragon 8 Elite reference phone  ·  Qwen3 0.6B on the CPU  ·  airplane mode on  ·  real time unless marked"
    d.text(((W - d.textlength(facts, font=ff)) / 2, 640), facts, font=ff, fill=ACCENT)
    return img


def end_card():
    img = Image.new("RGB", (W, H), PAPER)
    d = ImageDraw.Draw(img)
    m = mark(72)
    img.paste(m, (160, 110), m)
    d.text((252, 118), "What an app gets", font=font(64, "bold"), fill=INK)
    d.text((160, 220), "Measured from an app's process through the library: streamed, greedy, 256-token replies,"
           , font=font(30), fill=MUTED)
    d.text((160, 262), "the phone cooled to thermal status 0 before each request, medians of 5 runs.", font=font(30), fill=MUTED)
    cols = [160, 760, 1060, 1340]
    head = ["Prompt", "First token", "Decode", "256-token reply"]
    rows = [
        ["32 tokens", "40 ms", "92 tok/s", "2.8 s"],
        ["~500 tokens", "0.68 s", "51 tok/s", "5.7 s"],
        ["~1,430 tokens", "2.5 s", "27 tok/s", "12.2 s"],
        ["Follow-up, 1,375 tokens cached", "86 ms", "", ""],
    ]
    y = 350
    hf, rf = font(30, "bold"), font(34)
    for x, h in zip(cols, head):
        d.text((x, y), h, font=hf, fill=INK)
    y += 54
    d.line((160, y, 1760, y), fill=(200, 202, 208), width=2)
    y += 18
    for row in rows:
        for i, (x, cell) in enumerate(zip(cols, row)):
            d.text((x, y), cell, font=font(34, "bold") if i == 1 else rf, fill=INK)
        y += 62
    d.text((160, y + 30), "The library and HTTP add 3 to 5 ms per request.", font=font(36, "medium"), fill=ACCENT)
    d.text((160, H - 150), "Qwen3 0.6B, 4-bit weights, fp32 KV cache, on the CPU of a Snapdragon 8 Elite reference phone.",
           font=font(26), fill=MUTED)
    d.text((160, H - 110), "Method and raw data: docs/results/2026-11-27-sm8750-latency.md", font=font(26), fill=MUTED)
    d.text((160, H - 70), "ExecuServe client for Android  ·  Apache-2.0  ·  Experimental Machines", font=font(26, "medium"), fill=INK)
    return img


def run(cmd):
    subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)


def encode_args():
    return ["-c:v", "libx264", "-preset", "slow", "-crf", "20", "-pix_fmt", "yuv420p", "-r", str(FPS)]


def still(png, seconds, out):
    fade = f"fade=t=in:st=0:d=0.5,fade=t=out:st={seconds - 0.5}:d=0.5"
    run(["ffmpeg", "-y", "-loop", "1", "-t", str(seconds), "-i", str(png), "-vf", fade, *encode_args(), str(out)])


def constant_rate(raw, out):
    """screenrecord writes a frame only when the screen changes; a scene starting on a still
    screen would have no phone picture until the next change. 60 fps also keeps slow motion smooth."""
    run(["ffmpeg", "-y", "-i", str(raw), "-vf", f"fps=60,scale={SCREEN_W}:{SCREEN_H}:flags=lanczos",
         "-c:v", "libx264", "-preset", "fast", "-crf", "12", "-pix_fmt", "yuv420p", str(out)])


def scene(phone, frame_png, bezel_png, badge_png, start, end, speed, hold, out):
    length = (end - start) / speed + hold
    inputs = ["-loop", "1", "-i", str(frame_png), "-ss", f"{start:.3f}", "-t", f"{end - start:.3f}", "-i", str(phone),
              "-loop", "1", "-i", str(bezel_png)]
    graph = (
        f"[1:v]setpts=(PTS-STARTPTS)/{speed},fps={FPS},"
        f"tpad=stop_mode=clone:stop_duration={hold + 1}[ph];"
        f"[0:v][ph]overlay={SCREEN[0]}:{SCREEN[1]}:shortest=0[a];[a][2:v]overlay=0:0[b]"
    )
    last = "b"
    if badge_png:
        inputs += ["-loop", "1", "-i", str(badge_png)]
        graph += ";[b][3:v]overlay=0:0[c]"
        last = "c"
    graph += f";[{last}]fade=t=in:st=0:d=0.35,fade=t=out:st={length - 0.35:.3f}:d=0.35[v]"
    run(["ffmpeg", "-y", *inputs, "-filter_complex", graph, "-map", "[v]", "-t", f"{length:.3f}", *encode_args(), str(out)])


def main():
    p = argparse.ArgumentParser()
    p.add_argument("take")
    p.add_argument("--edit", default=str(ROOT / "scripts/showcase/edit.json"))
    p.add_argument("--out", default=str(ROOT / "docs/media"))
    a = p.parse_args()
    take, out = Path(a.take), Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    edit = json.loads(Path(a.edit).read_text())
    raw = take / "raw.mp4"

    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        bezel().save(tmp / "bezel.png")
        title_card().save(tmp / "title.png")
        end_card().save(tmp / "end.png")
        for step in CAPTIONS:
            scene_frame(step).save(tmp / f"step{step}.png")

        phone = tmp / "phone60.mp4"
        constant_rate(raw, phone)

        parts = [tmp / "00-title.mp4"]
        still(tmp / "title.png", edit["title_seconds"], parts[0])
        clock, gif_from, gif_to = edit["title_seconds"], None, None
        for i, s in enumerate(edit["scenes"], start=1):
            length = (s["to"] - s["from"]) / s["speed"] + s.get("hold_after", 0)
            # The preview runs from the real-time stream through its slowed replay.
            if s["step"] == 5 and s["speed"] <= 1:
                gif_from = clock if gif_from is None else gif_from
                gif_to = clock + length
            clock += length
            badge_png = None
            if s.get("badge"):
                badge_png = tmp / f"badge{i}.png"
                badge(s["badge"]).save(badge_png)
            part = tmp / f"{i:02d}-scene.mp4"
            scene(phone, tmp / f"step{s['step']}.png", tmp / "bezel.png", badge_png, s["from"], s["to"], s["speed"], s.get("hold_after", 0), part)
            parts.append(part)
        end = tmp / "99-end.mp4"
        still(tmp / "end.png", edit["end_seconds"], end)
        parts.append(end)

        listing = tmp / "parts.txt"
        listing.write_text("".join(f"file '{p}'\n" for p in parts))
        video = out / "execuserve-client-showcase.mp4"
        run(["ffmpeg", "-y", "-f", "concat", "-safe", "0", "-i", str(listing), "-c", "copy", "-movflags", "+faststart", str(video)])

        # A poster frame (the streamed answer) and a short preview GIF of the same moment.
        scene_frame(5).save(tmp / "poster-bg.png")
        run(["ffmpeg", "-y", "-ss", "100", "-i", str(raw), "-frames:v", "1", "-vf", f"scale={SCREEN_W}:{SCREEN_H}:flags=lanczos", str(tmp / "phone.png")])
        poster = Image.open(tmp / "poster-bg.png").convert("RGBA")
        poster.paste(Image.open(tmp / "phone.png").convert("RGBA"), (SCREEN[0], SCREEN[1]))
        poster.alpha_composite(Image.open(tmp / "bezel.png"))
        poster.convert("RGB").save(out / "execuserve-client-showcase-poster.png", optimize=True)
        shutil.copy(tmp / "title.png", out / "execuserve-client-showcase-title.png")
        if gif_from is not None:
            gif = out / "execuserve-client-showcase-preview.gif"
            graph = (f"fps=10,scale=960:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=128[p];"
                     f"[b][p]paletteuse=dither=bayer:bayer_scale=4")
            run(["ffmpeg", "-y", "-ss", f"{gif_from + 0.4:.2f}", "-t", f"{gif_to - gif_from - 0.8:.2f}", "-i", str(video),
                 "-filter_complex", graph, str(gif)])
    print(video)


if __name__ == "__main__":
    main()
