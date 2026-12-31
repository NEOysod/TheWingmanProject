package wingman;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModPlugin;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.CoreLifecyclePluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;
import com.fs.state.AppState;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.security.NoTypePermission;
import com.thoughtworks.xstream.security.TypePermission;

/**
 * A whole campaign packed in memory (on the host) and opened again (on a joiner), with the game's own save writer
 * and loader, so what any mod keeps in a campaign comes along without Wingman knowing the mod. No file is written or
 * read on either side.
 *
 * SAFETY. A packed campaign is a list of objects to create, so one from a harmful host could run code. It is opened by
 * a reader of our own that refuses every class but the game's, the installed mods' and a short list of plain values
 * (Strict), and that is tried on something it must refuse before each use: no filter, no map. The game's shared reader,
 * which opens the player's real saves, is never touched. The copy must never be saved: its save folder has a name no
 * file system accepts (NOWHERE), set as it opens and again before any save (guardSave).
 *
 * The names in quotes are the game's scrambled ones in 0.98.5a-RC10 (test/InternalsCheck looks for each). If one is
 * missing, problem() says so and nothing is offered.
 */
final class MapCopy {
    private MapCopy() {}

    static final String CAMPAIGN = "Campaign State";
    static final String GAME = "com.fs.starfarer.";
    static final String MANAGER = GAME + "campaign.save.CampaignGameManager";
    /** The game's loading marks ("a save is being read": begin, end), and its late texture loading. */
    static final String LOADING = GAME + "String.F", LOADING_BEGIN = "\u00f400000", LOADING_END = "return";
    static final String TEXTURES = "com.fs.graphics.void", TEXTURES_LATE = "super", TEXTURES_LOAD = "\u00d300000";
    static final String TICK = GAME + "util.o" + repeat('O', 255) + ".new";
    static final String SCRIPTS = GAME + "loading.scripts.ScriptStore", SCRIPTS_LOADER = "\u00f400000";
    /** A save folder name no file system accepts (it has a NUL in it): Java refuses it before anything is written. */
    static final String NOWHERE = "wingman" + (char) 0 + "copy";
    /** The game leaves a battle's result here for the dialog the battle came from; ours came from none. */
    static final String RESULT = "campaign battle result";

    private static String repeat(char c, int n) { StringBuilder sb = new StringBuilder(n); for (int i = 0; i < n; i++) sb.append(c); return sb.toString(); }

    // ---- which campaign is a copy ----

    private static volatile WeakReference<Object> copy;
    /** The copy has been on screen: the title screen fading out into it is not a return from it. */
    static volatile boolean shown;
    /** The packing it came from (the host's number for it), "" none. */
    static volatile String id = "";
    /** The host's map time it was packed at (see net/MapLive), -1 not known. */
    static double seconds = -1;

    /** The campaign open right now is a copy of the host's: never saved, never hosted. */
    static boolean isCopy() {
        WeakReference<Object> c = copy;
        if (c == null) return false;
        Object o = c.get();
        if (o == null) { copy = null; return false; }
        try { return o == Global.getSector(); } catch (Throwable t) { return true; }
    }

    /** From our beforeGameSave: whoever asked, this save goes nowhere. (Throwing here instead would crash the game.) */
    static void guardSave() {
        if (!isCopy()) return;
        CampaignEngine.getInstance().setSaveDirName(NOWHERE);
        Global.getLogger(MapCopy.class).info("Wingman map: something asked to save the copy of the host's campaign; refused (the game says it could not save)");
    }

    /** The autosave never comes due. */
    static void holdAutosave() throws Throwable {
        if (autosaveTimer == null) autosaveTimer = st(cls(MANAGER), "o00000", void.class, long.class);
        autosaveTimer.invoke(System.currentTimeMillis());
    }
    private static MethodHandle autosaveTimer;

    /** On the title screen, from the invisible panel (see MapJoin): the copy is no longer the current campaign. */
    static void drop() {
        if (!isCopy()) { copy = null; shown = false; return; }
        ((CampaignState) AppDriver.getInstance().getState(CAMPAIGN)).setHideUI(false); // (a campaign loaded next has its interface)
        CampaignEngine.resetInstance();
        CampaignEngine.getInstance(); // (the reset alone leaves the copy as Global.getSector() until a campaign is asked for)
        if (isCopy()) throw new IllegalStateException("the copy is still the current campaign");
        copy = null;
        shown = false;
        id = "";
        Global.getLogger(MapCopy.class).info("Wingman map: the copy is gone");
    }

    // ---- the game's parts ----

    static Class<?> cls(String n) throws ClassNotFoundException { return Class.forName(n, false, AppDriver.class.getClassLoader()); }

    private static MethodHandle st(Class<?> c, String name, Class<?> ret, Class<?>... args) throws Throwable {
        return MethodHandles.publicLookup().findStatic(c, name, MethodType.methodType(ret, args));
    }

    /** The manager's private static field that keeps the shared reader: { getter, setter }. */
    private static MethodHandle[] sharedReader() throws Throwable {
        Class<?> m = cls(MANAGER);
        MethodHandle pli = MethodHandles.lookup().findStatic(MethodHandles.class, "privateLookupIn",
                MethodType.methodType(MethodHandles.Lookup.class, Class.class, MethodHandles.Lookup.class));
        MethodHandles.Lookup l = (MethodHandles.Lookup) pli.invoke(m, MethodHandles.lookup());
        return new MethodHandle[] { l.findStaticGetter(m, "String", XStream.class), l.findStaticSetter(m, "String", XStream.class) };
    }

    private static String problem;

    /** Why this game can't pack or open a map ("" it can). Looked at once: nothing is run, only looked for. */
    static String problem() {
        if (problem != null) return problem;
        try {
            Class<?> manager = cls(MANAGER), loading = cls(LOADING), textures = cls(TEXTURES), tick = cls(TICK);
            st(manager, "new", XStream.class, String.class);
            st(manager, "o00000", void.class, long.class);
            sharedReader();
            st(loading, LOADING_BEGIN, void.class);
            st(loading, LOADING_END, void.class);
            st(textures, TEXTURES_LATE, void.class, boolean.class);
            st(textures, TEXTURES_LOAD, void.class);
            MethodHandles.publicLookup().findVirtual(CampaignEngine.class, "advance", MethodType.methodType(void.class, float.class, tick));
            MethodHandles.publicLookup().findVirtual(BaseLocation.class, "advanceEvenIfPaused", MethodType.methodType(void.class, float.class, tick));
            new Strict();
            problem = "";
        } catch (Throwable t) {
            problem = "this version of the game isn't supported yet";
            Global.getLogger(MapCopy.class).warn("Wingman map: a part of the game it needs is missing; the host's map can't be shared or opened here", t);
        }
        return problem;
    }

    private static List<ModPlugin> plugins() { return ModManager.getInstance().getEnabledModPlugins(); }

    // ---- packing (the host) ----

    static final class Packed {
        byte[] data;
        long full;
        int id;
    }

    /** Bytes kept in memory (the script sandbox refuses java.io.ByteArrayOutputStream). */
    static final class Mem extends OutputStream {
        private byte[] b = new byte[1 << 20];
        private int n;
        private void room(int more) { if (n + more > b.length) b = Arrays.copyOf(b, Math.max(b.length * 2, n + more)); }
        @Override public void write(int v) { room(1); b[n++] = (byte) v; }
        @Override public void write(byte[] s, int off, int len) { room(len); System.arraycopy(s, off, b, n, len); n += len; }
        byte[] bytes() { return Arrays.copyOf(b, n); }
    }

    static final class Count extends OutputStream {
        private final OutputStream to;
        long n;
        Count(OutputStream to) { this.to = to; }
        @Override public void write(int v) throws IOException { to.write(v); n++; }
        @Override public void write(byte[] s, int off, int len) throws IOException { to.write(s, off, len); n += len; }
        @Override public void flush() throws IOException { to.flush(); }
        @Override public void close() throws IOException { to.close(); }
    }

    /**
     * Leaves out where things are on this PC: a mod may keep a path in the campaign, and one under the Windows user
     * folder shows the user's name. Each path given (any case, either slash) becomes a dot as it streams past.
     */
    static final class NoPaths extends OutputStream {
        private final OutputStream to;
        private final byte[][] paths;
        private final int longest;
        private byte[] held = new byte[0];
        int found;

        NoPaths(OutputStream to, List<String> hide) {
            this.to = to;
            List<byte[]> l = new java.util.ArrayList<byte[]>();
            for (String s : hide) {
                if (s == null) continue;
                while (s.endsWith("/") || s.endsWith("\\")) s = s.substring(0, s.length() - 1);
                if (s.length() < 6 || (s.indexOf('/') < 0 && s.indexOf('\\') < 0)) continue; // a bare drive or root says nothing
                byte[] b;
                try { b = s.replace("&", "&amp;").replace("'", "&apos;").getBytes("UTF-8"); } catch (IOException e) { continue; }
                for (int i = 0; i < b.length; i++) b[i] = same(b[i]);
                l.add(b);
            }
            java.util.Collections.sort(l, new java.util.Comparator<byte[]>() { public int compare(byte[] x, byte[] y) { return y.length - x.length; } });
            paths = l.toArray(new byte[0][]);
            longest = paths.length == 0 ? 0 : paths[0].length;
        }

        private static byte same(byte c) { return c == '\\' ? (byte) '/' : c >= 'A' && c <= 'Z' ? (byte) (c + 32) : c; }

        @Override public void write(int v) throws IOException { write(new byte[] { (byte) v }, 0, 1); }

        @Override public void write(byte[] s, int off, int len) throws IOException {
            if (longest == 0) { to.write(s, off, len); return; }
            byte[] all = new byte[held.length + len];
            System.arraycopy(held, 0, all, 0, held.length);
            System.arraycopy(s, off, all, held.length, len);
            held = Arrays.copyOfRange(all, pass(all, all.length - longest + 1), all.length);
        }

        /** Everything a path could still start before 'end' is settled and written; returns how far that got. */
        private int pass(byte[] all, int end) throws IOException {
            int from = 0, i = 0;
            while (i < end) {
                int n = at(all, i);
                if (n == 0) { i++; continue; }
                to.write(all, from, i - from);
                to.write('.');
                found++;
                i += n;
                from = i;
            }
            if (i > from) to.write(all, from, i - from);
            return Math.max(i, 0);
        }

        private int at(byte[] all, int i) {
            byte first = same(all[i]);
            for (byte[] p : paths) {
                if (p[0] != first || i + p.length > all.length) continue;
                int k = 1;
                while (k < p.length && same(all[i + k]) == p[k]) k++;
                if (k == p.length) return p.length;
            }
            return 0;
        }

        @Override public void flush() { /* what is held back may be half a path */ }

        @Override public void close() throws IOException {
            int n = longest == 0 ? 0 : pass(held, held.length);
            to.write(held, n, held.length - n);
            held = new byte[0];
            to.close();
        }
    }

    /** Where this PC keeps the game and the user's own files. */
    private static List<String> ownPlaces() {
        List<String> l = new java.util.ArrayList<String>();
        String home = System.getProperty("user.home"), dir = System.getProperty("user.dir");
        l.add(home);
        l.add(dir);
        if (dir != null) { // the game runs in starsector-core; mods and saves are beside it
            int cut = Math.max(dir.lastIndexOf('/'), dir.lastIndexOf('\\'));
            if (cut > 0) l.add(dir.substring(0, cut));
        }
        for (String p : new String[] { "mods", "saves", "screenshots", "logs" }) l.add(System.getProperty("com.fs.starfarer.settings.paths." + p));
        return l;
    }

    /**
     * The campaign that is open, packed: mods are told as before and after a save, but it is written to memory. The
     * save files, Continue and the autosave timer are not touched. The game stands still meanwhile (about as long as
     * a save takes).
     */
    static Packed pack() throws Throwable {
        if (isCopy()) throw new IllegalStateException("this is a copy itself");
        long t0 = System.nanoTime();
        List<ModPlugin> told = new java.util.ArrayList<ModPlugin>();
        try {
            for (ModPlugin p : plugins()) { told.add(p); p.beforeGameSave(); }
            Mem mem = new Mem();
            Count all = new Count(new GZIPOutputStream(mem, 1 << 16));
            NoPaths clean = new NoPaths(all, ownPlaces());
            XStream x = (XStream) st(cls(MANAGER), "new", XStream.class, String.class).invoke("0.6");
            x.toXML(Global.getSector(), clean);
            clean.close();
            for (ModPlugin p : plugins()) p.afterGameSave();
            Packed r = new Packed();
            r.data = mem.bytes();
            r.full = all.n;
            r.id = 1 + (int) (Math.random() * (Integer.MAX_VALUE - 2));
            Global.getLogger(MapCopy.class).info("Wingman map: campaign packed in " + (System.nanoTime() - t0) / 1000000 + " ms: " + r.full / 1024 + " KB, "
                    + r.data.length / 1024 + " KB to send" + (clean.found > 0 ? "; " + clean.found + " folder names left out" : ""));
            return r;
        } catch (Throwable t) {
            for (ModPlugin p : told) try { p.onGameSaveFailed(); } catch (Throwable u) { /* told */ }
            throw t;
        }
    }

    // ---- opening (the joiner) ----

    /** Stops as soon as more comes out than was announced, so a small download can't unpack into something endless. */
    static final class Limit extends FilterInputStream {
        private final long most;
        private long n;
        Limit(InputStream in, long most) { super(in); this.most = most; }
        private void add(long k) throws IOException { n += k; if (n > most) throw new IOException("the map is bigger than the host said"); }
        @Override public int read() throws IOException { int v = super.read(); if (v >= 0) add(1); return v; }
        @Override public int read(byte[] b, int off, int len) throws IOException { int k = super.read(b, off, len); if (k > 0) add(k); return k; }
        @Override public long skip(long k) throws IOException { long s = super.skip(k); add(s); return s; }
        @Override public boolean markSupported() { return false; }
    }

    /** Plain values and the collections saves are made of. Nothing here does anything by being created or filled. */
    static final Set<String> PLAIN = new HashSet<String>();
    private static void names(String prefix, String list) { for (String s : list.split(" ")) PLAIN.add(prefix + s); }
    static {
        names("java.lang.", "Object String Boolean Byte Short Character Integer Long Float Double Number Enum StringBuilder StringBuffer");
        names("java.math.", "BigInteger BigDecimal");
        names("java.util.", "ArrayList LinkedList Vector Stack ArrayDeque PriorityQueue HashMap LinkedHashMap TreeMap Hashtable WeakHashMap "
                + "IdentityHashMap HashSet LinkedHashSet TreeSet EnumMap EnumSet BitSet Map Map$Entry AbstractMap$SimpleEntry List Set Collection "
                + "Queue Deque Arrays$ArrayList Random Date UUID GregorianCalendar Locale");
        names("java.util.concurrent.", "ConcurrentHashMap CopyOnWriteArrayList");
        names("java.util.concurrent.atomic.", "AtomicInteger AtomicLong AtomicBoolean");
        names("java.lang.ref.", "WeakReference SoftReference ReferenceQueue ReferenceQueue$Null ReferenceQueue$Lock");
        names("java.awt.", "Color");
        names("org.lwjgl.util.vector.", "Vector2f Vector3f Vector4f");
        names("org.json.", "JSONObject JSONArray JSONObject$Null");
        names("com.thoughtworks.xstream.mapper.", "Mapper$Null");
    }

    /**
     * What may be created from a host's map: the game's own classes, classes that came from an installed mod (known by
     * the loader they came from, so no mod needs an entry here), and the plain ones above. Everything else is refused.
     */
    static final class Strict implements TypePermission {
        private final Set<ClassLoader> mods = new HashSet<ClassLoader>();
        final Set<String> refused = new TreeSet<String>();

        Strict() throws Throwable {
            Class<?> store = cls(SCRIPTS);
            ClassLoader game = store.getClassLoader();
            ClassLoader c = (ClassLoader) st(store, SCRIPTS_LOADER, cls("org.codehaus.janino.JavaSourceClassLoader")).invoke();
            for (; c != null && c != game; c = c.getParent()) mods.add(c); // compiled scripts, then mods' jars
        }

        @SuppressWarnings("rawtypes")
        @Override public boolean allows(Class t) {
            if (t == null) return true;
            Class<?> c = t;
            while (c.isArray()) c = c.getComponentType();
            if (c.isPrimitive()) return true;
            String n = c.getName();
            ClassLoader from = c.getClassLoader();
            boolean ok = from != null && (mods.contains(from) || n.startsWith("com.fs.")) || PLAIN.contains(n);
            if (!ok) refused.add(n);
            return ok;
        }
    }

    /** A reader of our own behind the strict list, tried on something it has to refuse. */
    private static XStream reader(Strict strict) throws Throwable {
        MethodHandle[] shared = sharedReader();
        XStream games = (XStream) shared[0].invoke(), ours;
        try {
            shared[1].invoke((XStream) null);
            ours = (XStream) st(cls(MANAGER), "new", XStream.class, String.class).invoke("0.6");
        } finally { shared[1].invoke(games); }
        if (ours == null || ours == games) throw new IllegalStateException("no reader of our own");
        lock(ours, strict);
        return ours;
    }

    /** Puts the strict list on a reader and proves it works; throws if it doesn't. */
    static void lock(XStream x, TypePermission strict) {
        x.addPermission(NoTypePermission.NONE);
        x.addPermission(strict);
        boolean stopped = false;
        try { x.fromXML("<java.lang.ProcessBuilder/>"); }
        catch (com.thoughtworks.xstream.security.ForbiddenClassException e) { stopped = true; }
        catch (Throwable t) {
            for (Throwable c = t; c != null && !stopped; c = c.getCause() == c ? null : c.getCause()) stopped = c instanceof com.thoughtworks.xstream.security.ForbiddenClassException;
        }
        if (strict instanceof Strict) stopped |= ((Strict) strict).refused.contains("java.lang.ProcessBuilder");
        if (!stopped) throw new IllegalStateException("the safety list isn't working: nothing is opened");
        if (strict instanceof Strict) ((Strict) strict).refused.clear();
    }

    /** Null, or why a map of this size shouldn't be opened here. */
    static String tooBig(long full) {
        Runtime r = Runtime.getRuntime();
        long free = r.maxMemory() - (r.totalMemory() - r.freeMemory());
        return full * 2 > free ? "The host's map needs more memory than your game has free." : null;
    }

    /**
     * On the title screen, from the invisible panel: the packed campaign opened, as the game's loader does after
     * reading a save (without its Continue line), and gone to. Null if it is opening, else why not; the title screen
     * is then as it was.
     */
    static String open(byte[] packed, long full, String packId, double at) {
        long t0 = System.nanoTime();
        CampaignEngine before = null;
        boolean started = false;
        Strict strict = null;
        try {
            AppState title = AppDriver.getInstance().getCurrentState();
            if (!(title instanceof TitleScreenState)) return "the game is not on the title screen";
            if (isCopy()) drop();
            SaveWatch.note();
            Class<?> loading = cls(LOADING), textures = cls(TEXTURES);
            strict = new Strict();
            XStream x = reader(strict);
            before = CampaignEngine.getInstance();
            started = true;
            st(loading, LOADING_BEGIN, void.class).invoke();
            Global.LOADING_SAVE = true;
            CampaignEngine.resetInstance();
            MethodHandle late = st(textures, TEXTURES_LATE, void.class, boolean.class);
            Object read;
            late.invoke(true);
            InputStream in = new Limit(new GZIPInputStream(new ByteArrayInputStream(packed), 1 << 16), full);
            try { read = x.fromXML(in); } finally { late.invoke(false); in.close(); }
            if (!(read instanceof CampaignEngine)) throw new IllegalStateException("that is not a campaign");
            st(textures, TEXTURES_LOAD, void.class).invoke();

            CampaignEngine e = (CampaignEngine) read;
            CampaignState cs = (CampaignState) AppDriver.getInstance().getState(CAMPAIGN);
            e.setSaveDirName(NOWHERE); // first of all: it still had the host's
            e.setListener(cs);
            e.setCampaignUI(cs);
            CampaignEngine.setInstance(e);
            copy = new WeakReference<Object>(e); // known as a copy before any mod hears of it
            shown = false;
            id = packId;
            seconds = at;
            cs.setEngine(e);
            cs.clearMessages();
            cs.resetViewOffset();
            settle(e);
            e.getPlayerStats().refreshCharacterStatsEffects();
            for (ModManager.ModSpec s : ModManager.getInstance().getEnabledMods()) e.getModAndPluginData().notifyRunningWithMod(s.getId());
            e.getModAndPluginData().finishNotify();
            for (ModPlugin p : plugins()) p.onGameLoad(false);
            settle(e);
            for (StarSystemAPI s : e.getStarSystems()) {
                if ((s.getType() == StarSystemType.DEEP_SPACE || s.getType() == StarSystemType.DEEP_SPACE_GAS_GIANT)
                        && s.getStar() != null && s.getStar().isStar() && !s.getStar().getSpec().isNebulaCenter()) s.setType(StarSystemType.SINGLE);
            }
            if (HostileActivityEventIntel.get() != null) HostileActivityEventIntel.get().redoSetupIfNeeded();
            Class<?> tick = cls(TICK);
            MethodHandle none = MethodHandles.publicLookup().findConstructor(tick, MethodType.methodType(void.class));
            e.setPaused(false);
            MethodHandles.publicLookup().findVirtual(CampaignEngine.class, "advance", MethodType.methodType(void.class, float.class, tick)).invoke(e, 0f, none.invoke());
            e.setPaused(true);
            // One second for the place we are in: fleets are not drawn until they have had a moment.
            MethodHandles.publicLookup().findVirtual(BaseLocation.class, "advanceEvenIfPaused", MethodType.methodType(void.class, float.class, tick)).invoke(e.getCurrentLocation(), 1f, none.invoke());
            st(loading, LOADING_END, void.class).invoke();
            e.getPlayerStats().refreshCharacterStatsEffects();
            if (e.getPlayerFleet() == null) throw new IllegalStateException("the host has no fleet");
            for (FleetMemberAPI m : ((CampaignFleetAPI) e.getPlayerFleet()).getFleetData().getMembersListCopy()) m.updateStats();
            Global.getSector().getEconomy().doubleStep();
            holdAutosave();
            Global.LOADING_SAVE = false;
            Global.getLogger(MapCopy.class).info("Wingman map: the host's campaign opened in " + (System.nanoTime() - t0) / 1000000 + " ms");
            AppDriver.getInstance().getSession().remove(RESULT);
            title.goToState(CAMPAIGN);
            return null;
        } catch (Throwable t) {
            copy = null;
            id = "";
            if (started) {
                try {
                    CampaignEngine.setInstance(before);
                    st(cls(LOADING), LOADING_END, void.class).invoke();
                } catch (Throwable u) {
                    Global.getLogger(MapCopy.class).error("Wingman map: could not tidy up after a map that didn't open", u);
                }
            }
            Global.getLogger(MapCopy.class).error("Wingman map: the host's campaign could not be opened" + (strict == null || strict.refused.isEmpty() ? "" : "; refused: " + strict.refused), t);
            if (strict != null && !strict.refused.isEmpty()) return "it holds something the safety list doesn't allow (" + shortName(strict.refused.iterator().next()) + ")";
            return t instanceof OutOfMemoryError ? "there wasn't enough memory" : "the game couldn't read it (see starsector.log)";
        } finally { Global.LOADING_SAVE = false; }
    }

    /**
     * A place's first moment: planets, fleets and the like set up what they look like the first time they run, which in
     * a paused copy never comes, so they would not be drawn. Called once for each place come to after opening.
     */
    static void wake(LocationAPI place) {
        try {
            Class<?> tick = cls(TICK);
            Object none = MethodHandles.publicLookup().findConstructor(tick, MethodType.methodType(void.class)).invoke();
            MethodHandles.publicLookup().findVirtual(BaseLocation.class, "advanceEvenIfPaused", MethodType.methodType(void.class, float.class, tick)).invoke((BaseLocation) place, 1f, none);
        } catch (Throwable t) { Global.getLogger(MapCopy.class).warn("Wingman map: fleets may not show in " + place.getId(), t); }
        int failed = 0;
        for (SectorEntityToken e : new ArrayList<SectorEntityToken>(place.getAllEntities())) {
            if (e instanceof CampaignFleetAPI) continue;
            try { e.advance(0f); }
            catch (Throwable t) { if (failed++ == 0) Global.getLogger(MapCopy.class).warn("Wingman map: " + e.getId() + " may not show in " + place.getId(), t); }
        }
    }

    private static String shortName(String cls) { return cls.length() > 60 ? cls.substring(0, 60) : cls; }

    private static void settle(CampaignEngine e) {
        CoreLifecyclePluginImpl.econPostSaveRestore();
        e.getEconomy().tripleStep();
        e.getEconomy().updateAllPrices();
    }
}
