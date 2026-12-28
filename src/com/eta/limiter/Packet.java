package com.eta.limiter;

/**
 * IPv4 / IPv6 报文解析与构造。
 * srcIp / dstIp 长度为 4（IPv4）或 16（IPv6），构造时按长度自动选择版本。
 * IPv6 只处理没有扩展头的直接 TCP/UDP（next header = 6 / 17），
 * 带扩展头的极少见，直接丢弃。
 */
public final class Packet {

    public static final int PROTO_TCP = 6;
    public static final int PROTO_UDP = 17;

    public static final int FIN = 0x01;
    public static final int SYN = 0x02;
    public static final int RST = 0x04;
    public static final int PSH = 0x08;
    public static final int ACK = 0x10;

    public byte[] data;
    public int length;

    public int version;          // 4 或 6
    public int ipHeaderLen;
    public int totalLen;
    public int protocol;
    public byte[] srcIp;         // 4 或 16
    public byte[] dstIp;

    public int srcPort;
    public int dstPort;
    public int seq;
    public int ack;
    public int flags;
    public int window;
    public int payloadOffset;
    public int payloadLength;

    public int uid = -1;

    private Packet() {}

    public boolean isV6() { return version == 6; }

    /** 从 buf 的 off 位置解析一个包；失败返回 null。 */
    public static Packet parse(byte[] buf, int off, int len) {
        if (len < 20) return null;
        int v = (buf[off] >> 4) & 0x0F;
        if (v == 4) return parse4(buf, off, len);
        if (v == 6) return parse6(buf, off, len);
        return null;
    }

    private static Packet parse4(byte[] buf, int off, int len) {
        int ihl = (buf[off] & 0x0F) * 4;
        if (ihl < 20 || ihl > len) return null;

        Packet p = new Packet();
        p.data = buf;
        p.length = len;
        p.version = 4;
        p.ipHeaderLen = ihl;
        p.totalLen = ((buf[off + 2] & 0xFF) << 8) | (buf[off + 3] & 0xFF);
        if (p.totalLen <= 0 || p.totalLen > len) p.totalLen = len;
        p.protocol = buf[off + 9] & 0xFF;
        p.srcIp = new byte[4];
        p.dstIp = new byte[4];
        System.arraycopy(buf, off + 12, p.srcIp, 0, 4);
        System.arraycopy(buf, off + 16, p.dstIp, 0, 4);
        fillL4(p, buf, off + ihl, p.totalLen - ihl);
        return p;
    }

    private static Packet parse6(byte[] buf, int off, int len) {
        if (len < 40) return null;
        Packet p = new Packet();
        p.data = buf;
        p.length = len;
        p.version = 6;
        p.ipHeaderLen = 40;
        p.totalLen = 40 + (((buf[off + 4] & 0xFF) << 8) | (buf[off + 5] & 0xFF));
        if (p.totalLen > len) p.totalLen = len;
        p.protocol = buf[off + 6] & 0xFF;
        p.srcIp = new byte[16];
        p.dstIp = new byte[16];
        System.arraycopy(buf, off + 8, p.srcIp, 0, 16);
        System.arraycopy(buf, off + 24, p.dstIp, 0, 16);

        // 只处理直接 TCP/UDP，扩展头一律丢弃
        if (p.protocol != PROTO_TCP && p.protocol != PROTO_UDP) return null;
        fillL4(p, buf, off + 40, p.totalLen - 40);
        return p;
    }

    private static void fillL4(Packet p, byte[] buf, int l4, int l4len) {
        if (p.protocol == PROTO_TCP) {
            if (l4len < 20) { p.payloadOffset = l4; p.payloadLength = 0; return; }
            p.srcPort = ((buf[l4] & 0xFF) << 8) | (buf[l4 + 1] & 0xFF);
            p.dstPort = ((buf[l4 + 2] & 0xFF) << 8) | (buf[l4 + 3] & 0xFF);
            p.seq = readInt(buf, l4 + 4);
            p.ack = readInt(buf, l4 + 8);
            int doff = ((buf[l4 + 12] >> 4) & 0x0F) * 4;
            if (doff < 20 || doff > l4len) { p.payloadOffset = l4; p.payloadLength = 0; return; }
            p.flags = buf[l4 + 13] & 0xFF;
            p.window = ((buf[l4 + 14] & 0xFF) << 8) | (buf[l4 + 15] & 0xFF);
            p.payloadOffset = l4 + doff;
            p.payloadLength = l4len - doff;
        } else if (p.protocol == PROTO_UDP) {
            if (l4len < 8) { p.payloadOffset = l4; p.payloadLength = 0; return; }
            p.srcPort = ((buf[l4] & 0xFF) << 8) | (buf[l4 + 1] & 0xFF);
            p.dstPort = ((buf[l4 + 2] & 0xFF) << 8) | (buf[l4 + 3] & 0xFF);
            int ulen = ((buf[l4 + 4] & 0xFF) << 8) | (buf[l4 + 5] & 0xFF);
            if (ulen < 8 || ulen > l4len) ulen = l4len;
            p.payloadOffset = l4 + 8;
            p.payloadLength = ulen - 8;
        } else {
            p.payloadOffset = l4;
            p.payloadLength = l4len;
        }
    }

    public byte[] payloadBytes() {
        if (payloadLength <= 0) return new byte[0];
        byte[] out = new byte[payloadLength];
        System.arraycopy(data, payloadOffset, out, 0, payloadLength);
        return out;
    }

    public String srcIpString() { return ipToString(srcIp); }
    public String dstIpString() { return ipToString(dstIp); }

    public static String ipToString(byte[] ip) {
        if (ip == null) return "?";
        if (ip.length == 4) {
            return (ip[0] & 0xFF) + "." + (ip[1] & 0xFF) + "." + (ip[2] & 0xFF) + "." + (ip[3] & 0xFF);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i += 2) {
            int w = ((ip[i] & 0xFF) << 8) | (ip[i + 1] & 0xFF);
            if (sb.length() > 0) sb.append(':');
            sb.append(Integer.toHexString(w));
        }
        return sb.toString();
    }

    // ---------------- 构造 ----------------

    public static byte[] buildTcp(byte[] srcIp, byte[] dstIp, int srcPort, int dstPort,
                                  int seq, int ack, int flags, int window, byte[] payload) {
        int plen = payload == null ? 0 : payload.length;
        int tcpLen = 20 + plen;
        boolean v6 = srcIp.length == 16;
        int ipLen = v6 ? 40 : 20;
        int total = ipLen + tcpLen;
        byte[] b = new byte[total];

        if (!writeIpHeader(b, srcIp, dstIp, PROTO_TCP, total, ipLen)) return null;

        int t = ipLen;
        putShort(b, t, srcPort);
        putShort(b, t + 2, dstPort);
        putInt(b, t + 4, seq);
        putInt(b, t + 8, ack);
        b[t + 12] = (byte) (5 << 4);
        b[t + 13] = (byte) flags;
        putShort(b, t + 14, window <= 0 ? 65535 : window);
        putShort(b, t + 16, 0);
        putShort(b, t + 18, 0);
        if (plen > 0) System.arraycopy(payload, 0, b, t + 20, plen);

        putShort(b, t + 16, l4Checksum(srcIp, dstIp, PROTO_TCP, b, t, tcpLen));
        return b;
    }

    public static byte[] buildUdp(byte[] srcIp, byte[] dstIp, int srcPort, int dstPort, byte[] payload) {
        int plen = payload == null ? 0 : payload.length;
        int udpLen = 8 + plen;
        boolean v6 = srcIp.length == 16;
        int ipLen = v6 ? 40 : 20;
        int total = ipLen + udpLen;
        byte[] b = new byte[total];

        if (!writeIpHeader(b, srcIp, dstIp, PROTO_UDP, total, ipLen)) return null;

        int u = ipLen;
        putShort(b, u, srcPort);
        putShort(b, u + 2, dstPort);
        putShort(b, u + 4, udpLen);
        putShort(b, u + 6, 0);
        if (plen > 0) System.arraycopy(payload, 0, b, u + 8, plen);

        // IPv4 下 UDP 校验和可选（0 = 不校验）；IPv6 下必填
        int ck = v6 ? l4Checksum(srcIp, dstIp, PROTO_UDP, b, u, udpLen) : 0;
        putShort(b, u + 6, ck);
        return b;
    }

    /** 写 IP 头并返回是否成功；IPv4 会顺手算头校验和。 */
    private static boolean writeIpHeader(byte[] b, byte[] srcIp, byte[] dstIp,
                                         int proto, int total, int ipLen) {
        if (srcIp.length != dstIp.length) return false;
        if (srcIp.length == 4) {
            if (total > 65535) return false;
            b[0] = 0x45;
            putShort(b, 2, total);
            putShort(b, 4, 0);
            putShort(b, 6, 0);
            b[8] = 64;
            b[9] = (byte) proto;
            putShort(b, 10, 0);
            System.arraycopy(srcIp, 0, b, 12, 4);
            System.arraycopy(dstIp, 0, b, 16, 4);
            putShort(b, 10, checksum(b, 0, 20));
            return true;
        }
        if (srcIp.length == 16) {
            int payloadLen = total - 40;
            if (payloadLen > 65535) return false;
            b[0] = 0x60;
            b[1] = 0; b[2] = 0; b[3] = 0;
            putShort(b, 4, payloadLen);
            b[6] = (byte) proto;
            b[7] = 64;
            System.arraycopy(srcIp, 0, b, 8, 16);
            System.arraycopy(dstIp, 0, b, 24, 16);
            return true;
        }
        return false;
    }

    // ---------------- 工具 ----------------

    public static int readInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    public static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    public static void putShort(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 8);
        b[off + 1] = (byte) v;
    }

    public static int checksum(byte[] b, int off, int len) {
        int sum = 0;
        for (int i = 0; i + 1 < len; i += 2) {
            sum += ((b[off + i] & 0xFF) << 8) | (b[off + i + 1] & 0xFF);
        }
        if ((len & 1) == 1) sum += (b[off + len - 1] & 0xFF) << 8;
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        return (~sum) & 0xFFFF;
    }

    /** TCP / UDP 通用校验和，伪头部按 IPv4 / IPv6 自动切换。 */
    private static int l4Checksum(byte[] srcIp, byte[] dstIp, int proto, byte[] seg, int off, int len) {
        int sum = 0;
        if (srcIp.length == 4) {
            for (int i = 0; i < 4; i += 2) {
                sum += ((srcIp[i] & 0xFF) << 8) | (srcIp[i + 1] & 0xFF);
                sum += ((dstIp[i] & 0xFF) << 8) | (dstIp[i + 1] & 0xFF);
            }
            sum += proto;
            sum += len;
        } else {
            for (int i = 0; i < 16; i += 2) {
                sum += ((srcIp[i] & 0xFF) << 8) | (srcIp[i + 1] & 0xFF);
                sum += ((dstIp[i] & 0xFF) << 8) | (dstIp[i + 1] & 0xFF);
            }
            sum += len >>> 16;
            sum += len & 0xFFFF;
            sum += proto;
        }
        for (int i = 0; i + 1 < len; i += 2) {
            sum += ((seg[off + i] & 0xFF) << 8) | (seg[off + i + 1] & 0xFF);
        }
        if ((len & 1) == 1) sum += (seg[off + len - 1] & 0xFF) << 8;
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        int r = (~sum) & 0xFFFF;
        return r == 0 ? 0xFFFF : r;
    }
}
