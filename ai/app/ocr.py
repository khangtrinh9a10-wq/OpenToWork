"""Local Vietnamese OCR for the interactive upload. Never substitutes for decoding a QR."""

import io

from PIL import Image, ImageOps

from .engine import ROOT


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
            reader.SetImage(page)
            raw = reader.GetUTF8Text()
        lines = [s.strip() for s in raw.splitlines() if len(s.strip()) >= 3]
        return "\n".join(lines)[:12000]
    except (RuntimeError, ImportError, OSError):
        return None
