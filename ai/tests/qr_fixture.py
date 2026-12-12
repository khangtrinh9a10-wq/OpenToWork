import binascii
import io

import qrcode


def sample():
    # Synthetic all-zero account for local decoder demonstrations only.
    def field(tag, value):
        return f"{tag}{len(value):02d}{value}"

    account = field("00", "970422") + field("01", "0000000000")
    merchant = (
        field("00", "A000000727") + field("01", account) + field("02", "QRIBFTTA")
    )
    raw = "000201010211" + field("38", merchant) + "53037045802VN6304"
    payload = raw + f"{binascii.crc_hqx(raw.encode(), 0xFFFF):04X}"
    data = io.BytesIO()
    qrcode.make(payload).save(data, format="PNG")
    return data.getvalue()
