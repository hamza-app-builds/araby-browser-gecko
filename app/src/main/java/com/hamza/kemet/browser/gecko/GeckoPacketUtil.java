package com.hamza.kemet.browser.gecko;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Pure-Java IPv4/TCP/UDP/DNS packet utility for 3araby Gecko Pro Built-in Anti-DPI + DoH Unblock VPN. */
public final class GeckoPacketUtil {
    public static final int PROTO_TCP = 6;
    public static final int PROTO_UDP = 17;
    public static final int TCP_FIN = 0x01;
    public static final int TCP_SYN = 0x02;
    public static final int TCP_RST = 0x04;
    public static final int TCP_PSH = 0x08;
    public static final int TCP_ACK = 0x10;

    private static final String[] AD_SUFFIXES = {
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "pagead2.googlesyndication.com", "applovin.com", "unityads.unity3d.com", "vungle.com",
        "ironsrc.com", "taboola.com", "outbrain.com", "criteo.com", "adnxs.com", "popads.net",
        "popcash.net", "propellerads.com", "adsterra.com", "mgid.com", "scorecardresearch.com"
    };

    private GeckoPacketUtil() {}

    public static int readU16(byte[] b, int off) { return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF); }
    public static long readU32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24) | ((long) (b[off + 1] & 0xFF) << 16)
                | ((long) (b[off + 2] & 0xFF) << 8) | (long) (b[off + 3] & 0xFF);
    }
    public static int readIpInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }
    public static void writeU16(byte[] b, int off, int v) { b[off] = (byte) ((v >>> 8) & 0xFF); b[off + 1] = (byte) (v & 0xFF); }
    public static void writeU32(byte[] b, int off, long v) {
        b[off] = (byte) ((v >>> 24) & 0xFF); b[off + 1] = (byte) ((v >>> 16) & 0xFF);
        b[off + 2] = (byte) ((v >>> 8) & 0xFF); b[off + 3] = (byte) (v & 0xFF);
    }
    public static InetAddress intToInet4(int ip) throws Exception {
        return InetAddress.getByAddress(new byte[] { (byte) (ip >>> 24), (byte) (ip >>> 16), (byte) (ip >>> 8), (byte) ip });
    }

    public static int checksum(byte[] buf, int off, int len, long init) {
        long sum = init;
        int i = off;
        while (len > 1) { sum += ((buf[i] & 0xFF) << 8) | (buf[i + 1] & 0xFF); i += 2; len -= 2; }
        if (len > 0) sum += (buf[i] & 0xFF) << 8;
        while ((sum >>> 16) != 0) sum = (sum & 0xFFFF) + (sum >>> 16);
        return (int) (~sum & 0xFFFF);
    }

    public static int transportChecksum(byte[] buf, int off, int len, int srcIp, int dstIp, int proto) {
        long sum = ((srcIp >>> 16) & 0xFFFFL) + (srcIp & 0xFFFFL)
                 + ((dstIp >>> 16) & 0xFFFFL) + (dstIp & 0xFFFFL) + (proto & 0xFFL) + (len & 0xFFFFL);
        return checksum(buf, off, len, sum);
    }

    public static byte[] buildTcpPacket(int srcIp, int srcPort, int dstIp, int dstPort, long seq, long ack,
                                        int flags, int window, byte[] data, int dataOff, int dataLen) {
        boolean isSyn = (flags & TCP_SYN) != 0;
        int tcpHdr = isSyn ? 24 : 20;
        int total = 20 + tcpHdr + dataLen;
        byte[] p = new byte[total];
        p[0] = 0x45; writeU16(p, 2, total); writeU16(p, 4, (int) (seq & 0xFFFF)); p[6] = 0x40; p[8] = 64; p[9] = PROTO_TCP;
        writeU32(p, 12, srcIp & 0xFFFFFFFFL); writeU32(p, 16, dstIp & 0xFFFFFFFFL);
        writeU16(p, 10, checksum(p, 0, 20, 0));
        writeU16(p, 20, srcPort); writeU16(p, 22, dstPort); writeU32(p, 24, seq); writeU32(p, 28, ack);
        p[32] = (byte) ((tcpHdr / 4) << 4); p[33] = (byte) (flags & 0x3F); writeU16(p, 34, Math.min(65535, Math.max(0, window)));
        if (isSyn) { p[40] = 2; p[41] = 4; writeU16(p, 42, 1360); }
        if (data != null && dataLen > 0) System.arraycopy(data, dataOff, p, 20 + tcpHdr, dataLen);
        writeU16(p, 36, transportChecksum(p, 20, tcpHdr + dataLen, srcIp, dstIp, PROTO_TCP));
        return p;
    }

    public static byte[] buildUdpPacket(int srcIp, int srcPort, int dstIp, int dstPort, byte[] data, int off, int len) {
        int udpLen = 8 + len;
        int total = 20 + udpLen;
        byte[] p = new byte[total];
        p[0] = 0x45; writeU16(p, 2, total); p[6] = 0x40; p[8] = 64; p[9] = PROTO_UDP;
        writeU32(p, 12, srcIp & 0xFFFFFFFFL); writeU32(p, 16, dstIp & 0xFFFFFFFFL);
        writeU16(p, 10, checksum(p, 0, 20, 0));
        writeU16(p, 20, srcPort); writeU16(p, 22, dstPort); writeU16(p, 24, udpLen);
        if (data != null && len > 0) System.arraycopy(data, off, p, 28, len);
        writeU16(p, 26, transportChecksum(p, 20, udpLen, srcIp, dstIp, PROTO_UDP));
        return p;
    }

    public static String parseDnsDomain(byte[] pkt, int off, int len) {
        if (len < 17) return null;
        int p = off + 12, end = off + len;
        StringBuilder sb = new StringBuilder();
        while (p < end) {
            int lb = pkt[p++] & 0xFF;
            if (lb == 0) break;
            if ((lb & 0xC0) != 0 || p + lb > end) return null;
            if (sb.length() > 0) sb.append('.');
            sb.append(new String(pkt, p, lb, StandardCharsets.US_ASCII));
            p += lb;
        }
        return sb.length() > 0 ? sb.toString().toLowerCase(Locale.US) : null;
    }

    public static boolean isDnsAaaa(byte[] pkt, int off, int len) {
        if (len < 17) return false;
        int p = off + 12, end = off + len;
        while (p < end) { int lb = pkt[p++] & 0xFF; if (lb == 0) break; if ((lb & 0xC0) != 0 || p + lb > end) return false; p += lb; }
        return p + 2 <= end && readU16(pkt, p) == 28;
    }

    public static byte[] buildDnsReply(byte[] q, int off, int len, int rcode) {
        if (len < 12) return null;
        byte[] r = new byte[len];
        System.arraycopy(q, off, r, 0, len);
        r[2] = (byte) 0x81; r[3] = (byte) (0x80 | (rcode & 0x0F));
        writeU16(r, 6, 0); writeU16(r, 8, 0); writeU16(r, 10, 0);
        return r;
    }

    public static boolean isAdDomain(String dom) {
        if (dom == null || dom.isEmpty()) return false;
        String d = dom.toLowerCase(Locale.US);
        for (String s : AD_SUFFIXES) if (d.equals(s) || d.endsWith("." + s)) return true;
        return false;
    }

    /** Detects a TLS ClientHello record (ContentType=0x16 Handshake, HandshakeType=0x01 ClientHello). */
    public static boolean isTlsClientHello(byte[] buf, int off, int len) {
        return len >= 10 && (buf[off] & 0xFF) == 0x16 && (buf[off + 1] & 0xFF) == 0x03 && (buf[off + 5] & 0xFF) == 0x01;
    }
}
