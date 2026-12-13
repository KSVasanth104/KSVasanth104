"""
Phone Print: print to the office printer from an Android phone.

Run this on the Windows 11 PC that is connected to the printer. It starts a small
web page on the PC. Open that page in Chrome on the phone (both devices on the
same Wi-Fi / hotspot), pick a PDF, JPG or Word file, choose the options and tap Print.

The PC does the actual printing:
  * PDF  -> printed with SumatraPDF (supports copies, two-sided and page ranges)
  * JPG/PNG -> placed on an A4 page with Pillow, then printed as PDF
  * Word -> converted to PDF with Microsoft Word (or LibreOffice), then printed
"""

import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from datetime import datetime
from pathlib import Path

from flask import Flask, jsonify, render_template_string, request
from PIL import Image, ImageOps
from pypdf import PdfReader

HERE = Path(__file__).resolve().parent
IS_WINDOWS = sys.platform == "win32"
# DRY_RUN=1 skips the real printing (used for testing on a machine without the printer).
DRY_RUN = os.environ.get("DRY_RUN") == "1"

DEFAULT_CONFIG = {
    "port": 8080,
    # Exact Windows printer name. Leave empty to use the Windows default printer.
    "printer": "",
    # Full path to SumatraPDF.exe. Leave empty to search the usual places.
    "sumatra_path": "",
    # Maximum upload size in MB.
    "max_upload_mb": 100,
}

IMAGE_EXT = {".jpg", ".jpeg", ".png"}
WORD_EXT = {".doc", ".docx", ".rtf", ".odt"}
ALLOWED_EXT = {".pdf"} | IMAGE_EXT | WORD_EXT
DUPLEX_MODES = {
    "simplex": "simplex",
    "long": "duplexlong",   # two-sided, flip on long edge (normal portrait documents)
    "short": "duplexshort",  # two-sided, flip on short edge (landscape documents)
}
PAGE_RANGE_RE = re.compile(r"^\d+(-\d+)?(,\d+(-\d+)?)*$")


def load_config():
    config = dict(DEFAULT_CONFIG)
    path = HERE / "config.json"
    if path.exists():
        with open(path, encoding="utf-8") as f:
            config.update(json.load(f))
    return config


CONFIG = load_config()
app = Flask(__name__)
app.config["MAX_CONTENT_LENGTH"] = int(CONFIG["max_upload_mb"]) * 1024 * 1024
print_lock = threading.Lock()
recent_jobs = []  # newest first, kept in memory only


# ---------------------------------------------------------------- helpers

def run(cmd, timeout=180):
    """Run a command without opening a console window. Returns CompletedProcess."""
    kwargs = {"capture_output": True, "text": True, "timeout": timeout}
    if IS_WINDOWS:
        kwargs["creationflags"] = 0x08000000  # CREATE_NO_WINDOW
    return subprocess.run(cmd, **kwargs)


def find_sumatra():
    candidates = [CONFIG.get("sumatra_path") or ""]
    candidates.append(str(HERE / "SumatraPDF.exe"))
    for env in ("LOCALAPPDATA", "ProgramFiles", "ProgramFiles(x86)"):
        base = os.environ.get(env)
        if base:
            candidates.append(os.path.join(base, "SumatraPDF", "SumatraPDF.exe"))
    for c in candidates:
        if c and os.path.isfile(c):
            return c
    for name in HERE.glob("SumatraPDF*.exe"):  # portable download keeps its version in the name
        return str(name)
    return shutil.which("SumatraPDF")


def find_soffice():
    for env in ("ProgramFiles", "ProgramFiles(x86)"):
        base = os.environ.get(env)
        if base:
            p = os.path.join(base, "LibreOffice", "program", "soffice.exe")
            if os.path.isfile(p):
                return p
    return shutil.which("soffice")


_printer_cache = {"time": 0, "printers": [], "default": ""}


def list_printers():
    """Return (printer names, default printer name). Cached for 60 seconds."""
    if time.time() - _printer_cache["time"] < 60:
        return _printer_cache["printers"], _printer_cache["default"]
    printers, default = [], ""
    if IS_WINDOWS:
        ps = ("Get-CimInstance Win32_Printer | ForEach-Object "
              "{ if ($_.Default) { '*' + $_.Name } else { $_.Name } }")
        try:
            out = run(["powershell", "-NoProfile", "-Command", ps], timeout=30).stdout
            for line in out.splitlines():
                line = line.strip()
                if not line:
                    continue
                if line.startswith("*"):
                    line = line[1:]
                    default = line
                printers.append(line)
        except Exception as e:  # noqa: BLE001
            print("Could not list printers:", e)
    elif DRY_RUN:
        printers, default = ["Canon iR4570 (test)"], "Canon iR4570 (test)"
    _printer_cache.update(time=time.time(), printers=printers, default=default)
    return printers, default


def local_ip_addresses():
    """IP addresses the phone can use to reach this PC."""
    ips = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))  # no data is sent; this only picks the Wi-Fi route
        ips.append(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip not in ips and not ip.startswith(("127.", "169.254.")):
                ips.append(ip)
    except OSError:
        pass
    return ips


# ------------------------------------------------------------- conversion

A4_PX = (1654, 2339)  # A4 at 200 dpi
MARGIN_PX = 60        # about 7.5 mm


def image_to_pdf(src, dst):
    """Fit an image onto one A4 page (rotating landscape photos) and save it as a PDF."""
    with Image.open(src) as img:
        img = ImageOps.exif_transpose(img)  # respect the phone camera's rotation
        if img.mode != "RGB":
            background = Image.new("RGB", img.size, "white")
            rgba = img.convert("RGBA")
            background.paste(rgba, mask=rgba.split()[3])
            img = background
        if img.width > img.height:
            img = img.rotate(90, expand=True)
        box = (A4_PX[0] - 2 * MARGIN_PX, A4_PX[1] - 2 * MARGIN_PX)
        img.thumbnail(box, Image.LANCZOS)
        page = Image.new("RGB", A4_PX, "white")
        page.paste(img, ((A4_PX[0] - img.width) // 2, (A4_PX[1] - img.height) // 2))
        page.save(dst, "PDF", resolution=200)


def word_to_pdf(src, dst):
    """Convert a Word document to PDF with Microsoft Word, or LibreOffice if Word is missing."""
    errors = []
    if IS_WINDOWS:
        try:
            import pythoncom
            import win32com.client

            pythoncom.CoInitialize()
            word = None
            try:
                word = win32com.client.DispatchEx("Word.Application")
                word.Visible = False
                word.DisplayAlerts = 0
                doc = word.Documents.Open(str(src), ConfirmConversions=False,
                                          ReadOnly=True, AddToRecentFiles=False)
                doc.ExportAsFixedFormat(str(dst), 17)  # 17 = PDF
                doc.Close(False)
                return
            finally:
                if word is not None:
                    word.Quit()
                pythoncom.CoUninitialize()
        except Exception as e:  # noqa: BLE001
            errors.append(f"Microsoft Word: {e}")

    soffice = find_soffice()
    if soffice:
        outdir = Path(dst).parent
        result = run([soffice, "--headless", "--convert-to", "pdf", "--outdir", str(outdir), str(src)])
        produced = outdir / (Path(src).stem + ".pdf")
        if produced.exists():
            if produced != Path(dst):
                produced.replace(dst)
            return
        errors.append(f"LibreOffice: {result.stderr.strip() or 'conversion failed'}")
    else:
        errors.append("LibreOffice: not installed")
    raise RuntimeError("Could not convert the Word file. " + " | ".join(errors))


def to_pdf(src, workdir):
    ext = src.suffix.lower()
    if ext == ".pdf":
        return src
    dst = workdir / (src.stem + "_converted.pdf")
    if ext in IMAGE_EXT:
        image_to_pdf(src, dst)
    elif ext in WORD_EXT:
        word_to_pdf(src, dst)
    return dst


# ------------------------------------------------------------- printing

def parse_page_range(text, page_count):
    """Validate '1-3,5' style ranges against the page count. Returns '' for all pages."""
    text = (text or "").replace(" ", "")
    if text == "" or text.lower() == "all":
        return ""
    if not PAGE_RANGE_RE.match(text):
        raise ValueError("Page range should look like 1-3,5,8")
    for part in text.split(","):
        bounds = [int(n) for n in part.split("-")]
        if bounds[0] < 1 or (len(bounds) == 2 and bounds[1] < bounds[0]):
            raise ValueError(f"'{part}' is not a valid range")
        if max(bounds) > page_count:
            raise ValueError(f"This file has only {page_count} page(s), but you asked for '{part}'")
    return text


def print_pdf(pdf, printer, copies, duplex, pages):
    sumatra = find_sumatra()
    if not sumatra and not DRY_RUN:
        raise RuntimeError("SumatraPDF was not found. Run setup.bat or set sumatra_path in config.json.")
    settings = [s for s in (pages, f"{copies}x", DUPLEX_MODES[duplex]) if s]
    cmd = [sumatra or "SumatraPDF.exe"]
    cmd += ["-print-to", printer] if printer else ["-print-to-default"]
    cmd += ["-print-settings", ",".join(settings), "-silent", str(pdf)]
    if DRY_RUN:
        print("[DRY_RUN] would run:", cmd)
        return
    result = run(cmd)
    if result.returncode != 0:
        raise RuntimeError(f"SumatraPDF failed (code {result.returncode}). {result.stderr.strip()}")


# ------------------------------------------------------------- web routes

@app.get("/")
def index():
    printers, default = list_printers()
    selected = CONFIG.get("printer") or default
    return render_template_string(PAGE, printers=printers, selected=selected, jobs=recent_jobs[:10])


@app.post("/print")
def do_print():
    upload = request.files.get("file")
    if not upload or not upload.filename:
        return jsonify(ok=False, error="Please choose a file."), 400
    ext = Path(upload.filename).suffix.lower()
    if ext not in ALLOWED_EXT:
        return jsonify(ok=False, error="Only PDF, JPG, PNG and Word files can be printed."), 400

    try:
        copies = int(request.form.get("copies", "1"))
    except ValueError:
        copies = 0
    if not 1 <= copies <= 99:
        return jsonify(ok=False, error="Copies must be between 1 and 99."), 400
    duplex = request.form.get("duplex", "simplex")
    if duplex not in DUPLEX_MODES:
        return jsonify(ok=False, error="Unknown two-sided option."), 400
    printer = request.form.get("printer", "").strip()
    known, _ = list_printers()
    if printer and known and printer not in known:
        return jsonify(ok=False, error="That printer is not installed on the PC."), 400

    workdir = Path(tempfile.mkdtemp(prefix="phoneprint_"))
    try:
        src = workdir / f"{uuid.uuid4().hex}{ext}"
        upload.save(src)
        with print_lock:  # one job at a time, and Word is not happy with parallel conversions
            pdf = to_pdf(src, workdir)
            try:
                page_count = len(PdfReader(str(pdf)).pages)
            except Exception:  # noqa: BLE001
                return jsonify(ok=False, error="This file could not be read. Is it damaged?"), 400
            try:
                pages = parse_page_range(request.form.get("pages", ""), page_count)
            except ValueError as e:
                return jsonify(ok=False, error=str(e)), 400
            print_pdf(pdf, printer, copies, duplex, pages)

        job = {
            "time": datetime.now().strftime("%d %b %H:%M"),
            "name": upload.filename,
            "detail": f"{copies} cop{'y' if copies == 1 else 'ies'}, "
                      f"{'pages ' + pages if pages else 'all ' + str(page_count) + ' page(s)'}, "
                      f"{'one-sided' if duplex == 'simplex' else 'two-sided'}",
        }
        recent_jobs.insert(0, job)
        del recent_jobs[20:]
        print(f"Printed: {job['name']} ({job['detail']})")
        return jsonify(ok=True, message=f"Sent to printer: {upload.filename} ({job['detail']})")
    except Exception as e:  # noqa: BLE001
        print("Print failed:", e)
        return jsonify(ok=False, error=str(e)), 500
    finally:
        shutil.rmtree(workdir, ignore_errors=True)


@app.errorhandler(413)
def too_large(_):
    return jsonify(ok=False, error=f"File is larger than {CONFIG['max_upload_mb']} MB."), 413


PAGE = """<!doctype html>
<html lang="en"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="theme-color" content="#1f4e79">
<title>Phone Print</title>
<style>
  * { box-sizing: border-box; }
  body { margin: 0; font-family: system-ui, Roboto, sans-serif; background: #f2f4f7; color: #1b1f24; }
  header { background: #1f4e79; color: #fff; padding: 16px 20px; font-size: 20px; font-weight: 600; }
  main { padding: 16px; max-width: 520px; margin: 0 auto; }
  .card { background: #fff; border-radius: 14px; padding: 18px; margin-bottom: 16px;
          box-shadow: 0 1px 3px rgba(0,0,0,.08); }
  label { display: block; font-weight: 600; margin: 14px 0 6px; }
  label:first-child { margin-top: 0; }
  input, select { width: 100%; font-size: 17px; padding: 12px; border: 1px solid #c8ced6;
                  border-radius: 10px; background: #fff; }
  .file { border: 2px dashed #9fb3c8; border-radius: 12px; padding: 22px; text-align: center;
          color: #4a5868; cursor: pointer; }
  .file.has { border-color: #1f4e79; color: #1f4e79; font-weight: 600; }
  .file input { display: none; }
  .row { display: flex; gap: 12px; }
  .row > div { flex: 1; }
  .seg { display: flex; flex-direction: column; gap: 8px; }
  .seg label { margin: 0; font-weight: 400; display: flex; align-items: center; gap: 10px;
               padding: 12px; border: 1px solid #c8ced6; border-radius: 10px; }
  .seg input { width: auto; }
  .hint { color: #6b7785; font-size: 14px; margin-top: 4px; }
  button { width: 100%; margin-top: 18px; font-size: 19px; font-weight: 600; padding: 15px;
           border: 0; border-radius: 12px; background: #1f4e79; color: #fff; }
  button:disabled { background: #8aa1b8; }
  #msg { margin-top: 14px; padding: 12px; border-radius: 10px; display: none; }
  #msg.ok { display: block; background: #e3f4e6; color: #1d5b2a; }
  #msg.err { display: block; background: #fde8e8; color: #8a1c1c; }
  h2 { font-size: 16px; margin: 0 0 8px; }
  .job { padding: 8px 0; border-top: 1px solid #eef0f3; font-size: 14px; }
  .job b { display: block; font-size: 15px; word-break: break-all; }
</style>
</head><body>
<header>🖨️ Phone Print</header>
<main>
  <form id="form" class="card">
    <label class="file" id="drop">
      <input type="file" name="file" id="file"
             accept=".pdf,.jpg,.jpeg,.png,.doc,.docx,.rtf,.odt,application/pdf,image/jpeg,image/png">
      <span id="fname">Tap to choose a PDF, photo or Word file</span>
    </label>

    {% if printers|length > 1 %}
    <label for="printer">Printer</label>
    <select name="printer" id="printer">
      {% for p in printers %}<option {% if p == selected %}selected{% endif %}>{{ p }}</option>{% endfor %}
    </select>
    {% else %}
    <input type="hidden" name="printer" value="{{ selected }}">
    {% endif %}

    <div class="row">
      <div>
        <label for="copies">Copies</label>
        <input type="number" name="copies" id="copies" value="1" min="1" max="99" inputmode="numeric">
      </div>
      <div>
        <label for="pages">Pages</label>
        <input type="text" name="pages" id="pages" placeholder="All" inputmode="text">
      </div>
    </div>
    <div class="hint">Pages: leave empty for all, or type e.g. <b>1-3,5</b></div>

    <label>Sides</label>
    <div class="seg">
      <label><input type="radio" name="duplex" value="simplex" checked> One-sided</label>
      <label><input type="radio" name="duplex" value="long"> Two-sided (normal, like a book)</label>
      <label><input type="radio" name="duplex" value="short"> Two-sided (flip on short edge, for landscape)</label>
    </div>

    <button type="submit" id="btn">Print</button>
    <div id="msg"></div>
  </form>

  {% if jobs %}
  <div class="card">
    <h2>Recent prints</h2>
    {% for j in jobs %}<div class="job"><b>{{ j.name }}</b>{{ j.time }} · {{ j.detail }}</div>{% endfor %}
  </div>
  {% endif %}
</main>
<script>
  const file = document.getElementById('file'), fname = document.getElementById('fname'),
        drop = document.getElementById('drop'), btn = document.getElementById('btn'),
        msg = document.getElementById('msg'), form = document.getElementById('form');
  file.addEventListener('change', () => {
    const f = file.files[0];
    fname.textContent = f ? f.name : 'Tap to choose a PDF, photo or Word file';
    drop.classList.toggle('has', !!f);
  });
  function show(text, ok) { msg.textContent = text; msg.className = ok ? 'ok' : 'err'; }
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (!file.files[0]) { show('Please choose a file first.', false); return; }
    btn.disabled = true; btn.textContent = 'Sending…'; msg.className = '';
    try {
      const res = await fetch('print', { method: 'POST', body: new FormData(form) });
      const data = await res.json();
      show(data.ok ? '✅ ' + data.message : '⚠️ ' + data.error, data.ok);
    } catch (err) {
      show('⚠️ Could not reach the PC. Is it switched on and connected to the hotspot?', false);
    }
    btn.disabled = false; btn.textContent = 'Print';
  });
</script>
</body></html>
"""


def main():
    port = int(CONFIG["port"])
    print("=" * 60)
    print(" Phone Print is running. Keep this window open.")
    print("=" * 60)
    sumatra = find_sumatra()
    print(" SumatraPDF:", sumatra or "NOT FOUND - run setup.bat")
    printers, default = list_printers()
    print(" Printer   :", CONFIG.get("printer") or default or "(Windows default)")
    ips = local_ip_addresses()
    urls = [f"http://{ip}:{port}" for ip in ips] or [f"http://<this-PC-IP>:{port}"]
    print("\n Open this address in Chrome on your phone:")
    for u in urls:
        print("   ", u)
    try:
        import qrcode

        qr = qrcode.QRCode(border=1)
        qr.add_data(urls[0])
        print("\n Or scan this QR code with the phone camera:")
        qr.print_ascii(invert=True)
    except Exception:  # noqa: BLE001
        pass

    from waitress import serve
    serve(app, host="0.0.0.0", port=port, threads=4)


if __name__ == "__main__":
    main()
