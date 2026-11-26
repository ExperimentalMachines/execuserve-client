#!/usr/bin/env python3
"""Compose the real phone take with an animated opening and quiet step transitions.

    python3 scripts/showcase/compose.py TAKE_DIR --out docs/media

Every footage segment runs once at its recorded speed. The opening title and mark settle
into the stage header as the phone rises. Between steps, the frame and header stay anchored;
the caption/code and phone contents cross-dissolve briefly while the tracker glides.
Both recordings keep advancing. There are no reading holds, replays or crop overlays.
"""
import argparse
import json
import re
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont
from pygments import lex
from pygments.lexers import KotlinLexer
from pygments.token import Comment, Keyword, Literal, Name, Number, Operator, Punctuation, String

ROOT = Path(__file__).resolve().parents[2]
W, H, FPS = 1920, 1080, 30

# ExecuServe's brand (docs/brand in its repository): paper and ink, the darker ember for accents.
PAPER = (243, 244, 247)
PAPER_LOW = (232, 234, 239)
INK = (38, 38, 38)
MUTED = (91, 95, 103)
FAINT = (196, 199, 206)
ACCENT = (184, 48, 18)
ACCENT_SOFT = (252, 228, 222)

# Code in GitHub's dark theme, which most readers' eyes already know.
CODE_BG = (22, 27, 34)
CODE_BORDER = (48, 54, 61)
SYNTAX = {
    "text": (230, 237, 243),
    "keyword": (255, 123, 114),
    "type": (255, 166, 87),
    "function": (210, 168, 255),
    "property": (121, 192, 255),
    "string": (165, 214, 255),
    "number": (121, 192, 255),
    "comment": (139, 148, 158),
    "punct": (201, 209, 217),
}

HELVETICA = "/System/Library/Fonts/HelveticaNeue.ttc"
MENLO = "/System/Library/Fonts/Menlo.ttc"
MARK = ROOT / "scripts/showcase/assets/execuserve-mark.png"


def font(size, weight="regular"):
    return ImageFont.truetype(HELVETICA, max(1, int(round(size))), index={"regular": 0, "bold": 1, "medium": 10}[weight])


def mono(size, italic=False):
    return ImageFont.truetype(MENLO, size, index=2 if italic else 0)


# ---- layout ---------------------------------------------------------------------------

SRC_W, SRC_H = 1440, 3200          # the recording
DEC_W, DEC_H = 720, 1600           # source decode size before fitting into the phone
BODY = (150, 40, 616, 1040)        # the phone's ink body
BEZEL = 14
SCREEN = (BODY[0] + BEZEL, BODY[1] + BEZEL, BODY[2] - BEZEL, BODY[3] - BEZEL)
SCREEN_W, SCREEN_H = SCREEN[2] - SCREEN[0], SCREEN[3] - SCREEN[1]   # 438 x 972
PANEL_X = 700
PANEL_W = W - PANEL_X - 90
HEADER_Y = 64
CAPTION_TOP = 168

STEPS = ["Find", "Ask to start", "Approved", "Ask", "Stream", "Served"]
FOOTER_TEXT = "Snapdragon 8 Elite reference phone · Qwen3 0.6B on CPU · airplane mode on"

# What each step says. The code is the library's API as the README and the client sample
# (sample/.../MainActivity.kt) use it. Snippets omit surrounding activity/when blocks;
# step 5 extracts the same completion fields that the sample displays.
CAPTIONS = {
    1: dict(
        title="An app with no model inside.",
        body="Airplane mode is on. Everything you see happens on this phone.",
        chips=["Airplane mode on"],
        code='// build.gradle.kts\nimplementation(project(":client"))\n\nExecuServe.isInstalled(context) // true',
    ),
    2: dict(
        title="It asks ExecuServe to start.",
        body="ExecuServe asks the person holding the phone, and names the app that asked.",
        chips=[],
        code="val start = registerForActivityResult(\n"
             "    StartExecuServe()\n"
             ") { result ->\n"
             "    // StartResult.Running or StartResult.NotStarted\n}\nstart.launch(null)",
    ),
    3: dict(
        title="Approved. ExecuServe is serving.",
        body="The app gets ExecuServe's address back, on this phone's loopback.",
        chips=[],
        code="is StartResult.Running ->\n"
             "    result.openAiBaseUrl?.let {\n"
             "        client = ExecuServeClient(it, apiKey)\n"
             "    }",
    ),
    4: dict(
        title="Ask. The phone answers.",
        body="Qwen3 0.6B on the phone's CPU, served by ExecuServe.",
        chips=["First token 53 ms"],
        code="client.chatStream(\n"
             "    ChatRequest(\n"
             "        model.id, listOf(ChatMessage.user(prompt)),\n"
             "        maxTokens = 256, thinking = false\n"
             "    )\n"
             ")\n"
             "    .collect { event ->\n"
             "        if (event is ChatEvent.Content) output.append(event.text)\n"
             "    }",
    ),
    5: dict(
        title="Streamed, token by token.",
        body="84 tokens in under a second, with no network.",
        chips=["First token 57 ms", "97.7 tok/s"],
        code="is ChatEvent.Completed -> {\n"
             "    // Usage and timing, reported by ExecuServe\n"
             "    val tokens = event.usage.completionTokens\n"
             "    val speed = event.timings?.predictedPerSecond\n"
             "}",
    ),
    6: dict(
        title="Served by ExecuServe.",
        body="Its own log confirms both requests and their measured speed.",
        chips=["Prefill 640 tok/s", "Decode 96.5 tok/s"],
        code=None,
    ),
}

END_ROWS = [
    ("32 tokens", "40 ms", "92 tok/s", "2.8 s"),
    ("~500 tokens", "0.68 s", "51 tok/s", "5.7 s"),
    ("~1,430 tokens", "2.5 s", "27 tok/s", "12.2 s"),
]

# ---- easing -----------------------------------------------------------------------------

def clamp(x, lo=0.0, hi=1.0):
    return max(lo, min(hi, x))


def ease_out(x):
    x = clamp(x)
    return 1 - (1 - x) ** 3


def ease_in_out(x):
    x = clamp(x)
    return 4 * x ** 3 if x < 0.5 else 1 - (-2 * x + 2) ** 3 / 2



def lerp(a, b, t):
    return a + (b - a) * t


# ---- drawing helpers ---------------------------------------------------------------------

def wrap(text, fnt, width):
    probe = ImageDraw.Draw(Image.new("RGB", (1, 1)))
    lines, line = [], ""
    for word in text.split():
        trial = (line + " " + word).strip()
        if probe.textlength(trial, font=fnt) <= width:
            line = trial
        else:
            lines.append(line)
            line = word
    return lines + ([line] if line else [])


def text_image(lines, fnt, colour, line_h):
    probe = ImageDraw.Draw(Image.new("RGB", (1, 1)))
    width = int(max(probe.textlength(line, font=fnt) for line in lines)) + 4
    img = Image.new("RGBA", (width, line_h * len(lines) + 12), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    for i, line in enumerate(lines):
        d.text((0, i * line_h), line, font=fnt, fill=colour)
    return img


def chip_image(label):
    f = font(26, "bold")
    probe = ImageDraw.Draw(Image.new("RGB", (1, 1)))
    w = int(probe.textlength(label, font=f)) + 40
    img = Image.new("RGBA", (w, 50), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((0, 0, w - 1, 49), 25, fill=ACCENT_SOFT + (255,))
    d.text((20, 10), label, font=f, fill=ACCENT)
    return img


def kotlin_tokens(code):
    """Kotlin tokens with IDE-like roles: Pygments' lexer, then calls, types and properties
    told apart using naming and surrounding tokens."""
    raw = [(t, v) for t, v in lex(code, KotlinLexer()) if v]
    roles = []
    for i, (t, v) in enumerate(raw):
        nxt = next((w for _, w in raw[i + 1:] if w.strip()), "")
        prev = next((w for _, w in reversed(raw[:i]) if w.strip()), "")
        if t in Comment:
            role = "comment"
        elif t in String or t in Literal.String:
            role = "string"
        elif t in Number or t in Keyword.Constant:
            role = "number"
        elif t in Keyword:
            role = "keyword"
        elif t in Name:
            ident = v.strip()
            if not ident or not re.match(r"^[A-Za-z_]\w*$", ident):
                role = "text"
            elif ident[0].isupper():
                role = "type"
            elif nxt.startswith("(") or nxt.startswith("{"):
                role = "function"
            elif prev in (".", "?."):
                role = "property"
            else:
                role = "text"
        elif t in Punctuation or t in Operator:
            role = "punct"
        else:
            role = "text"
        roles.append((role, v))
    return roles


def code_image(code, width):
    f, fi = mono(26), mono(26, italic=True)
    line_h = 36
    lines = code.split("\n")
    img = Image.new("RGBA", (width, 40 + line_h * len(lines)), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((0, 0, width - 1, img.height - 1), 20, fill=CODE_BG + (255,), outline=CODE_BORDER + (255,), width=2)
    x0, y = 30, 20
    x = x0
    for role, value in kotlin_tokens(code):
        for k, piece in enumerate(value.split("\n")):
            if k:
                y += line_h
                x = x0
            if piece:
                fnt = fi if role == "comment" else f
                d.text((x, y), piece, font=fnt, fill=SYNTAX[role])
                x += d.textlength(piece, font=fnt)
                if x > width - 24:
                    raise ValueError("Code card overflows; wrap its Kotlin snippet")
    return img


def rounded_mask(size, radius):
    m = Image.new("L", size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), radius, fill=255)
    return m


# ---- static layers -----------------------------------------------------------------------

def background():
    img = Image.new("RGB", (W, H), PAPER)
    d = ImageDraw.Draw(img)
    for y in range(H):
        t = y / H
        d.line([(0, y), (W, y)], fill=tuple(int(lerp(PAPER[i], PAPER_LOW[i], t)) for i in range(3)))
    return img


def opacity(img, amount):
    if amount >= 1:
        return img
    result = img.copy()
    result.putalpha(img.getchannel("A").point(lambda a: round(a * clamp(amount))))
    return result


def phone_layers():
    """The phone's shadow and its ink body with a rounded, transparent screen, both sized to
    the body plus a margin so they can move together."""
    margin = 60
    size = (BODY[2] - BODY[0] + 2 * margin, BODY[3] - BODY[1] + 2 * margin)
    shadow = Image.new("RGBA", size, (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((margin + 8, margin + 22, size[0] - margin + 8, size[1] - margin + 22), 70, fill=(0, 0, 0, 80))
    shadow = shadow.filter(ImageFilter.GaussianBlur(26))
    body = Image.new("RGBA", size, (0, 0, 0, 0))
    ImageDraw.Draw(body).rounded_rectangle((margin, margin, size[0] - margin, size[1] - margin), 64, fill=INK + (255,))
    hole = Image.new("L", size, 0)
    ImageDraw.Draw(hole).rounded_rectangle((margin + BEZEL, margin + BEZEL, size[0] - margin - BEZEL, size[1] - margin - BEZEL), 50, fill=255)
    a = body.getchannel("A")
    a.paste(0, mask=hole)
    body.putalpha(a)
    return shadow, body, margin


class Caption:
    """A complete caption/code composition, moved only as part of its whole scene."""

    def __init__(self, step):
        c = CAPTIONS[step]
        self.pieces = []
        y = CAPTION_TOP
        self.pieces.append((text_image([f"{step} / {len(STEPS)}  ·  {STEPS[step - 1]}"], font(26, "bold"), ACCENT, 34), y))
        y += 46
        title = wrap(c["title"], font(62, "bold"), PANEL_W)
        self.pieces.append((text_image(title, font(62, "bold"), INK, 74), y))
        y += 74 * len(title) + 12
        body = wrap(c["body"], font(33), PANEL_W - 40)
        self.pieces.append((text_image(body, font(33), MUTED, 45), y))
        y += 45 * len(body) + 22
        if c["chips"]:
            chips = [chip_image(label) for label in c["chips"]]
            row = Image.new("RGBA", (sum(ch.width for ch in chips) + 16 * (len(chips) - 1), 50), (0, 0, 0, 0))
            x = 0
            for ch in chips:
                row.paste(ch, (x, 0), ch)
                x += ch.width + 16
            self.pieces.append((row, y))
            y += 50 + 30
        if c["code"]:
            self.pieces.append((code_image(c["code"], PANEL_W), y))

    def draw(self, canvas):
        """Keep the entire caption and code visible throughout the scene."""
        for img, y in self.pieces:
            canvas.alpha_composite(img, (PANEL_X, y))


def tracker_layer():
    """The six-step tracker, included in each complete scene."""
    img = Image.new("RGBA", (PANEL_W + 40, 60), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    f = font(22, "medium")
    x = 0
    centres = []
    for name in STEPS:
        d.ellipse((x, 18, x + 18, 36), fill=FAINT + (255,))
        centres.append(x + 9)
        d.text((x + 28, 15), name, font=f, fill=MUTED)
        x += 28 + d.textlength(name, font=f) + 36
    return img, centres


# ---- the footage -----------------------------------------------------------------------

def constant_rate(raw, out):
    """Fill screenrecord's variable-rate gaps without changing the recorded timing."""
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-i", str(raw), "-vf", f"fps=60,scale={DEC_W}:{DEC_H}:flags=lanczos",
                    "-c:v", "libx264", "-preset", "fast", "-crf", "10", "-pix_fmt", "yuv420p", str(out)], check=True)


def scene_frames(cfr, scene):
    """Yields the scene's phone frames at the output rate, retimed by its speed."""
    n = int(round(scene["seconds"] * FPS))
    span = scene["seconds"] * scene["speed"]
    proc = subprocess.Popen(
        ["ffmpeg", "-v", "error", "-ss", f"{scene['from']:.3f}", "-t", f"{span + 0.5:.3f}", "-i", str(cfr),
         "-vf", f"setpts=(PTS-STARTPTS)/{scene['speed']},fps={FPS}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
        stdout=subprocess.PIPE)
    size = DEC_W * DEC_H * 3
    try:
        for _ in range(n):
            buf = proc.stdout.read(size)
            if len(buf) != size:
                raise RuntimeError(f"Incomplete phone footage for scene at {scene['from']} s")
            yield Image.frombytes("RGB", (DEC_W, DEC_H), buf)
    finally:
        if proc.poll() is None:
            proc.kill()
        proc.stdout.close()
        proc.wait()


# ---- cards -------------------------------------------------------------------------------

def centred(canvas, text, y, size, colour=INK, weight="regular"):
    d = ImageDraw.Draw(canvas)
    f = font(size, weight)
    x = (W - d.textlength(text, font=f)) / 2
    d.text((x, y), text, font=f, fill=colour)


def opening_card(bg):
    """Restore the original product-led title and subtitle."""
    canvas = bg.copy().convert("RGBA")
    mark = Image.open(MARK).convert("RGBA").resize((150, 150), Image.LANCZOS)
    canvas.alpha_composite(mark, ((W - 150) // 2, 220))
    centred(canvas, "ExecuServe client for Android", 420, 76, weight="bold")
    centred(canvas, "Your app uses the model ExecuServe serves on the same phone.", 530, 38, MUTED)
    centred(canvas, FOOTER_TEXT, 640, 26, MUTED)
    return canvas


def results_card(bg):
    """Restore the original plain table; keep the short follow-up out of 256-token rows."""
    canvas = bg.copy().convert("RGBA")
    d = ImageDraw.Draw(canvas)
    mark = Image.open(MARK).convert("RGBA").resize((72, 72), Image.LANCZOS)
    canvas.alpha_composite(mark, (160, 110))
    d.text((252, 118), "What an app gets", font=font(64, "bold"), fill=INK)
    d.text((160, 220), "Measured through the client: streamed, greedy, 256-token replies.", font=font(30), fill=MUTED)
    d.text((160, 262), "Cooled phone · medians of 5 runs · separate latency study", font=font(30), fill=MUTED)
    cols = [160, 760, 1060, 1340]
    for x, label in zip(cols, ["Prompt", "First token", "Decode", "256-token reply"]):
        d.text((x, 350), label, font=font(30, "bold"), fill=INK)
    d.line((160, 404, 1760, 404), fill=FAINT, width=2)
    for y, row in zip([428, 490, 552], END_ROWS):
        for i, (x, cell) in enumerate(zip(cols, row)):
            d.text((x, y), cell, font=font(34, "bold" if i == 1 else "regular"), fill=INK)
    d.text((160, 670), "Cached follow-up: 86 ms to first token · 1,375 tokens reused.", font=font(32), fill=INK)
    d.text((160, 730), "Measured app-side overhead: 3–5 ms (medians).", font=font(34, "medium"), fill=ACCENT)
    d.text((160, 910), "Qwen3 0.6B · 4-bit weights · fp32 KV cache · Snapdragon 8 Elite CPU", font=font(26), fill=MUTED)
    d.text((160, 950), "Method and raw data: docs/results/2026-11-27-sm8750-latency.md", font=font(26), fill=MUTED)
    d.text((160, 990), "ExecuServe client for Android · Apache-2.0 · Experimental Machines", font=font(26, "medium"), fill=INK)
    return canvas


def closing_card(bg):
    canvas = bg.copy().convert("RGBA")
    mark = Image.open(MARK).convert("RGBA").resize((130, 130), Image.LANCZOS)
    canvas.alpha_composite(mark, ((W - 130) // 2, 245))
    centred(canvas, "ExecuServe client for Android", 465, 70, weight="bold")
    centred(canvas, "On-device AI, from your app.", 580, 38, MUTED)
    ImageDraw.Draw(canvas).rounded_rectangle((800, 695, 1120, 701), 3, fill=ACCENT)
    centred(canvas, "Experimental Machines · Apache-2.0", 790, 27, MUTED)
    return canvas


def build_timeline(edit):
    """Use a longer title morph and short, local dissolves between demo steps."""
    cards = [dict(kind="intro", frames=round(edit["intro_seconds"] * FPS))]
    for scene in edit["scenes"]:
        if scene.get("speed", 1) != 1 or scene.get("hold_seconds", 0):
            raise ValueError("Showcase footage must play once at 1× with no added holds")
        cards.append(dict(kind="scene", frames=round(scene["seconds"] * FPS), scene=scene))
    cards.extend([dict(kind="results", frames=round(edit["results_seconds"] * FPS)),
                  dict(kind="closing", frames=round(edit["end_seconds"] * FPS))])
    clock = 0
    for i, card in enumerate(cards):
        if i:
            previous = cards[i - 1]
            key = ("intro_transition_seconds" if previous["kind"] == "intro" else
                   "step_transition_seconds" if previous["kind"] == card["kind"] == "scene" else
                   "transition_seconds")
            overlap = round(edit[key] * FPS)
            clock = previous["end"] - overlap
        else:
            overlap = 0
        card.update(start=clock, end=clock + card["frames"], index=i, transition=overlap)
        if i and overlap >= min(card["frames"], cards[i - 1]["frames"]) / 2:
            raise ValueError("Cards need a readable interval between transitions")
    return cards


def push(outgoing, incoming, progress):
    """Translate two intact scenes; no opacity changes or individual element motion."""
    offset = round(W * ease_in_out(progress))
    canvas = Image.new("RGB", (W, H))
    canvas.paste(outgoing, (-offset, 0))
    canvas.paste(incoming, (W - offset, 0))
    return canvas


# ---- the film ----------------------------------------------------------------------------

def render(take, edit, out_dir):
    out_dir.mkdir(parents=True, exist_ok=True)
    cfr = take / "phone-60fps-720.mp4"
    if not cfr.exists() or cfr.stat().st_mtime < (take / "raw.mp4").stat().st_mtime:
        constant_rate(take / "raw.mp4", cfr)

    bg = background()
    stills = {"intro": opening_card(bg), "results": results_card(bg), "closing": closing_card(bg)}
    shadow, body, margin = phone_layers()
    screen_mask = rounded_mask((SCREEN_W, SCREEN_H), 50)
    track_img, track_centres = tracker_layer()
    mark = Image.open(MARK).convert("RGBA").resize((44, 44), Image.LANCZOS)
    footer_text = FOOTER_TEXT
    footer = text_image([footer_text], font(22), MUTED, 30)
    # Bake the entire caption and code into one overlay per scene.
    overlays = {}
    for step in CAPTIONS:
        overlay = Image.new("RGBA", (W, H))
        overlay.alpha_composite(mark, (PANEL_X, HEADER_Y - 4))
        ImageDraw.Draw(overlay).text((PANEL_X + 58, HEADER_Y + 2), "ExecuServe client for Android", font=font(28, "bold"), fill=INK)
        Caption(step).draw(overlay)
        tracker = track_img.copy()
        td = ImageDraw.Draw(tracker)
        for i, cx in enumerate(track_centres):
            if i < step - 1:
                td.ellipse((cx - 9, 18, cx + 9, 36), fill=INK)
        cx = track_centres[step - 1]
        td.ellipse((cx - 12, 15, cx + 12, 39), fill=ACCENT)
        overlay.alpha_composite(tracker, (PANEL_X, H - 150))
        overlay.alpha_composite(footer, (PANEL_X, H - 62))
        overlays[step] = overlay

    def draw_tracker(canvas, position):
        # Replace just the tracker region; the stage never translates between steps.
        canvas.paste(bg.crop((PANEL_X, H - 150, PANEL_X + PANEL_W, H - 90)), (PANEL_X, H - 150))
        layer = track_img.copy()
        d = ImageDraw.Draw(layer)
        lower = min(int(position), len(track_centres) - 1)
        cx = lerp(track_centres[lower], track_centres[min(lower + 1, len(track_centres) - 1)], position - lower)
        for i, x in enumerate(track_centres):
            if i < position:
                d.ellipse((x - 9, 18, x + 9, 36), fill=INK)
        d.ellipse((cx - 12, 15, cx + 12, 39), fill=ACCENT)
        canvas.paste(layer, (PANEL_X, H - 150), layer)

    def intro_morph(phone_frame, progress):
        # Shared title and mark become the existing header; no replacement title pops in.
        p = ease_in_out(progress)
        canvas = bg.copy().convert("RGBA")
        dy = round((1 - ease_out((progress - 0.35) / 0.65)) * (H + 40))
        canvas.alpha_composite(shadow, (BODY[0] - margin, BODY[1] - margin + dy))
        canvas.paste(phone_frame.resize((SCREEN_W, SCREEN_H), Image.LANCZOS),
                     (SCREEN[0], SCREEN[1] + dy), screen_mask)
        canvas.alpha_composite(body, (BODY[0] - margin, BODY[1] - margin + dy))
        title = "ExecuServe client for Android"
        f = font(lerp(76, 28, p), "bold")
        d = ImageDraw.Draw(canvas)
        tw = d.textlength(title, font=f)
        x, y = lerp((W - tw) / 2, PANEL_X + 58, p), lerp(420, HEADER_Y + 2, p)
        d.text((x, y), title, font=f, fill=INK)
        mark_p = ease_out(progress / 0.65)
        size = round(lerp(150, 44, mark_p))
        moving_mark = Image.open(MARK).convert("RGBA").resize((size, size), Image.LANCZOS)
        canvas.alpha_composite(moving_mark, (round(lerp((W - 150) / 2, PANEL_X, mark_p)), round(lerp(220, HEADER_Y - 4, p))))
        # Supporting copy leaves as a unit before the first caption occupies that space.
        sub = text_image(["Your app uses the model ExecuServe serves on the same phone."], font(38), MUTED, 48)
        sub_p = ease_in_out(progress / 0.5)
        if sub_p < 1:
            canvas.alpha_composite(opacity(sub, 1 - sub_p), (round((W - sub.width + 4) / 2), round(530 - sub_p * 24)))
        # The intro facts move into the existing footer, too.
        fact = text_image([footer_text], font(lerp(26, 22, p)), MUTED, 34)
        canvas.alpha_composite(fact, (round(lerp((W - fact.width + 4) / 2, PANEL_X, ease_out(progress / 0.55))), round(lerp(640, H - 62, p))))
        appear = ease_out((progress - 0.65) / 0.35)
        if appear > 0:
            group = Image.new("RGBA", (W, H))
            Caption(1).draw(group)
            group.alpha_composite(track_img, (PANEL_X, H - 150))
            cx = track_centres[0]
            ImageDraw.Draw(group).ellipse((PANEL_X + cx - 12, H - 135, PANEL_X + cx + 12, H - 111), fill=ACCENT)
            canvas.alpha_composite(opacity(group, appear), (0, round((1 - appear) * 16)))
        return canvas.convert("RGB")

    cards = build_timeline(edit)
    decoders = {c["index"]: scene_frames(cfr, c["scene"]) for c in cards if c["kind"] == "scene"}
    total_frames = cards[-1]["end"]
    video = out_dir / "execuserve-client-showcase.mp4"
    enc = subprocess.Popen(["ffmpeg", "-y", "-v", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS),
                            "-i", "-", "-c:v", "libx264", "-preset", "slow", "-crf", "18", "-pix_fmt", "yuv420p",
                            "-movflags", "+faststart", str(video)], stdin=subprocess.PIPE)
    poster_saved = False
    try:
        for n in range(total_frames):
            active = [c for c in cards if c["start"] <= n < c["end"]]
            pictures = []
            phone_frames = {}
            for card in active:
                if card["kind"] != "scene":
                    pictures.append(stills[card["kind"]])
                    continue
                frame = next(decoders[card["index"]])
                phone_frames[card["index"]] = frame
                canvas = bg.copy().convert("RGBA")
                canvas.alpha_composite(shadow, (BODY[0] - margin, BODY[1] - margin))
                canvas.paste(frame.resize((SCREEN_W, SCREEN_H), Image.LANCZOS), (SCREEN[0], SCREEN[1]), screen_mask)
                canvas.alpha_composite(body, (BODY[0] - margin, BODY[1] - margin))
                canvas.alpha_composite(overlays[card["scene"]["step"]])
                pictures.append(canvas)
                if card["scene"]["step"] == 5 and not poster_saved and n - card["start"] >= round(3.0 * FPS):
                    canvas.convert("RGB").save(out_dir / "execuserve-client-showcase-poster.png", optimize=True)
                    poster_saved = True
                if n == card["end"] - 1:
                    decoders[card["index"]].close()
            if len(pictures) == 2:
                outgoing, incoming = active
                q = (n - incoming["start"]) / incoming["transition"]
                if outgoing["kind"] == "intro":
                    canvas = intro_morph(phone_frames[incoming["index"]], q)
                elif outgoing["kind"] == incoming["kind"] == "scene":
                    p = ease_in_out(q)
                    canvas = Image.blend(pictures[0].convert("RGB"), pictures[1].convert("RGB"), p)
                    position = lerp(outgoing["scene"]["step"] - 1, incoming["scene"]["step"] - 1, p)
                    draw_tracker(canvas, position)
                else:
                    canvas = push(pictures[0], pictures[1], q)
            else:
                canvas = pictures[0].convert("RGB")
            enc.stdin.write(canvas.tobytes())
    finally:
        for decoder in decoders.values():
            decoder.close()
        try:
            enc.stdin.close()
        finally:
            result = enc.wait()
    if result:
        raise RuntimeError(f"ffmpeg encoder failed with exit code {result}")

    story = next(c for c in cards if c["kind"] == "scene" and c["scene"]["step"] == 5)
    preview_start = (story["start"] + story["transition"]) / FPS
    next_card = cards[story["index"] + 1]
    preview_seconds = (story["frames"] - story["transition"] - next_card["transition"]) / FPS
    gif = out_dir / "execuserve-client-showcase-preview.gif"
    graph = "fps=12,scale=960:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=160[p];[b][p]paletteuse=dither=bayer:bayer_scale=4"
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-ss", f"{preview_start:.3f}", "-t", f"{preview_seconds:.3f}", "-i", str(video), "-filter_complex", graph, str(gif)], check=True)
    print(f"{video}  {total_frames / FPS:.1f} s")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("take")
    p.add_argument("--edit", default=str(ROOT / "scripts/showcase/edit.json"))
    p.add_argument("--out", default=str(ROOT / "docs/media"))
    a = p.parse_args()
    render(Path(a.take), json.loads(Path(a.edit).read_text()), Path(a.out))


if __name__ == "__main__":
    main()
