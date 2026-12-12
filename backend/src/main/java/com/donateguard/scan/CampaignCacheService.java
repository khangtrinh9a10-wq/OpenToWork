package com.donateguard.scan;

import com.donateguard.campaign.CampaignDto.VerifiedAccountJson;
import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.campaign.VerifiedCampaignRepository;
import com.donateguard.whitelist.OfficialWhitelist;
import com.donateguard.whitelist.OfficialWhitelistRepository;
import java.time.OffsetDateTime;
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
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Service
@RequiredArgsConstructor
public class CampaignCacheService {

    private final VerifiedCampaignRepository campaignRepository;
    private final OfficialWhitelistRepository whitelistRepository;
    private final JsonMapper jsonMapper;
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
            Map<String, Double> idf) {

        public boolean matchesOfficialAccount(String bankBin, String normalizedStk) {
            if (normalizedStk == null || normalizedStk.isBlank()) {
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

        public boolean matchesWhitelistOnly(String bankBin, String normalizedStk) {
            if (normalizedStk == null || normalizedStk.isBlank()) {
                return false;
            }
            for (OfficialWhitelist w : whitelists) {
                if (accountEquals(bankBin, normalizedStk, w.getBankBin(), w.getNormalizedStk())) {
                    return true;
                }
            }
            return false;
        }

        public Set<String> findOrganizationIds(String bankBin, String normalizedStk) {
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
            for (IndexedCampaign ic : campaigns) {
                if (campaignHasAccount(ic.campaign(), bankBin, normalizedStk)) {
                    ids.add(ic.campaign().getId());
                }
            }
            return ids;
        }

        public static boolean campaignHasAccount(VerifiedCampaign campaign, String bankBin, String normalizedStk) {
            if (campaign == null || campaign.getVerifiedAccounts() == null || normalizedStk == null) {
                return false;
            }
            for (VerifiedAccountJson acc : campaign.getVerifiedAccounts()) {
                if (accountEquals(bankBin, normalizedStk, acc.bankBin(), acc.normalizedStk())) {
                    return true;
                }
            }
            return false;
        }

        public static boolean accountEquals(String inputBin, String inputStk, String refBin, String refStk) {
            if (inputStk == null || refStk == null || !inputStk.equals(refStk)) {
                return false;
            }
            // Compare (bank_bin, normalized_stk) as strings; if bank_bin unknown in text, match on STK alone
            return inputBin == null || inputBin.isBlank() || refBin == null || refBin.isBlank()
                    || inputBin.equals(refBin);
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

    public CacheSnapshot reload() {
        List<OfficialWhitelist> whitelists = List.copyOf(
                whitelistRepository.findByIsActiveTrueOrderByOrganizationNameAsc());
        List<VerifiedCampaign> campaigns = loadCampaignRows();
        CacheSnapshot built = buildSnapshot(whitelists, campaigns);
        snapshotRef.set(built);
        log.info("Loaded DonateGuard RAM cache: {} whitelists, {} campaigns",
                whitelists.size(), campaigns.size());
        return built;
    }

    /**
     * Loads campaign rows via a native projection instead of entity hydration on purpose:
     * application Jackson uses SNAKE_CASE while Hibernate's JSON mapper does not, so hydrating
     * the jsonb {@code verified_accounts} column as an entity would fail to deserialize it.
     */
    private List<VerifiedCampaign> loadCampaignRows() {
        List<VerifiedCampaign> campaigns = new ArrayList<>();
        for (Object[] row : campaignRepository.findCacheRows()) {
            campaigns.add(VerifiedCampaign.builder()
                    .id(toLong(row[0]))
                    .campaignCode((String) row[1])
                    .title((String) row[2])
                    .normalizedContent((String) row[3])
                    .sourceName((String) row[4])
                    .sourceUrl((String) row[5])
                    .status((String) row[6])
                    .verifiedAt(toOffsetDateTime(row[7]))
                    .imagePhashes(toHashList(row[8]))
                    .imageDhashes(toHashList(row[9]))
                    .build());
        }
        return campaigns;
    }

    private static Long toLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private static OffsetDateTime toOffsetDateTime(Object value) {
        if (value instanceof OffsetDateTime odt) {
            return odt;
        }
        if (value == null) {
            return null;
        }
        return OffsetDateTime.parse(value.toString());
    }

    private List<String> toHashList(Object value) {
        if (value == null) {
            return new ArrayList<>();
        }
        List<String> hashes = jsonMapper.readValue(
                value.toString(), jsonMapper.getTypeFactory().constructCollectionType(List.class, String.class));
        return new ArrayList<>(hashes);
    }

    static CacheSnapshot buildSnapshot(List<OfficialWhitelist> whitelists, List<VerifiedCampaign> campaigns) {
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
