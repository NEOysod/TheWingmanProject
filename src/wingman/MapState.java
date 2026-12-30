package wingman;

/** For the API and add-ons: whether this game is showing a copy of the host's campaign map (see MapCopy). */
public final class MapState {
    private MapState() {}

    /** True on a joiner's PC while the open campaign is the host's copy: nothing in it is this player's, and it is never saved. */
    public static boolean onHostsMap() {
        try { return MapCopy.isCopy(); } catch (Throwable t) { return false; }
    }
}
