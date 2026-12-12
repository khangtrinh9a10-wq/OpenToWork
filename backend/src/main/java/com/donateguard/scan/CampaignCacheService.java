package com.donateguard.scan;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.campaign.VerifiedCampaignRepository;
import com.donateguard.whitelist.OfficialWhitelist;
import com.donateguard.whitelist.OfficialWhitelistRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class CampaignCacheService {

    private final VerifiedCampaignRepository campaignRepository;
    private final OfficialWhitelistRepository whitelistRepository;
    private final AtomicReference<CacheSnapshot> snapshotRef = new AtomicReference<>();

    public record IndexedCampaign(
            VerifiedCampaign campaign,
            Set<String> unique2Grams,
            Map<String, Double> tfidfVector,
            double tfidfNorm,
            long[] phashes,
            long[] dhashes) {}

    public record CacheSnapshot(
            List<OfficialWhitelist> whitelists,
            List<IndexedCampaign> campaigns,
            Map<String, Double> idf,
            Map<String, Set<String>> accountOrgIds) {

        public CacheSnapshot(
                List<OfficialWhitelist> whitelists,
                List<IndexedCampaign> campaigns,
                Map<String, Double> idf) {
            this(whitelists, campaigns, idf, buildAccountOrgMap(whitelists, campaigns));
        }

        private static String accountKey(String bankBin, String normalizedStk) {
            return bankBin.trim() + "|" + normalizedStk.trim();
        }

        private static Map<String, Set<String>> buildAccountOrgMap(
                List<OfficialWhitelist> whitelists, List<IndexedCampaign> campaigns) {
            Map<String, Set<String>> map = new HashMap<>();
            if (whitelists != null) {
                for (OfficialWhitelist w : whitelists) {
                    if (isValidBankBin(w.getBankBin())
                            && w.getNormalizedStk() != null
                            && !w.getNormalizedStk().isBlank()
                            && w.getOrganizationId() != null
                            && !w.getOrganizationId().isBlank()) {
                        map.computeIfAbsent(accountKey(w.getBankBin(), w.getNormalizedStk()), k -> new HashSet<>())
                                .add(w.getOrganizationId().trim());
                    }
                }
            }
            if (campaigns != null) {
                for (IndexedCampaign ic : campaigns) {
                    VerifiedCampaign c = ic.campaign();
                    if (c == null || c.getVerifiedAccounts() == null || c.getVerifiedAccounts().isEmpty()) {
                        continue;
                    }
                    Set<String> resolvedCampaignOrgs = new HashSet<>();
                    for (VerifiedAccountJson acc : c.getVerifiedAccounts()) {
                        if (!isValidBankBin(acc.bankBin())
                                || acc.normalizedStk() == null
                                || acc.normalizedStk().isBlank()) {
                            continue;
                        }
                        if (acc.organizationId() != null && !acc.organizationId().isBlank()) {
                            String explicitOrg = acc.organizationId().trim();
                            resolvedCampaignOrgs.add(explicitOrg);
                            map.computeIfAbsent(accountKey(acc.bankBin(), acc.normalizedStk()), k -> new HashSet<>())
                                    .add(explicitOrg);
                        }
                        Set<String> wlOrgs = map.get(accountKey(acc.bankBin(), acc.normalizedStk()));
                        if (wlOrgs != null) {
                            resolvedCampaignOrgs.addAll(wlOrgs);
                        }
                    }
                    // Only propagate organization linkage across campaign accounts when the campaign maps to
                    // exactly one verified organization from its whitelist/account records (never from title).
                    if (resolvedCampaignOrgs.size() == 1) {
                        String singleOrg = resolvedCampaignOrgs.iterator().next();
                        for (VerifiedAccountJson acc : c.getVerifiedAccounts()) {
                            if (isValidBankBin(acc.bankBin())
                                    && acc.normalizedStk() != null
                                    && !acc.normalizedStk().isBlank()) {
                                map.computeIfAbsent(
                                        accountKey(acc.bankBin(), acc.normalizedStk()),
                                        k -> new HashSet<>()).add(singleOrg);
                            }
                        }
                    }
                }
            }
            Map<String, Set<String>> frozen = new HashMap<>(map.size());
            for (Map.Entry<String, Set<String>> entry : map.entrySet()) {
                frozen.put(entry.getKey(), Set.copyOf(entry.getValue()));
            }
            return Map.copyOf(frozen);
        }

        public boolean matchesOfficialAccount(String bankBin, String normalizedStk) {
            if (normalizedStk == null || normalizedStk.isBlank() || !isValidBankBin(bankBin)) {
                return false;
            }
            for (OfficialWhitelist w : whitelists) {
                if (accountEquals(bankBin, normalizedStk, w.getBankBin(), w.getNormalizedStk())) {
                    return true;
                }
            }
            for (IndexedCampaign ic : campaigns) {
                if (campaignHasAccount(ic.campaign(), bankBin, normalizedStk)) {
                    return true;
                }
            }
            return false;
        }

        public boolean matchesOfficialStkOnly(String normalizedStk) {
            if (normalizedStk == null || normalizedStk.isBlank()) {
                return false;
            }
            for (OfficialWhitelist w : whitelists) {
                if (normalizedStk.equals(w.getNormalizedStk())) {
                    return true;
                }
            }
            for (IndexedCampaign ic : campaigns) {
                if (campaignHasStkOnly(ic.campaign(), normalizedStk)) {
                    return true;
                }
            }
            return false;
        }

        public boolean matchesOfficialStkWithDifferentBin(String bankBin, String normalizedStk) {
            if (!isValidBankBin(bankBin) || normalizedStk == null || normalizedStk.isBlank()) {
                return false;
            }
            return !matchesOfficialAccount(bankBin, normalizedStk) && matchesOfficialStkOnly(normalizedStk);
        }

        public String findVerifiedAccountHolder(String bankBin, String normalizedStk) {
            if (!isValidBankBin(bankBin) || normalizedStk == null || normalizedStk.isBlank()) {
                return null;
            }
            for (OfficialWhitelist w : whitelists) {
                if (accountEquals(bankBin, normalizedStk, w.getBankBin(), w.getNormalizedStk())
                        && w.getAccountHolder() != null
                        && !w.getAccountHolder().isBlank()) {
                    return w.getAccountHolder().trim();
                }
            }
            for (IndexedCampaign ic : campaigns) {
                VerifiedCampaign c = ic.campaign();
                if (c != null && c.getVerifiedAccounts() != null) {
                    for (VerifiedAccountJson acc : c.getVerifiedAccounts()) {
                        if (accountEquals(bankBin, normalizedStk, acc.bankBin(), acc.normalizedStk())
                                && acc.accountHolder() != null
                                && !acc.accountHolder().isBlank()) {
                            return acc.accountHolder().trim();
                        }
                    }
                }
            }
            return null;
        }

        public String findPrimaryOrganizationName(String bankBin, String normalizedStk) {
            if (!isValidBankBin(bankBin) || normalizedStk == null || normalizedStk.isBlank()) {
                return null;
            }
            for (OfficialWhitelist w : whitelists) {
                if (accountEquals(bankBin, normalizedStk, w.getBankBin(), w.getNormalizedStk())
                        && w.getOrganizationName() != null
                        && !w.getOrganizationName().isBlank()) {
                    return w.getOrganizationName().trim();
                }
            }
            for (IndexedCampaign ic : campaigns) {
                VerifiedCampaign c = ic.campaign();
                if (c != null && campaignHasAccount(c, bankBin, normalizedStk)
                        && c.getSourceName() != null && !c.getSourceName().isBlank()) {
                    return c.getSourceName().trim();
                }
            }
            return null;
        }

        public Set<String> findOrganizationIds(String bankBin, String normalizedStk) {
            if (!isValidBankBin(bankBin) || normalizedStk == null || normalizedStk.isBlank()) {
                return Set.of();
            }
            if (accountOrgIds != null) {
                return accountOrgIds.getOrDefault(accountKey(bankBin, normalizedStk), Set.of());
            }
            Set<String> orgIds = new HashSet<>();
            for (OfficialWhitelist w : whitelists) {
                if (accountEquals(bankBin, normalizedStk, w.getBankBin(), w.getNormalizedStk())) {
                    orgIds.add(w.getOrganizationId());
                }
            }
            return orgIds;
        }

        public Set<Long> findCampaignIds(String bankBin, String normalizedStk) {
            Set<Long> ids = new HashSet<>();
            if (!isValidBankBin(bankBin) || normalizedStk == null || normalizedStk.isBlank()) {
                return ids;
            }
            for (IndexedCampaign ic : campaigns) {
                if (campaignHasAccount(ic.campaign(), bankBin, normalizedStk)) {
                    ids.add(ic.campaign().getId());
                }
            }
            return ids;
        }

        public static boolean campaignHasAccount(VerifiedCampaign campaign, String bankBin, String normalizedStk) {
            if (campaign == null || campaign.getVerifiedAccounts() == null
                    || normalizedStk == null || !isValidBankBin(bankBin)) {
                return false;
            }
            for (VerifiedAccountJson acc : campaign.getVerifiedAccounts()) {
                if (accountEquals(bankBin, normalizedStk, acc.bankBin(), acc.normalizedStk())) {
                    return true;
                }
            }
            return false;
        }

        public static boolean campaignHasStkOnly(VerifiedCampaign campaign, String normalizedStk) {
            if (campaign == null || campaign.getVerifiedAccounts() == null
                    || normalizedStk == null || normalizedStk.isBlank()) {
                return false;
            }
            for (VerifiedAccountJson acc : campaign.getVerifiedAccounts()) {
                if (normalizedStk.equals(acc.normalizedStk())) {
                    return true;
                }
            }
            return false;
        }

        public static boolean isValidBankBin(String bin) {
            if (bin == null) {
                return false;
            }
            String trimmed = bin.trim();
            if (trimmed.length() != 6) {
                return false;
            }
            for (int i = 0; i < 6; i++) {
                if (!Character.isDigit(trimmed.charAt(i))) {
                    return false;
                }
            }
            return true;
        }

        public static boolean accountEquals(String inputBin, String inputStk, String refBin, String refStk) {
            if (inputStk == null || inputStk.isBlank() || refStk == null || refStk.isBlank()
                    || !inputStk.equals(refStk)) {
                return false;
            }
            // Strict verification: both BINs must be present, valid 6-digit NAPAS BINs, and equal
            return isValidBankBin(inputBin) && isValidBankBin(refBin)
                    && inputBin.trim().equals(refBin.trim());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warmUp() {
        reload();
    }

    public CacheSnapshot getSnapshot() {
        CacheSnapshot current = snapshotRef.get();
        if (current == null) {
            return reload();
        }
        return current;
    }

    // Approvals happen outside the web process. Keep the last complete snapshot
    // on a transient database error and never refresh in the scan request path.
    @org.springframework.scheduling.annotation.Scheduled(initialDelay = 60000, fixedDelay = 60000)
    public void refreshDirectory() {
        try {
            reload();
        } catch (org.springframework.dao.DataAccessException ex) {
            log.warn("Directory refresh unavailable; retaining previous snapshot.");
        }
    }

    public CacheSnapshot reload() {
        List<OfficialWhitelist> whitelists = List.copyOf(
                whitelistRepository.findByIsActiveTrueOrderByOrganizationNameAsc());
        List<VerifiedCampaign> campaigns = campaignRepository.findAll();
        CacheSnapshot built = buildSnapshot(whitelists, campaigns);
        snapshotRef.set(built);
        log.info("Loaded DonateGuard RAM cache: {} whitelists, {} campaigns",
                whitelists.size(), campaigns.size());
        return built;
    }

    public static CacheSnapshot buildSnapshot(List<OfficialWhitelist> whitelists, List<VerifiedCampaign> campaigns) {
        List<List<String>> docGrams = new ArrayList<>(campaigns.size());
        Map<String, Integer> docFreq = new HashMap<>();

        for (VerifiedCampaign c : campaigns) {
            List<String> grams = MatcherService.extractWord2Grams(c.getNormalizedContent());
            docGrams.add(grams);
            for (String unique : new HashSet<>(grams)) {
                docFreq.merge(unique, 1, Integer::sum);
            }
        }

        int totalDocs = Math.max(1, campaigns.size());
        Map<String, Double> idf = new HashMap<>(docFreq.size());
        for (Map.Entry<String, Integer> entry : docFreq.entrySet()) {
            double val = Math.log((totalDocs + 1.0) / (entry.getValue() + 1.0)) + 1.0;
            idf.put(entry.getKey(), val);
        }

        List<IndexedCampaign> indexed = new ArrayList<>(campaigns.size());
        for (int i = 0; i < campaigns.size(); i++) {
            VerifiedCampaign c = campaigns.get(i);
            List<String> grams = docGrams.get(i);
            Map<String, Double> vec = MatcherService.toTfidfVector(grams, idf);
            double norm = MatcherService.l2Norm(vec);
            indexed.add(new IndexedCampaign(
                    c,
                    Set.copyOf(grams),
                    Map.copyOf(vec),
                    norm,
                    parseHashes(c.getImagePhashes()),
                    parseHashes(c.getImageDhashes())));
        }

        return new CacheSnapshot(List.copyOf(whitelists), List.copyOf(indexed), Map.copyOf(idf));
    }

    private static long[] parseHashes(List<String> hexList) {
        if (hexList == null || hexList.isEmpty()) {
            return new long[0];
        }
        List<Long> parsed = new ArrayList<>(hexList.size());
        for (String hex : hexList) {
            if (hex == null || hex.isBlank()) {
                continue;
            }
            try {
                parsed.add(Long.parseUnsignedLong(hex.trim(), 16));
            } catch (NumberFormatException ignored) {
                // Skip invalid hex hashes rather than failing cache load
            }
        }
        long[] arr = new long[parsed.size()];
        for (int i = 0; i < parsed.size(); i++) {
            arr[i] = parsed.get(i);
        }
        return arr;
    }
}
