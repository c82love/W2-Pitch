package com.w2.pitch;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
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
        /** Server thread. a = arm, flip, undo or resume. */
        void onRemoteCommand(String a);
    }

    static final int PORT = 8765;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final Context ctx;
    private final Host host;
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
            if (q >= 0) path = path.substring(0, q);
            String[] seg = path.split("/");
            // seg[0] is "" because the path starts with "/"
            OutputStream out = c.getOutputStream();
            if (seg.length >= 2 && seg[1].equals(code)) {
                send(out, 200, "text/html; charset=utf-8", page());
            } else if (seg.length >= 3 && seg[1].equals("s") && seg[2].equals(code)) {
                lastPoll = System.currentTimeMillis();
                send(out, 200, "application/json; charset=utf-8", state.getBytes(UTF8));
            } else if (seg.length >= 3 && seg[1].equals("v") && seg[2].equals(code)) {
                lastFrameAsk = System.currentTimeMillis();
                byte[] f = frame;
                if (f == null) send(out, 404, "text/plain; charset=utf-8", "아직 없어요".getBytes(UTF8));
                else send(out, 200, "image/jpeg", f);
            } else if (seg.length >= 4 && seg[1].equals("c") && seg[2].equals(code)) {
                String a = seg[3];
                if (a.equals("arm") || a.equals("flip") || a.equals("undo") || a.equals("resume")) {
                    host.onRemoteCommand(a);
                    send(out, 200, "text/plain; charset=utf-8", "ok".getBytes(UTF8));
                } else {
                    send(out, 404, "text/plain; charset=utf-8", "?".getBytes(UTF8));
                }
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
            InputStream in = ctx.getAssets().open("remote.html");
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
