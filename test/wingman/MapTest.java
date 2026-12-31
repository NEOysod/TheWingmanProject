package wingman;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Random;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.security.TypePermission;

import wingman.net.ClientLink;
import wingman.net.HostSession;
import wingman.net.MapLive;
import wingman.net.MapShare;
import wingman.net.ModList;
import wingman.net.Msg;

/** The host's campaign map on a joiner's PC, without the game: the messages, the sending, and the safety pieces. */
public class MapTest {
    static int fails;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }

    static MapShare.Offer coming(int id, int packed, long full) {
        MapShare.Offer o = new MapShare.Offer(MapShare.COMING, "");
        o.id = id; o.packed = packed; o.full = full;
        return o;
    }

    static byte[] noise(int n) { byte[] b = new byte[n]; new Random(5).nextBytes(b); return b; }

    static String clean(String text, int chunk, String... hide) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MapCopy.NoPaths p = new MapCopy.NoPaths(out, Arrays.asList(hide));
        byte[] b = text.getBytes("UTF-8");
        for (int i = 0; i < b.length; i += chunk) p.write(b, i, Math.min(chunk, b.length - i));
        p.close();
        return new String(out.toByteArray(), "UTF-8");
    }

    static boolean refuses(XStream x, String xml) {
        try { x.fromXML(xml); return false; } catch (Throwable t) { return true; }
    }

    public static void main(String[] a) throws Exception {
        // ---- messages ----
        MapShare.Where w = new MapShare.Where();
        w.location = "corvus"; w.doing = "at Jangala"; w.date = 1L << 41; w.paused = true; w.x = -1500.5f; w.y = 22f; w.facing = 270f;
        MapShare.Where w2 = MapShare.Where.decode(w.encode());
        check(w2.location.equals("corvus") && w2.doing.equals("at Jangala") && w2.date == w.date && w2.paused && w2.x == w.x && w2.y == 22f && w2.facing == 270f, "where: round trip");
        w.x = Float.NaN;
        try { MapShare.Where.decode(w.encode()); check(false, "where: no place at all is refused"); } catch (java.io.IOException e) { /* refused */ }
        MapShare.Offer o = MapShare.Offer.decode(coming(7, 1000, 9000).encode());
        check(o.status == MapShare.COMING && o.id == 7 && o.packed == 1000 && o.full == 9000, "offer: round trip");
        for (long[] bad : new long[][] { { 0, 5 }, { -1, 5 }, { 5, 0 }, { Integer.MAX_VALUE, 5 }, { 5, Long.MAX_VALUE } }) {
            try { MapShare.Offer.decode(coming(1, (int) bad[0], bad[1]).encode()); check(false, "offer: impossible size " + bad[0] + "/" + bad[1]); } catch (java.io.IOException e) { /* refused */ }
        }

        // ---- what moves on the map ----
        MapShare.Offer timed = coming(7, 1000, 9000);
        timed.seconds = 1234.5;
        byte[] tb = timed.encode();
        check(MapShare.Offer.decode(tb).seconds == 1234.5, "offer: the map time it was packed at");
        check(MapShare.Offer.decode(Arrays.copyOf(tb, tb.length - 8)).seconds == -1, "offer: an older host's, with no time");
        MapLive.Fleets fs = new MapLive.Fleets();
        fs.location = "corvus"; fs.seconds = 1e7 + 0.25; fs.transponder = true;
        fs.sensors.base = 300; fs.sensors.flat = 10; fs.sensors.percent = -20; fs.sensors.mult = 0.5f;
        for (int i = 0; i < 300; i++) {
            MapLive.Fleet f = new MapLive.Fleet();
            f.num = i + 1; f.x = i * 10.5f; f.y = -i; f.facing = i == 0 ? -90f : i * 1.17f; f.shown = i % 2; f.contact = 0.5f; f.vx = i; f.vy = -i;
            fs.list.add(f);
        }
        MapLive.Fleets fd = MapLive.Fleets.decode(fs.encode());
        check(fd.location.equals("corvus") && fd.seconds == fs.seconds && fd.transponder && fd.sensors.base == 300 && fd.sensors.flat == 10
                && fd.sensors.percent == -20 && fd.sensors.mult == 0.5f && fd.list.size() == 300, "fleets: round trip");
        check(Math.abs(fd.list.get(0).facing - 270f) < 0.01f && Math.abs(fd.list.get(299).facing - 299 * 1.17f % 360f) < 0.01f, "fleets: facing");
        check(fd.list.get(7).num == 8 && fd.list.get(7).x == 73.5f && fd.list.get(7).shown == 1f && fd.list.get(6).shown == 0f && Math.abs(fd.list.get(7).contact - 0.5f) < 0.01f, "fleets: one of them");
        check(fd.list.get(7).vx == 7f && fd.list.get(7).vy == -7f, "fleets: how fast");
        check(fs.encode().length < 300 * 22 + 64, "fleets: 20 bytes a fleet");
        MapLive.About ab = new MapLive.About();
        ab.num = 4; ab.id = "fleet_1"; ab.name = "Patrol"; ab.faction = "hegemony"; ab.station = true; ab.profile.base = 90;
        for (int i = 0; i < 3; i++) { MapLive.Ship sh = new MapLive.Ship(); sh.id = "m" + i; sh.hullId = "lasher"; sh.name = "HSS " + i; sh.flagship = i == 1; sh.mothballed = i == 2; ab.ships.add(sh); }
        MapLive.About ad = MapLive.About.decode(ab.encode());
        check(ad.num == 4 && ad.id.equals("fleet_1") && ad.faction.equals("hegemony") && ad.station && !ad.transponder && !ad.plainName && ad.profile.base == 90 && ad.ships.size() == 3
                && ad.ships.get(1).flagship && ad.ships.get(2).mothballed && !ad.ships.get(2).flagship && ad.ships.get(2).name.equals("HSS 2"), "what a fleet is: round trip");
        MapLive.Things ts = new MapLive.Things();
        ts.location = "corvus"; ts.seconds = 5;
        MapLive.Thing t1 = new MapLive.Thing(), t2 = new MapLive.Thing();
        t1.id = "jangala"; t1.seen = true; t1.orbits = true; t1.angle = 123.5f; t1.x = 4;
        t2.id = "relay"; t2.seen = true; t2.custom = true; t2.type = "comm_relay"; t2.name = "Relay"; t2.faction = "neutral"; t2.y = 9;
        ts.list.add(t1); ts.list.add(t2);
        MapLive.Things td = MapLive.Things.decode(ts.encode());
        check(td.list.size() == 2 && td.list.get(0).angle == 123.5f && td.list.get(0).type.isEmpty() && td.list.get(1).type.equals("comm_relay") && td.list.get(1).y == 9 && !td.list.get(1).orbits, "things: round trip");
        t2.orbits = true; t2.focus = "jangala"; t2.radius = 400; t2.period = -31;
        MapLive.Thing round = MapLive.Things.decode(ts.encode()).list.get(1);
        check(round.focus.equals("jangala") && round.radius == 400 && round.period == -31, "things: what one goes round");
        t2.seen = false;
        check(MapLive.Things.decode(ts.encode()).list.get(1).type.isEmpty(), "things: what the host doesn't see isn't described");
        t1.x = Float.NaN;
        try { MapLive.Things.decode(ts.encode()); check(false, "things: no place at all is refused"); } catch (java.io.IOException e) { /* refused */ }
        fs.sensors.base = Float.POSITIVE_INFINITY;
        try { MapLive.Fleets.decode(fs.encode()); check(false, "fleets: endless sensors are refused"); } catch (java.io.IOException e) { /* refused */ }
        fs.sensors.base = 1;
        MapLive.Inbox box = new MapLive.Inbox();
        box.take(Msg.MAP_FLEETS, fs.encode());
        box.take(Msg.MAP_FLEETS, new byte[] { 1 });
        check(box.takeFleets() != null && box.takeFleets() == null, "inbox: the newest that reads, once");
        box.take(Msg.MAP_FLEET, ab.encode());
        ab.name = "Renamed";
        box.take(Msg.MAP_FLEET, ab.encode());
        java.util.List<MapLive.About> heard = box.takeAbouts();
        check(heard.size() == 1 && heard.get(0).name.equals("Renamed") && box.takeAbouts().isEmpty(), "inbox: the newest word on each fleet");

        // ---- the time shown follows the time told: smooth, never back, at once when far behind ----
        double shown = 100;
        for (int i = 0; i < 60; i++) { double next = MapFollow.ease(shown, 100.5, 1 / 60f, false); check(next >= shown && next <= 100.5, "time: goes on"); shown = next; }
        check(100.5 - shown < 0.001, "time: gets there within a second");
        check(MapFollow.ease(100, 99, 0.1f, false) == 100, "time: never back");
        check(MapFollow.ease(100, 200, 0.01f, false) == 200 && MapFollow.ease(100, 101, 0.01f, true) == 101, "time: at once when far behind or come from elsewhere");

        // ---- the date: a real clock of the game, whose cycles (year 206) are long before 1970 ----
        com.fs.starfarer.campaign.CampaignClock hosts = new com.fs.starfarer.campaign.CampaignClock(), ours = new com.fs.starfarer.campaign.CampaignClock();
        hosts.advance(4567.8f);
        check(hosts.getTimestamp() < 0, "date: below 0");
        MapFollow.date(ours, hosts.getTimestamp());
        check(ours.getTimestamp() == hosts.getTimestamp() && ours.getDateString().equals(hosts.getDateString()) && ours.getHour() == hosts.getHour(), "date: ours follows: " + ours.getDateString() + " / " + hosts.getDateString());

        // ---- a panel's buttons ----
        java.util.List<float[]> rows = Panel.rows(new float[] { 50, 60, 70 }, 300, 8);
        check(rows.size() == 1 && rows.get(0)[0] == rows.get(0)[2], "buttons: equal when they fit");
        rows = Panel.rows(new float[] { 40, 140, 40 }, 300, 8);
        check(rows.size() == 1 && rows.get(0)[1] >= 140 && Math.abs(rows.get(0)[0] + rows.get(0)[1] + rows.get(0)[2] + 16 - 300) < 0.01f, "buttons: a long label gets its room");
        rows = Panel.rows(new float[] { 140, 140, 140 }, 300, 8);
        check(rows.size() == 2 && rows.get(1)[0] == 300, "buttons: a next row when they don't fit");

        // ---- the player's own saves, before and after ----
        java.util.List<String> saves = Arrays.asList("Ann, level 3\t100/1", "Bob, level 9\t200/2");
        check(SaveWatch.changed(saves, Arrays.asList(saves.get(1), saves.get(0))).isEmpty(), "saves: the same in another order");
        String more = SaveWatch.changed(saves, Arrays.asList(saves.get(0), saves.get(1), "Cy, level 1\t300/3"));
        check(more.contains("Cy, level 1") && !more.contains("Ann") && !more.contains("300") && !more.contains("No longer"), "saves: a new one is named: " + more);
        check(SaveWatch.changed(saves, Arrays.asList(saves.get(0))).contains("No longer there as it was: Bob, level 9"), "saves: one gone is named");
        check(SaveWatch.changed(saves, Arrays.asList(saves.get(0), "Bob, level 9\t250/2")).startsWith("New or changed"), "saves: one written over is named");

        // ---- receiving ----
        for (int size : new int[] { 1, MapShare.PIECE - 1, MapShare.PIECE, MapShare.PIECE + 1, 5 * MapShare.PIECE + 77 }) {
            byte[] data = noise(size);
            MapShare.Incoming in = new MapShare.Incoming();
            in.begin();
            in.take(Msg.MAP_OFFER, coming(3, size, size).encode());
            for (int i = 0; i < MapShare.pieces(size); i++) {
                check(in.takeWhole() == null, "receiving: not whole before the last piece");
                in.take(Msg.MAP_PIECE, MapShare.piece(3, i, data));
            }
            check(Arrays.equals(in.takeWhole(), data), "receiving: " + size + " bytes arrive as sent");
            check(in.takeWhole() == null, "receiving: taken once");
        }
        byte[] data = noise(3 * MapShare.PIECE);
        MapShare.Incoming in = new MapShare.Incoming();
        in.take(Msg.MAP_OFFER, coming(3, data.length, 9).encode());
        in.take(Msg.MAP_PIECE, MapShare.piece(3, 0, data));
        check(in.offer() == null, "receiving: nothing is taken that wasn't asked for");
        in.begin();
        in.take(Msg.MAP_OFFER, coming(3, data.length, 9).encode());
        in.take(Msg.MAP_PIECE, MapShare.piece(2, 0, data));
        check(in.percent() == 0, "receiving: pieces of another packing are left out");
        in.take(Msg.MAP_PIECE, MapShare.piece(3, 1, data));
        check(in.offer().status == MapShare.NO, "receiving: a missing piece ends it");
        in.begin();
        in.take(Msg.MAP_OFFER, coming(3, MapShare.PIECE / 2, 9).encode());
        in.take(Msg.MAP_PIECE, MapShare.piece(3, 0, data));
        check(in.offer().status == MapShare.NO && in.takeWhole() == null, "receiving: more than announced ends it");
        in.begin();
        in.take(Msg.MAP_OFFER, coming(3, data.length, 9).encode());
        in.take(Msg.MAP_PIECE, MapShare.piece(3, 0, data));
        in.clear();
        in.take(Msg.MAP_PIECE, MapShare.piece(3, 1, data));
        check(in.offer() == null && in.takeWhole() == null, "receiving: what still comes after giving up is dropped");
        in.take(Msg.MAP_OFFER, new MapShare.Offer(MapShare.OVER, "gone").encode());
        check("gone".equals(in.takeEnded()) && in.takeEnded() == null, "receiving: the host ends it, heard once");
        in.take(Msg.MAP_OFFER, new byte[] { 1 });
        in.take(Msg.MAP_STATE, new byte[] { 1 });
        check(in.takeWhere() == null, "receiving: garbled messages are passed over");

        // ---- counted into the host's battle ----
        MapBattle b1 = new MapBattle();
        b1.roster(1);
        check(b1.on && b1.joinAt == 0, "battle: the roster alone starts no countdown");
        b1.battlefield(1000, true);
        check(b1.joinAt == 1000 + MapBattle.COUNT_MS, "battle: counted in though the roster came first");
        b1.joinAt = 0;
        b1.battlefield(2000, true);
        check(b1.joinAt == 0, "battle: the same battle isn't counted twice");
        b1.over();
        check(!b1.on, "battle: over");
        b1.battlefield(9000, false);
        check(b1.on && b1.joinAt == 0, "battle: with auto-join off, only the button");

        // ---- folder names left out ----
        String home = "C:\\Users\\Bob", game = "C:\\Users\\Bob\\Games\\Starsector";
        String text = "<a>C:\\Users\\Bob\\Games\\Starsector\\mods\\X</a><b>c:/users/bob/stuff</b><c>C:\\Users\\Alice</c>C:\\Users\\Bo";
        for (int chunk : new int[] { 1, 2, 7, 13, 1000 }) {
            check(clean(text, chunk, home, game, null, "C:\\", "/").equals("<a>.\\mods\\X</a><b>./stuff</b><c>C:\\Users\\Alice</c>C:\\Users\\Bo"),
                    "folder names, " + chunk + " at a time: " + clean(text, chunk, home, game));
        }
        check(clean("nothing here \u2603", 3, home).equals("nothing here \u2603"), "folder names: other text as it was");
        check(clean(text, 5).equals(text), "folder names: none known, nothing changed");
        String amp = "D:\\Tom & Jerry's\\game";
        check(clean("<p>D:\\Tom &amp; Jerry&apos;s\\game\\x</p>", 4, amp).equals("<p>.\\x</p>"), "folder names: as written in a save");

        // ---- never more than announced ----
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        GZIPOutputStream gz = new GZIPOutputStream(z);
        gz.write(new byte[5000000]);
        gz.close();
        MapCopy.Limit lim = new MapCopy.Limit(new GZIPInputStream(new ByteArrayInputStream(z.toByteArray())), 100000);
        long got = 0;
        try { byte[] b = new byte[4096]; for (int n; (n = lim.read(b, 0, b.length)) > 0; ) got += n; check(false, "limit: a small download can't unpack without end"); }
        catch (java.io.IOException e) { check(got <= 100000, "limit: stopped at " + got); }

        // ---- the strict list, on the same reader library ----
        XStream x = new XStream(new com.thoughtworks.xstream.io.xml.StaxDriver());
        MapCopy.lock(x, new TypePermission() {
            public boolean allows(Class t) { return t != null && MapCopy.PLAIN.contains(t.getName()); }
        });
        HashMap<String, Object> plain = new HashMap<String, Object>();
        plain.put("a", 1);
        check(plain.equals(x.fromXML(new XStream(new com.thoughtworks.xstream.io.xml.StaxDriver()).toXML(plain))), "strict list: plain things open");
        check(refuses(x, "<java.lang.ProcessBuilder><command><string>x</string></command></java.lang.ProcessBuilder>"), "strict list: a program to run");
        check(refuses(x, "<dynamic-proxy><interface>java.lang.Runnable</interface><handler class=\"java.beans.EventHandler\"/></dynamic-proxy>"), "strict list: a proxy");
        check(refuses(x, "<map><entry><string>a</string><java.net.URL>http://localhost/</java.net.URL></entry></map>"), "strict list: hidden inside a plain one");
        check(refuses(x, "<list><java.io.File>x</java.io.File></list>"), "strict list: a file");
        boolean threw = false;
        try { MapCopy.lock(new XStream(new com.thoughtworks.xstream.io.xml.StaxDriver()), new TypePermission() { public boolean allows(Class t) { return true; } }); } catch (IllegalStateException e) { threw = true; }
        check(threw, "strict list: one that refuses nothing is noticed, and nothing is opened");

        // ---- a host and a joiner, over a real connection ----
        int port = 24877;
        ModList mods = new ModList();
        mods.add("m", "M", "1", false);
        mods.add("u", "U", "2", true);
        HostSession host = HostSession.getOrStart(port, 4, 20, "Host", mods, HostSession.MOD_CHECK_CONTENT);
        ClientLink link = ClientLink.get();
        link.connect("127.0.0.1", port, "Friend", mods, "", "");
        for (int i = 0; i < 500 && host.getPlayers().isEmpty(); i++) { host.pump(); Thread.sleep(10); }
        check(host.getPlayers().size() == 1, "link: joined");
        HostSession.Player p = host.getPlayers().get(0);
        check(p.mods.mods.size() == 2 && ModList.differences(mods, p.mods, true).isEmpty(), "link: the joiner's mods are kept, utility ones too");
        MapShare.incoming.begin();
        for (int i = 0; i < 300 && link.getState() != ClientLink.State.CONNECTED; i++) Thread.sleep(10);
        link.getConn().send(Msg.MAP_JOIN, MapShare.join(MapShare.OPENED, "12"));
        link.getConn().send(Msg.MAP_JOIN, MapShare.join(MapShare.ASK, ""));
        for (int i = 0; i < 300 && p.mapWords.size() < 2; i++) { host.pump(); Thread.sleep(10); }
        check(p.mapWords.size() == 2 && (Integer) p.mapWords.get(0)[0] == MapShare.OPENED && "12".equals(p.mapWords.get(0)[1])
                && (Integer) p.mapWords.get(1)[0] == MapShare.ASK, "link: the host hears each word, in order");
        byte[] big = noise(9 * 1024 * 1024 + 123);
        p.conn.send(Msg.MAP_OFFER, coming(44, big.length, 1).encode());
        MapShare.Sending s = new MapShare.Sending(44, big);
        byte[] whole = null;
        boolean done = false;
        int most = 0;
        for (int i = 0; i < 6000 && whole == null; i++) {
            if (!done) done = s.feed(p.conn);
            most = Math.max(most, p.conn.queued());
            host.pump();
            whole = MapShare.incoming.takeWhole();
            Thread.sleep(2);
        }
        check(Arrays.equals(whole, big), "link: a 9 MB campaign arrives whole");
        check(most <= 8, "link: never many pieces waiting ahead of other messages (" + most + ")");
        link.disconnect();
        HostSession.stopActive();
        System.out.println(fails == 0 ? "MAP TEST OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
