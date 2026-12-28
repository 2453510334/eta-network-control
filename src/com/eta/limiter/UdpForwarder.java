package com.eta.limiter;

import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * UDP 转发：tun 里的 UDP 包 -> 真实 DatagramSocket；回包再封成 IP 包写回 tun。
 * 每条会话一个 socket，用 socket 的本地端口区分不同 App 的同一目标。
 */
public final class UdpForwarder {

    private static final String TAG = "EtaLimiter/Udp";
    private static final int MAX_SESSIONS = 512;

    public interface Sink {
        void write(byte[] pkt);
        boolean protect(DatagramSocket s);
        TokenBucket bucketFor(int uid, boolean upload);
        void log(String s);
        /** -1 = 丢弃，>=0 = 延迟毫秒 */
        int shape(int uid, boolean upload);
        void schedule(Runnable r, long delayMs);
    }

    private final Sink sink;
    private final FileOutputStream out;
    private final Map<String, Session> sessions = new ConcurrentHashMap<String, Session>();

    public UdpForwarder(ParcelFileDescriptor tun, Sink sink) {
        this.out = new FileOutputStream(tun.getFileDescriptor());
        this.sink = sink;
    }

    private static final class Session {
        DatagramSocket socket;
        int appSrcPort;
        byte[] appSrcIp;
        byte[] dstIp;
        int dstPort;
        int uid;
        int sent;
        int recvd;
        int dbg;
        Thread reader;
        volatile boolean alive = true;
    }

    public void handle(Packet p) {
        String key = p.srcPort + ">" + p.dstIpString() + ":" + p.dstPort;
        Session s = sessions.get(key);
        if (s == null) {
            if (sessions.size() >= MAX_SESSIONS) return;
            s = open(p, key);
            if (s == null) return;
        }
        int len = p.payloadLength;
        if (len <= 0) return;

        // 上传方向限速
        TokenBucket tb = sink.bucketFor(s.uid, true);
        if (tb != null && !tb.acquire(len, 3000)) return;

        int sh = sink.shape(s.uid, true);
        if (sh < 0) return;
        final byte[] payload = p.payloadBytes();
        final Session fs = s;
        final String fk = key;
        if (sh > 0) {
            sink.schedule(new Runnable() {
                @Override public void run() { sendOut(fk, fs, payload); }
            }, sh);
        } else {
            sendOut(fk, s, payload);
        }
    }

    private void sendOut(String key, Session s, byte[] payload) {
        try {
            DatagramPacket dp = new DatagramPacket(payload, payload.length,
                    InetAddress.getByAddress(s.dstIp), s.dstPort);
            s.socket.send(dp);
        } catch (Throwable t) {
            close(key, s);
        }
    }

    private Session open(Packet p, String key) {
        try {
            final Session s = new Session();
            s.appSrcIp = p.srcIp.clone();
            s.appSrcPort = p.srcPort;
            s.dstIp = p.dstIp.clone();
            s.dstPort = p.dstPort;
            s.uid = p.uid;
            s.socket = new DatagramSocket();
            if (!sink.protect(s.socket)) {
                s.socket.close();
                return null;
            }
            s.socket.connect(InetAddress.getByAddress(s.dstIp), s.dstPort);
            sessions.put(key, s);
            sink.log("UDP open " + key + " uid=" + s.uid);

            s.reader = new Thread(new Runnable() {
                @Override public void run() { readLoop(s); }
            }, "eta-udp-" + s.socket.getLocalPort());
            s.reader.setDaemon(true);
            s.reader.start();
            return s;
        } catch (Throwable t) {
            sink.log("UDP open fail " + key + " " + t);
            return null;
        }
    }

    private void readLoop(Session s) {
        byte[] buf = new byte[65535];
        DatagramPacket dp = new DatagramPacket(buf, buf.length);
        while (s.alive) {
            try {
                s.socket.receive(dp);
            } catch (Throwable t) {
                break;
            }
            int len = dp.getLength();
            if (len <= 0) continue;

            // 下载方向限速
            TokenBucket tb = sink.bucketFor(s.uid, false);
            if (tb != null && !tb.acquire(len, 3000)) continue;

            byte[] payload = new byte[len];
            System.arraycopy(dp.getData(), dp.getOffset(), payload, 0, len);

            // 回包：源 = 目标地址:目标端口，目的 = App 的 tun 地址:App 源端口
            final byte[] ip = Packet.buildUdp(s.dstIp, s.appSrcIp, s.dstPort, s.appSrcPort, payload);
            int sh = sink.shape(s.uid, false);
            if (sh < 0) continue;
            if (sh > 0) {
                sink.schedule(new Runnable() {
                    @Override public void run() { sink.write(ip); }
                }, sh);
            } else {
                sink.write(ip);
            }
        }
        s.alive = false;
    }

    private void close(String key, Session s) {
        s.alive = false;
        sessions.remove(key);
        try { s.socket.close(); } catch (Throwable ignored) {}
    }

    public void closeAll() {
        for (Map.Entry<String, Session> e : sessions.entrySet()) close(e.getKey(), e.getValue());
        sessions.clear();
    }

    public int sessionCount() { return sessions.size(); }
}
