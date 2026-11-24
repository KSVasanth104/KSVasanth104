#!/usr/bin/env python3
"""Build the Special 01 Short from still images + voice files.

Inputs (relative to this folder):
  images/shot01.png … shot10.png   (9:16 stills)
  voice/sp01_shotXX_<who>.mp3      (ElevenLabs lines)
Output:
  sp01_whose_hill_is_this.mp4      (1080x1920, 30 fps, ~60 s)

Each still gets a slow camera move (zoompan), shots are joined with cross-fades,
a tanpura drone + temple bells + simple sound effects are synthesised with numpy,
Murugan's lines get reverb, and Tamil + English captions are burned in.
Needs: ffmpeg with libass, numpy, the Noto Sans Tamil font.
"""
import os, subprocess, wave
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
os.chdir(HERE)
BUILD = os.path.join(HERE, "build")
os.makedirs(BUILD, exist_ok=True)
FPS, W, H, SR, X = 30, 1080, 1920, 44100, 0.5  # X = cross-fade length (s)

# ---------------------------------------------------------------- timeline
# (length s, zoom start, zoom end, pan-x start, pan-x end, pan-y start, pan-y end, transition INTO next shot)
SHOTS = [
    (9.8, 1.25, 1.25, .5, .5, 0.0, 1.0, "fade"),       # 1 hook: god's-eye tilt down
    (5.4, 1.00, 1.12, .5, .5, .5, .4, "fade"),         # 2 Raghu & Paati
    (2.8, 1.05, 1.15, .5, .5, .4, .3, "fade"),         # 3 Imran's stall
    (4.4, 1.00, 1.15, .5, .5, .5, .35, "fade"),        # 4 barricades
    (4.6, 1.15, 1.05, .3, .5, .6, .6, "fadeblack"),    # 5 lamp breaks
    (5.3, 1.00, 1.18, .5, .5, .3, .25, "fadewhite"),   # 6 breaking point
    (8.8, 1.20, 1.00, .5, .5, .4, .5, "fade"),         # 7 Murugan appears
    (9.8, 1.00, 1.12, .6, .6, .5, .5, "fade"),         # 8 guidance
    (5.2, 1.18, 1.00, .5, .5, .7, .5, "fade"),         # 9 Raghu acts
    (9.5, 1.30, 1.30, .5, .5, 0.0, 1.0, None),         # 10 moral + feather
]
START = []
t = 0.0
for s in SHOTS:
    START.append(t)
    t += s[0] - X
TOTAL = START[-1] + SHOTS[-1][0]

# (shot index 1-based, file, offset in shot, is_murugan, Tamil caption, English caption)
LINES = [
    (1, "sp01_shot01_murugan.mp3", 0.3, True,
     "ஒவ்வொரு வருஷமும் ஒரு தீபம் ஏத்த என் மலையில ஏறுறாங்க.\\Nஇந்த வருஷம்… எங்கே ஏத்தணும்னு சண்டை போடுறாங்க.",
     "Every year, they climb my hill to light one lamp.\\NThis year… they are fighting over where."),
    (2, "sp01_shot02_paati.mp3", 0.4, False,
     "ரகு, இதே மலையில தான் முருகன்\\Nதெய்வானையைக் கல்யாணம் பண்ணிக்கிட்டார்.",
     "Raghu, Murugan married Deivanai on this very hill."),
    (4, "sp01_shot04_raghu.mp3", 0.6, False,
     "பாட்டி, எல்லாரும் ஏன் கத்துறாங்க?", "Paati, why is everyone shouting?"),
    (5, "sp01_shot05_stranger.mp3", 0.3, False,
     "அந்தக் கடைக்குப் போகாதே. இனிமே வேண்டாம்.", "Don't go to that stall. Not anymore."),
    (6, "sp01_shot06_raghu.mp3", 0.6, False,
     "முருகா… இந்த மலை யாருடையது?", "Muruga… whose hill is this?"),
    (7, "sp01_shot07_murugan.mp3", 0.9, True,
     "ரகு. எல்லா சண்டைக்கும் முன்னாடியே இந்த மலை நின்னுச்சு.\\Nஎல்லா சண்டைக்கும் அப்புறமும் நிக்கும்.",
     "Raghu. This hill stood before every argument,\\Nand it will stand after."),
    (8, "sp01_shot08_murugan.mp3", 0.3, True,
     "தீபம் இருளைப் போக்கத்தான், பரப்ப இல்லை.\\Nகல்லை நீதிமன்றம் முடிவு பண்ணட்டும்.\\Nஒளியை உன் மனசு முடிவு பண்ணட்டும்.",
     "A deepam is lit to remove darkness, not to spread it.\\NLet the courts decide the stone. Let your heart decide the light."),
    (9, "sp01_shot09_raghu.mp3", 0.4, False,
     "இம்ரான்! என்கூட சேர்ந்து ஏத்துறியா?", "Imran! Light it with me?"),
    (9, "sp01_shot09_imran.mp3", 3.4, False, "சேர்ந்தே!", "Together!"),
    (10, "sp01_shot10_narrator.mp3", 0.3, False,
     "முதல்ல உன் மனசுக்குள்ள தீபம் ஏத்து.\\Nஅப்புறம் எந்த மலையும் இருட்டா இருக்காது.",
     "Light the lamp in your heart first,\\Nand no hill will ever stay dark."),
]


def run(cmd):
    subprocess.run(cmd, check=True)


def decode(path):
    """Decode any audio file to mono float32 at SR."""
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-f", "f32le", "-ac", "1",
                          "-ar", str(SR), "-"], check=True, capture_output=True).stdout
    return np.frombuffer(raw, dtype=np.float32).copy()


# ---------------------------------------------------------------- video
def render_shot(i, s):
    L, z0, z1, px0, px1, py0, py1, _ = s
    n = int(round(L * FPS))
    out = os.path.join(BUILD, f"v{i:02d}_{n}.mp4")
    if os.path.exists(out):
        return out
    p = f"(on/{n - 1})"
    ease = f"(0.5-0.5*cos(PI*{p}))"  # smooth ease-in-out
    z = f"{z0}+({z1}-{z0})*{ease}"
    x = f"(iw-iw/zoom)*({px0}+({px1}-{px0})*{ease})"
    y = f"(ih-ih/zoom)*({py0}+({py1}-{py0})*{ease})"
    grade = {4: "eq=saturation=0.85:gamma_b=1.05", 5: "eq=saturation=0.85:gamma_b=1.05",
             6: "eq=saturation=0.75:gamma_b=1.08"}.get(i, "eq=saturation=1.05")
    vf = (f"scale=2160:3860:flags=lanczos,crop=2160:3840,"
          f"zoompan=z='{z}':x='{x}':y='{y}':d={n}:s={W}x{H}:fps={FPS},"
          f"{grade},vignette=angle=PI/6,format=yuv420p")
    run(["ffmpeg", "-v", "error", "-y", "-i", f"images/shot{i:02d}.png", "-vf", vf,
         "-frames:v", str(n), "-c:v", "libx264", "-preset", "medium", "-crf", "17", out])
    return out


def join_shots(clips):
    inputs, fc, last = [], [], "[0:v]"
    for c in clips:
        inputs += ["-i", c]
    for k in range(1, len(clips)):
        trans = SHOTS[k - 1][7]
        off = START[k]
        lab = f"[x{k}]"
        fc.append(f"{last}[{k}:v]xfade=transition={trans}:duration={X}:offset={off:.3f}{lab}")
        last = lab
    fc.append(f"{last}fade=t=out:st={TOTAL - 0.6:.3f}:d=0.6[v]")
    out = os.path.join(BUILD, "video_raw.mp4")
    run(["ffmpeg", "-v", "error", "-y", *inputs, "-filter_complex", ";".join(fc), "-map", "[v]",
         "-c:v", "libx264", "-preset", "medium", "-crf", "17", "-pix_fmt", "yuv420p", out])
    return out


# ---------------------------------------------------------------- audio
rng = np.random.default_rng(7)
N = int(TOTAL * SR) + SR
tt = np.arange(N) / SR


def env_lin(points):
    """Piecewise-linear envelope from [(time, value), ...]."""
    ts, vs = zip(*points)
    return np.interp(tt, ts, vs)


def add(buf, sig, at):
    i = int(at * SR)
    j = min(len(buf), i + len(sig))
    if j > i:
        buf[i:j] += sig[: j - i]


def fft_lowpass(sig, cutoff, highpass=0.0):
    spec = np.fft.rfft(sig)
    f = np.fft.rfftfreq(len(sig), 1 / SR)
    mask = 1 / (1 + (f / cutoff) ** 4)
    if highpass:
        mask *= 1 - 1 / (1 + (f / highpass) ** 4)
    return np.fft.irfft(spec * mask, len(sig)).astype(np.float32)


def pluck(freq, dur=3.2):
    n = int(dur * SR)
    t = np.arange(n) / SR
    sig = np.zeros(n)
    for h in range(1, 16):  # bright, buzzy (jawari-like) harmonic stack
        amp = (1 / h) * (1.0 if h < 6 else 0.6)
        sig += amp * np.sin(2 * np.pi * freq * h * (1 + 0.0004 * h) * t + rng.uniform(0, 6.28))
    sig *= np.exp(-t / 1.4) * np.minimum(1, t / 0.01)
    return sig / 4


def bell(freq=620, dur=4.0, gain=1.0):
    n = int(dur * SR)
    t = np.arange(n) / SR
    sig = np.zeros(n)
    for ratio, amp, dec in [(1, 1, 2.2), (2.0, .6, 1.6), (2.76, .45, 1.2), (5.4, .3, .7), (8.93, .18, .4)]:
        sig += amp * np.sin(2 * np.pi * freq * ratio * t) * np.exp(-t / dec)
    return gain * sig * np.minimum(1, t / 0.002) / 2.5


def noise(dur):
    return rng.standard_normal(int(dur * SR)).astype(np.float32)


def build_audio():
    music = np.zeros(N, dtype=np.float32)
    sfx = np.zeros(N, dtype=np.float32)
    voice = np.zeros(N, dtype=np.float32)
    duck = np.ones(N, dtype=np.float32)

    sa = 138.59  # C#3
    # tanpura cycle: Pa, Sa', Sa', Sa every 3.2 s
    cyc = [sa * 1.5, sa * 2, sa * 2, sa]
    tpos, k = 0.0, 0
    while tpos < TOTAL:
        add(music, pluck(cyc[k % 4]), tpos)
        tpos += 0.8
        k += 1
    # warm pad (Sa + Pa) that swells when Murugan appears
    pad = (np.sin(2 * np.pi * sa * tt) + 0.6 * np.sin(2 * np.pi * sa * 1.5 * tt)
           + 0.4 * np.sin(2 * np.pi * sa * 2 * tt)) * (1 + 0.15 * np.sin(2 * np.pi * 0.25 * tt))
    s4, s7, s10 = START[3], START[6], START[9]
    music *= env_lin([(0, 0), (1.5, .55), (s4, .55), (s4 + 1, .25), (s7, .2), (s7 + 2, .55), (TOTAL - 1.5, .5), (TOTAL, 0)])
    music += 0.10 * pad * env_lin([(0, 0), (s7 - .2, 0), (s7 + 2.5, 1), (TOTAL - 1.5, .8), (TOTAL, 0)])

    # crowd murmur + heartbeat in the tense section
    crowd = fft_lowpass(noise(TOTAL + 1), 1800, highpass=250)[:N]
    crowd *= (1 + 0.5 * np.sin(2 * np.pi * 0.7 * tt) * np.sin(2 * np.pi * 0.23 * tt))
    sfx += 0.05 * crowd * env_lin([(0, 0), (s4 - .5, 0), (s4 + .5, 1), (START[5], .5), (START[5] + 1, 0), (TOTAL, 0)])
    thump_t = np.arange(int(.25 * SR)) / SR
    thump = np.sin(2 * np.pi * 55 * thump_t) * np.exp(-thump_t / .07)
    tb = START[4]
    while tb < START[6] - .3:
        add(sfx, 0.35 * thump, tb)
        add(sfx, 0.22 * thump, tb + .22)
        tb += 1.0
    # clay crack
    crack = fft_lowpass(noise(.18), 5000, highpass=900) * np.exp(-np.arange(int(.18 * SR)) / SR / .03)
    add(sfx, 0.9 * crack / np.abs(crack).max(), START[4] + 3.9)
    # wind at the hook and at Murugan's arrival
    wind = fft_lowpass(noise(TOTAL + 1), 500, highpass=80)[:N]
    wind *= (0.6 + 0.4 * np.sin(2 * np.pi * 0.17 * tt))
    sfx += 0.10 * wind * env_lin([(0, .6), (START[1], 0), (s7 - .3, 0), (s7, 1.2), (s7 + 3, 0), (TOTAL, 0)])
    # temple bells
    add(sfx, bell(640, gain=.35), START[1] + .1)
    add(sfx, bell(700, gain=.55), s7 - .1)
    add(sfx, bell(830, gain=.4), s7 + .5)
    add(sfx, bell(640, gain=.35), s7 + 1.1)
    add(sfx, bell(620, gain=.4), s10 + .2)
    add(sfx, bell(620, 5.0, gain=.3), TOTAL - 4.5)
    # match strike + flame in shot 9
    strike = fft_lowpass(noise(.5), 6000, highpass=1500) * np.exp(-np.arange(int(.5 * SR)) / SR / .12)
    add(sfx, 0.18 * strike, START[8] + 2.6)

    # voices
    ir_n = int(1.6 * SR)
    ir = rng.standard_normal(ir_n) * np.exp(-np.arange(ir_n) / SR / .35)
    ir[0] = 0
    ir = ir / np.sqrt((ir ** 2).sum()) * .35
    for shot, fn, off, divine, *_ in LINES:
        v = decode(os.path.join("voice", fn))
        if divine:
            wet = np.fft.irfft(np.fft.rfft(v, len(v) + ir_n) * np.fft.rfft(ir, len(v) + ir_n), len(v) + ir_n)
            v = np.concatenate([v, np.zeros(ir_n)]) + wet
        at = START[shot - 1] + off
        add(voice, v.astype(np.float32), at)
        # duck music & sfx under each line
        a, b = at - .25, at + len(v) / SR
        duck = np.minimum(duck, env_lin([(0, 1), (max(a, 0), 1), (a + .25, .45), (b, .45), (b + .4, 1), (TOTAL + 1, 1)]).astype(np.float32))

    mix = voice * 1.0 + (music * 0.5 + sfx) * duck
    mix = mix[: int(TOTAL * SR)]
    mix = mix / max(1e-6, np.abs(mix).max()) * 0.89
    stereo = np.stack([mix, mix], 1)
    out = os.path.join(BUILD, "mix.wav")
    with wave.open(out, "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes((stereo * 32767).astype(np.int16).tobytes())
    return out


# ---------------------------------------------------------------- captions
def ts(sec):
    sec = max(0, sec)
    h, m, s = int(sec // 3600), int(sec % 3600 // 60), sec % 60
    return f"{h}:{m:02d}:{s:05.2f}"


def build_ass():
    hdr = f"""[Script Info]
ScriptType: v4.00+
PlayResX: {W}
PlayResY: {H}
WrapStyle: 0

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: TA,Noto Sans Tamil,50,&H00FFFFFF,&H00FFFFFF,&H00000000,&H80000000,1,0,0,0,100,100,0,0,1,4,2,2,60,60,470,1
Style: TAGold,Noto Sans Tamil,50,&H0060D8FF,&H0060D8FF,&H00102040,&H80000000,1,0,0,0,100,100,0,0,1,4,2,2,60,60,470,1
Style: EN,Noto Sans,40,&H00F0F0F0,&H00FFFFFF,&H00000000,&H80000000,1,0,0,0,100,100,0,0,1,3,1,8,60,60,1470,1
Style: Label,Noto Sans Tamil,40,&H00FFFFFF,&H00FFFFFF,&H00000000,&H64000000,1,0,0,0,100,100,0,0,3,10,0,8,60,60,150,1
Style: Card,Noto Sans Tamil,54,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,1,0,0,0,100,100,0,0,1,4,3,5,80,80,0,1
Style: CardEN,Noto Sans,40,&H0060D8FF,&H00FFFFFF,&H00000000,&H00000000,0,1,0,0,100,100,0,0,1,3,2,5,80,80,0,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""
    ev = []
    for shot, fn, off, divine, ta, en in LINES:
        d = float(subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0",
                                  os.path.join("voice", fn)], capture_output=True, text=True).stdout)
        a = START[shot - 1] + off
        b = a + d + 0.25
        fade = r"{\fad(150,150)}"
        ev.append(f"Dialogue: 1,{ts(a)},{ts(b)},{'TAGold' if divine else 'TA'},,0,0,0,,{fade}{ta}")
        ev.append(f"Dialogue: 1,{ts(a)},{ts(b)},EN,,0,0,0,,{fade}{en}")
    ev.append(r"Dialogue: 2,0:00:00.20,0:00:03.80,Label,,0,0,0,,{\fad(300,400)}திருப்பரங்குன்றம் · கார்த்திகை தீபம்")
    end_a = TOTAL - 2.2
    ev.append(f"Dialogue: 3,{ts(end_a)},{ts(TOTAL)},Card,,0,0,0,,{{\\fad(400,0)\\pos(540,820)}}கடவுள் உன்னோடு நடக்கிறார்…\\Nநடப்பது நீதான்.")
    ev.append(f"Dialogue: 3,{ts(end_a)},{ts(TOTAL)},CardEN,,0,0,0,,{{\\fad(400,0)\\pos(540,1000)}}God walks beside you, but you must walk.")
    out = os.path.join(BUILD, "captions.ass")
    with open(out, "w", encoding="utf-8") as f:
        f.write(hdr + "\n".join(ev) + "\n")
    return out


def main():
    clips = [render_shot(i + 1, s) for i, s in enumerate(SHOTS)]
    raw = join_shots(clips)
    mix = build_audio()
    ass = build_ass()
    final = os.path.join(HERE, "sp01_whose_hill_is_this.mp4")
    run(["ffmpeg", "-v", "error", "-y", "-i", raw, "-i", mix,
         "-vf", f"ass={ass}:fontsdir=/usr/share/fonts/truetype/noto",
         "-c:v", "libx264", "-preset", "slow", "-crf", "19", "-pix_fmt", "yuv420p",
         "-af", "loudnorm=I=-14:TP=-1.5:LRA=11", "-ar", "44100",
         "-c:a", "aac", "-b:a", "192k", "-shortest", "-movflags", "+faststart", final])
    print(f"done: {final}  ({TOTAL:.1f} s)")


if __name__ == "__main__":
    main()
