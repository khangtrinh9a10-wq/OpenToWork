"""Local Vietnamese OCR (tesserocr Tier-1 + rapidocr-onnxruntime Tier-2 fallback). Never substitutes for decoding a QR."""

import io

from PIL import Image, ImageOps

from .engine import ROOT, extract

_RAPID_OCR = None


def _extract_lines(reader, image):
    reader.SetImage(image)
    raw = reader.GetUTF8Text()
    return [s.strip() for s in raw.splitlines() if len(s.strip()) >= 3]


def recognize(blob):
    """Tier-1 local Vietnamese OCR via tesserocr."""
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


def _get_rapidocr():
    global _RAPID_OCR
    if _RAPID_OCR is None:
        from rapidocr_onnxruntime import RapidOCR

        _RAPID_OCR = RapidOCR()
    return _RAPID_OCR


def recognize_rapidocr(blob):
    """Tier-2 detection + recognition OCR fallback via rapidocr-onnxruntime."""
    try:
        import numpy as np

        with Image.open(io.BytesIO(blob), formats=["JPEG", "PNG", "WEBP"]) as im:
            if im.width * im.height > Image.MAX_IMAGE_PIXELS:
                raise ValueError("Ảnh quá lớn.")
            rgb = ImageOps.exif_transpose(im).convert("RGB")
            rgb.thumbnail((2200, 2200))
            arr = np.asarray(rgb)
        result, _ = _get_rapidocr()(arr)
        if not result:
            return ""
        lines = [str(item[1]).strip() for item in result if len(str(item[1]).strip()) >= 2]
        return "\n".join(lines)[:12000]
    except (RuntimeError, ImportError, OSError, ValueError):
        return None


def recognize_with_fallback(blob, *, require_account=False):
    """Run Tier-1 tesserocr and fall back to Tier-2 rapidocr when empty or missing STK."""
    tier1 = recognize(blob)
    if tier1 and (not require_account or extract(tier1)):
        return tier1
    tier2 = recognize_rapidocr(blob)
    if tier2:
        if tier1 and tier1.strip() and tier1.strip() not in tier2:
            return (tier1.strip() + "\n" + tier2.strip())[:12000]
        return tier2
    return tier1
