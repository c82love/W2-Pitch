package com.w2.pitch;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.util.Collections;

/**
 * Tiny web server on the camera phone, so a second phone on the same Wi-Fi can
 * watch the zone and the score board and press 투구 시작 / 직전 판정 취소 / 오동작 취소.
 * The second phone opens http://&lt;ip&gt;:&lt;port&gt;/&lt;code&gt; in its browser or in this app.
 * No internet is needed. The 4-digit code keeps other people on the same Wi-Fi out.
 */
final class RemoteServer {

    interface Host {
        /** Server thread. a = one command word from the other phone (go, pause, ball, undo, o_g1 ...). */
        void onRemoteCommand(String a);

        /** Server thread. The side (auxiliary) camera phone saw a pitch cross the plate, or only says hello. */
        void onAuxEvent(boolean hello, float ny, boolean bounce, boolean inZone);
    }

    /** 1.0.0 batting: the side camera phone's swing reach (0 = inside edge of the plate, 1 = outside edge). */
    interface BatAux {
        /** Server thread. hello: only says it is there. r: how far across the plate the bat tip reached (NaN = no swing seen). */
        void onBatAux(boolean hello, float r);
    }

    /** 1.0.0: the batting mode uses its own remote page and gets swing reports on /y. */
    volatile String pageAsset = "remote.html";
    volatile BatAux batAux;

    static final int PORT = 8765;
    /** UDP port where the camera phone says "I'm here" once a second, so the app on the other phone can find it. */
    static final int BEACON_PORT = 8780;
    private static final String BEACON = "W2PITCH ";
    /** 1.4.11: second beacon with this phone's id, name and what it is doing, so the other phone can list them. */
    private static final String BEACON2 = "W2PITCH2 ";
    /** 1.4.11: what this phone is doing, shown in the other phone's list ("투구 판정", "타격"). */
    volatile String role = "투구 판정";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final Context ctx;
    /** 1.4.18: the screen in front on this phone (pitching or batting); one server for the whole app, so a
     *  remote or side camera phone stays connected when this phone moves between pitching and batting. */
    private volatile Host host;
    private volatile Object owner;
    final String code;
    volatile String state = "{\"ok\":false}";
    volatile long lastPoll;
    /** Small JPEG of the camera picture, for the other phone (only made while it asks). */
    volatile byte[] frame;
    volatile long lastFrameAsk;
    private volatile ServerSocket server;
    private volatile int port;
    private byte[] page;

    RemoteServer(Context ctx, Host host, String code) {
        this.ctx = ctx.getApplicationContext();
        this.host = host;
        this.code = code;
        loadPaired();
    }

    private static RemoteServer shared;

    /** 1.4.18: the one server of this app (same port and number in pitching and batting). */
    static synchronized RemoteServer shared(Context c) {
        if (shared == null) {
            android.content.SharedPreferences p = c.getSharedPreferences("w2pitch", Context.MODE_PRIVATE);
            String rc = p.getString("remoteCode", null);
            if (rc == null) {
                rc = String.valueOf(1000 + new java.security.SecureRandom().nextInt(9000));
                p.edit().putString("remoteCode", rc).apply();
            }
            shared = new RemoteServer(c, null, rc);
        }
        return shared;
    }

    /** 1.4.18: the screen now in front takes the server: its commands, its remote page and its name in the list. */
    void attach(Object who, Host h, String role, String page, BatAux ba) {
        owner = who;
        host = h;
        this.role = role;
        batAux = ba;
        if (!page.equals(pageAsset)) {
            synchronized (this) {
                pageAsset = page;
                this.page = null;
            }
        }
    }

    /** true when this screen is the one the server works for now (only it may publish the score) */
    boolean ownedBy(Object who) {
        return owner == who;
    }

    // ---------------------------------------------------------------- 1.4.18: pairing by 허용 (no number)

    /** Shown on the camera phone, on whatever screen is in front, when another phone asks to connect. */
    interface PairAsk {
        void ask(String id, String name, String kind);
    }

    static volatile PairAsk pairAsk;

    /** paired phones: id -> {key, name} (the key is used in place of the 4-digit number) */
    private final java.util.LinkedHashMap<String, String[]> paired = new java.util.LinkedHashMap<String, String[]>();
    private final java.util.HashMap<String, Long> asking = new java.util.HashMap<String, Long>();
    private final java.util.HashMap<String, Long> refused = new java.util.HashMap<String, Long>();

    private void loadPaired() {
        android.content.SharedPreferences p = ctx.getSharedPreferences("w2pitch", Context.MODE_PRIVATE);
        synchronized (paired) {
            paired.clear();
            for (String line : p.getString("pairedPhones", "").split("\n")) {
                String[] f = line.split("\t", 3);
                if (f.length == 3 && f[1].matches("[0-9a-z]{8,16}")) paired.put(f[0], new String[]{f[1], f[2]});
            }
        }
    }

    private void savePaired() {
        StringBuilder sb = new StringBuilder();
        synchronized (paired) {
            for (java.util.Map.Entry<String, String[]> e : paired.entrySet()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(e.getKey()).append('\t').append(e.getValue()[0]).append('\t').append(e.getValue()[1]);
            }
        }
        ctx.getSharedPreferences("w2pitch", Context.MODE_PRIVATE).edit().putString("pairedPhones", sb.toString()).apply();
    }

    /** UI: the camera phone's 허용 or 거절. */
    void answer(String id, String name, boolean yes) {
        synchronized (paired) {
            asking.remove(id);
            if (yes) {
                if (!paired.containsKey(id)) {
                    String key = Long.toString(new java.security.SecureRandom().nextLong() & 0xFFFFFFFFFFFL, 36);
                    while (key.length() < 8) key = "0" + key;
                    paired.put(id, new String[]{key, name});
                }
                refused.remove(id);
            } else refused.put(id, System.currentTimeMillis());
        }
        if (yes) savePaired();
    }

    /** UI: the phones that may connect without asking, as {id, name}. */
    java.util.List<String[]> pairedList() {
        java.util.List<String[]> out = new java.util.ArrayList<String[]>();
        synchronized (paired) {
            for (java.util.Map.Entry<String, String[]> e : paired.entrySet()) out.add(new String[]{e.getKey(), e.getValue()[1]});
        }
        return out;
    }

    /** UI or the other phone itself: forget a paired phone; it has to ask again (its key stops working at once). */
    void unpair(String id) {
        synchronized (paired) {
            paired.remove(id);
        }
        savePaired();
    }

    /** the 4-digit number (browser, QR) or a paired phone's key */
    private boolean okKey(String k) {
        if (k == null) return false;
        if (k.equals(code)) return true;
        synchronized (paired) {
            for (String[] v : paired.values()) if (v[0].equals(k)) return true;
        }
        return false;
    }

    private String pairReply(String id, String name, String kind) {
        if (id == null || !id.matches("[0-9a-zA-Z.:]{1,40}")) return "no";
        if (name == null || name.isEmpty()) name = "다른 폰";
        boolean ask = false;
        synchronized (paired) {
            String[] v = paired.get(id);
            if (v != null) return "ok " + v[0];
            Long r = refused.get(id);
            if (r != null && System.currentTimeMillis() - r < 30000) return "no";
            Long a = asking.get(id);
            if (a == null || System.currentTimeMillis() - a > 70000) {
                asking.put(id, System.currentTimeMillis());
                ask = true;
            }
        }
        PairAsk pa = pairAsk;
        if (ask && pa != null) pa.ask(id, name, kind == null ? "" : kind);
        return pa != null && PairUi.inFront() ? "wait" : "away";
    }

    /** Other phone: one GET that returns the answer's text, or null. */
    static String getText(String url, int timeoutMs) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            if (c.getResponseCode() != 200) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int n;
            while ((n = in.read(buf)) > 0 && b.size() < 4096) b.write(buf, 0, n);
            in.close();
            return new String(b.toByteArray(), UTF8).trim();
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    static String dec(String s) {
        try {
            return s == null ? null : java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** When the side camera phone last said something. */
    volatile long lastAux;

    boolean auxConnected() {
        return System.currentTimeMillis() - lastAux < 6000;
    }

    private final java.util.LinkedHashSet<String> seenIds = new java.util.LinkedHashSet<String>();

    /** True the first time this press id arrives; the last 64 ids are kept. */
    private boolean firstTime(String id) {
        synchronized (seenIds) {
            if (seenIds.contains(id)) return false;
            seenIds.add(id);
            if (seenIds.size() > 64) {
                java.util.Iterator<String> it = seenIds.iterator();
                it.next();
                it.remove();
            }
            return true;
        }
    }

    static String param(String query, String name) {
        if (query == null) return null;
        for (String kv : query.split("&")) {
            int e = kv.indexOf('=');
            String k = e < 0 ? kv : kv.substring(0, e);
            if (k.equals(name)) {
                String v = e < 0 ? "" : kv.substring(e + 1);
                return v.length() > 160 ? v.substring(0, 160) : v;
            }
        }
        return null;
    }

    boolean running() {
        return server != null;
    }

    int port() {
        return port;
    }

    /** True when a second phone asked for the score in the last few seconds. */
    boolean viewerConnected() {
        return System.currentTimeMillis() - lastPoll < 3000;
    }

    /** True while the other phone shows the camera picture. */
    private volatile long lastBigAsk;

    /** 0.8.5: the other phone is drawing the zone on the picture, so it wants a sharper one. */
    boolean wantsBig() {
        return System.currentTimeMillis() - lastBigAsk < 3000;
    }

    boolean wantsVideo() {
        return System.currentTimeMillis() - lastFrameAsk < 2000;
    }

    synchronized void start() {
        if (server != null) return;
        ServerSocket s = null;
        for (int p = PORT; p < PORT + 10 && s == null; p++) {
            try {
                ServerSocket t = new ServerSocket();
                t.setReuseAddress(true);
                t.bind(new InetSocketAddress(p));
                s = t;
                port = p;
            } catch (Exception ignored) {
            }
        }
        if (s == null) return;
        server = s;
        final ServerSocket ss = s;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (server == ss) {
                    try {
                        final Socket c = ss.accept();
                        Thread h = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                handle(c);
                            }
                        }, "w2-remote-conn");
                        h.setDaemon(true);
                        h.start();
                    } catch (Exception e) {
                        if (server != ss) return;
                    }
                }
            }
        }, "w2-remote");
        t.setDaemon(true);
        t.start();
        Thread b = new Thread(new Runnable() {
            @Override
            public void run() {
                beacon(ss);
            }
        }, "w2-beacon");
        b.setDaemon(true);
        b.start();
    }

    /** Only the port goes out, never the code: the other phone still needs the 4-digit number. */
    private void beacon(ServerSocket ss) {
        DatagramSocket ds = null;
        try {
            ds = new DatagramSocket();
            ds.setBroadcast(true);
            String me = phoneId(ctx), name = phoneName(ctx);
            while (server == ss) {
                byte[] msg = (BEACON + port).getBytes(UTF8);
                byte[] msg2 = (BEACON2 + port + "|" + me + "|" + role + "|" + name).getBytes(UTF8);
                for (InetAddress to : broadcastAddresses()) {
                    try {
                        ds.send(new DatagramPacket(msg, msg.length, to, BEACON_PORT));
                        ds.send(new DatagramPacket(msg2, msg2.length, to, BEACON_PORT));
                    } catch (Exception ignored) {
                    }
                }
                Thread.sleep(1000);
            }
        } catch (Exception ignored) {
        } finally {
            if (ds != null) ds.close();
        }
    }

    private static java.util.List<InetAddress> broadcastAddresses() {
        java.util.List<InetAddress> out = new java.util.ArrayList<InetAddress>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress b = ia.getBroadcast();
                    if (b != null && !out.contains(b)) out.add(b);
                }
            }
            InetAddress all = InetAddress.getByName("255.255.255.255");
            if (!out.contains(all)) out.add(all);
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 1.4.11: one camera phone heard on the Wi-Fi. */
    static final class Found {
        String addr, id, role, name;
    }

    /** 1.4.11: this phone's own id (made once, kept), so the other phone can remember its 4-digit number. */
    static String phoneId(Context ctx) {
        android.content.SharedPreferences p = ctx.getSharedPreferences("w2pitch", Context.MODE_PRIVATE);
        String id = p.getString("phoneId", null);
        if (id == null) {
            id = Long.toHexString(new java.security.SecureRandom().nextLong() & 0xFFFFFFFFFFL);
            p.edit().putString("phoneId", id).apply();
        }
        return id;
    }

    /** 1.4.11: the phone's name as set in its settings (for example "원님의 S25+"), or its model. */
    static String phoneName(Context ctx) {
        String n = null;
        try {
            n = android.provider.Settings.Global.getString(ctx.getContentResolver(), "device_name");
            if (n == null || n.trim().isEmpty()) n = android.provider.Settings.Secure.getString(ctx.getContentResolver(), "bluetooth_name");
        } catch (Exception ignored) {
        }
        if (n == null || n.trim().isEmpty()) n = android.os.Build.MODEL;
        n = n.replace('|', ' ').trim();
        return n.length() > 24 ? n.substring(0, 24) : n;
    }

    /** Second phone: listen a few seconds for a camera phone. Returns "ip:port" or null. Blocks; call off the UI thread. */
    static String find(Context ctx, int millis) {
        return find(ctx, millis, null);
    }

    /**
     * 1.4.11: like find, but when wantId is given only that phone counts, so with two camera phones on the
     * same Wi-Fi the other phone never moves to the wrong one.
     */
    static String find(Context ctx, int millis, String wantId) {
        java.util.List<Found> all = findAll(ctx, millis, wantId);
        for (Found f : all) if (wantId == null || wantId.equals(f.id)) return f.addr;
        return null;
    }

    /** 1.4.11: every camera phone heard in a few seconds (not this phone itself). Blocks; call off the UI thread. */
    static java.util.List<Found> findAll(Context ctx, int millis) {
        return findAll(ctx, millis, null);
    }

    private static java.util.List<Found> findAll(Context ctx, int millis, String stopAt) {
        java.util.List<Found> out = new java.util.ArrayList<Found>();
        String me = phoneId(ctx);
        // 1.4.25: this phone hears its own beacons too; the old kind carries no id, so its addresses are left out
        java.util.Set<String> own = new java.util.HashSet<String>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress ia : Collections.list(ni.getInetAddresses()))
                    if (ia instanceof Inet4Address) own.add(ia.getHostAddress());
        } catch (Exception ignored) {
        }
        android.net.wifi.WifiManager.MulticastLock lock = null;
        DatagramSocket ds = null;
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                lock = wm.createMulticastLock("w2-find");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
        } catch (Exception ignored) {
            lock = null;
        }
        try {
            ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.setBroadcast(true);
            ds.bind(new InetSocketAddress(BEACON_PORT));
            long end = System.currentTimeMillis() + millis;
            byte[] buf = new byte[512];
            while (true) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                ds.setSoTimeout((int) left);
                DatagramPacket pk = new DatagramPacket(buf, buf.length);
                try {
                    ds.receive(pk);
                } catch (java.net.SocketTimeoutException e) {
                    break;
                }
                String m = new String(pk.getData(), 0, pk.getLength(), UTF8);
                if (!(pk.getAddress() instanceof Inet4Address)) continue;
                String ip = pk.getAddress().getHostAddress();
                if (own.contains(ip)) continue;
                Found f = new Found();
                String portText;
                if (m.startsWith(BEACON2)) {
                    String[] parts = m.substring(BEACON2.length()).split("\\|", 4);
                    if (parts.length < 4) continue;
                    portText = parts[0];
                    f.id = parts[1].trim();
                    f.role = parts[2].trim();
                    f.name = parts[3].trim();
                } else if (m.startsWith(BEACON)) {
                    portText = m.substring(BEACON.length());
                    f.id = ip; // an older app version: known only by its address
                    f.role = "";
                    f.name = ip;
                } else continue;
                int p;
                try {
                    p = Integer.parseInt(portText.trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                if (me.equals(f.id)) {
                    // its own named beacon: drop anything already heard from that address and never list it
                    own.add(ip);
                    for (int i = out.size() - 1; i >= 0; i--) if (out.get(i).addr.startsWith(ip + ":")) out.remove(i);
                    continue;
                }
                if (p < PORT || p >= PORT + 10) continue;
                f.addr = ip + ":" + p;
                // one entry per phone; the named beacon wins over the old one from the same address
                Found same = null;
                for (Found o : out) if (o.addr.equals(f.addr)) same = o;
                if (same != null) {
                    if (same.id.equals(ip) && !f.id.equals(ip)) {
                        same.id = f.id;
                        same.role = f.role;
                        same.name = f.name;
                    }
                } else out.add(f);
                if (stopAt == null ? false : stopAt.equals(f.id)) break;
            }
        } catch (Exception e) {
            // keep what was heard
        } finally {
            if (ds != null) ds.close();
            if (lock != null) {
                try {
                    lock.release();
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    /** Side camera phone: one short GET to the judging phone; true when it answered "ok". */
    static boolean get(String url, int timeoutMs) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            return c.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    synchronized void stop() {
        ServerSocket s = server;
        server = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Address for the second phone, or null when this phone has no Wi-Fi/hotspot address. */
    String address() {
        String ip = wifiIp();
        return ip == null ? null : "http://" + ip + ":" + port + "/" + code;
    }

    static String wifiIp() {
        String best = null;
        int bestRank = 99;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName().toLowerCase();
                int rank = n.startsWith("wlan") ? 0 : (n.startsWith("swlan") || n.startsWith("ap") || n.contains("softap")) ? 1
                        : (n.startsWith("eth") ? 2 : (n.startsWith("rmnet") || n.startsWith("ccmni") ? 9 : 5));
                if (rank >= 9) continue; // mobile data is not reachable from the other phone
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress() && rank < bestRank) {
                        best = a.getHostAddress();
                        bestRank = rank;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return best;
    }

    private void handle(Socket c) {
        try {
            c.setSoTimeout(5000);
            InputStream in = c.getInputStream();
            String line = readLine(in);
            if (line == null) return;
            // skip headers
            String h;
            while ((h = readLine(in)) != null && h.length() > 0) {
                // nothing needed from headers
            }
            String[] parts = line.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            int q = path.indexOf('?');
            String query = "";
            if (q >= 0) {
                query = path.substring(q + 1);
                path = path.substring(0, q);
            }
            String[] seg = path.split("/");
            // seg[0] is "" because the path starts with "/"
            OutputStream out = c.getOutputStream();
            if (seg.length >= 2 && okKey(seg[1])) {
                send(out, 200, "text/html; charset=utf-8", page());
            } else if (seg.length >= 3 && seg[1].equals("s") && okKey(seg[2])) {
                lastPoll = System.currentTimeMillis();
                String st = state;
                if (st.endsWith("}")) st = st.substring(0, st.length() - 1) + ",\"pg\":\"" + ("bat_remote.html".equals(pageAsset) ? "bat" : "pitch") + "\"}";
                send(out, 200, "application/json; charset=utf-8", st.getBytes(UTF8));
            } else if (seg.length >= 3 && seg[1].equals("v") && okKey(seg[2])) {
                lastFrameAsk = System.currentTimeMillis();
                if ("1".equals(param(query, "big"))) lastBigAsk = lastFrameAsk;
                byte[] f = frame;
                if (f == null) send(out, 404, "text/plain; charset=utf-8", "아직 없어요".getBytes(UTF8));
                else send(out, 200, "image/jpeg", f);
            } else if (seg.length >= 4 && seg[1].equals("c") && okKey(seg[2])) {
                // 0.8.4: every command word is passed on (0.8.2-0.8.3 let only a few through, so
                // 판정 시작/멈춤 and 볼 넣기 always came back as "연결을 확인해 주세요").
                // The other phone sends each press with its own id and sends it again until it hears
                // "ok"; a press that already arrived is answered "ok" but not done twice.
                String a = seg[3];
                if (a.matches("[a-z0-9_]{1,24}")) {
                    String id = param(query, "id");
                    Host hh = host;
                    if (hh != null && (id == null || firstTime(id))) hh.onRemoteCommand(a);
                    send(out, 200, "text/plain; charset=utf-8", "ok".getBytes(UTF8));
                } else {
                    send(out, 404, "text/plain; charset=utf-8", "?".getBytes(UTF8));
                }
            } else if (seg.length >= 3 && seg[1].equals("x") && okKey(seg[2])) {
                // the side camera phone: "hello" now and then, and one line per pitch it saw
                String id = param(query, "id");
                if (id == null || firstTime(id)) {
                    boolean hello = "1".equals(param(query, "hello"));
                    float ny = Float.NaN;
                    try {
                        String v = param(query, "ny");
                        if (v != null) ny = Float.parseFloat(v);
                    } catch (NumberFormatException ignored) {
                    }
                    lastAux = System.currentTimeMillis();
                    Host hh = host;
                    if (hh != null) hh.onAuxEvent(hello, ny, "1".equals(param(query, "b")), "1".equals(param(query, "in")));
                }
                send(out, 200, "text/plain; charset=utf-8", "ok".getBytes(UTF8));
            } else if (seg.length >= 2 && seg[1].equals("p")) {
                // 1.4.18: another phone asks to pair; the answer is its key once 허용 is pressed here
                String n = dec(param(query, "name"));
                if (n != null && n.length() > 24) n = n.substring(0, 24);
                send(out, 200, "text/plain; charset=utf-8", pairReply(param(query, "id"), n, dec(param(query, "kind"))).getBytes(UTF8));
            } else if (seg.length >= 3 && seg[1].equals("bye") && okKey(seg[2])) {
                // 1.4.18: the other phone pressed 연결 해제
                String id = param(query, "id");
                if (id != null) unpair(id);
                send(out, 200, "text/plain; charset=utf-8", "ok".getBytes(UTF8));
            } else if (seg.length >= 3 && seg[1].equals("y") && okKey(seg[2]) && batAux != null) {
                // 1.0.0 batting: the side camera phone's swing report
                String id = param(query, "id");
                if (id == null || firstTime(id)) {
                    float r = Float.NaN;
                    try {
                        String v = param(query, "r");
                        if (v != null) r = Float.parseFloat(v);
                    } catch (NumberFormatException ignored) {
                    }
                    lastAux = System.currentTimeMillis();
                    batAux.onBatAux("1".equals(param(query, "hello")), r);
                }
                send(out, 200, "text/plain; charset=utf-8", "ok".getBytes(UTF8));
            } else if (seg.length <= 1 || seg[1].isEmpty()) {
                send(out, 200, "text/html; charset=utf-8", ("<!doctype html><meta charset=utf-8>"
                        + "<meta name=viewport content='width=device-width'>"
                        + "<body style='background:#0E1116;color:#E8EDF3;font-family:sans-serif;padding:24px'>"
                        + "주소 끝에 카메라 폰에 나온 숫자 4자리를 붙여 주세요.</body>").getBytes(UTF8));
            } else {
                send(out, 403, "text/plain; charset=utf-8", "숫자가 맞지 않아요".getBytes(UTF8));
            }
        } catch (Exception ignored) {
        } finally {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized byte[] page() throws Exception {
        if (page == null) {
            InputStream in = ctx.getAssets().open(pageAsset);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            in.close();
            page = b.toByteArray();
        }
        return page;
    }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int ch;
        while ((ch = in.read()) >= 0) {
            if (ch == '\n') break;
            if (ch != '\r') sb.append((char) ch);
            if (sb.length() > 4096) return null;
        }
        if (ch < 0 && sb.length() == 0) return null;
        return sb.toString();
    }

    private static void send(OutputStream out, int status, String type, byte[] body) throws Exception {
        String head = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Error") + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(UTF8));
        out.write(body);
        out.flush();
    }

    // ---------------------------------------------------------------- JSON helpers

    static String q(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': break;
                default:
                    if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch));
                    else sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    static String color(int c) {
        return q(String.format("#%06X", c & 0xFFFFFF));
    }
}
