"""Renders scene.html to signallink.mp4. Needs Chrome, ffmpeg and `pip install playwright numpy`.

    python render.py             the whole video
    python render.py 12.5 40     only stills at those seconds, into stills/
    python render.py sound       new soundtrack on the parts already in build/
"""
import base64, multiprocessing as mp, os, pathlib, subprocess, sys
import sound

HERE = pathlib.Path(__file__).parent
FPS = 30
WORKERS = max(2, (os.cpu_count() or 4) - 2)


def browser(p):
    page = p.chromium.launch(channel="chrome", args=["--allow-file-access-from-files"]).new_page(viewport={"width": 960, "height": 540})
    page.goto((HERE / "scene.html").as_uri() + "#render")
    page.evaluate("ready")
    return page


def frame(page, t):
    url = page.evaluate("t=>{render(t);return document.getElementById('c').toDataURL('image/jpeg',.95)}", t)
    return base64.b64decode(url.split(",", 1)[1])


def part(job):
    from playwright.sync_api import sync_playwright
    index, first, last = job
    out = HERE / "build" / f"{index:02}.mp4"
    encoder = subprocess.Popen(
        ["ffmpeg", "-v", "error", "-y", "-f", "image2pipe", "-c:v", "mjpeg", "-r", str(FPS), "-i", "-", "-c:v", "libx264",
         "-threads", "1", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p", "-video_track_timescale", "15360", str(out)],
        stdin=subprocess.PIPE)
    with sync_playwright() as p:
        page = browser(p)
        for n in range(first, last):
            encoder.stdin.write(frame(page, n / FPS))
    encoder.stdin.close()
    if encoder.wait():
        raise RuntimeError(f"ffmpeg failed on part {index}")
    return out


def main():
    from playwright.sync_api import sync_playwright
    with sync_playwright() as p:
        page = browser(p)
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        duration, starts, in_step = page.evaluate("[DURATION,STARTS,IN_STEP]")
        only_sound = sys.argv[1:] == ["sound"]
        if sys.argv[1:] and not only_sound:
            (HERE / "stills").mkdir(exist_ok=True)
            for t in sys.argv[1:]:
                (HERE / "stills" / f"{float(t):06.2f}.jpg").write_bytes(frame(page, float(t)))
            print(duration, starts, in_step, errors)
            return
    (HERE / "build").mkdir(exist_ok=True)
    total = round(duration * FPS)
    chunks = WORKERS * 3  # short parts, so one slow scene does not hold everything up
    jobs = [(i, total * i // chunks, total * (i + 1) // chunks) for i in range(chunks)]
    with mp.Pool(WORKERS) as pool:
        track = pool.apply_async(sound.write, (str(HERE / "build" / "sound.wav"), duration, starts, in_step))
        parts = sorted((HERE / "build").glob("[0-9]*.mp4")) if only_sound else pool.map(part, jobs, chunksize=1)
        track.get()
    (HERE / "build" / "parts.txt").write_text("".join(f"file '{p.name}'\n" for p in parts))
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "concat", "-i", str(HERE / "build" / "parts.txt"), "-i", str(HERE / "build" / "sound.wav"),
                    "-c:v", "copy", "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart", "-shortest", str(HERE / "signallink.mp4")], check=True)
    print("done", duration, "s")


if __name__ == "__main__":
    main()
