package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class PgVectorFormatTest {

    @Test
    void formatsPositiveNegativeAndDecimalPrecisionValues() {
        float[] vector = { 0.12345679f, -0.9876543f, -0.0f, 1.0e-6f, 42.5f };

        String literal = PgVectorFormat.format(vector, 5);

        assertThat(literal).isEqualTo("[0.12345679,-0.9876543,0.0,1.0E-6,42.5]");
        assertThat(PgVectorFormat.format(vector)).isEqualTo(literal);
    }

    @Test
    void serializationIsLocaleIndependent() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            assertThat(PgVectorFormat.format(new float[] { 1.25f, -3.5f }, 2))
                    .isEqualTo("[1.25,-3.5]");
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void rejectsNaNAndInfinityValues() {
        assertThatThrownBy(() -> PgVectorFormat.format(new float[] { 0.1f, Float.NaN }, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("index 1");
        assertThatThrownBy(() -> PgVectorFormat.format(new float[] { Float.POSITIVE_INFINITY }, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PgVectorFormat.format(new float[] { Float.NEGATIVE_INFINITY }, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNullEmptyAndDimensionMismatch() {
        assertThatThrownBy(() -> PgVectorFormat.format(null, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PgVectorFormat.format(new float[0], 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PgVectorFormat.format(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PgVectorFormat.format(new float[0])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PgVectorFormat.format(new float[] { 1.0f }, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PgVectorFormat.format(new float[] { 1.0f, 2.0f }, 3))
                .isInstanceOf(EmbeddingDimensionMismatchException.class)
                .hasMessageContaining("2 dimensions, but 3 are expected");
    }

    @Test
    void formatsFull768DimensionVector() {
        float[] vector = new float[768];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = (i % 2 == 0 ? 1.0f : -1.0f) * (i + 1) / 1000.0f;
        }

        String literal = PgVectorFormat.format(vector, 768);

        assertThat(literal).startsWith("[0.001,-0.002,").endsWith(",-0.768]");
        assertThat(literal.chars().filter(ch -> ch == ',').count()).isEqualTo(767);
    }
}
