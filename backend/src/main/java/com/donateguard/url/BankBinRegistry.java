package com.donateguard.url;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class BankBinRegistry {

    public record BankInfo(String bin, String canonicalName) {}

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");

    private static final Map<String, BankInfo> BY_BIN = Map.ofEntries(
            Map.entry("970441", new BankInfo("970441", "VIB")),
            Map.entry("970410", new BankInfo("970410", "Standard Chartered")),
            Map.entry("970422", new BankInfo("970422", "MB")),
            Map.entry("970436", new BankInfo("970436", "Vietcombank")),
            Map.entry("970418", new BankInfo("970418", "BIDV")),
            Map.entry("970415", new BankInfo("970415", "VietinBank")),
            Map.entry("970405", new BankInfo("970405", "Agribank")),
            Map.entry("970407", new BankInfo("970407", "Techcombank")),
            Map.entry("970416", new BankInfo("970416", "ACB")),
            Map.entry("970432", new BankInfo("970432", "VPBank")),
            Map.entry("970423", new BankInfo("970423", "TPBank")),
            Map.entry("970403", new BankInfo("970403", "Sacombank")),
            Map.entry("970443", new BankInfo("970443", "SHB")),
            Map.entry("970437", new BankInfo("970437", "HDBank")),
            Map.entry("970448", new BankInfo("970448", "OCB")),
            Map.entry("970426", new BankInfo("970426", "MSB")),
            Map.entry("970449", new BankInfo("970449", "LPBank")),
            Map.entry("970440", new BankInfo("970440", "SeABank")),
            Map.entry("970431", new BankInfo("970431", "Eximbank")),
            Map.entry("970428", new BankInfo("970428", "Nam A Bank")),
            Map.entry("970425", new BankInfo("970425", "ABBANK")),
            Map.entry("970412", new BankInfo("970412", "PVcomBank")),
            Map.entry("970454", new BankInfo("970454", "BVBank")),
            Map.entry("970424", new BankInfo("970424", "Shinhan Bank")),
            Map.entry("546034", new BankInfo("546034", "CAKE")),
            Map.entry("963388", new BankInfo("963388", "Timo")),
            Map.entry("970400", new BankInfo("970400", "Saigonbank")),
            Map.entry("970406", new BankInfo("970406", "DongABank")),
            Map.entry("970408", new BankInfo("970408", "GPBank")),
            Map.entry("970409", new BankInfo("970409", "BacABank")),
            Map.entry("970414", new BankInfo("970414", "OceanBank")),
            Map.entry("970419", new BankInfo("970419", "NCB")),
            Map.entry("970427", new BankInfo("970427", "VietABank")),
            Map.entry("970429", new BankInfo("970429", "SCB")),
            Map.entry("970430", new BankInfo("970430", "PGBank")),
            Map.entry("970433", new BankInfo("970433", "VietBank")),
            Map.entry("970434", new BankInfo("970434", "Indovina Bank")),
            Map.entry("970438", new BankInfo("970438", "BaoVietBank")),
            Map.entry("970439", new BankInfo("970439", "PublicBank")),
            Map.entry("970444", new BankInfo("970444", "CBBank")),
            Map.entry("970446", new BankInfo("970446", "Co-opBank")),
            Map.entry("970452", new BankInfo("970452", "KienLongBank")),
            Map.entry("970457", new BankInfo("970457", "Woori Bank")),
            Map.entry("970458", new BankInfo("970458", "UOB")),
            Map.entry("458761", new BankInfo("458761", "HSBC")));

    private static final List<Map.Entry<String, String>> CODE_TO_BIN = List.of(
            Map.entry("mb", "970422"),
            Map.entry("mbb", "970422"),
            Map.entry("mbbank", "970422"),
            Map.entry("mb bank", "970422"),
            Map.entry("quan doi", "970422"),
            Map.entry("vcb", "970436"),
            Map.entry("vietcombank", "970436"),
            Map.entry("ngoai thuong", "970436"),
            Map.entry("bidv", "970418"),
            Map.entry("dau tu va phat trien", "970418"),
            Map.entry("ctg", "970415"),
            Map.entry("icb", "970415"),
            Map.entry("vietinbank", "970415"),
            Map.entry("cong thuong", "970415"),
            Map.entry("vba", "970405"),
            Map.entry("agribank", "970405"),
            Map.entry("nong nghiep", "970405"),
            Map.entry("tcb", "970407"),
            Map.entry("techcombank", "970407"),
            Map.entry("ky thuong", "970407"),
            Map.entry("acb", "970416"),
            Map.entry("a chau", "970416"),
            Map.entry("vpb", "970432"),
            Map.entry("vpbank", "970432"),
            Map.entry("viet nam thinh vuong", "970432"),
            Map.entry("tpb", "970423"),
            Map.entry("tpbank", "970423"),
            Map.entry("tien phong", "970423"),
            Map.entry("stb", "970403"),
            Map.entry("sacombank", "970403"),
            Map.entry("sai gon thuong tin", "970403"),
            Map.entry("shb", "970443"),
            Map.entry("sai gon ha noi", "970443"),
            Map.entry("hdb", "970437"),
            Map.entry("hdbank", "970437"),
            Map.entry("vib", "970441"),
            Map.entry("quoc te", "970441"),
            Map.entry("ocb", "970448"),
            Map.entry("phuong dong", "970448"),
            Map.entry("msb", "970426"),
            Map.entry("maritime", "970426"),
            Map.entry("hang hai", "970426"),
            Map.entry("lpb", "970449"),
            Map.entry("lpbank", "970449"),
            Map.entry("lienvietpostbank", "970449"),
            Map.entry("loc phat", "970449"),
            Map.entry("seab", "970440"),
            Map.entry("seabank", "970440"),
            Map.entry("dong nam a", "970440"),
            Map.entry("eib", "970431"),
            Map.entry("eximbank", "970431"),
            Map.entry("nab", "970428"),
            Map.entry("nam a", "970428"),
            Map.entry("namabank", "970428"),
            Map.entry("abb", "970425"),
            Map.entry("abbank", "970425"),
            Map.entry("an binh", "970425"),
            Map.entry("pvcb", "970412"),
            Map.entry("pvcombank", "970412"),
            Map.entry("bvb", "970454"),
            Map.entry("bvbank", "970454"),
            Map.entry("ban viet", "970454"),
            Map.entry("shbvn", "970424"),
            Map.entry("shinhan", "970424"),
            Map.entry("cake", "546034"),
            Map.entry("timo", "963388"),
            Map.entry("sgb", "970400"),
            Map.entry("saigonbank", "970400"),
            Map.entry("sai gon cong thuong", "970400"),
            Map.entry("scb", "970429"),
            Map.entry("scvn", "970410"),
            Map.entry("standard chartered", "970410"),
            Map.entry("hsbc", "458761"),
            Map.entry("uob", "970458"));

    private BankBinRegistry() {}

    public static BankInfo resolve(String bankCode, String bankName) {
        BankInfo fromCode = resolveSingle(bankCode);
        if (fromCode != null) {
            return fromCode;
        }
        return resolveSingle(bankName);
    }

    public static BankInfo byBin(String bin) {
        if (bin == null) {
            return null;
        }
        return BY_BIN.get(bin.trim());
    }

    private static BankInfo resolveSingle(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (BY_BIN.containsKey(trimmed)) {
            return BY_BIN.get(trimmed);
        }
        String norm = normalize(trimmed);
        if (norm.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, String> entry : CODE_TO_BIN) {
            if (norm.equals(entry.getKey())) {
                return BY_BIN.get(entry.getValue());
            }
        }
        String[] tokens = norm.split("\\s+");
        for (Map.Entry<String, String> entry : CODE_TO_BIN) {
            String key = entry.getKey();
            if (!key.contains(" ")) {
                for (String token : tokens) {
                    if (token.equals(key)) {
                        return BY_BIN.get(entry.getValue());
                    }
                }
            }
        }
        for (Map.Entry<String, String> entry : CODE_TO_BIN) {
            if (entry.getKey().length() >= 4 && norm.contains(entry.getKey())) {
                return BY_BIN.get(entry.getValue());
            }
        }
        return null;
    }

    private static String normalize(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT).replace('đ', 'd');
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String ascii = COMBINING_MARKS.matcher(decomposed).replaceAll("");
        return NON_ALNUM.matcher(ascii).replaceAll(" ").trim();
    }
}
