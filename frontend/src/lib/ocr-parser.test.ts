import assert from "node:assert/strict";
import test from "node:test";
import {
  extractUrlsFromText,
  getUrlDomain,
  isStandaloneUrlText,
  normalizeViLabelKey,
  parseStructuredOcr,
  stripTrackingParamsForPreview,
} from "./utils";

test("parses Hope Vietcombank QR OCR strings preserving QUY HY VONG and masked prefix 001****602", () => {
  // Tier-1 clean label + masked STK + QR account must NOT leak QR full number into OCR card
  const t1 = "VIETCOMBANK\nTên chủ TK: QUY HY VONG\nSố tài khoản: 001****602\nVietQR NAPAS 247";
  const res1 = parseStructuredOcr(t1, [
    { source: "QR", bank_name: "Vietcombank", normalized_stk: "0011007300602" },
  ]);
  assert.equal(res1.isAmbiguousMultiSource, false);
  assert.equal(res1.provider, "Vietcombank");
  assert.equal(res1.accountName, "QUY HY VONG");
  assert.equal(res1.accountNumber, "001****602");

  // Tier-2 garbled label "Tên ch TK: QUY HY VONG"
  const t2 = "Vietcombank\nTên ch TK: QUY HY VONG\nSố TK: 001****602";
  const res2 = parseStructuredOcr(t2, []);
  assert.equal(res2.accountName, "QUY HY VONG");
  assert.equal(res2.accountNumber, "001****602");

  // Narrow garbled "Tên chú TK", NFD decomposed Unicode, fullwidth colon, multiline value
  const nfd = "Te\u0302n chu\u0309 TK\uFF1A Qu\u1ef9 Hy V\u1ecdng\nNg\u00e2n h\u00e0ng: Vietcombank";
  const resNfd = parseStructuredOcr(nfd, []);
  assert.equal(resNfd.accountName, "Qu\u1ef9 Hy V\u1ecdng");

  const multiLine = "Vietcombank\nTên chủ tài khoản:\nQuỹ Hy Vọng\nSố tài khoản: 001****602";
  const resMulti = parseStructuredOcr(multiLine, []);
  assert.equal(resMulti.accountName, "Quỹ Hy Vọng");
  assert.equal(normalizeViLabelKey(resMulti.accountName ?? ""), "quy hy vong");

  const typoChu = "Vietcombank\nTên chú TK - QUY HY VONG";
  assert.equal(parseStructuredOcr(typoChu, []).accountName, "QUY HY VONG");
});

test("rejects uppercase headings, bank names, hotlines, dates, amounts, and blank images", () => {
  const noiseOcr = [
    "THÔNG TIN CHUYỂN KHOẢN",
    "NỘI DUNG CHUYỂN KHOẢN",
    "GY BANTRUNG UONG",
    "VIETCOMBANK",
    "NAPAS 247",
    "Hỗ trợ liên hệ: 0901234567",
    "Hotline: 19001234",
    "Ngày 12/12/2026",
    "Số tiền: 500.000 VNĐ",
  ].join("\n");
  const res = parseStructuredOcr(noiseOcr, []);
  assert.equal(res.accountName, null);
  assert.equal(res.accountNumber, null);

  // Typed text account from Mẫu 3 must NOT bleed into OCR block when OCR text has a different STK
  const crossSource = parseStructuredOcr("Ngân hàng MB Bank\nSTK: 0000000002", [
    { source: "TEXT", bank_name: "MB Bank", normalized_stk: "2022" },
    { source: "OCR", bank_name: "MB", normalized_stk: "0000000002" },
  ]);
  assert.equal(crossSource.accountNumber, "0000000002");

  // Bad CRC QR must never be used in OCR block
  const badCrc = parseStructuredOcr("MB Bank\nTên chủ TK: NGUYEN VAN A", [
    { source: "QR", bank_name: "MB", normalized_stk: "0000000001", qr_crc_valid: false },
  ]);
  assert.equal(badCrc.accountNumber, null);
});

test("marks multi-account or multi-bank OCR ambiguous regardless of order", () => {
  const vcbFirst = "Vietcombank\nSTK: 0011007300602\nTPBank\nSTK: 73007300602";
  const tpFirst = "TPBank\nSTK: 73007300602\nVietcombank\nSTK: 0011007300602";
  for (const txt of [vcbFirst, tpFirst]) {
    const res = parseStructuredOcr(txt, []);
    assert.equal(res.isAmbiguousMultiSource, true);
    assert.equal(res.provider, null);
    assert.equal(res.accountName, null);
    assert.equal(res.accountNumber, null);
  }
});

test("extracts single/multi URLs, cleans tracking params, and separates per-image OCR", () => {
  const cleanUrl = "https://thiennguyen.app/donate-target/9000123456789012345";
  const trackingUrl = `${cleanUrl}?fbclid=demo_token&utm_source=facebook#top`;
  assert.equal(isStandaloneUrlText(trackingUrl), true);
  assert.equal(getUrlDomain(trackingUrl), "thiennguyen.app");
  assert.equal(stripTrackingParamsForPreview(trackingUrl), cleanUrl);

  const multi = "Xem https://vnexpress.net/a.html và https://tuoitre.vn/b.htm";
  assert.equal(isStandaloneUrlText(multi), false);
  assert.deepEqual(extractUrlsFromText(multi), [
    "https://vnexpress.net/a.html",
    "https://tuoitre.vn/b.htm",
  ]);

  // P0-5: Per-image parsing keeps Image A holder separate from Image B STK
  const pageA = parseStructuredOcr("Tên chủ TK: NGUYEN VAN A", []);
  const pageB = parseStructuredOcr("STK: 0000000001 - MB", [
    { source: "OCR", bank_name: "MB", normalized_stk: "0000000001" },
  ]);
  assert.equal(pageA.accountName, "NGUYEN VAN A");
  assert.equal(pageA.accountNumber, null);
  assert.equal(pageB.accountName, null);
  assert.equal(pageB.accountNumber, "0000000001");
});

test("MoMo unlabeled adjacent OCR name rule: positive match and strict negative controls", () => {
  // Positive: single MoMo wallet evidence + 1 masked line + single valid name immediately above
  const momoOcr = "Ví MoMo\nNGUYEN VAN MAU\n090****123\nQuét mã để chuyển tiền";
  const okMomo = parseStructuredOcr(momoOcr, [], {
    qrObservationsForPage: [{ account_kind: "WALLET", provider_hint: "MoMo", status_code: "UNSUPPORTED_WALLET_IDENTIFIER" }],
  });
  assert.equal(okMomo.provider, "MoMo");
  assert.equal(okMomo.accountName, "NGUYEN VAN MAU");
  assert.equal(okMomo.accountNameUnverified, true);
  assert.equal(okMomo.accountNumber, "090****123");

  // Negative controls: heading/logo/slogan/hotline/digits/multiple recipients/non-MoMo bank
  const negativeCases = [
    "MoMo\nQUÉT MÃ\n090****123",
    "MoMo\nHotline 19001234\n090****123",
    "MoMo\nNGUYEN VAN A 123\n090****123",
    "MoMo\nNGUYEN VAN A\n090****123\nTRAN THI B\n091****456",
    "Vietcombank\nNGUYEN VAN MAU\n001****602",
  ];
  for (const txt of negativeCases) {
    const res = parseStructuredOcr(txt, []);
    assert.equal(res.accountName, null);
  }
});
