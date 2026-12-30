package wingman;

/**
 * The host's battle as a joiner on the map hears of it. The roster says "in a battle" a moment before the battlefield
 * comes, so only the battlefield, the first time it comes for a battle, starts the countdown.
 */
final class MapBattle {
    static final long COUNT_MS = 3000;

    boolean on;
    /** When to go in by ourselves; 0 not. */
    long joinAt;
    private boolean counted;

    void roster(int hostState) { if (hostState == 1) on = true; }

    void battlefield(long now, boolean byItself) {
        on = true;
        if (counted) return;
        counted = true;
        if (byItself) joinAt = now + COUNT_MS;
    }

    /** It ended, or the link that told us of it did. */
    void over() { on = false; counted = false; joinAt = 0; }
}
