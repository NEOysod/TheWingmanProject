package wingman.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The encrypted connection (SecureIO, Crypt): what gets in, what someone in between can see and do. */
public class SecureTest {
    static int failed, checks;
    static void check(String what, boolean ok) { checks++; if (!ok) failed++; System.out.println((ok ? "PASS  " : "FAIL  ") + what); }

    static final int PORT = 24961;
    static HostSession host;
    static volatile boolean pumping = true;

    /** Someone in between: passes everything on, keeps a copy, and changes it if told to. */
    static class Middle {
        final RawIO.Listener door;
        final ByteArrayOutputStream toHost = new ByteArrayOutputStream(), toJoiner = new ByteArrayOutputStream();
        interface Change { byte[] change(boolean fromJoiner, int soFar, byte[] b); }
        volatile Change change;
        Middle(final int port, final int hostPort) throws IOException {
            door = StreamIO.listen(port);
            daemon(new Runnable() { public void run() {
                while (true) try {
                    final RawIO j = door.accept(), h = StreamIO.connect("127.0.0.1", hostPort);
                    toHost.reset(); toJoiner.reset();
                    daemon(new Runnable() { public void run() { pass(j, h, true, toHost); } });
                    daemon(new Runnable() { public void run() { pass(h, j, false, toJoiner); } });
                } catch (IOException e) { return; }
            } });
        }
        void pass(RawIO from, RawIO to, boolean fromJoiner, ByteArrayOutputStream log) {
            byte[] b = new byte[70000];
            int soFar = 0;
            try {
                for (int n; (n = from.read(b, 0, b.length)) > 0; ) {
                    byte[] c = Arrays.copyOf(b, n);
                    synchronized (log) { log.write(c); }
                    Change ch = change;
                    if (ch != null) c = ch.change(fromJoiner, soFar, c);
                    soFar += n;
                    to.write(c, 0, c.length);
                }
            } catch (IOException e) { /* over */ }
            from.close(); to.close();
        }
    }
    static void daemon(Runnable r) { Thread t = new Thread(r); t.setDaemon(true); t.start(); }

    static String refusal(int port, String password, byte[] code) {
        try { Conn c = Conn.open("127.0.0.1", port, password, code); c.close("test"); return ""; }
        catch (SecureIO.Refused e) { return "refused: " + e.getMessage(); }
        catch (IOException e) { return "failed: " + e.getMessage(); }
    }

    static boolean contains(byte[] in, byte[] what) {
        for (int i = 0; i + what.length <= in.length; i++) { int k = 0; while (k < what.length && in[i + k] == what[k]) k++; if (k == what.length) return true; }
        return false;
    }

    static ClientLink.State link(String address, int port, String password) throws Exception {
        ClientLink l = ClientLink.get();
        l.connect(address, port, "Friend", new ModList(), "", password);
        long end = System.currentTimeMillis() + 15000;
        while (l.getState() == ClientLink.State.CONNECTING && System.currentTimeMillis() < end) Thread.sleep(5);
        return l.getState();
    }
    static Conn.Packet next(Conn c, byte type, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) { Conn.Packet p = c.poll(); if (p == null) Thread.sleep(2); else if (p.type == type) return p; }
        return null;
    }

    public static void main(String[] a) throws Exception {
        pieces();
        host = HostSession.getOrStart(PORT, 8, 20, "Host", new ModList(), HostSession.MOD_CHECK_OFF);
        daemon(new Runnable() { public void run() { while (pumping) { synchronized (host) { synchronized (events) { events.addAll(host.pump()); } } try { Thread.sleep(3); } catch (InterruptedException e) { return; } } } });
        Middle mid = new Middle(PORT + 1, PORT);
        ClientLink l = ClientLink.get();

        // no password: encrypted, but not verified
        String secretChat = "the pirates are behind the moon";
        check("no password: a joiner gets in", link("127.0.0.1", PORT + 1, "") == ClientLink.State.CONNECTED && next(l.getConn(), Msg.WELCOME, 3000) != null);
        check("...and neither side calls it verified", !l.verified() && !player().verified());
        l.chat(secretChat);
        check("chat arrives", next(l.getConn(), Msg.PINGS, 1) == null && waitChat(secretChat));
        byte[] seen; synchronized (mid.toHost) { seen = mid.toHost.toByteArray(); }
        check("someone in between sees neither the name nor the chat (" + seen.length + " bytes seen)", seen.length > 500 && !contains(seen, Crypt.ascii("Friend")) && !contains(seen, Crypt.ascii("pirates")));
        l.disconnect(); empty();

        // with a password
        host.setAccess("hunter2", null);
        long t0 = System.currentTimeMillis();
        check("right password: in, and both sides call it verified", link("127.0.0.1", PORT + 1, " hunter2 ") == ClientLink.State.CONNECTED && next(l.getConn(), Msg.WELCOME, 3000) != null && l.verified() && player().verified());
        System.out.println("      (took " + (System.currentTimeMillis() - t0) + " ms on this PC)");
        synchronized (mid.toHost) { seen = mid.toHost.toByteArray(); }
        check("the password is never sent", !contains(seen, Crypt.ascii("hunter2")));

        // changed on the way: one bit of a record
        mid.change = new Middle.Change() { public byte[] change(boolean j, int soFar, byte[] b) { if (!j) b[b.length / 2] ^= 1; return b; } };
        long end = System.currentTimeMillis() + 4000;
        while (l.getState() == ClientLink.State.CONNECTED && System.currentTimeMillis() < end) Thread.sleep(5);
        check("data changed on the way ends the connection (" + l.getError() + ")", l.getState() == ClientLink.State.FAILED && l.getError().contains("tampered"));
        l.disconnect(); empty();

        // changed during the opening: every kind of byte in turn
        int in = 0, tried = 0;
        for (int at : new int[] { 12, 13, 44, 45, 200, 428, 429, 440 }) { // flags, number, public value, proof
            final int where = at;
            tried++;
            mid.change = new Middle.Change() { public byte[] change(boolean j, int soFar, byte[] b) { if (j && where >= soFar && where < soFar + b.length) b[where - soFar] ^= 2; return b; } };
            if (refusal(PORT + 1, "hunter2", null).isEmpty()) in++;
            clearWaits();
        }
        for (int at : new int[] { 1, 32, 33, 300, 418, 430 }) {
            final int where = at;
            tried++;
            mid.change = new Middle.Change() { public byte[] change(boolean j, int soFar, byte[] b) { if (!j && where >= soFar && where < soFar + b.length) b[where - soFar] ^= 2; return b; } };
            if (refusal(PORT + 1, "hunter2", null).isEmpty()) in++;
            clearWaits();
        }
        check("the opening changed on the way in " + tried + " places: never gets through", in == 0);
        mid.change = null;

        // someone posing as the host, without the password
        final RawIO.Listener fake = StreamIO.listen(PORT + 2);
        final String[] fakeSaw = { "" };
        daemon(new Runnable() { public void run() {
            while (true) try {
                RawIO r = fake.accept();
                SecureIO s = SecureIO.host(r, new SecureIO.Gate() {
                    public String password() { return "a guess"; }
                    public byte[] codeSecret() { return new byte[6]; }
                    public int mustWait(String remote) { return 0; }
                    public void wrong(String remote, boolean noneGiven) { }
                    public void right(String remote) { fakeSaw[0] = "right!"; }
                });
                byte[] b = new byte[1000];
                int n = s.read(b, 0, b.length);
                fakeSaw[0] = "read " + n;
            } catch (IOException e) { if (fake.isClosed()) return; }
        } });
        String why = refusal(PORT + 2, "hunter2", null);
        check("a fake host that doesn't know the password gets nothing (" + why + ")", why.startsWith("refused") && fakeSaw[0].isEmpty());
        // a fake host that says "right" whatever was proven
        final RawIO.Listener liar = StreamIO.listen(PORT + 3);
        daemon(new Runnable() { public void run() {
            try {
                RawIO r = liar.accept();
                byte[] b = new byte[2000];
                int n = 0; while (n < 429) n += r.read(b, n, b.length - n);
                byte[] second = new byte[1 + 32 + Crypt.PUBLIC];
                System.arraycopy(new Crypt.Agree(Crypt.random(32), Crypt.random(32)).mine, 0, second, 33, Crypt.PUBLIC);
                r.write(second, 0, second.length);
                n = 0; while (n < 32) n += r.read(b, n, b.length - n);
                r.write(new byte[33], 0, 33);
                Thread.sleep(1000);
            } catch (Exception e) { /* over */ }
        } });
        why = refusal(PORT + 3, "hunter2", null);
        check("a fake host that just says yes is caught (" + why + ")", why.contains("could not prove"));

        // refusals in plain words
        check("no password typed", refusal(PORT, "", null).contains("needs a password"));
        check("wrong password", refusal(PORT, "hunter3", null).contains("Wrong password"));
        refusal(PORT, "hunter4", null); refusal(PORT, "hunter5", null);
        check("after three wrong ones, a wait, for the right one too", refusal(PORT, "hunter2", null).contains("Too many wrong passwords"));
        clearWaits();
        // many guesses at once must not slip past the count
        final int[] checked = new int[1];
        Thread[] many = new Thread[4];
        for (int i = 0; i < 4; i++) { final int k = i; many[i] = new Thread(new Runnable() { public void run() { if (refusal(PORT, "guess" + k, null).contains("Wrong password")) synchronized (checked) { checked[0]++; } } }); many[i].start(); }
        for (Thread t : many) t.join();
        check("four guesses at the same moment: at most three are looked at (" + checked[0] + ")", checked[0] > 0 && checked[0] <= 3);
        clearWaits();
        host.setAccess("", null);
        check("a password typed where none is set is not quietly ignored", refusal(PORT, "hunter2", null).contains("has no password"));
        synchronized (events) { check("the host is told of refusals", events.toString().contains("wrong password")); }

        // join codes
        byte[] secret = { 1, 2, 3, 4, 5, 6 };
        host.setCodeSecret(secret);
        JoinCode code = new JoinCode();
        code.v4 = new byte[] { 127, 0, 0, 1 }; code.port = code.v4port = PORT; code.secret = secret;
        JoinCode back = JoinCode.decode(code.encode());
        check("a code carries its secret (" + code.encode().length() + " letters)", back != null && Arrays.equals(back.secret, secret) && back.v4port == PORT);
        JoinCode full = new JoinCode();
        full.v6 = Crypt.random(16); full.v4 = Crypt.random(4); full.port = 50000; full.v4port = 50001; full.secret = secret;
        check("the longest code fits the address box (" + full.encode().length() + " of 64)", full.encode().length() <= 64 && JoinCode.decode(full.encode()) != null);
        link(code.encode(), 0, "");
        check("by a code, no password: in and verified (" + l.getError() + ")", l.getState() == ClientLink.State.CONNECTED && l.verified() && next(l.getConn(), Msg.WELCOME, 3000) != null && player().verified());
        l.disconnect(); empty();
        code.secret = new byte[] { 1, 2, 3, 4, 5, 7 };
        link(code.encode(), 0, "");
        check("a code with another secret is refused (" + l.getError() + ")", l.getState() == ClientLink.State.FAILED && l.refused != null && l.refused.contains("join code"));
        code.secret = null;
        link(code.encode(), 0, "");
        check("a code from an older Wingman is explained (" + l.getError() + ")", l.getError().contains("older Wingman"));
        clearWaits();

        // who a wrong password counts against
        String home = HostSession.guesser("/2a02:1234:5678:9a01:1:2:3:4:50000");
        check("a home's IPv6 addresses count as one, however Java writes them", home.equals(HostSession.guesser("/[2a02:1234:5678:9aff:9:8:7:6]:4 (UDP only)")) && home.equals(HostSession.guesser("name/2a02:1234:5678:9a01:0:0:0:1:7")));
        check("another home's do not", !home.equals(HostSession.guesser("/2a02:1234:5678:9b01:1:2:3:4:50000")));
        check("virtual LANs, Teredo and this network count each PC", !HostSession.guesser("/fdfd:0:0:0:0:0:1a01:203:5").equals(HostSession.guesser("/fdfd:0:0:0:0:0:1a01:204:5"))
                && !HostSession.guesser("/fe80:0:0:0:1:2:3:4%eth0:5").equals(HostSession.guesser("/fe80:0:0:0:1:2:3:5%eth0:5")) && !HostSession.guesser("/2001:0:1:2:3:4:5:6:9").equals(HostSession.guesser("/2001:0:1:2:3:4:5:7:9")));
        check("IPv4 as before", HostSession.guesser("/26.1.2.3:50000").equals("26.1.2.3") && !HostSession.guesser("/26.1.2.4:1").equals("26.1.2.3"));

        older();
        datagramsOnTheWire(l);
        cannotAccept();

        pumping = false;
        System.out.println(failed == 0 ? "SECURE TEST PASSED (" + checks + " checks)" : "SECURE TEST FAILED " + failed + " of " + checks);
        System.exit(failed == 0 ? 0 : 1);
    }

    /** Encryption refused by the game: the host is told, once, and joiners are not left waiting. */
    static void cannotAccept() throws Exception {
        java.lang.reflect.Field f = HostSession.class.getDeclaredField("server"); f.setAccessible(true);
        RawIO.Listener door = (RawIO.Listener) f.get(host);
        synchronized (events) { events.clear(); }
        host.cannotAccept(door, "the game doesn't allow it");
        host.cannotAccept(door, "the game doesn't allow it");
        Thread.sleep(300);
        synchronized (events) { check("the host is told once that friends can't connect " + events, events.toString().split("can't connect to you").length == 2); }
        check("and the door is shut", door.isClosed() && host.acceptError != null);
    }

    static final List<String> events = new ArrayList<String>();
    static HostSession.Player player() throws Exception {
        for (int i = 0; i < 500; i++) { synchronized (host) { if (!host.getPlayers().isEmpty()) return host.getPlayers().get(0); } Thread.sleep(5); }
        throw new IllegalStateException("nobody joined");
    }
    static void empty() throws Exception {
        for (int i = 0; i < 1000; i++) { synchronized (host) { if (host.getPlayers().isEmpty()) return; } Thread.sleep(5); }
        throw new IllegalStateException("still there");
    }
    static boolean waitChat(String text) throws Exception {
        for (int i = 0; i < 400; i++) { for (ChatLog.Line o : ChatLog.last(20)) if (o.text.contains(text)) return true; Thread.sleep(5); }
        return false;
    }
    static void clearWaits() throws Exception { java.lang.reflect.Field f = HostSession.class.getDeclaredField("wrongPasswords"); f.setAccessible(true); ((java.util.Map<?, ?>) f.get(host)).clear(); }

    /** The parts by themselves. */
    static void pieces() throws Exception {
        byte[] session = Crypt.random(32), pw = Crypt.ascii("pw");
        Crypt.Agree x = new Crypt.Agree(pw, session), y = new Crypt.Agree(pw, session), z = new Crypt.Agree(Crypt.ascii("pW"), session);
        check("same password: same key; another password: another key", Arrays.equals(x.with(y.mine), y.with(x.mine)) && !Arrays.equals(x.with(z.mine), z.with(x.mine)));
        check("the group is the published one", Crypt.P.bitLength() == 3072 && Crypt.P.isProbablePrime(40) && Crypt.P.shiftRight(1).isProbablePrime(40));
        int refused = 0;
        byte[] one = new byte[Crypt.PUBLIC]; one[Crypt.PUBLIC - 1] = 1;
        byte[] minus = Arrays.copyOfRange(Crypt.P.subtract(java.math.BigInteger.ONE).toByteArray(), 1, Crypt.PUBLIC + 1);
        for (byte[] bad : new byte[][] { new byte[Crypt.PUBLIC], one, minus }) try { x.with(bad); } catch (java.security.GeneralSecurityException e) { refused++; }
        check("public values that would give the key away are refused", refused == 3);
        // RFC 5869, test case 1 (the second half)
        byte[] prk = hex("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5");
        StringBuilder info = new StringBuilder(); for (int i = 0xf0; i <= 0xf9; i++) info.append((char) i);
        check("key making matches the published test", Arrays.equals(Crypt.expand(prk, info.toString(), 42), hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")));

        Crypt.Datagrams j = new Crypt.Datagrams(prk, "a", "b"), h = new Crypt.Datagrams(prk, "b", "a");
        byte[] plain = Crypt.random(40), s1 = j.seal(plain), s2 = j.seal(plain);
        check("a datagram opens as it was, and no two look alike", Arrays.equals(h.open(s1, s1.length), plain) && !Arrays.equals(s1, s2));
        check("a copy of it does not open again", h.open(s1, s1.length) == null);
        byte[] bad = s2.clone(); bad[20] ^= 1;
        check("a changed one doesn't open, and the real one still does", h.open(bad, bad.length) == null && h.open(s2, s2.length) != null);
        byte[] late = j.seal(plain), old = j.seal(plain);
        for (int i = 0; i < 500; i++) { byte[] b = j.seal(plain); h.open(b, b.length); }
        check("one 500 late still opens, once", h.open(late, late.length) != null && h.open(late, late.length) == null);
        for (int i = 0; i < 1000; i++) { byte[] b = j.seal(plain); h.open(b, b.length); }
        check("one 1500 late doesn't", h.open(old, old.length) == null);
        check("its own datagrams sent back don't open", j.open(s2, s2.length) == null);
        byte[] big = new byte[1120];
        for (int i = 0; i < 30000; i++) j.seal(big);
        long t = System.nanoTime();
        for (int i = 0; i < 30000; i++) j.seal(big);
        double us = (System.nanoTime() - t) / 30000 / 1000.0;
        check("sealing a full datagram takes " + us + " microseconds", us < 100);
    }
    static byte[] hex(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }

    /** A joiner on protocol 69 gets the refusal it knows how to show; a host on 69 hangs up on us, and we say why. */
    static void older() throws Exception {
        Conn old = new Conn(StreamIO.connect("127.0.0.1", PORT)); // no encryption, as before
        Msg.W w = new Msg.W(); w.out.writeInt(69); w.out.writeUTF("Old"); new ModList().write(w.out); w.out.writeUTF(""); w.out.writeUTF("");
        old.send(Msg.HELLO, w.done());
        Conn.Packet p = next(old, Msg.REJECT, 3000);
        check("a joiner on an older Wingman is told about the version (" + (p == null ? "nothing" : Msg.readUtf(p.data)) + ")", p != null && Msg.readUtf(p.data).contains("you have 69"));
        old.close("test");
        final RawIO.Listener oldHost = StreamIO.listen(PORT + 4);
        daemon(new Runnable() { public void run() { try { new Conn(oldHost.accept(), 256 * 1024, 300); } catch (IOException e) { /* over */ } } });
        String why = refusal(PORT + 4, "", null);
        check("an older host: said plainly (" + why + ")", why.contains("same version"));
    }

    /** The UDP side road through someone in between who copies, changes and sends again. */
    static void datagramsOnTheWire(ClientLink l) throws Exception {
        final DatagramSocket outside = new DatagramSocket(PORT + 5), inside = new DatagramSocket();
        final InetSocketAddress to = new InetSocketAddress("127.0.0.1", PORT);
        final java.net.SocketAddress[] joiner = new java.net.SocketAddress[1];
        final List<byte[]> up = java.util.Collections.synchronizedList(new ArrayList<byte[]>());
        daemon(new Runnable() { public void run() { byte[] b = new byte[4096]; while (true) try { DatagramPacket d = new DatagramPacket(b, b.length); outside.receive(d); joiner[0] = d.getSocketAddress(); up.add(Arrays.copyOf(b, d.getLength())); inside.send(new DatagramPacket(b, d.getLength(), to)); } catch (IOException e) { return; } } });
        daemon(new Runnable() { public void run() { byte[] b = new byte[4096]; while (true) try { DatagramPacket d = new DatagramPacket(b, b.length); inside.receive(d); outside.send(new DatagramPacket(b, d.getLength(), joiner[0])); } catch (IOException e) { return; } } });
        // (updates from the main thread would race the pump; only the joiner's half is needed here)
        ClientLink.udpOnly = true;
        check("by UDP alone, encrypted: in", link("127.0.0.1", PORT + 5, "") == ClientLink.State.CONNECTED);
        ClientLink.udpOnly = false;
        HostSession.Player p = player();
        long end = System.currentTimeMillis() + 5000;
        while (!l.describeUdp().contains("UDP open") && System.currentTimeMillis() < end) Thread.sleep(5);
        check("the UDP side road opens too (" + l.describeUdp() + ")", l.describeUdp().contains("UDP open"));
        Object real = p.udpAddress;
        byte[] hello = null;
        synchronized (up) { for (byte[] b : up) if (!ReliableUdp.ours(b, b.length) && b.length > 8) hello = b; }
        DatagramSocket thief = new DatagramSocket();
        for (int i = 0; i < 20; i++) thief.send(new DatagramPacket(hello, hello.length, to)); // a copy of the joiner's own, from elsewhere
        byte[] guess = hello.clone(); guess[15] += 100;
        thief.send(new DatagramPacket(guess, guess.length, to));
        Thread.sleep(300);
        check("a copied datagram sent from elsewhere doesn't steal the player's updates", real != null && real.equals(p.udpAddress));
        thief.close();
        l.disconnect();
    }
}
