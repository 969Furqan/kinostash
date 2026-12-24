#!/usr/bin/env python3
"""A film with the kind of subtitles anime comes with: a font of its own, signs in their places, drawings, karaoke, things that move.

styled.py make <out.mkv>                     makes it (40 seconds)
styled.py draw <film.mkv> <ms> <out.png>     the picture it should have there, drawn by libass on this machine
styled.py compare <right.png> <seen.png> [x y w h]   how much they're alike (the film is in that part of the second one)
styled.py moving <out.mkv>                   a film with a block that moves, and a subtitle that moves the same below it, frame by frame
styled.py number|behind <seen.png> [x y w h]         which of the film's pictures is on; how many of them that subtitle is behind
"""
import os, random, subprocess, sys

W, H = 1280, 720
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf"
BACK = "0x203040"


def clock(s): return f"{int(s // 3600)}:{int(s % 3600 // 60):02d}:{s % 60:05.2f}"


def text():
    out = f"""[Script Info]
ScriptType: v4.00+
PlayResX: {W}
PlayResY: {H}
YCbCr Matrix: TV.709
ScaledBorderAndShadow: yes
WrapStyle: 0

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Main,DejaVu Serif,52,&H00FFFFFF,&H000000FF,&H00101010,&H80000000,-1,0,0,0,100,100,0,0,1,3,1.5,2,60,60,44,1
Style: Sign,DejaVu Serif,64,&H0000A5FF,&H000000FF,&H00FFFFFF,&H00000000,-1,0,0,0,100,100,0,0,1,4,0,5,0,0,0,1
Style: Song,DejaVu Serif,46,&H0000FFFF,&H00FF8040,&H00402000,&H00000000,-1,0,0,0,100,100,2,0,1,2,0,8,60,60,30,1
Style: Other,A font nobody has,48,&H0080FF80,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,60,60,120,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""
    def line(a, b, style, words, layer=0): return f"Dialogue: {layer},{clock(a)},{clock(b)},{style},,0,0,0,,{words}\n"
    out += line(0, 9, "Main", "A line in the film's own font,\\Nand {\\i1}one{\\i0} {\\c&H50C0FF&}more{\\c} below it")
    out += line(1, 9, "Sign", "{\\pos(300,230)\\frz18\\blur1}CLOSED")
    out += line(1, 9, "Sign", "{\\pos(860,140)\\an7\\p1\\bord0\\1c&HD07020&}m 0 0 l 260 0 260 130 0 130")
    out += line(1, 9, "Sign", "{\\pos(990,205)\\fs40\\bord0\\1c&HFFFFFF&}Station", 1)
    out += line(10, 19, "Song", "{\\k100}Ka{\\k100}ra{\\k100}o{\\k100}ke {\\k200}goes {\\k200}along")
    out += line(10, 19, "Main", "{\\move(200,560,1080,400)\\t(\\frz360)}moves")
    out += line(20, 29, "Other", "Its font isn't there: shown all the same. Größe, žluťoučký, Привет, 日本語")
    out += line(20, 29, "Main", "{\\an9\\fad(500,500)}Up here on the right", 1)
    # A lot at once, as in an opening: it shouldn't make the film stop.
    r = random.Random(4)
    for i in range(90):
        x, y, a = r.randrange(W), r.randrange(H), r.randrange(30, 39)
        out += line(30 + r.random() * 2, a + 1, "Sign", f"{{\\move({x},{y},{x + r.randrange(-300, 300)},{y + r.randrange(-300, 300)})\\p1\\bord1\\blur2\\1c&H{r.randrange(1 << 24):06X}&\\t(\\frz{r.randrange(-720, 720)}\\fscx{r.randrange(50, 200)})}}m 0 -20 l 6 -6 20 0 6 6 0 20 -6 6 -20 0 -6 -6")
    out += line(30, 39, "Song", "".join(f"{{\\k{r.randrange(10, 40)}}}{w} " for w in "An opening with a great many small stars all over the picture".split()))
    return out


# The number of each picture is written along the film's top edge, as white and black blocks (the smallest digit first; then one that's always white).
BITS, BLOCK, EDGE = 11, 40, 12
NUMBERS = ",".join(f"drawbox=x={i * BLOCK}:y=0:w={BLOCK}:h={EDGE}:color=white:t=fill:enable='gt(bitand(n,{1 << i}),0)'" for i in range(BITS)) + f",drawbox=x={BITS * BLOCK}:y=0:w={BLOCK}:h={EDGE}:color=white:t=fill"


def number(seen, part=None):
    """Which of the film's pictures is on in this one of the screen; None when that can't be read."""
    crop = f"crop={part[2]}:{part[3]}:{part[0]}:{part[1]}," if part else ""
    d = subprocess.run(["ffmpeg", "-v", "error", "-i", seen, "-vf", f"{crop}scale={W}:{H}:flags=area,crop={W}:4:0:4,scale={W // BLOCK}:1:flags=area,format=gray", "-frames:v", "1", "-f", "rawvideo", "-"], check=True, capture_output=True).stdout
    return sum((d[i] > 140) << i for i in range(BITS)) if d[BITS] > 140 else None


def make(film):
    ass = film + ".ass"; open(ass, "w", encoding="utf-8").write(text())
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"color=c={BACK}:size={W}x{H}:rate=24,{NUMBERS}", "-f", "lavfi", "-i", "sine=frequency=220:beep_factor=2", "-i", ass, "-t", "40",
                    "-map", "0:v", "-map", "1:a", "-map", "2:s", "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-color_primaries", "bt709", "-color_trc", "bt709", "-colorspace", "bt709", "-c:a", "aac", "-c:s", "copy",
                    "-metadata:s:s:0", "language=eng", "-metadata:s:s:0", "title=Styled", "-disposition:s:0", "default",
                    "-attach", FONT, "-metadata:s:t", "mimetype=application/x-truetype-font", film], check=True)


def draw(film, ms, png):
    # (libass only knows the font that's in the film, as on the phone.)
    ass = os.path.abspath(film + ".ass").replace(":", "\\:")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"color=c={BACK}:size={W}x{H}:rate=1000", "-vf", f"setpts=PTS+{ms / 1000}/TB,subtitles={ass}:fontsdir={os.path.dirname(FONT)},setpts=PTS-STARTPTS", "-frames:v", "1", png], check=True)


def pixels(png, part=None, w=320, h=180):
    crop = f"crop={part[2]}:{part[3]}:{part[0]}:{part[1]}," if part else ""
    return subprocess.run(["ffmpeg", "-v", "error", "-i", png, "-vf", f"{crop}scale={w}:{h}:flags=area", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], check=True, capture_output=True).stdout


def compare(right, seen, part=None):
    """Of all that's drawn over the plain background in one or the other: the share that's (about) the same in both."""
    a, b = pixels(right), pixels(seen, part); far = lambda x, y: max(abs(i - j) for i, j in zip(x, y))
    # (A device's idea of the background's colour may be a little different: it's what there's most of.)
    dots = lambda p: [p[i:i + 3] for i in range(0, len(p), 3)]; a, b = dots(a), dots(b)
    most = lambda p: max(set(p), key=p.count); here, there = most(a), most(b); both = same = 0
    for p, q in list(zip(a, b))[320 * 4:]:  # (without the numbers at the top)
        in_p, in_q = far(p, here) >= 24, far(q, there) >= 24
        if not in_p and not in_q: continue
        both += 1; same += in_p and in_q and far(p, q) < 80
    return same / both if both else 1.0


STEP = 12  # how far the block goes from one picture to the next


def moving(film, secs=24):
    ass = film + ".ass"; at = lambda n: n * 100 // 24 / 100
    lines = "".join(f"Dialogue: 0,{clock(at(n))},{clock(at(n + 1))},Sign,,0,0,0,,{{\\an7\\pos({n % 100 * STEP},360)\\p1\\bord0\\1c&HFFFFFF&}}m 0 0 l 60 0 60 80 0 80\n" for n in range(secs * 24))
    open(ass, "w", encoding="utf-8").write(text().split("Dialogue:")[0] + lines)
    # (Small, so that an emulator that does everything in software keeps up.)
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"color=c={BACK}:size={W}x{H}:rate=24,{NUMBERS},scale=640:360", "-f", "lavfi", "-i", "sine=frequency=220:beep_factor=2", "-i", ass, "-t", str(secs),
                    "-map", "0:v", "-map", "1:a", "-map", "2:s", "-c:v", "libx264", "-preset", "veryfast", "-g", "48", "-pix_fmt", "yuv420p", "-c:a", "aac", "-c:s", "copy", "-metadata:s:s:0", "language=eng", "-disposition:s:0", "default", film], check=True)


def behind(seen, part=None):
    """How many of the film's pictures the subtitle in this one of the screen is behind (below 0: ahead); None when one of them isn't on."""
    n = number(seen, part); crop = f"crop={part[2]}:{part[3]}:{part[0]}:{part[1]}," if part else ""
    row = subprocess.run(["ffmpeg", "-v", "error", "-i", seen, "-vf", f"{crop}scale={W}:{H}:flags=area,crop={W}:20:0:390,scale={W}:1:flags=area,format=gray", "-frames:v", "1", "-f", "rawvideo", "-"], check=True, capture_output=True).stdout
    lit = [i for i, v in enumerate(row) if v > 180]
    if n is None or not 40 <= len(lit) <= 80: return None
    d = (n % 100 - round(lit[0] / STEP)) % 100
    return d - 100 if d > 50 else d


if __name__ == "__main__":
    part = [int(v) for v in sys.argv[3:7]] or None
    if sys.argv[1] == "make": make(sys.argv[2])
    elif sys.argv[1] == "moving": moving(sys.argv[2])
    elif sys.argv[1] == "number": print(number(sys.argv[2], part))
    elif sys.argv[1] == "behind": print(behind(sys.argv[2], part))
    elif sys.argv[1] == "draw": draw(sys.argv[2], float(sys.argv[3]), sys.argv[4])
    else: print(f"{compare(sys.argv[2], sys.argv[3], [int(x) for x in sys.argv[4:8]] or None):.0%} alike")
