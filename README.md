# PDF Markup

A personal Android app for opening and annotating PDFs on a Pixel.

## What it does
- Opens any PDF: from the in-app picker (Files, Downloads, Google Drive…), or via
  **Open with → PDF Markup** / **Share → PDF Markup** from Files, Gmail, Chrome, Drive, etc.
- **Scan to PDF**: tap *Scan to PDF* on the home screen to photograph pages with the camera
  (automatic edge detection, crop/rotate, cleanup filters, multiple pages) or pick photos from
  the gallery. The app reads the scan on the phone (nothing is uploaded) and suggests a name,
  e.g. *Driving license Prasad Bhandary*, *Health insurance card …*, *Kentucky Utilities Bill Nov 2026* —
  edit it if you like, choose where to save, and it opens straight away, ready to mark up.
  People's names you keep in file names are remembered (on the phone only) so they're spotted
  more reliably next time.
  Uses the same Google document scanner as Scan Vault (via Google Play services, no camera permission).
- Password-protected PDFs: asks for the password.
- Damaged or unusual files: falls back to a second PDF engine if Android's built-in one can't read them.
- Smooth continuous scrolling, pinch-zoom up to 6×, double-tap to zoom; text stays sharp when zoomed.
- Tools: **Pen**, **Highlighter**, **Text notes**, **Eraser**, with colours and thickness.
  When drawing, one finger draws and two fingers scroll/zoom.
- Text notes can be edited (tap) and moved (drag) with the Text tool.
- Undo / redo.
- **Save** writes real PDF annotations back into the file, so they show up in Acrobat, Chrome,
  Drive, etc. If the app that shared the file only allows reading, it offers **Save a copy**.
- Annotations the app saved earlier stay editable when you reopen the file.
- Unsaved work is kept as a draft, so nothing is lost if Android closes the app.
- Recent files, remembering the page you were on. Share the annotated PDF from the ⋮ menu.

## Where files are kept
Every PDF the app opens, saves or scans is kept in **Internal storage › Documents ›
Prasad Bhandary Pixel PDF and scans** (visible in the Files app). Annotating a file updates its
copy there. The same folder is mirrored to **Google Drive › My Drive › Prasad Bhandary Pixel PDF and scans**
once Drive is connected (home screen → *Connect*). Uploads wait for a connection and retry.
The app can only see files it created in Drive (`drive.file` permission).

### One-time Google Drive setup (about 3 minutes)
Use the same Google Cloud project as Scan Vault (<https://console.cloud.google.com/>), where the
Drive API is already enabled:
1. **Google Auth Platform → Clients → Create client → Android**
   - Package name: `com.prasadbhandary.pdfmarkup`
   - SHA-1 certificate fingerprint: `BC:BE:94:1A:4A:99:DF:D1:58:E8:C6:71:29:53:F0:C1:9D:61:42:49`
2. On the phone: PDF Markup → **Connect** on the home screen, pick your Google account.

## Build
Push to `main` on GitHub. The **Build APK** workflow builds the app and publishes
`PdfMarkup.apk` as a GitHub Release (and as a workflow artifact).

## Install on the Pixel
Open the latest release on your phone, download `PdfMarkup.apk`, tap it and allow
"Install unknown apps" for your browser when asked. Later builds install over the top.
