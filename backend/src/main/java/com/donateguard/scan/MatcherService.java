package com.donateguard.scan;

import com.donateguard.campaign.VerifiedCampaign;
import com.donateguard.scan.AiWorkerClient.ImageHashDto;
import com.donateguard.scan.CampaignCacheService.CacheSnapshot;
import com.donateguard.scan.CampaignCacheService.IndexedCampaign;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class MatcherService {

    public static final int MIN_WORD_2GRAMS = 10;
    public static final double TEXT_CONTAINMENT_THRESHOLD = 0.60;
    public static final double TEXT_COSINE_THRESHOLD = 0.50;
    public static final double TEXT_COMBO_CONTAINMENT_MIN = 0.45;
    public static final int PHASH_MAX_HAMMING = 6;
    public static final int DHASH_MAX_HAMMING = 8;

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");

    public record MatchResult(
            VerifiedCampaign campaign,
            boolean textMatched,
            boolean imageMatched,
            Double textContainmentScore,
            Double tfidfCosineScore,
            Integer imageMinHamming) {

        public static MatchResult none() {
            return new MatchResult(null, false, false, null, null, null);
        }

        public boolean hasMatch() {
            return campaign != null && (textMatched || imageMatched);
        }
    }

    public MatchResult match(
            CacheSnapshot snapshot,
            List<String> queryWord2Grams,
            List<ImageHashDto> queryImageHashes) {
        if (snapshot == null || snapshot.campaigns().isEmpty()) {
            return MatchResult.none();
        }

        boolean runText = queryWord2Grams != null && queryWord2Grams.size() >= MIN_WORD_2GRAMS;
        Set<String> queryUnique2Grams = runText ? new HashSet<>(queryWord2Grams) : Set.of();
        Map<String, Double> queryVec = runText ? toTfidfVector(queryWord2Grams, snapshot.idf()) : Map.of();
        double queryNorm = runText ? l2Norm(queryVec) : 0.0;

        long[] queryPhashes = extractHashes(queryImageHashes, true);
        long[] queryDhashes = extractHashes(queryImageHashes, false);
        boolean runImage = queryPhashes.length > 0 || queryDhashes.length > 0;

        MatchResult bestText = null;
        double bestTextRank = -1.0;

        MatchResult bestImage = null;
        int bestImageHamming = Integer.MAX_VALUE;

        for (IndexedCampaign ic : snapshot.campaigns()) {
            Double containment = null;
            Double cosine = null;
            boolean textHit = false;

            if (runText && !ic.unique2Grams().isEmpty()) {
                containment = containmentSimilarity(queryUnique2Grams, ic.unique2Grams());
                cosine = cosineSimilarity(queryVec, queryNorm, ic.tfidfVector(), ic.tfidfNorm());
                textHit = containment >= TEXT_CONTAINMENT_THRESHOLD
                        || (containment >= TEXT_COMBO_CONTAINMENT_MIN && cosine >= TEXT_COSINE_THRESHOLD);
            }

            Integer minHamming = null;
            boolean imageHit = false;
            if (runImage) {
                int pMin = minHammingDistance(queryPhashes, ic.phashes());
                int dMin = minHammingDistance(queryDhashes, ic.dhashes());
                boolean pHit = pMin <= PHASH_MAX_HAMMING;
                boolean dHit = dMin <= DHASH_MAX_HAMMING;
                imageHit = pHit || dHit;
                int combinedMin = Math.min(pMin, dMin);
                if (combinedMin < Integer.MAX_VALUE) {
                    minHamming = combinedMin;
                }
            }

            if (textHit) {
                double rank = 0.7 * containment + 0.3 * cosine;
                if (rank > bestTextRank) {
                    bestTextRank = rank;
                    bestText = new MatchResult(
                            ic.campaign(),
                            true,
                            imageHit,
                            round2(containment),
                            round2(cosine),
                            minHamming);
                }
            } else if (imageHit && minHamming != null && minHamming < bestImageHamming) {
                bestImageHamming = minHamming;
                bestImage = new MatchResult(
                        ic.campaign(),
                        false,
                        true,
                        containment != null ? round2(containment) : null,
                        cosine != null ? round2(cosine) : null,
                        minHamming);
            }
        }

        if (bestText != null) {
            return bestText;
        }
        return bestImage != null ? bestImage : MatchResult.none();
    }

    public static String normalizeText(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String lower = raw.toLowerCase(Locale.ROOT).replace('đ', 'd');
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String ascii = COMBINING_MARKS.matcher(decomposed).replaceAll("");
        return NON_ALNUM.matcher(ascii).replaceAll(" ").trim();
    }

    public static List<String> extractWord2Grams(String text) {
        String normalized = normalizeText(text);
        if (normalized.isEmpty()) {
            return List.of();
        }
        String[] tokens = normalized.split(" ");
        if (tokens.length < 2) {
            return List.of();
        }
        List<String> grams = new ArrayList<>(tokens.length - 1);
        for (int i = 0; i < tokens.length - 1; i++) {
            grams.add(tokens[i] + " " + tokens[i + 1]);
        }
        return grams;
    }

    public static double containmentSimilarity(Set<String> queryGrams, Set<String> refGrams) {
        if (queryGrams.isEmpty() || refGrams.isEmpty()) {
            return 0.0;
        }
        int overlap = 0;
        for (String gram : queryGrams) {
            if (refGrams.contains(gram)) {
                overlap++;
            }
        }
        return (double) overlap / queryGrams.size();
    }

    public static Map<String, Double> toTfidfVector(List<String> grams, Map<String, Double> idf) {
        if (grams == null || grams.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> counts = new HashMap<>();
        for (String gram : grams) {
            counts.merge(gram, 1, Integer::sum);
        }
        double invLen = 1.0 / grams.size();
        Map<String, Double> vector = new HashMap<>(counts.size());
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            double weight = (entry.getValue() * invLen) * idf.getOrDefault(entry.getKey(), 1.0);
            vector.put(entry.getKey(), weight);
        }
        return vector;
    }

    public static double l2Norm(Map<String, Double> vector) {
        double sum = 0.0;
        for (double v : vector.values()) {
            sum += v * v;
        }
        return Math.sqrt(sum);
    }

    public static double cosineSimilarity(
            Map<String, Double> a, double normA,
            Map<String, Double> b, double normB) {
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        Map<String, Double> smaller = a.size() <= b.size() ? a : b;
        Map<String, Double> larger = a.size() <= b.size() ? b : a;
        double dot = 0.0;
        for (Map.Entry<String, Double> entry : smaller.entrySet()) {
            Double other = larger.get(entry.getKey());
            if (other != null) {
                dot += entry.getValue() * other;
            }
        }
        return dot / (normA * normB);
    }

    public static int hammingDistance(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    private static int minHammingDistance(long[] queryHashes, long[] refHashes) {
        int min = Integer.MAX_VALUE;
        for (long q : queryHashes) {
            for (long r : refHashes) {
                int dist = hammingDistance(q, r);
                if (dist < min) {
                    min = dist;
                }
            }
        }
        return min;
    }

    private static long[] extractHashes(List<ImageHashDto> hashes, boolean phash) {
        if (hashes == null || hashes.isEmpty()) {
            return new long[0];
        }
        List<Long> parsed = new ArrayList<>(hashes.size());
        for (ImageHashDto h : hashes) {
            String hex = phash ? h.phashHex() : h.dhashHex();
            if (hex == null || hex.isBlank()) {
                continue;
            }
            try {
                parsed.add(Long.parseUnsignedLong(hex.trim(), 16));
            } catch (NumberFormatException ignored) {
                // Ignore malformed hash from worker
            }
        }
        long[] arr = new long[parsed.size()];
        for (int i = 0; i < parsed.size(); i++) {
            arr[i] = parsed.get(i);
        }
        return arr;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
