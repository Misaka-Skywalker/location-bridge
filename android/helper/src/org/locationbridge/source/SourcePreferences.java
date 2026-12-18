package org.locationbridge.source;

/** Immutable selection policy for the four local position sources. */
final class SourcePreferences {
    private static final String[] SOURCES = {"gps", "inertial", "fused", "network"};
    private static final int ALL_REJECTED = (1 << SOURCES.length) - 1;
    static final SourcePreferences AUTO = new SourcePreferences("", 0);

    final String preferred;
    private final int rejected;

    private SourcePreferences(String preferred, int rejected) {
        this.preferred = preferred;
        this.rejected = rejected;
    }

    private static int bit(String source) {
        for (int i = 0; i < SOURCES.length; i++) {
            if (SOURCES[i].equals(source)) return 1 << i;
        }
        return 0;
    }

    static String sourceAt(int index) { return SOURCES[index]; }

    static SourcePreferences parse(String preferred, int mask) {
        mask &= ALL_REJECTED;
        if (mask == ALL_REJECTED) return AUTO;
        if (preferred == null || bit(preferred) == 0 || (mask & bit(preferred)) != 0) preferred = "";
        return new SourcePreferences(preferred, mask);
    }

    boolean rejected(String source) { return (rejected & bit(source)) != 0; }
    boolean prefers(String source) { return !preferred.isEmpty() && preferred.equals(source); }
    int rejectionMask() { return rejected; }

    SourcePreferences withPreferred(String source) {
        if (!source.isEmpty() && bit(source) == 0) throw new IllegalArgumentException("Unknown source");
        return new SourcePreferences(source, rejected & ~bit(source));
    }

    SourcePreferences withRejected(String source, boolean value) {
        int sourceBit = bit(source);
        if (sourceBit == 0) throw new IllegalArgumentException("Unknown source");
        int mask = value ? rejected | sourceBit : rejected & ~sourceBit;
        if (mask == ALL_REJECTED) throw new IllegalArgumentException("At least one source must remain available");
        return new SourcePreferences(value && preferred.equals(source) ? "" : preferred, mask);
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof SourcePreferences)) return false;
        SourcePreferences that = (SourcePreferences) other;
        return preferred.equals(that.preferred) && rejected == that.rejected;
    }

    @Override public int hashCode() { return 31 * preferred.hashCode() + rejected; }
}
