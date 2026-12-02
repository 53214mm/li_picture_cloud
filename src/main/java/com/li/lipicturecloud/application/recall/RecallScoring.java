package com.li.lipicturecloud.application.recall;

import java.util.Set;

public final class RecallScoring {
    public static final double DESC = 0.45, TEXT = 0.30, LEXICAL = 0.25;
    private RecallScoring() { }
    public static double score(double descSimilarity, double textSimilarity, double lexical) {
        return DESC * descSimilarity + TEXT * textSimilarity + LEXICAL * lexical;
    }
    public static double lexical(Set<String> query, Set<String> segment) {
        if (query.isEmpty()) return 0.0;
        long hit = query.stream().filter(segment::contains).count();
        return (double) hit / query.size();
    }
    public static double cosine(float[] a, float[] b) {
        if (a.length != b.length) throw new IllegalArgumentException("Vector dimensions differ");
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        return normA == 0 || normB == 0 ? 0 : dot / Math.sqrt(normA * normB);
    }
}
