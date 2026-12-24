#!/usr/bin/env python3
"""Small films in the formats copies come in, to see which of them a device plays: formats.py <folder> [name...]

Each has its pictures' numbers along the top edge (see styled.py), and a tone.
"""
import os, subprocess, sys
import styled

PICTURE = lambda w, h: f"testsrc2=size={styled.W}x{styled.H}:rate=24,drawbox=x=0:y=0:w=iw:h={styled.EDGE}:color=black:t=fill,{styled.NUMBERS},scale={w}:{h}"
X265 = ["-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=error:keyint=48"]
AAC = ["-c:a", "aac", "-b:a", "96k"]
# name: (what it is, width, height, options, how the file's name ends)
ALL = {
    "avc": ("H.264, as most anime", 1280, 720, ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "48", *AAC], ".mkv"),
    "hevc8": ("HEVC", 1920, 1080, [*X265, "-pix_fmt", "yuv420p", *AAC], ".mkv"),
    "hevc10": ("HEVC 10-bit, as most donghua", 1920, 1080, [*X265, "-pix_fmt", "yuv420p10le", *AAC], ".mkv"),
    "hevc10mp4": ("HEVC 10-bit in an .mp4", 1920, 1080, [*X265, "-pix_fmt", "yuv420p10le", "-tag:v", "hev1", *AAC], ".mp4"),
    "hevc4k": ("HEVC 10-bit in 4K", 3840, 2160, [*X265, "-pix_fmt", "yuv420p10le", *AAC], ".mkv"),
    "av1": ("AV1 10-bit with Opus", 1920, 1080, ["-c:v", "libsvtav1", "-preset", "12", "-g", "48", "-pix_fmt", "yuv420p10le", "-svtav1-params", "enable-overlays=0", "-c:a", "libopus"], ".mkv"),
    "hi10": ("H.264 10-bit, as older anime", 1280, 720, ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p10le", "-g", "48", *AAC], ".mkv"),
    "eac3": ("H.264 with E-AC3 only", 1280, 720, ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "48", "-c:a", "eac3", "-b:a", "128k"], ".mkv"),
    "dts": ("H.264 with DTS only", 1280, 720, ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "48", "-ac", "2", "-c:a", "dca", "-strict", "-2"], ".mkv"),
    "both": ("HEVC with E-AC3 and AAC", 1280, 720, [*X265, "-pix_fmt", "yuv420p", "-map", "1:a", "-c:a:0", "eac3", "-c:a:1", "aac"], ".mkv"),
}


def make(folder, name, secs=30):
    what, w, h, how, ends = ALL[name]; film = os.path.join(folder, name + ends)
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", PICTURE(w, h), "-f", "lavfi", "-i", "sine=frequency=330:beep_factor=3:sample_rate=48000", "-t", str(secs), "-map", "0:v", "-map", "1:a", *how, film], check=True)
    return film


if __name__ == "__main__":
    os.makedirs(sys.argv[1], exist_ok=True)
    for n in sys.argv[2:] or ALL: f = make(sys.argv[1], n); print(f, os.path.getsize(f) // 1024, "KB")
