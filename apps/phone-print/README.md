# Phone Print

Print PDF, JPG/PNG and Word files to the office **Canon imageRUNNER 4570** from an **Android phone**,
with options for **copies**, **two-sided** printing and **page range**.

## How it works

```
Android phone (Chrome)  --Wi-Fi / hotspot-->  Windows 11 PC  --USB-->  Canon iR4570
   choose file + options                       converts + prints
```

The PC runs a small web page. You open it in Chrome on the phone. Nothing needs to be installed on the phone.

- **PDF:** printed silently by SumatraPDF, with copies, two-sided printing and page range.
- **JPG/PNG:** fitted onto an A4 page. Landscape photos are rotated automatically.
- **Word (.doc/.docx):** converted to PDF with Microsoft Word, or with LibreOffice if Word is not installed.

## One-time setup (on the PC)

1. Check that printing from the PC already works: print any page from Word or a PDF.
2. **Two-sided printing:** open *Settings → Bluetooth & devices → Printers & scanners → Canon iR4570 →
   Printer properties → Device Settings* and make sure the **duplex unit** is set to *Installed*.
3. Copy this `phone-print` folder to the PC, for example `C:\PhonePrint`.
4. Right-click **`setup.bat`** and choose **Run as administrator**. It does four things:
   - installs Python if it is missing (if it does, run `setup.bat` a second time afterwards)
   - installs the Python packages and **SumatraPDF**
   - allows port 8080 through Windows Firewall, so the phone can connect
   - makes Phone Print start automatically when you log in to Windows
5. Double-click **`start.bat`**. A window shows the address (e.g. `http://192.168.43.25:8080`) and a QR code.

## Printing from the phone

1. Turn on the phone's **hotspot** and connect the PC to it, as you normally do.
2. Scan the QR code, or type the address into **Chrome** on the phone.
3. In Chrome, tap **⋮ → Add to Home screen** so next time it opens like an app.
4. Choose a file, set the copies, pages and sides, then tap **Print**.

> **Note:** the address can change when the PC reconnects to the hotspot. If the page will not open,
> look at the Phone Print window on the PC for the current address.

## Settings (`config.json`)

| Setting | Meaning |
|---|---|
| `port` | Web page port (default 8080; also update the firewall rule if you change it) |
| `printer` | Exact Windows printer name. Leave `""` to use the Windows default printer |
| `sumatra_path` | Path to `SumatraPDF.exe`, if it was not found automatically |
| `max_upload_mb` | Largest file allowed (default 100 MB) |

## Troubleshooting

| Problem | Fix |
|---|---|
| Phone says *Could not reach the PC* | Check that the PC is on the hotspot, `start.bat` is running and the address matches. Re-run `setup.bat` as administrator to fix the firewall rule |
| "SumatraPDF was not found" | Install it from sumatrapdfreader.org and set `sumatra_path` in `config.json` |
| Word files fail | Install Microsoft Word or LibreOffice on the PC |
| Prints one-sided when two-sided was chosen | Set the duplex unit to *Installed* in the printer's Device Settings (setup step 2) |
| Wrong printer used | Set `printer` in `config.json` to the exact name shown in *Printers & scanners* |

## Testing without a printer

```bash
pip install -r requirements.txt
DRY_RUN=1 python server.py
```
`DRY_RUN=1` shows the print command instead of printing.
