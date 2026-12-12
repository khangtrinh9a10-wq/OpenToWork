import binascii
import hashlib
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
WALLET_BINS = {
    "971025": "MoMo",
}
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
NUMBER = re.compile(r"(?<!\w)[0-9](?:[. \t-]*[0-9]){3,18}(?!\w)")
LABEL = r"(?:stk|so tk|so tai khoan|tai khoan|tk|so hieu tai khoan)"
_EXCLUDED_NUM_LABEL = (
    r"(?:"
    r"ma don hang|don hang|ma hoa don|hoa don|ma giao dich|ma gd|ma tham chieu|ma don|"
    r"hotline|tong dai|sdt|so dien thoai|dien thoai|lien he|zalo|fax|tel|lh|"
    r"ngay|thang|(?<!\bviet\s)(?<!\bmien\s)(?<!\bdong\s)(?<!\btay\s)(?<!\bha\s)(?<!\bquang\s)nam|"
    r"ma don vi|quan he ngan sach|mst|ma so thue|phong|"
    r"ma code|order|invoice|ref|cccd|cmnd|so tien|muc tieu|da nhan|so du tai khoan|so du"
    r")"
)
_EXCLUDED_NUM_LABEL_RE = re.compile(r"\b" + _EXCLUDED_NUM_LABEL + r"\b")
_POS_LABEL_RE = re.compile(r"\b" + LABEL + r"\b")
_CLAUSE_SEP_RE = re.compile(r"[\n;•|]|(?<!\d)[.,](?!\d)")
_CARD_META_LINE_RE = re.compile(
    r"^(?:\W|ten chu tai khoan|ten chu tk|chu tai khoan|chu tk|ten tai khoan|ten tk|"
    r"nguoi thu huong|nguoi nhan|don vi thu huong|chi nhanh|pgd|phong giao dich|"
    r"loai tien|vnd|usd|vietqr|napas|247|" + LABEL + r"\b)*$"
)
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


def _is_card_meta_line(line: str) -> bool:
    clean = line.strip()
    if not clean:
        return True
    if _CARD_META_LINE_RE.fullmatch(clean):
        return True
    return bool(
        re.match(
            r"^(?:ten chu tai khoan|ten chu tk|chu tai khoan|chu tk|ten tai khoan|ten tk|"
            r"nguoi thu huong|nguoi nhan|don vi thu huong|chi nhanh|pgd|phong giao dich|"
            r"loai tien|noi dung)\s*[:\-]\s*[^\n]*$",
            clean,
        )
        and not re.search(r"\d{4,}", clean)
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
        clause_start = prev_num_end
        for sep_m in _CLAUSE_SEP_RE.finditer(s, prev_num_end, m.start()):
            clause_start = sep_m.end()
        clause_left = s[clause_start : m.start()]
        last_excl = None
        for em in _EXCLUDED_NUM_LABEL_RE.finditer(clause_left):
            last_excl = em
        last_pos = None
        for pm in _POS_LABEL_RE.finditer(clause_left):
            last_pos = pm
        if last_excl is not None and (last_pos is None or last_excl.end() >= last_pos.end()):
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
            # Same-block bank header above holder/branch lines (e.g. "Sacombank\nTên chủ TK: ...\nSố TK: ...").
            min_start = max(prev_num_end, m.start() - 220)
            for b_idx in range(len(banks) - 1, -1, -1):
                if b_idx in used_banks:
                    continue
                start, end, candidate = banks[b_idx]
                if end > m.start() or start < min_start or start <= consumed_until:
                    continue
                bank_line_start = s.rfind("\n", 0, start) + 1
                bank_line_end = s.find("\n", end)
                bank_line = s[bank_line_start : (len(s) if bank_line_end == -1 else bank_line_end)].strip()
                between = s[end : m.start()]
                if re.search(r"\b(?:kho bac|tien mat)\b", bank_line + "\n" + between):
                    break
                # Bank line should be a concise bank header/label line (not narrative prose with other banks).
                bank_line_stripped = re.sub(
                    r"\b(?:" + _ALL_BANK_PATTERN + r"|ngoi thuong)\b",
                    " ",
                    bank_line,
                )
                is_bank_header_line = bool(
                    len(bank_line) <= 75
                    and (
                        BANK_PREFIX.search(s[max(bank_line_start, start - 55) : start])
                        or re.fullmatch(
                            r"(?:\W|ngan hang|nh|tmcp|vietqr|napas|247|bank|chi nhanh|vnd|usd|tai)*",
                            bank_line_stripped,
                        )
                    )
                )
                if not is_bank_header_line:
                    continue
                lines_between = between.splitlines()
                if len(lines_between) <= 4 and all(
                    _is_card_meta_line(ln) for ln in lines_between
                ):
                    bank = candidate
                    used_banks.add(b_idx)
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
        if not (labeled or bank):
            continue
        number = re.sub(r"\D", "", m[0])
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


def _target_digest(prefix: str, bin_code: str, raw_id: str) -> str:
    return hashlib.sha256(f"{prefix}:{bin_code}:{raw_id}".encode()).hexdigest()[:12]


def parse_qr_observation(
    raw: bytes,
    *,
    source_id: str = "raw:0",
    channel: str = "CAMERA_RAW",
    file_index: int | None = None,
    qr_index: int = 0,
):
    obs = {
        "observation_id": f"{source_id}:qr:{qr_index}",
        "source_id": source_id,
        "channel": channel,
        "file_index": file_index,
        "qr_index": qr_index,
        "payload_type": "NON_PAYMENT_TEXT",
        "account_kind": "NONE",
        "decoded": True,
        "crc_valid": None,
        "status_code": "NON_PAYMENT_QR",
        "reason": "",
        "bank_bin": None,
        "bank_name": None,
        "provider_hint": None,
        "service_code": None,
        "normalized_stk": None,
        "masked_identifier": None,
        "target_key": None,
    }
    if not raw.startswith(b"000201"):
        decoded_text = raw.decode("utf-8", "ignore").strip()
        if re.match(r"https?://", decoded_text, re.IGNORECASE):
            obs["payload_type"] = "NON_PAYMENT_URL"
            obs["reason"] = (
                "Mã QR chứa liên kết web, không phải mã thanh toán VietQR "
                "(hệ thống không tự mở liên kết trong mã)."
            )
        else:
            obs["payload_type"] = "NON_PAYMENT_TEXT"
            obs["reason"] = "QR ngoài định dạng VietQR hỗ trợ."
        return obs, None, obs["reason"]
    if (
        len(raw) < 12
        or raw[-8:-4] != b"6304"
        or raw[-4:].upper() != b"%04X" % binascii.crc_hqx(raw[:-4], 0xFFFF)
    ):
        obs["payload_type"] = "MALFORMED_EMV"
        obs["crc_valid"] = False
        obs["status_code"] = "INVALID_CRC"
        obs["reason"] = "CRC-16 sai hoặc thiếu. Hãy kiểm tra lại ảnh QR."
        return obs, None, obs["reason"]
    try:
        data = tlv(raw)
        if (
            data[b"53"] != b"704"
            or data[b"58"] != b"VN"
            or data.get(b"01", b"11") not in (b"11", b"12")
        ):
            raise ValueError
        group = tlv(data[b"38"])
        guid = group[b"00"]
        service_bytes = group[b"02"]
        service_code = service_bytes.decode("ascii", "ignore") or None
        if guid != b"A000000727" or service_bytes != b"QRIBFTTA":
            obs["payload_type"] = "VIETQR_OTHER"
            obs["crc_valid"] = True
            obs["service_code"] = service_code
            obs["status_code"] = "UNSUPPORTED_SERVICE_CODE"
            obs["reason"] = "Chỉ hỗ trợ VietQR chuyển đến số tài khoản."
            return obs, None, obs["reason"]
        info = tlv(group[b"01"])
        bin_code = info[b"00"].decode("ascii")
        raw_id_bytes = info[b"01"]
        raw_id = raw_id_bytes.decode("ascii")
        if not raw_id:
            raise ValueError
        obs["crc_valid"] = True
        obs["bank_bin"] = bin_code
        obs["service_code"] = "QRIBFTTA"

        if bin_code in WALLET_BINS:
            provider = WALLET_BINS[bin_code]
            obs.update(
                {
                    "payload_type": "WALLET_VIETQR",
                    "account_kind": "WALLET",
                    "status_code": "UNSUPPORTED_WALLET_IDENTIFIER",
                    "bank_name": None,
                    "provider_hint": provider,
                    "normalized_stk": None,
                    "masked_identifier": f"Ví {provider} (định danh đã che)",
                    "target_key": f"WALLET:{bin_code}:{_target_digest('WALLET', bin_code, raw_id)}",
                    "reason": "Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này.",
                }
            )
            return obs, None, f"Đã đọc QR ({provider} theo ảnh/mã), chưa hỗ trợ đối chiếu định danh ví này."

        bank = BY_BIN.get(bin_code)
        if bank:
            if re.fullmatch(rb"[0-9]{4,19}", raw_id_bytes):
                obs.update(
                    {
                        "payload_type": "VIETQR_ACCOUNT",
                        "account_kind": "BANK_ACCOUNT",
                        "status_code": "PARSED_BANK_ACCOUNT",
                        "bank_name": bank,
                        "provider_hint": bank,
                        "normalized_stk": raw_id,
                        "masked_identifier": None,
                        "target_key": f"BANK:{bin_code}:{raw_id}",
                        "reason": "",
                    }
                )
                return obs, (bank, raw_id), ""
            obs.update(
                {
                    "payload_type": "WALLET_VIETQR",
                    "account_kind": "WALLET",
                    "status_code": "UNSUPPORTED_WALLET_IDENTIFIER",
                    "bank_name": bank,
                    "provider_hint": bank,
                    "normalized_stk": None,
                    "masked_identifier": "Định danh không phải STK số (đã che)",
                    "target_key": f"OTHER:{bin_code}:{_target_digest('OTHER', bin_code, raw_id)}",
                    "reason": "Đã đọc QR, chưa hỗ trợ đối chiếu định danh dạng chữ-số này.",
                }
            )
            return obs, None, obs["reason"]

        if not re.fullmatch(rb"[0-9]{4,19}", raw_id_bytes):
            obs.update(
                {
                    "payload_type": "WALLET_VIETQR",
                    "account_kind": "WALLET",
                    "status_code": "UNSUPPORTED_WALLET_IDENTIFIER",
                    "bank_name": None,
                    "provider_hint": None,
                    "normalized_stk": None,
                    "masked_identifier": "Định danh ví chưa hỗ trợ (đã che)",
                    "target_key": f"UNKNOWN:{bin_code}:{_target_digest('UNKNOWN', bin_code, raw_id)}",
                    "reason": "Đã đọc QR, chưa hỗ trợ đối chiếu định danh ví này.",
                }
            )
            return obs, None, obs["reason"]

        obs.update(
            {
                "payload_type": "VIETQR_OTHER",
                "account_kind": "UNKNOWN",
                "status_code": "UNKNOWN_BIN",
                "bank_name": None,
                "provider_hint": None,
                "normalized_stk": None,
                "masked_identifier": "Mã ngân hàng chưa hỗ trợ (đã che)",
                "target_key": f"UNKNOWN_BIN:{bin_code}:{_target_digest('UNKNOWN_BIN', bin_code, raw_id)}",
                "reason": "Mã ngân hàng chưa có trong bảng BIN của bản demo.",
            }
        )
        return obs, None, obs["reason"]
    except (ValueError, KeyError, UnicodeDecodeError):
        obs["payload_type"] = "MALFORMED_EMV"
        obs["account_kind"] = "NONE"
        obs["crc_valid"] = True
        obs["status_code"] = "MALFORMED_VIETQR"
        obs["reason"] = "Cấu trúc VietQR không hợp lệ hoặc chưa được hỗ trợ."
        return obs, None, obs["reason"]


def parse_qr(raw):
    _obs, pair, warning = parse_qr_observation(raw)
    return pair, warning


def open_image(blob):
    try:
        with Image.open(io.BytesIO(blob), formats=["PNG", "JPEG", "WEBP"]) as im:
            if im.width * im.height > Image.MAX_IMAGE_PIXELS:
                raise ValueError
            return ImageOps.exif_transpose(im).copy()
    except (OSError, ValueError, Image.DecompressionBombError, SyntaxError) as exc:
        raise ValueError("Ảnh không hợp lệ hoặc vượt 16 triệu điểm ảnh.") from exc


def decode_image_observations(im, *, source_id: str = "img:0", file_index: int = 0):
    gray = ImageOps.grayscale(im)
    codes = zxingcpp.read_barcodes(gray, formats=zxingcpp.BarcodeFormat.QRCode)
    if not codes:
        codes = zxingcpp.read_barcodes(
            ImageOps.autocontrast(gray), formats=zxingcpp.BarcodeFormat.QRCode
        )
    if not codes:
        return [], ["Không đọc được QR. Thử tải ảnh rõ hơn hoặc dán STK vào ô văn bản."], []
    accounts, warnings, observations = [], [], []
    for qr_index, code in enumerate(codes):
        obs, pair, warning = parse_qr_observation(
            code.bytes,
            source_id=source_id,
            channel="IMAGE",
            file_index=file_index,
            qr_index=qr_index,
        )
        observations.append(obs)
        if warning:
            warnings.append(warning)
        elif pair not in accounts:
            accounts.append(pair)
    return accounts, warnings, observations


def decode_image(im):
    accounts, warnings, _ = decode_image_observations(im)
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
