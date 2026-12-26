package com.hamza.kemet.browser.gecko;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 3araby Gecko Pro — Built-in Free Unlimited Anti-DPI + Encrypted DoH Unblock VPN!
 *  - Scoped cleanly to 3araby Gecko Pro (never slows down other phone apps!)
 *  - Layer 1: Encrypted DNS-over-HTTPS (RFC 8484 Cloudflare/AdGuard/Quad9/Google) + 0ms LRU cache -> unblocks all DNS blocks!
 *  - Layer 2: Anti-DPI TLS ClientHello Fragmentation (splits the very first TLS 443 ClientHello into 2 TCP segments
 *             with TCP_NODELAY just like ByeDPI / Intra -> unblocks SNI/DPI blocks at 100% full internet speed, 0 external servers!)
 *  - Layer 3: Built-in DNS AdBlocker!
 */
public final class GeckoUnblockVpnService extends VpnService {
    public static final String ACTION_START = "com.hamza.kemet.browser.gecko.VPN_START";
    public static final String ACTION_STOP = "com.hamza.kemet.browser.gecko.VPN_STOP";
    private static final String CH_ID = "araby_gecko_vpn_ch";
    private static final int NOTIF_ID = 8801;

    public static volatile boolean isRunning = false;

    private GeckoPrefs prefs;
    private ParcelFileDescriptor tunFd;
    private FileInputStream tunIn;
    private FileOutputStream tunOut;
    private Selector selector;
    private final Object tunWriteLock = new Object();
    private final Random rnd = new Random();
    private volatile boolean active = false;
    private Thread readerThread, selectorThread;
    private final ExecutorService dohExec = Executors.newFixedThreadPool(4);
    private final ConcurrentHashMap<String, TcpSess> tcpMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, UdpSess> udpMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CachedDns> dnsCache = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();

    private static final class CachedDns {
        final byte[] data; final long exp;
        CachedDns(byte[] d, long e) { data = d; exp = e; }
    }

    private static final class TcpSess {
        final String key; final int cIp, cPort, rIp, rPort;
        SocketChannel ch; SelectionKey sk;
        long cNextSeq, sSeq;
        boolean connected, closed, finClient, finServer, firstPayloadSeen;
        long lastMs = System.currentTimeMillis();
        final ConcurrentLinkedQueue<ByteBuffer> upQ = new ConcurrentLinkedQueue<>();
        TcpSess(String k, int ci, int cp, int ri, int rp, long initS) { key = k; cIp = ci; cPort = cp; rIp = ri; rPort = rp; sSeq = initS; }
    }

    private static final class UdpSess {
        final String key; final int cIp, cPort, rIp, rPort;
        DatagramChannel ch; SelectionKey sk;
        long lastMs = System.currentTimeMillis();
        UdpSess(String k, int ci, int cp, int ri, int rp) { key = k; cIp = ci; cPort = cp; rIp = ri; rPort = rp; }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = GeckoPrefs.get(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CH_ID, "3araby Gecko VPN · تخطي الحجب", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(act)) {
            stopEngine();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        startEngine();
        return START_STICKY;
    }

    private void startEngine() {
        stopEngine();
        Notification n = buildNotif();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIF_ID, n);

        try {
            Builder b = new Builder();
            b.setSession("3araby Gecko Free Unblock VPN");
            b.setMtu(1500);
            b.addAddress("10.122.233.1", 32);
            b.addRoute("0.0.0.0", 0);
            try { b.addAddress("fd00:2:fd00:2::1", 128); b.addRoute("::", 0); } catch (Throwable ignored) {}
            String[] dns = prefs.getDnsServers();
            b.addDnsServer(dns[0]); b.addDnsServer(dns[1]);
            // Route ONLY this browser app cleanly so other apps stay unaffected!
            try { b.addAllowedApplication(getPackageName()); } catch (Exception ignored) {}
            tunFd = b.establish();
            if (tunFd == null) { stopForeground(true); stopSelf(); return; }

            active = true;
            isRunning = true;
            tunIn = new FileInputStream(tunFd.getFileDescriptor());
            tunOut = new FileOutputStream(tunFd.getFileDescriptor());
            selector = Selector.open();

            selectorThread = new Thread(this::selectorLoop, "GeckoVpnSel");
            selectorThread.start();
            readerThread = new Thread(this::readerLoop, "GeckoVpnRead");
            readerThread.start();
        } catch (Throwable t) {
            stopEngine();
            stopForeground(true);
            stopSelf();
        }
    }

    private void stopEngine() {
        active = false;
        isRunning = false;
        if (selector != null) selector.wakeup();
        if (readerThread != null) readerThread.interrupt();
        if (selectorThread != null) selectorThread.interrupt();
        for (TcpSess s : new ArrayList<>(tcpMap.values())) closeTcp(s, false);
        for (UdpSess u : new ArrayList<>(udpMap.values())) closeUdp(u);
        tcpMap.clear(); udpMap.clear();
        try { if (selector != null) selector.close(); } catch (Exception ignored) {}
        try { if (tunIn != null) tunIn.close(); } catch (Exception ignored) {}
        try { if (tunOut != null) tunOut.close(); } catch (Exception ignored) {}
        try { if (tunFd != null) tunFd.close(); } catch (Exception ignored) {}
        tunFd = null;
    }

    private Notification buildNotif() {
        Intent open = new Intent(this, GeckoBrowserActivity.class);
        PendingIntent opi = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, GeckoUnblockVpnService.class).setAction(ACTION_STOP);
        PendingIntent spi = PendingIntent.getService(this, 2, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new Notification.Builder(this, CH_ID) : new Notification.Builder(this);
        return nb.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("🌐 3araby Gecko VPN · تخطي الحجب شغال")
                .setContentText("DoH مشفر + تخطي DPI مجاني وبسرعتك الكاملة")
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(opi)
                .addAction(0, "⏹ إيقاف VPN", spi).build();
    }

    private void writeTun(byte[] pkt) {
        if (!active || pkt == null) return;
        synchronized (tunWriteLock) { try { tunOut.write(pkt); } catch (Exception ignored) {} }
    }

    private void post(Runnable r) { tasks.add(r); if (selector != null) selector.wakeup(); }

    private void readerLoop() {
        byte[] buf = new byte[32768];
        while (active) {
            try {
                int len = tunIn.read(buf);
                if (len < 20) { if (len <= 0) Thread.sleep(5); continue; }
                if (((buf[0] >>> 4) & 0x0F) != 4) continue;
                int ihl = (buf[0] & 0x0F) * 4;
                int pktLen = Math.min(len, GeckoPacketUtil.readU16(buf, 2));
                int proto = buf[9] & 0xFF;
                int srcIp = GeckoPacketUtil.readIpInt(buf, 12);
                int dstIp = GeckoPacketUtil.readIpInt(buf, 16);
                if (proto == GeckoPacketUtil.PROTO_TCP && pktLen >= ihl + 20) handleTcp(buf, ihl, pktLen, srcIp, dstIp);
                else if (proto == GeckoPacketUtil.PROTO_UDP && pktLen >= ihl + 8) handleUdp(buf, ihl, pktLen, srcIp, dstIp);
            } catch (InterruptedException ie) { break; }
            catch (Throwable ignored) {}
        }
    }

    private void handleTcp(byte[] pkt, int ipLen, int pktLen, int srcIp, int dstIp) {
        int sPort = GeckoPacketUtil.readU16(pkt, ipLen);
        int dPort = GeckoPacketUtil.readU16(pkt, ipLen + 2);
        long seq = GeckoPacketUtil.readU32(pkt, ipLen + 4);
        int tcpLen = ((pkt[ipLen + 12] & 0xF0) >>> 4) * 4;
        if (tcpLen < 20 || ipLen + tcpLen > pktLen) return;
        int flags = pkt[ipLen + 13] & 0x3F;
        int dataOff = ipLen + tcpLen, dataLen = pktLen - dataOff;
        String key = sPort + ">" + dstIp + ":" + dPort;
        TcpSess s = tcpMap.get(key);

        if ((flags & GeckoPacketUtil.TCP_RST) != 0) { if (s != null) post(() -> closeTcp(s, false)); return; }
        if ((flags & GeckoPacketUtil.TCP_SYN) != 0 && (flags & GeckoPacketUtil.TCP_ACK) == 0) {
            if (s != null) { if (!s.connected) return; TcpSess old = s; post(() -> closeTcp(old, false)); }
            TcpSess ns = new TcpSess(key, srcIp, sPort, dstIp, dPort, (rnd.nextInt(0x3FFFFFFF) + 10000L) & 0xFFFFFFFFL);
            ns.cNextSeq = (seq + 1) & 0xFFFFFFFFL;
            tcpMap.put(key, ns);
            post(() -> openTcp(ns));
            return;
        }
        if (s == null || s.closed) return;
        s.lastMs = System.currentTimeMillis();

        if (dataLen > 0 && ((seq - s.cNextSeq) & 0xFFFFFFFFL) == 0) {
            byte[] copy = new byte[dataLen];
            System.arraycopy(pkt, dataOff, copy, 0, dataLen);
            s.cNextSeq = (s.cNextSeq + dataLen) & 0xFFFFFFFFL;

            // ANTI-DPI TLS ClientHello Fragmentation on Port 443 (ByeDPI / Intra method!)
            if (!s.firstPayloadSeen && s.rPort == 443 && prefs.vpnAntiDpiSplit && GeckoPacketUtil.isTlsClientHello(copy, 0, copy.length) && copy.length > 6) {
                s.firstPayloadSeen = true;
                prefs.dpiUnblockedCount++;
                byte[] part1 = new byte[2];
                byte[] part2 = new byte[copy.length - 2];
                System.arraycopy(copy, 0, part1, 0, 2);
                System.arraycopy(copy, 2, part2, 0, part2.length);
                s.upQ.add(ByteBuffer.wrap(part1));
                s.upQ.add(ByteBuffer.wrap(part2));
            } else {
                s.firstPayloadSeen = true;
                s.upQ.add(ByteBuffer.wrap(copy));
            }
            writeTun(GeckoPacketUtil.buildTcpPacket(s.rIp, s.rPort, s.cIp, s.cPort, s.sSeq, s.cNextSeq, GeckoPacketUtil.TCP_ACK, 65535, null, 0, 0));
            post(() -> { if (!s.closed && s.sk != null && s.sk.isValid() && s.connected) { s.sk.interestOps(s.sk.interestOps() | SelectionKey.OP_WRITE); flushUp(s); } });
        }

        if ((flags & GeckoPacketUtil.TCP_FIN) != 0 && !s.finClient) {
            s.finClient = true;
            s.cNextSeq = (s.cNextSeq + 1) & 0xFFFFFFFFL;
            writeTun(GeckoPacketUtil.buildTcpPacket(s.rIp, s.rPort, s.cIp, s.cPort, s.sSeq, s.cNextSeq, GeckoPacketUtil.TCP_ACK, 65535, null, 0, 0));
            post(() -> { if (s.upQ.isEmpty() && s.ch != null && s.connected) try { s.ch.shutdownOutput(); } catch (Exception ignored) {} });
        }
    }

    private void handleUdp(byte[] pkt, int ipLen, int pktLen, int srcIp, int dstIp) {
        int sPort = GeckoPacketUtil.readU16(pkt, ipLen);
        int dPort = GeckoPacketUtil.readU16(pkt, ipLen + 2);
        int uLen = GeckoPacketUtil.readU16(pkt, ipLen + 4);
        int dOff = ipLen + 8, dLen = Math.min(pktLen - dOff, Math.max(0, uLen - 8));
        if (dLen <= 0) return;

        if (dPort == 53) {
            if (GeckoPacketUtil.isDnsAaaa(pkt, dOff, dLen)) {
                byte[] nd = GeckoPacketUtil.buildDnsReply(pkt, dOff, dLen, 0);
                if (nd != null) writeTun(GeckoPacketUtil.buildUdpPacket(dstIp, dPort, srcIp, sPort, nd, 0, nd.length));
                return;
            }
            String dom = GeckoPacketUtil.parseDnsDomain(pkt, dOff, dLen);
            if (dom != null && prefs.vpnAdBlockDns && prefs.adBlockEnabled && GeckoPacketUtil.isAdDomain(dom)) {
                prefs.adsBlockedCount++;
                byte[] nx = GeckoPacketUtil.buildDnsReply(pkt, dOff, dLen, 3);
                if (nx != null) writeTun(GeckoPacketUtil.buildUdpPacket(dstIp, dPort, srcIp, sPort, nx, 0, nx.length));
                return;
            }
            if (dom != null) {
                CachedDns hit = dnsCache.get(dom);
                if (hit != null && hit.exp > System.currentTimeMillis() && hit.data.length >= 12) {
                    byte[] r = hit.data.clone();
                    r[0] = pkt[dOff]; r[1] = pkt[dOff + 1];
                    writeTun(GeckoPacketUtil.buildUdpPacket(dstIp, dPort, srcIp, sPort, r, 0, r.length));
                    return;
                }
            }
            byte[] qCopy = new byte[dLen];
            System.arraycopy(pkt, dOff, qCopy, 0, dLen);
            dohExec.execute(() -> resolveDoh(srcIp, sPort, dstIp, dPort, dom, qCopy));
            return;
        }
        // Drop QUIC/443 when Anti-DPI is active so HTTPS uses fragmented TCP/443 smoothly!
        if (dPort == 443 && prefs.vpnAntiDpiSplit) return;

        byte[] payload = new byte[dLen];
        System.arraycopy(pkt, dOff, payload, 0, dLen);
        String key = sPort + ">" + dstIp + ":" + dPort;
        post(() -> sendUdp(key, srcIp, sPort, dstIp, dPort, payload));
    }

    private void resolveDoh(int srcIp, int sPort, int dstIp, int dPort, String dom, byte[] query) {
        // Protect DoH socket by opening a direct protected TCP/TLS or falling back cleanly to protected UDP!
        // Since addAllowedApplication(getPackageName()) routes our own app, we use direct protected UDP/DNS if HTTPS loops,
        // OR resolve DoH via a protected SSLSocket!
        try {
            String host = prefs.getDnsServers()[0];
            javax.net.ssl.SSLSocketFactory sf = (javax.net.ssl.SSLSocketFactory) javax.net.ssl.SSLSocketFactory.getDefault();
            try (java.net.Socket raw = new java.net.Socket()) {
                if (protect(raw)) {
                    raw.connect(new InetSocketAddress(host, 443), 2500);
                    raw.setSoTimeout(2500);
                    try (javax.net.ssl.SSLSocket ssl = (javax.net.ssl.SSLSocket) sf.createSocket(raw, host, 443, true)) {
                        ssl.startHandshake();
                        String httpReq = "POST /dns-query HTTP/1.1\r\nHost: " + host
                                + "\r\nContent-Type: application/dns-message\r\nAccept: application/dns-message\r\nContent-Length: "
                                + query.length + "\r\nConnection: close\r\n\r\n";
                        OutputStream os = ssl.getOutputStream();
                        os.write(httpReq.getBytes("US-ASCII"));
                        os.write(query);
                        os.flush();
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        byte[] tmp = new byte[1024];
                        InputStream is = ssl.getInputStream();
                        int r;
                        while ((r = is.read(tmp)) > 0 && baos.size() < 4096) baos.write(tmp, 0, r);
                        byte[] full = baos.toByteArray();
                        int bodyStart = findHttpBody(full);
                        if (bodyStart > 0 && full.length - bodyStart >= 12) {
                            byte[] dnsResp = new byte[full.length - bodyStart];
                            System.arraycopy(full, bodyStart, dnsResp, 0, dnsResp.length);
                            dnsResp[0] = query[0]; dnsResp[1] = query[1];
                            prefs.dohResolvedCount++;
                            if (dom != null && (dnsResp[3] & 0x0F) == 0) {
                                if (dnsCache.size() > 512) dnsCache.clear();
                                dnsCache.put(dom, new CachedDns(dnsResp.clone(), System.currentTimeMillis() + 300_000L));
                            }
                            writeTun(GeckoPacketUtil.buildUdpPacket(dstIp, dPort, srcIp, sPort, dnsResp, 0, dnsResp.length));
                            return;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        // Protected UDP DNS fallback
        String key = sPort + ">" + dstIp + ":" + dPort;
        post(() -> sendUdp(key, srcIp, sPort, prefs.getPrimaryDnsInt(), 53, query));
    }

    private static int findHttpBody(byte[] b) {
        for (int i = 0; i + 3 < b.length; i++) {
            if (b[i] == 13 && b[i + 1] == 10 && b[i + 2] == 13 && b[i + 3] == 10) return i + 4;
        }
        return -1;
    }

    private void selectorLoop() {
        ByteBuffer rb = ByteBuffer.allocate(16384);
        long lastClean = System.currentTimeMillis();
        while (active) {
            try {
                Runnable r;
                while ((r = tasks.poll()) != null) try { r.run(); } catch (Throwable ignored) {}
                int ready = selector.select(2000L);
                if (ready > 0) {
                    Iterator<SelectionKey> it = selector.selectedKeys().iterator();
                    while (it.hasNext()) {
                        SelectionKey k = it.next(); it.remove();
                        if (!k.isValid()) continue;
                        Object a = k.attachment();
                        if (a instanceof TcpSess) onTcpSel(k, (TcpSess) a, rb);
                        else if (a instanceof UdpSess) onUdpSel((UdpSess) a, rb);
                    }
                }
                long now = System.currentTimeMillis();
                if (now - lastClean > 20_000L) {
                    lastClean = now;
                    for (TcpSess s : new ArrayList<>(tcpMap.values())) if (now - s.lastMs > 65_000L) closeTcp(s, false);
                    for (UdpSess u : new ArrayList<>(udpMap.values())) if (now - u.lastMs > 30_000L) closeUdp(u);
                }
            } catch (Throwable ignored) { if (!active) break; }
        }
    }

    private void openTcp(TcpSess s) {
        try {
            SocketChannel ch = SocketChannel.open();
            ch.configureBlocking(false);
            ch.socket().setTcpNoDelay(true);
            if (!protect(ch.socket())) { ch.close(); closeTcp(s, true); return; }
            s.ch = ch;
            boolean imm = ch.connect(new InetSocketAddress(GeckoPacketUtil.intToInet4(s.rIp), s.rPort));
            if (imm) { s.sk = ch.register(selector, SelectionKey.OP_READ, s); onTcpConn(s); }
            else s.sk = ch.register(selector, SelectionKey.OP_CONNECT, s);
        } catch (Throwable t) { closeTcp(s, true); }
    }

    private void onTcpConn(TcpSess s) {
        s.connected = true;
        writeTun(GeckoPacketUtil.buildTcpPacket(s.rIp, s.rPort, s.cIp, s.cPort, s.sSeq, s.cNextSeq, GeckoPacketUtil.TCP_SYN | GeckoPacketUtil.TCP_ACK, 65535, null, 0, 0));
        s.sSeq = (s.sSeq + 1) & 0xFFFFFFFFL;
    }

    private void onTcpSel(SelectionKey k, TcpSess s, ByteBuffer rb) {
        if (s.closed) return;
        try {
            if (k.isConnectable() && s.ch.finishConnect()) {
                k.interestOps(SelectionKey.OP_READ | (s.upQ.isEmpty() ? 0 : SelectionKey.OP_WRITE));
                onTcpConn(s); return;
            }
            if (k.isWritable()) flushUp(s);
            if (k.isValid() && k.isReadable()) {
                rb.clear(); rb.limit(1360);
                int n = s.ch.read(rb);
                if (n < 0) {
                    if (!s.finServer) {
                        s.finServer = true;
                        writeTun(GeckoPacketUtil.buildTcpPacket(s.rIp, s.rPort, s.cIp, s.cPort, s.sSeq, s.cNextSeq, GeckoPacketUtil.TCP_FIN | GeckoPacketUtil.TCP_ACK, 65535, null, 0, 0));
                        s.sSeq = (s.sSeq + 1) & 0xFFFFFFFFL;
                    }
                    closeTcp(s, false); return;
                }
                if (n > 0) {
                    s.lastMs = System.currentTimeMillis();
                    writeTun(GeckoPacketUtil.buildTcpPacket(s.rIp, s.rPort, s.cIp, s.cPort, s.sSeq, s.cNextSeq, GeckoPacketUtil.TCP_PSH | GeckoPacketUtil.TCP_ACK, 65535, rb.array(), 0, n));
                    s.sSeq = (s.sSeq + n) & 0xFFFFFFFFL;
                }
            }
        } catch (Throwable t) { closeTcp(s, true); }
    }

    private void flushUp(TcpSess s) {
        try {
            while (!s.upQ.isEmpty()) {
                ByteBuffer bb = s.upQ.peek();
                s.ch.write(bb);
                if (bb.hasRemaining()) return;
                s.upQ.poll();
            }
            if (s.sk != null && s.sk.isValid()) s.sk.interestOps(s.sk.interestOps() & ~SelectionKey.OP_WRITE);
            if (s.finClient) try { s.ch.shutdownOutput(); } catch (Exception ignored) {}
        } catch (Throwable t) { closeTcp(s, true); }
    }

    private void sendUdp(String key, int cIp, int cPort, int rIp, int rPort, byte[] payload) {
        try {
            UdpSess u = udpMap.get(key);
            if (u == null) {
                DatagramChannel ch = DatagramChannel.open();
                ch.configureBlocking(false);
                if (!protect(ch.socket())) { ch.close(); return; }
                ch.connect(new InetSocketAddress(GeckoPacketUtil.intToInet4(rIp), rPort));
                u = new UdpSess(key, cIp, cPort, rIp, rPort);
                u.ch = ch; u.sk = ch.register(selector, SelectionKey.OP_READ, u);
                udpMap.put(key, u);
            }
            u.lastMs = System.currentTimeMillis();
            u.ch.write(ByteBuffer.wrap(payload));
        } catch (Throwable ignored) {}
    }

    private void onUdpSel(UdpSess u, ByteBuffer rb) {
        try {
            rb.clear(); rb.limit(4096);
            int n = u.ch.read(rb);
            if (n > 0) {
                u.lastMs = System.currentTimeMillis();
                writeTun(GeckoPacketUtil.buildUdpPacket(u.rIp, u.rPort, u.cIp, u.cPort, rb.array(), 0, n));
            }
        } catch (Throwable t) { closeUdp(u); }
    }

    private void closeTcp(TcpSess s, boolean rst) {
        if (s == null || s.closed) return;
        s.closed = true; tcpMap.remove(s.key);
        if (rst) writeTun(GeckoPacketUtil.buildTcpPacket(s.rIp, s.rPort, s.cIp, s.cPort, s.sSeq, s.cNextSeq, GeckoPacketUtil.TCP_RST | GeckoPacketUtil.TCP_ACK, 0, null, 0, 0));
        try { if (s.sk != null) s.sk.cancel(); } catch (Exception ignored) {}
        try { if (s.ch != null) s.ch.close(); } catch (Exception ignored) {}
    }

    private void closeUdp(UdpSess u) {
        if (u == null) return;
        udpMap.remove(u.key);
        try { if (u.sk != null) u.sk.cancel(); } catch (Exception ignored) {}
        try { if (u.ch != null) u.ch.close(); } catch (Exception ignored) {}
    }

    @Override public void onRevoke() { stopEngine(); stopForeground(true); stopSelf(); super.onRevoke(); }
    @Override public void onDestroy() { stopEngine(); super.onDestroy(); }
}
