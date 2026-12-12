"""Perceptual image hashing (pHash and dHash) for matching official campaign images."""

import io

import imagehash
from PIL import Image, ImageOps


def compute_hashes_from_image(im: Image.Image) -> dict[str, str] | None:
    """Compute pHash and dHash hex strings from an already-normalized PIL image."""
    try:
        if im.width * im.height > Image.MAX_IMAGE_PIXELS:
            return None
        normalized = im if im.mode == "RGB" else im.convert("RGB")
        return {
            "phash": str(imagehash.phash(normalized)),
            "dhash": str(imagehash.dhash(normalized)),
        }
    except (OSError, ValueError, Image.DecompressionBombError, SyntaxError):
        return None


def compute_hashes(blob: bytes) -> dict[str, str] | None:
    """Compute pHash and dHash hex strings for an uploaded JPEG/PNG/WEBP image."""
    try:
        with Image.open(io.BytesIO(blob), formats=["JPEG", "PNG", "WEBP"]) as im:
            if im.width * im.height > Image.MAX_IMAGE_PIXELS:
                return None
            normalized = ImageOps.exif_transpose(im).convert("RGB")
            return compute_hashes_from_image(normalized)
    except (OSError, ValueError, Image.DecompressionBombError, SyntaxError):
        return None


def match_campaign_images(
    uploaded_hashes: list[dict[str, str]],
    campaigns: list[dict],
    max_distance: int = 10,
) -> dict | None:
    """Find the closest campaign image match within Hamming distance threshold."""
    if not uploaded_hashes or not campaigns:
        return None
    best: dict | None = None
    for item in uploaded_hashes:
        for hash_type, field in (("phash", "image_phashes"), ("dhash", "image_dhashes")):
            raw_query = item.get(hash_type)
            if not raw_query:
                continue
            try:
                q_hash = imagehash.hex_to_hash(raw_query)
            except ValueError:
                continue
            for camp in campaigns:
                for ref_hex in camp.get(field) or []:
                    try:
                        dist = int(q_hash - imagehash.hex_to_hash(str(ref_hex)))
                    except ValueError:
                        continue
                    if dist <= max_distance and (best is None or dist < best["distance"]):
                        best = {
                            "campaign_id": camp.get("id"),
                            "campaign_title": camp.get("title"),
                            "hash_type": hash_type,
                            "distance": dist,
                            "matched_hash": str(ref_hex),
                        }
    return best
