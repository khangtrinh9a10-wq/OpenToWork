import binascii
import io
import json
import os
import re
import sys
import unicodedata
from pathlib import Path

import zxingcpp
from PIL import Image, ImageOps

ROOT = Path(__file__).resolve().parents[1]


def in_test_harness() -> bool:
    """Return True only when invoked by pytest or python -m unittest (not when torch imports unittest)."""
    main_mod = sys.modules.get("__main__")
    main_pkg = getattr(main_mod, "__package__", None) or ""
    main_file = getattr(main_mod, "__file__", None) or ""
    return (
        "PYTEST_CURRENT_TEST" in os.environ
        or main_pkg == "unittest"
        or main_file.endswith(("unittest\\__main__.py", "unittest/__main__.py"))
    )
CAMPAIGNS = json.loads(
    (ROOT / "data/curated/campaigns.json").read_text(encoding="utf8")
)
BANKS = {
    "VIB": ("970441", "vib"),
    "Standard Chartered": ("970410", "standard chartered|scvn"),
    "MB": ("970422", "mb bank|mbbank|mb|quan doi"),
    "Vietcombank": ("970436", "vietcombank|vietcom bank|vcb|ngoai thuong"),
    "BIDV": ("970418", "bidv|dau tu va phat trien viet nam"),
    "VietinBank": ("970415", "vietinbank|vietin bank|ctg|cong thuong"),
    "Agribank": ("970405", "agribank|agri bank|nong nghiep"),
    "Techcombank": ("970407", "techcombank|tcb"),
    "ACB": ("970416", "acb|a chau"),
    "VPBank": ("970432", "vpbank|vp bank"),
    "TPBank": ("970423", "tpbank|tp bank"),
    "Sacombank": ("970403", "sacombank|stb"),
    "SHB": ("970443", "shb|sai gon ha noi"),
    "HDBank": ("970437", "hdbank|hd bank"),
    "OCB": ("970448", "ocb|phuong dong"),
    "MSB": ("970426", "msb|maritime bank|hang hai"),
    "LPBank": ("970449", "lpbank|lienvietpostbank|loc phat"),
    "SeABank": ("970440", "seabank|sea bank|dong nam a"),
    "Eximbank": ("970431", "eximbank|xuat nhap khau"),
    "Nam A Bank": ("970428", "nam a bank|namabank"),
    "ABBANK": ("970425", "abbank|an binh"),
    "PVcomBank": ("970412", "pvcombank|dai chung"),
    "BVBank": ("970454", "bvbank|ban viet|vietcapitalbank"),
    "Shinhan Bank": ("970424", "shinhan bank|shinhan"),
    "CAKE": ("546034", "cake by vpbank"),
    "Timo": ("963388", "timo"),
    "Saigonbank": ("970400", "saigonbank|sai gon cong thuong|sgb"),
    "DongABank": ("970406", "dong a bank|dongabank|vikki"),
    "GPBank": ("970408", "gpbank"),
    "BacABank": ("970409", "bac a bank|bacabank"),
    "OceanBank": ("970414", "oceanbank|mbv"),
    "NCB": ("970419", "ncb"),
    "VietABank": ("970427", "vietabank|viet a bank"),
    "SCB": ("970429", "scb"),
    "PGBank": ("970430", "pgbank|pg bank"),
    "VietBank": ("970433", "vietbank"),
    "Indovina Bank": ("970434", "indovina|ivb"),
    "BaoVietBank": ("970438", "baovietbank|bao viet bank"),
    "PublicBank": ("970439", "public bank|publicbank"),
    "CBBank": ("970444", "cbbank|vcbneo"),
    "Co-opBank": ("970446", "coopbank|co-opbank"),
    "KienLongBank": ("970452", "kienlongbank|kien long bank"),
    "Woori Bank": ("970457", "woori bank|wooribank"),
    "UOB": ("970458", "uob"),
    "HSBC": ("458761", "hsbc"),
}
BY_BIN = {value[0]: name for name, value in BANKS.items()}
_CONTEXTUAL_BANK_PHRASES = frozenset(
    {
        "quan doi",
        "ngoai thuong",
        "ngoi thuong",
        "dau tu va phat trien viet nam",
        "cong thuong",
        "nong nghiep",
        "a chau",
        "phuong dong",
        "hang hai",
        "loc phat",
        "dong nam a",
        "xuat nhap khau",
        "an binh",
        "dai chung",
        "ban viet",
        "sai gon ha noi",
        "sai gon cong thuong",
    }
)
_ALL_BANK_PATTERN = "|".join(v[1] for v in BANKS.values()) + "|ngoi thuong"
BANK_RE = re.compile(r"\b(?:" + _ALL_BANK_PATTERN + r")\b")
NUMBER = re.compile(r"(?<!\w)(?:ct1111|[0-9](?:[. \t-]*[0-9]){3,18})(?!\w)")
LABEL = r"(?:stk|so tk|so tai khoan|tai khoan|tk|so hieu tai khoan)"
BANK_PREFIX = re.compile(r"\b(?:ngan hang|nh|tmcp)\b[^\n]{0,55}$")
_SAME_LINE_BANK_CTX = re.compile(r"\b(?:ngan hang|nh|tmcp)\b[^\n]{0,45}$")
Image.MAX_IMAGE_PIXELS = 16_000_000


def _match_bank_name(token: str) -> str:
    if token == "ngoi thuong":
        return "Vietcombank"
    return next(k for k, v in BANKS.items() if re.fullmatch(v[1], token))


def _find_banks(s: str) -> list[tuple[int, int, str]]:
    found: list[tuple[int, int, str]] = []
    for m in BANK_RE.finditer(s):
        tok = m[0]
        if tok in _CONTEXTUAL_BANK_PHRASES:
            line_start = s.rfind("\n", 0, m.start()) + 1
            if not _SAME_LINE_BANK_CTX.search(s[line_start : m.start()]):
                continue
        found.append((m.start(), m.end(), _match_bank_name(tok)))
    return found


def _section_banks(s: str) -> list[tuple[int, str | None]]:
    """Track section headers like '2. TAI KHOAN TAI VIETCOMBANK' with no digits."""
    events: list[tuple[int, str | None]] = []
    pos = 0
    for line in s.splitlines(keepends=True):
        clean = line.strip()
        if clean:
            if re.search(r"\b(?:kho bac|tien mat)\b", clean):
                events.append((pos, None))
            elif re.search(r"\btai khoan\b", clean) and not re.search(r"\d{4,}", clean):
                line_banks = _find_banks(clean)
                if len({b for _, _, b in line_banks}) == 1:
                    events.append((pos, line_banks[0][2]))
        pos += len(line)
    return events


def fold(s):
    return "".join(
        c
        for c in unicodedata.normalize(
            "NFD", s.lower().replace("Đ", "d").replace("đ", "d")
        )
        if not unicodedata.combining(c)
    )


def words(s):
    return " " + " ".join(re.findall(r"[a-z0-9]+", fold(s))) + " "


def extract(text):
    s = fold(text)
    banks = _find_banks(s)
    sec_events = _section_banks(s)
    num_matches = list(NUMBER.finditer(s))
    consumed_until = -1
    used_banks: set[int] = set()
    result = []
    for idx, m in enumerate(num_matches):
        prev_num_end = num_matches[idx - 1].end() if idx > 0 else 0
        next_num_start = (
            num_matches[idx + 1].start() if idx + 1 < len(num_matches) else len(s)
        )
        left = s[max(0, m.start() - 70) : m.start()]
        right = s[m.end() : m.end() + 40]
        if re.search(r"\d/\W*$", left) or re.match(r"^\W*/\d", right):
            continue
        if re.search(
            r"(?:sdt|lien he|hotline|zalo|dien thoai|nam|ngay|thang|lh|ma don vi|quan he ngan sach|mst|ma so thue|phong)\W*$",
            left,
        ):
            continue
        labeled = bool(
            re.search(
                r"\b" + LABEL + r"\b(?:\W|la\b|so\b|vnd\b|usd\b)*$",
                left,
            )
        )
        if re.match(r"^\s*\(\s*(?:vnd|usd)\s*\)", right) and labeled:
            pass
        elif re.match(r"^\s*(?:trieu|ty|nghin|dong|d|tuoi)\b", right) or (
            re.match(r"^\s*vnd\b", right) and not labeled
        ):
            continue
        if re.match(r"^\d{1,2}-\d{1,2}-(?:19|20)\d{2}$", m[0]) and not labeled:
            continue
        if re.search(r"^[^\n]{0,45}\bkho bac\b", right):
            continue

        neighbors = []
        for b_idx, (start, end, bank) in enumerate(banks):
            if b_idx in used_banks:
                continue
            if end <= m.start() and start <= consumed_until:
                continue
            if start < prev_num_end or end > next_num_start:
                continue
            if end <= m.start():
                gap = s[end : m.start()]
                if "\n" in gap and idx > 0 and "\n" not in s[prev_num_end:start]:
                    continue
            else:
                gap = s[m.end() : start]
                if (
                    "\n" in gap
                    and idx + 1 < len(num_matches)
                    and "\n" not in s[end:next_num_start]
                ):
                    continue
            if len(gap) <= 40 and re.fullmatch(
                r"(?:\W|tai\b|ngan hang\b|nh\b|tmcp\b|vnd\b|usd\b|" + LABEL + r"\b)*",
                gap,
            ):
                same_line = 0 if "\n" not in gap else 1
                neighbors.append((same_line, len(gap), b_idx, bank))

        bank = ""
        if neighbors:
            _, _, chosen_idx, bank = min(neighbors)
            used_banks.add(chosen_idx)

        if labeled and not bank:
            # A column of bank logos can interleave with the selected banking form in OCR.
            explicit = re.search(
                r"\bngan hang\s+("
                + BANK_RE.pattern
                + r")\s*(?:usd\s*|vnd\s*)?"
                + LABEL
                + r"\W*$",
                left,
            )
            if explicit:
                bank = _match_bank_name(explicit[1])
        if labeled and not bank:
            window_end = min(next_num_start, m.end() + 180)
            for b_idx, (start, end, candidate) in enumerate(banks):
                if b_idx in used_banks:
                    continue
                if m.end() <= start < window_end:
                    line_start = max(m.end(), s.rfind("\n", m.end(), start) + 1)
                    if BANK_PREFIX.search(s[line_start:start]):
                        bank = candidate
                        used_banks.add(b_idx)
                        line_end = s.find("\n", end)
                        consumed_until = max(
                            consumed_until, len(s) if line_end == -1 else line_end
                        )
                        break
        if labeled and not bank:
            sec_bank = None
            for ev_pos, ev_bank in sec_events:
                if ev_pos <= m.start():
                    sec_bank = ev_bank
                else:
                    break
            if sec_bank:
                bank = sec_bank
        if labeled and not bank and len({b for _, _, b in banks}) == 1:
            for start, _end, candidate in banks:
                context = s[max(0, start - 55) : start]
                if abs(start - m.start()) <= 160 and BANK_PREFIX.search(context):
                    bank = candidate
                    break
        if not (labeled or bank or m[0] == "ct1111"):
            continue
        number = re.sub(r"\D", "", m[0])
        if m[0] == "ct1111":
            number, bank = "111602391111", bank or "VietinBank"
        if (bank, number) not in result:
            result.append((bank, number))
    return result


def tlv(raw):
    fields = {}
    while raw:
        if len(raw) < 4 or not raw[:4].isdigit():
            raise ValueError
        tag, size = raw[:2], int(raw[2:4])
        if tag in fields or len(raw) < 4 + size:
            raise ValueError
        fields[tag] = raw[4 : 4 + size]
        raw = raw[4 + size :]
    return fields


def parse_qr(raw):
    if not raw.startswith(b"000201"):
        return None, "QR ngoài định dạng VietQR hỗ trợ."
    if raw[-8:-4] != b"6304" or raw[-4:].upper() != b"%04X" % binascii.crc_hqx(
        raw[:-4], 0xFFFF
    ):
        return None, "CRC-16 sai hoặc thiếu. Hãy kiểm tra lại ảnh QR."
    try:
        data = tlv(raw)
        group = tlv(data[b"38"])
        if group[b"00"] != b"A000000727" or group[b"02"] != b"QRIBFTTA":
            return None, "Chỉ hỗ trợ VietQR chuyển đến số tài khoản."
        if (
            data[b"53"] != b"704"
            or data[b"58"] != b"VN"
            or data.get(b"01", b"11") not in (b"11", b"12")
        ):
            raise ValueError
        info = tlv(group[b"01"])
        bank = BY_BIN.get(info[b"00"].decode("ascii"))
        number = info[b"01"]
        if not bank:
            return None, "Mã ngân hàng chưa có trong bảng BIN của bản demo."
        if not re.fullmatch(rb"[0-9]{4,19}", number):
            return None, "Định dạng số tài khoản QR chưa được hỗ trợ."
        return (bank, number.decode()), ""
    except (ValueError, KeyError):
        return None, "Cấu trúc VietQR không hợp lệ hoặc chưa được hỗ trợ."


def open_image(blob):
    try:
        with Image.open(io.BytesIO(blob), formats=["PNG", "JPEG", "WEBP"]) as im:
            if im.width * im.height > Image.MAX_IMAGE_PIXELS:
                raise ValueError
            return ImageOps.exif_transpose(im).copy()
    except (OSError, ValueError, Image.DecompressionBombError, SyntaxError) as exc:
        raise ValueError("Ảnh không hợp lệ hoặc vượt 16 triệu điểm ảnh.") from exc


def decode_image(im):
    gray = ImageOps.grayscale(im)
    codes = zxingcpp.read_barcodes(gray, formats=zxingcpp.BarcodeFormat.QRCode)
    if not codes:
        codes = zxingcpp.read_barcodes(
            ImageOps.autocontrast(gray), formats=zxingcpp.BarcodeFormat.QRCode
        )
    if not codes:
        return [], ["Không đọc được QR. Thử tải ảnh rõ hơn hoặc dán STK vào ô văn bản."]
    accounts, warnings = [], []
    for code in codes:
        pair, warning = parse_qr(code.bytes)
        if warning:
            warnings.append(warning)
        elif pair not in accounts:
            accounts.append(pair)
    return accounts, warnings


def decode(image):
    with open_image(image) as im:
        return decode_image(im)


def analyze(
    text,
    image=None,
    *,
    scanned=None,
    records=None,
    similar_id=None,
    typed_accounts=None,
    ocr_accounts=None,
):
    catalog = CAMPAIGNS if records is None else records
    if typed_accounts is None and ocr_accounts is None:
        explicit_typed = extract(text)
        extracted_ocr = []
        typed = explicit_typed
    else:
        explicit_typed = list(typed_accounts or [])
        extracted_ocr = list(ocr_accounts or [])
        typed = []
        for pair in explicit_typed + extracted_ocr:
            if pair not in typed:
                typed.append(pair)
    qrs, warnings = (
        scanned if scanned is not None else (decode(image) if image else ([], []))
    )
    norm = words(text)
    matches = []
    for row in catalog:
        terms = [
            next((t for t in group if words(t) in norm), None)
            for group in row["anchors"]
        ]
        if row.get("anchors") and all(terms):
            matches.append((row, terms))
    row, terms = matches[0] if len(matches) == 1 else (None, [])
    confirmed_campaign = len(matches) == 1
    if not matches and similar_id:
        row = next((r for r in catalog if r["id"] == similar_id), None)
        if row:
            warnings.append(
                "Nội dung gần giống một nguồn đã lưu. Hãy kiểm tra đúng chiến dịch."
            )
    if len(matches) > 1:
        warnings.append("Có nhiều chiến dịch trong bài. Hãy tách từng chiến dịch.")
    accounts = typed + qrs
    if any(not bank for bank, _ in typed):
        warnings.append(
            "Thiếu hoặc chưa nhận diện được ngân hàng. Ghi tên ngân hàng bên cạnh STK."
        )

    def covers(r):
        return all([b, n] in r["accounts"] for b, n in accounts)

    shared = any(covers(r) for r in catalog)
    conflict = False
    if explicit_typed and qrs and not shared:
        conflict = any(
            not any(n == m and (not b or b == q) for b, n in explicit_typed)
            for q, m in qrs
        )
    elif extracted_ocr and qrs and not shared:
        complete_ocr = [(b, n) for b, n in extracted_ocr if b]
        if complete_ocr:
            overlap = any(
                any(b == q and n == m for b, n in complete_ocr) for q, m in qrs
            )
            if not overlap or (
                len(qrs) == 1 and any((b, n) not in qrs for b, n in complete_ocr)
            ):
                conflict = True
    if conflict:
        warnings.append("Tài khoản trong chữ và QR không trùng nhau.")
    if confirmed_campaign and row and any(b and [b, n] not in row["accounts"] for b, n in accounts):
        status = "DIFFERENT"
    elif conflict:
        status = "CONFLICT"
    elif not matches and not row:
        status = "UNVERIFIED"
    elif (not confirmed_campaign and row) or warnings:
        status = "REVIEW"
    elif confirmed_campaign and row and accounts and covers(row):
        status = "MATCH"
    else:
        status = "REVIEW"
    if not accounts and not warnings:
        warnings.append(
            "Chưa thấy STK. Thử nhập theo mẫu “STK 0000000000 MB” hoặc tải ảnh QR."
        )
    bank_mismatch = bool(
        confirmed_campaign
        and row
        and any(
            bank and bank != refbank and number == refno
            for bank, number in accounts
            for refbank, refno in row["accounts"]
            if [bank, number] not in row["accounts"]
        )
    )
    if bank_mismatch:
        warnings.append(
            "Cùng số tài khoản nhưng khác mã ngân hàng (BIN) với nguồn. Tạm dừng chuyển tiền để xác minh."
        )
    return {
        "status": status,
        "campaign": row,
        "terms": terms,
        "text_accounts": typed,
        "qr_accounts": qrs,
        "bank_mismatch": bank_mismatch,
        "warnings": warnings,
        "references": [r["title"] for r in catalog if accounts and covers(r)]
        if not row
        else [],
    }
