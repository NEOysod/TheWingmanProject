package wingman.net;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The host's campaign map on a joiner's PC: the messages, and the joiner's side of receiving the packed campaign.
 * Opening it, and everything about trust, is in wingman.MapCopy; this only moves bytes and never looks inside them.
 *
 * The joiner asks (ASK). The host answers with how it is coming along (WAIT: not packed yet; NO), then COMING with
 * the sizes, and the packed campaign follows in pieces. Once the joiner has it open (OPENED), the host says where its
 * fleet is (Where) until the joiner stops (STOP) or the host leaves that campaign (OVER).
 */
public final class MapShare {
    private MapShare() {}

    /** joiner -> host */
    public static final int ASK = 0, STOP = 1, OPENED = 2, FAILED = 3, NEVERMIND = 4; // (NEVERMIND: no fresh copy after all, but still on the map)
    /** host -> joiner */
    public static final int WAIT = 0, COMING = 1, NO = 2, OVER = 3;

    /** A piece's size: small enough that a battle's messages never wait long behind one. */
    public static final int PIECE = 64 * 1024;
    /** Nothing sensible is bigger; an announcement past this is refused before any memory is set aside. */
    public static final int MAX_PACKED = 512 * 1024 * 1024;
    public static final long MAX_FULL = 4L * 1024 * 1024 * 1024;

    public static byte[] join(int word, String why) {
        Msg.W w = new Msg.W();
        try {
            w.out.writeByte(word);
            w.out.writeUTF(why == null ? "" : why.length() > 200 ? why.substring(0, 200) : why);
        } catch (IOException e) { throw new IllegalStateException(e); }
        return w.done();
    }

    public static final class Offer {
        public int status, id, packed;
        public long full;
        public String text = "";
        /** The host's map time when it was packed (see MapLive), -1 from an older host. */
        public double seconds = -1;

        public Offer() {}
        public Offer(int status, String text) { this.status = status; this.text = text; }

        public byte[] encode() {
            Msg.W w = new Msg.W();
            try {
                w.out.writeByte(status);
                w.out.writeUTF(text.length() > 400 ? text.substring(0, 400) : text);
                w.out.writeInt(id);
                w.out.writeInt(packed);
                w.out.writeLong(full);
                w.out.writeDouble(seconds);
            } catch (IOException e) { throw new IllegalStateException(e); }
            return w.done();
        }

        public static Offer decode(byte[] data) throws IOException {
            In in = Msg.reader(data);
            Offer o = new Offer();
            o.status = in.readByte();
            o.text = Roster.cleanLong(in.readUTF());
            o.id = in.readInt();
            o.packed = in.readInt();
            o.full = in.readLong();
            if (in.remaining() > 0) o.seconds = in.readDouble();
            if (!(o.seconds >= 0 && o.seconds < 1e12)) o.seconds = -1;
            if (o.status == COMING && (o.packed <= 0 || o.packed > MAX_PACKED || o.full <= 0 || o.full > MAX_FULL)) throw new IOException("a campaign of an impossible size");
            return o;
        }
    }

    /** Where the host's fleet is, and what the host is doing. */
    public static final class Where {
        public String location = "", doing = "";
        public long date;
        public boolean paused;
        public float x, y, facing;

        public byte[] encode() {
            Msg.W w = new Msg.W();
            try {
                w.out.writeUTF(location.length() > 200 ? location.substring(0, 200) : location);
                w.out.writeUTF(doing.length() > 120 ? doing.substring(0, 120) : doing);
                w.out.writeLong(date);
                w.out.writeBoolean(paused);
                w.out.writeFloat(x);
                w.out.writeFloat(y);
                w.out.writeFloat(facing);
            } catch (IOException e) { throw new IllegalStateException(e); }
            return w.done();
        }

        public static Where decode(byte[] data) throws IOException {
            In in = Msg.reader(data);
            Where s = new Where();
            s.location = in.readUTF();
            s.doing = Roster.cleanLong(in.readUTF());
            s.date = in.readLong();
            s.paused = in.readBoolean();
            s.x = in.readFloat();
            s.y = in.readFloat();
            s.facing = in.readFloat();
            if (bad(s.x) || bad(s.y) || bad(s.facing)) throw new IOException("not a place");
            return s;
        }

        private static boolean bad(float f) { return Float.isNaN(f) || Math.abs(f) > 1e7f; }
    }

    public static int pieces(int packed) { return (int) (((long) packed + PIECE - 1) / PIECE); }

    public static byte[] piece(int id, int index, byte[] packed) {
        int at = index * PIECE, n = Math.min(PIECE, packed.length - at);
        Msg.W w = new Msg.W();
        try {
            w.out.writeInt(id);
            w.out.writeInt(index);
            w.out.write(packed, at, n);
        } catch (IOException e) { throw new IllegalStateException(e); }
        return w.done();
    }

    /** One packed campaign on its way to one player: a few pieces at a time, more as they get out. */
    public static final class Sending {
        final int id;
        final byte[] packed;
        int next;

        public Sending(int id, byte[] packed) { this.id = id; this.packed = packed; }

        /** Call each frame. True once the last piece is on its way. */
        public boolean feed(Conn c) {
            int all = pieces(packed.length);
            while (next < all && c.queued() < 4) c.send(Msg.MAP_PIECE, piece(id, next++, packed));
            return next >= all;
        }

        public int percent() { return (int) (100L * next / Math.max(1, pieces(packed.length))); }
    }

    /** The joiner's side. Filled by the network thread, read by the game thread. */
    public static final class Incoming {
        private boolean asked;
        private Offer offer;
        private List<byte[]> parts;
        private int got;
        private byte[] whole;
        private String ended;
        private Where where;

        /** We are about to ask: anything from before is forgotten. */
        public synchronized void begin() { clear(); asked = true; }

        /** No longer wanted: whatever still arrives is dropped. */
        public synchronized void clear() {
            asked = false; offer = null; parts = null; got = 0; whole = null; ended = null; where = null;
        }

        public synchronized void take(byte type, byte[] data) {
            try {
                if (type == Msg.MAP_STATE) { where = Where.decode(data); return; }
                if (type == Msg.MAP_OFFER) {
                    Offer o = Offer.decode(data);
                    if (o.status == OVER) { ended = o.text; return; }
                    if (!asked) return;
                    offer = o;
                    parts = o.status == COMING ? new ArrayList<byte[]>() : null;
                    got = 0;
                    return;
                }
                if (!asked || offer == null || parts == null) return; // nothing we asked for
                In in = Msg.reader(data);
                if (in.readInt() != offer.id) return; // of one we gave up on
                int index = in.readInt(), n = in.remaining();
                if (index != parts.size() || n != Math.min(PIECE, offer.packed - got)) throw new IOException("the map arrived out of order");
                byte[] b = new byte[n];
                in.readFully(b);
                parts.add(b);
                got += n;
                if (got < offer.packed) return;
                byte[] all = new byte[got];
                int at = 0;
                for (byte[] p : parts) { System.arraycopy(p, 0, all, at, p.length); at += p.length; }
                parts = null;
                whole = all;
                asked = false;
            } catch (IOException e) {
                fail("The map didn't arrive in one piece (" + e.getMessage() + ").");
            } catch (OutOfMemoryError e) {
                fail("There isn't enough free memory for the host's map.");
            }
        }

        private void fail(String why) { clear(); offer = new Offer(NO, why); }

        /** The host's last word on our asking, or null. */
        public synchronized Offer offer() { return offer; }
        public synchronized int percent() { return offer == null || offer.packed <= 0 ? 0 : (int) (100L * got / offer.packed); }
        /** The whole packed campaign, once, when it is all here. */
        public synchronized byte[] takeWhole() { byte[] b = whole; whole = null; return b; }
        /** Why the host ended the map, once, or null. */
        public synchronized String takeEnded() { String s = ended; ended = null; return s; }
        /** The newest word on where the host is, once, or null. */
        public synchronized Where takeWhere() { Where s = where; where = null; return s; }
    }

    public static final Incoming incoming = new Incoming();
}
