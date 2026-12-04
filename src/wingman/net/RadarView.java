package wingman.net;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * What the host's campaign radar shows (Msg.RADAR, host -> joiners who are looking at the lobby's Radar page):
 * where the host's fleet is and what is around it, so joiners waiting in the lobby can see the map too. Built by
 * wingman.HostRadar about once a second; positions are relative to the host's fleet, in the game's map units.
 */
public final class RadarView {
    /** Most things sent; the nearest come first, so a crowded view loses its far edge. */
    public static final int MAX_BLIPS = 160;
    /** How far out things are sent (map units from the host's fleet): the widest zoom on the joiner's page. */
    public static final float REACH = 12000f;

    public static final int STAR = 0, PLANET = 1, STATION = 2, JUMP_POINT = 3, FLEET = 4, CONTACT = 5, OBJECTIVE = 6, GATE = 7, OTHER = 8;
    /** Blip flags: hostile to the host; the host's own fleet; a market (a colony or a station with one). */
    public static final int HOSTILE = 1, OWN = 2, MARKET = 4;

    public static final class Blip {
        public int kind = OTHER;
        /** From the host's fleet, map units (y up). */
        public float x, y;
        /** Its size on the map (a planet's or a star's radius), map units. */
        public float radius;
        /** Fleets: the way it is heading, degrees (0 = right, counter-clockwise). */
        public float facing;
        /** 0xRRGGBB: the faction's colour, a planet's map colour, grey for a sensor contact. */
        public int color = 0xFFFFFF;
        /** Fleets: 0 to 3, the game's fleet icon size. */
        public int size;
        public int flags;
        /** Fleets: how many ships (0 unknown). */
        public int ships;
        /** Its name, and a second line (faction, type, "14 ships"). */
        public String name = "", sub = "";
        /** The game's map icon for it, a path under graphics/ ("" for the joiner's default for its kind). */
        public String icon = "";
    }

    /** Where the host is: "Corvus Star System", "Hyperspace". */
    public String location = "";
    /** The location's id (for the navigator, later: clicks only count in the same place). */
    public String locationId = "";
    public boolean hyperspace;
    /** The game's date on the host, as the game writes it. */
    public String date = "";
    /** The host's fleet: its place on the map (map units), heading, sensor range, name and size. */
    public float hostX, hostY, hostFacing, sensorRange;
    public String hostFleet = "";
    public int hostShips;
    /** 1 when the host's fleet is moving. */
    public boolean moving;
    public List<Blip> blips = new ArrayList<Blip>();

    private static String cap(String s, int n) { return s == null ? "" : s.length() > n ? s.substring(0, n) : s; }
    private static int clampShort(float v) { return Math.max(-32768, Math.min(32767, Math.round(v))); }

    public byte[] encode() {
        Msg.W w = new Msg.W();
        try {
            w.out.writeUTF(cap(location, 60));
            w.out.writeUTF(cap(locationId, 80));
            w.out.writeBoolean(hyperspace);
            w.out.writeUTF(cap(date, 40));
            w.out.writeFloat(hostX);
            w.out.writeFloat(hostY);
            w.out.writeShort(Math.round(norm(hostFacing) * 10f));
            w.out.writeShort(clampShort(Math.max(0f, sensorRange)));
            w.out.writeUTF(cap(hostFleet, 60));
            w.out.writeShort(Math.max(0, Math.min(9999, hostShips)));
            w.out.writeBoolean(moving);
            int n = Math.min(blips.size(), MAX_BLIPS);
            w.out.writeByte(n);
            for (int i = 0; i < n; i++) {
                Blip b = blips.get(i);
                w.out.writeByte(b.kind);
                w.out.writeShort(clampShort(b.x / 2f)); // (2 units a step: plenty for a picture)
                w.out.writeShort(clampShort(b.y / 2f));
                w.out.writeShort(clampShort(Math.max(0f, b.radius)));
                w.out.writeByte(Math.round(norm(b.facing) / 360f * 256f) & 0xFF);
                w.out.writeByte((b.color >> 16) & 0xFF);
                w.out.writeByte((b.color >> 8) & 0xFF);
                w.out.writeByte(b.color & 0xFF);
                w.out.writeByte(Math.max(0, Math.min(3, b.size)));
                w.out.writeByte(b.flags);
                w.out.writeShort(Math.max(0, Math.min(9999, b.ships)));
                w.out.writeUTF(cap(b.name, 48));
                w.out.writeUTF(cap(b.sub, 60));
                w.out.writeUTF(cap(b.icon, 120));
            }
        } catch (IOException ex) { throw new IllegalStateException(ex); }
        return w.done();
    }

    public static RadarView decode(byte[] data) throws IOException {
        In in = Msg.reader(data);
        RadarView r = new RadarView();
        r.location = Roster.clean(in.readUTF());
        r.locationId = in.readUTF();
        r.hyperspace = in.readBoolean();
        r.date = Roster.clean(in.readUTF());
        r.hostX = in.readFloat();
        r.hostY = in.readFloat();
        if (Float.isNaN(r.hostX) || Float.isInfinite(r.hostX)) r.hostX = 0f;
        if (Float.isNaN(r.hostY) || Float.isInfinite(r.hostY)) r.hostY = 0f;
        r.hostFacing = in.readShort() / 10f;
        r.sensorRange = in.readShort() & 0xFFFF;
        if (r.sensorRange > 32767f) r.sensorRange = 0f;
        r.hostFleet = Roster.clean(in.readUTF());
        r.hostShips = Math.max(0, (int) in.readShort());
        r.moving = in.readBoolean();
        int n = in.readByte() & 0xFF;
        if (n > MAX_BLIPS) throw new IOException("too many radar blips");
        for (int i = 0; i < n; i++) {
            Blip b = new Blip();
            b.kind = in.readByte() & 0xFF;
            if (b.kind > OTHER) b.kind = OTHER;
            b.x = in.readShort() * 2f;
            b.y = in.readShort() * 2f;
            b.radius = Math.max(0, in.readShort());
            b.facing = (in.readByte() & 0xFF) / 256f * 360f;
            int cr = in.readByte() & 0xFF, cg = in.readByte() & 0xFF, cb = in.readByte() & 0xFF;
            b.color = (cr << 16) | (cg << 8) | cb;
            b.size = Math.min(3, in.readByte() & 0xFF);
            b.flags = in.readByte() & 0xFF;
            b.ships = Math.max(0, (int) in.readShort());
            b.name = Roster.clean(in.readUTF());
            b.sub = Roster.clean(in.readUTF());
            b.icon = in.readUTF();
            r.blips.add(b);
        }
        return r;
    }

    /** An angle in [0, 360). */
    static float norm(float a) {
        if (Float.isNaN(a) || Float.isInfinite(a)) return 0f;
        a %= 360f;
        return a < 0f ? a + 360f : a;
    }

    /** The size of icon the game gives a fleet of this many fleet points (0 to 3). */
    public static int sizeOf(float fleetPoints) {
        if (fleetPoints >= 200f) return 3;
        if (fleetPoints >= 100f) return 2;
        if (fleetPoints >= 40f) return 1;
        return 0;
    }
}
