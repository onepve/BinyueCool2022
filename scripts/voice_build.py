"""缤越车机播报语音：一次成批合成 + 按句间停顿切割（唯一权威脚本）

做法：把 lines_v3.json 里的**全部**台词拼成一段连续文本（句号相连），让微软晓晓
（zh-CN-XiaoxiaoNeural，语速 +0%）一口气念完，再按句间停顿（~650 ms）切回一条一个文件。
这样所有条目来自同一次合成，音色/语气同源。**严禁只追加生成新台词**——一追加，新旧
批次音色就对不上；每次改动（包括以后新增台词）都把全部台词整体重生成一遍。
**也严禁用 --pitch 逐条硬拉音高**：短词天然高、长句天然低，硬拉 3 个半音会让音色发闷发假。

用法（默认全部重生成到 /data/projects/voice-notes/pack）：
  python3 build_single_session.py
  python3 build_single_session.py --rate=+0% --lead 0.30 --tail 0.40 --out <dir>
生成后体检：
  ./asr-venv/bin/python verify_pack.py pack        # 语音识别逐条回读 + 基频/语速/响度
"""
import argparse
import json
import os
import re
import subprocess

HERE = os.path.dirname(os.path.abspath(__file__))
LINES = os.path.join(HERE, "voice_lines.json")
OUT_DEFAULT = "/data/projects/voice-notes/pack"
VOICE = "zh-CN-XiaoxiaoNeural"
RAW = "/data/tmp/voice_session_raw.mp3"
CUT = "/data/tmp/voice_session_cut.mp3"
NORM = "/data/tmp/voice_session_norm.wav"


def run(a, check=True):
    r = subprocess.run(a, capture_output=True, text=True)
    if check and r.returncode != 0:
        raise RuntimeError(f"{a[:3]} -> {r.stderr[-300:]}")
    return r


def loudness(p):
    e = run(["ffmpeg", "-hide_banner", "-nostats", "-i", p, "-af",
             "ebur128=peak=true", "-f", "null", "-"]).stderr
    return (float(re.findall(r"I:\s+(-?[\d.]+) LUFS", e)[-1]),
            float(re.findall(r"Peak:\s+(-?[\d.]+) dBFS", e)[-1]))


def duration(p):
    return float(run(["ffprobe", "-v", "error", "-show_entries",
                      "format=duration", "-of", "csv=p=0", p]).stdout)


def speech_segments(p, db=-40, d=0.12):
    e = run(["ffmpeg", "-hide_banner", "-nostats", "-i", p, "-af",
             f"silencedetect=n={db}dB:d={d}", "-f", "null", "-"]).stderr
    st = [float(t) for t in re.findall(r"silence_start: ([\d.]+)", e)]
    en = [float(t) for t in re.findall(r"silence_end: ([\d.]+)", e)]
    dur = duration(p)
    segs, prev = [], 0.0
    for s, e2 in zip(st, en):
        if s > prev:
            segs.append((prev, s))
        prev = e2
    if prev < dur:
        segs.append((prev, dur))
    return segs


def norm_fixed(src, out, lead, tail, target_i=-13.2):
    """切好的片段已无头尾静音：补统一前导/尾巴，响度拉到 target_i，24k 单声道 48kbps。"""
    total = round(lead + duration(src) + tail, 3)
    g = target_i - loudness(src)[0]
    for _ in range(6):
        afx = (f"adelay={int(lead * 1000)}:all=1,volume={g:.2f}dB,"
               f"alimiter=limit=0.79:level=false,apad=whole_dur={total},atrim=end={total}")
        run(["ffmpeg", "-y", "-v", "error", "-i", src, "-af", afx,
             "-ar", "24000", "-ac", "1", NORM])
        i2 = loudness(NORM)[0]
        if abs(i2 - target_i) < 0.08:
            break
        g += target_i - i2
    run(["ffmpeg", "-y", "-v", "error", "-i", NORM, "-ar", "24000", "-ac", "1",
         "-c:a", "libmp3lame", "-b:a", "48k", out])
    return total


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--rate", default="+0%")
    ap.add_argument("--lead", type=float, default=0.30)
    ap.add_argument("--tail", type=float, default=0.40)
    ap.add_argument("--out", default=OUT_DEFAULT)
    ap.add_argument("--lines", default=LINES)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    lines = json.load(open(a.lines, encoding="utf-8"))
    text = "。".join(it["text"] for it in lines) + "。"
    run(["edge-tts", "--voice", VOICE, f"--rate={a.rate}", "--text", text,
         "--write-media", RAW])
    segs = speech_segments(RAW)
    if len(segs) != len(lines):
        print("语音段数", len(segs), "与台词数", len(lines), "不符，放弃切割：")
        for i, s in enumerate(segs, 1):
            print(i, round(s[0], 3), round(s[1], 3), round(s[1] - s[0], 3))
        raise SystemExit(1)
    for it, (s, e) in zip(lines, segs):
        k = os.path.splitext(it["file"])[0]
        run(["ffmpeg", "-y", "-v", "error", "-i", RAW, "-af",
             f"atrim=start={max(0, s - 0.03)}:end={e + 0.03},aresample=24000",
             "-ar", "24000", "-ac", "1", CUT])
        total = norm_fixed(CUT, f"{a.out}/{k}.mp3", a.lead, a.tail)
        print(f"{k}\t{it['text']}\t{total}", flush=True)


if __name__ == "__main__":
    main()