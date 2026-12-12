"""Local Vietnamese OCR for the interactive upload. Never substitutes for decoding a QR."""

import io

from PIL import Image, ImageOps

from .engine import ROOT


def _extract_lines(reader, image):
    reader.SetImage(image)
    raw = reader.GetUTF8Text()
    return [s.strip() for s in raw.splitlines() if len(s.strip()) >= 3]


def recognize(blob):
    try:
        from tesserocr import PSM, PyTessBaseAPI

        with Image.open(io.BytesIO(blob), formats=["JPEG", "PNG", "WEBP"]) as im:
            if im.width * im.height > Image.MAX_IMAGE_PIXELS:
                raise ValueError("Ảnh quá lớn.")
            page = ImageOps.exif_transpose(im).convert("L")
            page.thumbnail((2200, 2200))
        with PyTessBaseAPI(
            path=str(ROOT / "app/tessdata"), lang="vie", psm=PSM.SPARSE_TEXT
        ) as reader:
            lines = _extract_lines(reader, page)
            if not lines:
                lines = _extract_lines(reader, ImageOps.autocontrast(page))
        return "\n".join(lines)[:12000]
    except (RuntimeError, ImportError, OSError):
        return None
