package com.li.lipicturecloud.infrastructure.recall;

public final class PgVectorLiteral {
    private PgVectorLiteral() {}

    static String of(float[] vector) {
        StringBuilder text = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(vector[i]);
        }
        return text.append(']').toString();
    }
}
