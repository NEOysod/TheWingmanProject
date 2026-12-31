package wingman.net;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What moves on the host's map after a joiner has its copy (see MapShare): the fleets the host sees, each frame they
 * move (Fleets), what each of those is, when it comes into view or changes (About), and what else is in the place the
 * host is in, with where on its orbit (Things). The host's own names for things (their ids) are the same in the copy,
 * so nothing here knows which mod made what. Times are the host's map time in its own seconds, counted since its game
 * was started; the copy was packed at one such moment and is moved on from there.
 */
public final class MapLive {
    private MapLive() {}

    static final int MAX_FLEETS = 2000, MAX_SHIPS = 400;
    /** At this many, the list may have been cut short: what isn't in it may still be there. */
    public static final int MAX_THINGS = 8000;

    static float place(In in) throws IOException {
        float f = in.readFloat();
        if (Float.isNaN(f) || Math.abs(f) > 1e7f) throw new IOException("not a place");
        return f;
    }

    static float number(In in) throws IOException {
        float f = in.readFloat();
        if (Float.isNaN(f) || Float.isInfinite(f)) throw new IOException("not a number");
        return f;
    }

    static double seconds(In in) throws IOException {
        double d = in.readDouble();
        if (Double.isNaN(d) || d < 0 || d > 1e12) throw new IOException("not a time");
        return d;
    }

    /** Whole units a second are enough; no number is 0. */
    static int speed(float v) { return Math.round(Math.max(-32000f, Math.min(32000f, v))); }

    static String cap(String s) { return s == null ? "" : s.length() > 200 ? s.substring(0, 200) : s; }

    /** How far something is seen from, as the game works it out: its own figure and what changes it. */
    public static final class Senses {
        public float base, flat, percent, mult = 1f;
        void write(Out out) throws IOException { out.writeFloat(base); out.writeFloat(flat); out.writeFloat(percent); out.writeFloat(mult); }
        static Senses read(In in) throws IOException {
            Senses s = new Senses();
            s.base = number(in); s.flat = number(in); s.percent = number(in); s.mult = number(in);
            return s;
        }
    }

    /** A fleet the host sees, now. 'shown' is how far it has faded in (0 to 1), 'contact' the same for the sensors' word of it. */
    public static final class Fleet {
        public int num;
        public float x, y, facing, shown = 1f, contact = 1f;
        /** How fast it goes, for its engines and trail. */
        public float vx, vy;
    }

    /** Every fleet the host sees in the place it is in (one not in here isn't seen), and what the host's own fleet sees with. */
    public static final class Fleets {
        public String location = "";
        public double seconds;
        public Senses sensors = new Senses();
        public boolean transponder;
        /** How fast the host's own fleet goes. */
        public float vx, vy;
        public final List<Fleet> list = new ArrayList<Fleet>();

        public byte[] encode() {
            Msg.W w = new Msg.W();
            try {
                w.out.writeUTF(cap(location));
                w.out.writeDouble(seconds);
                sensors.write(w.out);
                w.out.writeBoolean(transponder);
                w.out.writeShort(speed(vx));
                w.out.writeShort(speed(vy));
                int n = Math.min(MAX_FLEETS, list.size());
                w.out.writeShort(n);
                for (int i = 0; i < n; i++) {
                    Fleet f = list.get(i);
                    w.out.writeInt(f.num);
                    w.out.writeFloat(f.x);
                    w.out.writeFloat(f.y);
                    w.out.writeShort(Math.round(((f.facing % 360f) + 360f) % 360f * 100f));
                    w.out.writeByte(Math.round(Math.max(0f, Math.min(1f, f.shown)) * 255f));
                    w.out.writeByte(Math.round(Math.max(0f, Math.min(1f, f.contact)) * 255f));
                    w.out.writeShort(speed(f.vx));
                    w.out.writeShort(speed(f.vy));
                }
            } catch (IOException e) { throw new IllegalStateException(e); }
            return w.done();
        }

        public static Fleets decode(byte[] data) throws IOException {
            In in = Msg.reader(data);
            Fleets s = new Fleets();
            s.location = in.readUTF();
            s.seconds = seconds(in);
            s.sensors = Senses.read(in);
            s.transponder = in.readBoolean();
            s.vx = in.readShort();
            s.vy = in.readShort();
            int n = in.readShort() & 0xFFFF;
            if (n > MAX_FLEETS) throw new IOException("too many fleets: " + n);
            for (int i = 0; i < n; i++) {
                Fleet f = new Fleet();
                f.num = in.readInt();
                f.x = place(in);
                f.y = place(in);
                f.facing = (in.readShort() & 0xFFFF) / 100f;
                f.shown = (in.readByte() & 0xFF) / 255f;
                f.contact = (in.readByte() & 0xFF) / 255f;
                f.vx = in.readShort();
                f.vy = in.readShort();
                s.list.add(f);
            }
            return s;
        }
    }

    public static final class Ship {
        public String id = "", hullId = "", name = "";
        public boolean flagship, mothballed;
    }

    /** What a fleet is. Number 0 is the host's own. */
    public static final class About {
        public int num;
        public String id = "", name = "", faction = "";
        public boolean transponder, station, plainName;
        public Senses profile = new Senses();
        public final List<Ship> ships = new ArrayList<Ship>();

        public byte[] encode() {
            Msg.W w = new Msg.W();
            try {
                w.out.writeInt(num);
                w.out.writeUTF(cap(id));
                w.out.writeUTF(cap(name));
                w.out.writeUTF(cap(faction));
                w.out.writeByte((transponder ? 1 : 0) | (station ? 2 : 0) | (plainName ? 4 : 0));
                profile.write(w.out);
                int n = Math.min(MAX_SHIPS, ships.size());
                w.out.writeShort(n);
                for (int i = 0; i < n; i++) {
                    Ship s = ships.get(i);
                    w.out.writeUTF(cap(s.id));
                    w.out.writeUTF(cap(s.hullId));
                    w.out.writeUTF(cap(s.name));
                    w.out.writeByte((s.flagship ? 1 : 0) | (s.mothballed ? 2 : 0));
                }
            } catch (IOException e) { throw new IllegalStateException(e); }
            return w.done();
        }

        public static About decode(byte[] data) throws IOException {
            In in = Msg.reader(data);
            About a = new About();
            a.num = in.readInt();
            a.id = in.readUTF();
            a.name = in.readUTF();
            a.faction = in.readUTF();
            int f = in.readByte();
            a.transponder = (f & 1) != 0; a.station = (f & 2) != 0; a.plainName = (f & 4) != 0;
            a.profile = Senses.read(in);
            int n = in.readShort() & 0xFFFF;
            if (n > MAX_SHIPS) throw new IOException("too many ships: " + n);
            for (int i = 0; i < n; i++) {
                Ship s = new Ship();
                s.id = in.readUTF();
                s.hullId = in.readUTF();
                s.name = in.readUTF();
                int g = in.readByte();
                s.flagship = (g & 1) != 0; s.mothballed = (g & 2) != 0;
                a.ships.add(s);
            }
            return a;
        }
    }

    /** Something in the place other than a fleet or an asteroid. */
    public static final class Thing {
        public String id = "";
        /** The host sees it; it is of a kind (type) that can be made afresh; it goes round something, 'angle' far. */
        public boolean seen, custom, orbits;
        public float x, y, facing, angle;
        /** Only for a kind the host sees. */
        public String type = "", name = "", faction = "";
        /** And if it orbits: round what, how far out and how many days once round, so that one made afresh does too. */
        public String focus = "";
        public float radius, period;
    }

    public static final class Things {
        public String location = "";
        public double seconds;
        public final List<Thing> list = new ArrayList<Thing>();

        public byte[] encode() {
            Msg.W w = new Msg.W();
            try {
                w.out.writeUTF(cap(location));
                w.out.writeDouble(seconds);
                int n = Math.min(MAX_THINGS, list.size());
                w.out.writeShort(n);
                for (int i = 0; i < n; i++) {
                    Thing t = list.get(i);
                    boolean named = t.custom && t.seen;
                    w.out.writeUTF(cap(t.id));
                    w.out.writeByte((t.seen ? 1 : 0) | (t.custom ? 2 : 0) | (t.orbits ? 4 : 0));
                    w.out.writeFloat(t.x);
                    w.out.writeFloat(t.y);
                    w.out.writeFloat(t.facing);
                    if (t.orbits) w.out.writeFloat(t.angle);
                    if (named) { w.out.writeUTF(cap(t.type)); w.out.writeUTF(cap(t.name)); w.out.writeUTF(cap(t.faction)); }
                    if (named && t.orbits) { w.out.writeUTF(cap(t.focus)); w.out.writeFloat(t.radius); w.out.writeFloat(t.period); }
                }
            } catch (IOException e) { throw new IllegalStateException(e); }
            return w.done();
        }

        public static Things decode(byte[] data) throws IOException {
            In in = Msg.reader(data);
            Things s = new Things();
            s.location = in.readUTF();
            s.seconds = seconds(in);
            int n = in.readShort() & 0xFFFF;
            if (n > MAX_THINGS) throw new IOException("too many things: " + n);
            for (int i = 0; i < n; i++) {
                Thing t = new Thing();
                t.id = in.readUTF();
                int f = in.readByte();
                t.seen = (f & 1) != 0; t.custom = (f & 2) != 0; t.orbits = (f & 4) != 0;
                t.x = place(in);
                t.y = place(in);
                t.facing = place(in);
                if (t.orbits) t.angle = place(in);
                if (t.custom && t.seen) { t.type = in.readUTF(); t.name = in.readUTF(); t.faction = in.readUTF(); }
                if (t.custom && t.seen && t.orbits) { t.focus = in.readUTF(); t.radius = place(in); t.period = place(in); }
                s.list.add(t);
            }
            return s;
        }
    }

    /** The joiner's side: the newest of each, filled by the network thread, read by the game thread. */
    public static final class Inbox {
        private Fleets fleets;
        private Things things;
        private final Map<Integer, About> abouts = new LinkedHashMap<Integer, About>();

        public synchronized void clear() { fleets = null; things = null; abouts.clear(); }

        /** A message that doesn't read is left out: the next one of its kind replaces it. */
        public void take(byte type, byte[] data) {
            try {
                if (type == Msg.MAP_FLEETS) { Fleets f = Fleets.decode(data); synchronized (this) { fleets = f; } }
                else if (type == Msg.MAP_THINGS) { Things t = Things.decode(data); synchronized (this) { things = t; } }
                else if (type == Msg.MAP_FLEET) {
                    About a = About.decode(data);
                    synchronized (this) { if (abouts.size() < MAX_FLEETS || abouts.containsKey(a.num)) abouts.put(a.num, a); }
                }
            } catch (IOException e) { /* left out */ }
        }

        /** The newest word on the fleets, once, or null. */
        public synchronized Fleets takeFleets() { Fleets f = fleets; fleets = null; return f; }
        public synchronized Things takeThings() { Things t = things; things = null; return t; }
        /** What fleets are, those heard since the last call. */
        public synchronized List<About> takeAbouts() {
            List<About> l = new ArrayList<About>(abouts.values());
            abouts.clear();
            return l;
        }
    }

    public static final Inbox inbox = new Inbox();
}
