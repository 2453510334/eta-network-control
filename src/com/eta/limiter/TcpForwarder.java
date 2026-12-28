package com.eta.limiter;

import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TCP 透明中继：对 App 扮演服务器，对真实服务器扮演客户端。
 * 只做负载搬运 + 序列号翻译，重传/窗口由两端自己的 TCP 栈负责。
 */
public final class TcpForwarder {

    private static final String TAG = "EtaLimiter/Tcp";
    private static final int MAX_CONNS = 256;

    public interface Sink {
        void write(byte[] pkt);
        boolean protect(Socket s);
        TokenBucket bucketFor(int uid, boolean upload);
        void log(String s);
        /** -1 = 丢弃，>=0 = 延迟毫秒 */
        int shape(int uid, boolean upload);
        void schedule(Runnable r, long delayMs);
    }

    private final Sink sink;
    private final FileOutputStream out;
    private final Map<String, Conn> conns = new ConcurrentHashMap<String, Conn>();
    private final AtomicInteger counter = new AtomicInteger(1);

    public TcpForwarder(ParcelFileDescriptor tun, Sink sink) {
        this.out = new FileOutputStream(tun.getFileDescriptor());
        this.sink = sink;
    }

    private static final class Conn {
        Socket socket;
        OutputStream toServer;
        InputStream fromServer;
        byte[] appIp;
        int appPort;
        byte[] dstIp;
        int dstPort;
        int uid;
        int mySeq;          // 我们发给 App 的下一个 seq
        int expectSeq;      // 期望 App 发来的下一个 seq
        volatile boolean alive = true;
        Thread pump;
    }

    private static String key(Packet p) {
        return p.srcPort + ">" + p.dstIpString() + ":" + p.dstPort;
    }

    public void handle(Packet p) {
        String k = key(p);
        Conn c = conns.get(k);

        if (c == null) {
            if ((p.flags & Packet.SYN) != 0 && (p.flags & Packet.ACK) == 0) {
                if (conns.size() >= MAX_CONNS) { sink.log("TCP full " + conns.size()); return; }
                open(k, p);
            }
            return;
        }

        if ((p.flags & Packet.RST) != 0) {
            close(k, c, false);
            return;
        }

        int plen = p.payloadLength;
        if (plen > 0) {
            if (p.seq != c.expectSeq) {
                int diff = p.seq - c.expectSeq;
                if (diff < 0 && -diff <= plen) {
                    // 部分重传，截掉已收部分
                    int skip = -diff;
                    byte[] pay = p.payloadBytes();
                    byte[] rest = new byte[plen - skip];
                    System.arraycopy(pay, skip, rest, 0, rest.length);
                    plen = rest.length;
                    c.expectSeq = p.seq + p.payloadBytes().length;
                    writeOut(k, c, rest);
                } else {
                    // 乱序/异常，直接回当前 ack
                    sendAck(c);
                    return;
                }
            } else {
                c.expectSeq += plen;
                writeOut(k, c, p.payloadBytes());
            }
        }

        sendAck(c);

        if ((p.flags & Packet.FIN) != 0) {
            c.expectSeq += 1;
            try { c.socket.shutdownOutput(); } catch (Throwable ignored) {}
            byte[] fin = Packet.buildTcp(c.dstIp, c.appIp, c.dstPort, c.appPort,
                    c.mySeq, c.expectSeq, Packet.FIN | Packet.ACK, 65535, null);
            c.mySeq += 1;
            sink.write(fin);
            close(k, c, false);
        }
    }

    private void writeOut(final String k, final Conn c, byte[] data) {
        if (data.length == 0) return;
        TokenBucket tb = sink.bucketFor(c.uid, true);
        if (tb != null && !tb.acquire(data.length, 3000)) {
            // 限速期间丢弃该段：App 侧会重传，不会丢数据
            return;
        }
        int sh = sink.shape(c.uid, true);
        if (sh < 0) return;                 // 命中丢包率
        if (sh > 0) {
            final byte[] d = data;
            sink.schedule(new Runnable() {
                @Override public void run() {
                    try {
                        c.toServer.write(d);
                        c.toServer.flush();
                    } catch (Throwable ignored) {}
                }
            }, sh);
            return;
        }
        try {
            c.toServer.write(data);
            c.toServer.flush();
        } catch (Throwable t) {
            close(k, c, true);
        }
    }

    private void sendAck(Conn c) {
        byte[] a = Packet.buildTcp(c.dstIp, c.appIp, c.dstPort, c.appPort,
                c.mySeq, c.expectSeq, Packet.ACK, 65535, null);
        sink.write(a);
    }

    private void open(final String k, final Packet p) {
        sink.log("TCP open " + k + " uid=" + p.uid);
        final Conn c = new Conn();
        c.appIp = p.srcIp.clone();
        c.appPort = p.srcPort;
        c.dstIp = p.dstIp.clone();
        c.dstPort = p.dstPort;
        c.expectSeq = p.seq + 1;
        c.mySeq = 0x10000000 + counter.getAndIncrement() * 1024;
        c.uid = p.uid;
        conns.put(k, c);

        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Socket s = new Socket();
                    // Java 的 Socket 在 connect 前没有底层 fd，protect() 会拿不到 fd 返回 false。
                    // 先 bind 一个临时端口把 fd 建出来，再 protect，最后 connect。
                    try { s.bind(new java.net.InetSocketAddress(0)); } catch (Throwable ignored) {}
                    if (!sink.protect(s)) {
                        sink.log("TCP protect fail " + k);
                        s.close();
                        close(k, c, true);
                        return;
                    }
                    s.setTcpNoDelay(true);
                    s.connect(new InetSocketAddress(InetAddress.getByAddress(c.dstIp), c.dstPort), 10000);
                    c.socket = s;
                    c.toServer = s.getOutputStream();
                    c.fromServer = s.getInputStream();

                    byte[] synack = Packet.buildTcp(c.dstIp, c.appIp, c.dstPort, c.appPort,
                            c.mySeq, c.expectSeq, Packet.SYN | Packet.ACK, 65535, null);
                    c.mySeq += 1;
                    sink.write(synack);

                    sink.log("TCP up " + k + " uid=" + c.uid);

                    c.pump = new Thread(new Runnable() {
                        @Override public void run() { pump(c, k); }
                    }, "eta-tcp-" + c.dstPort);
                    c.pump.setDaemon(true);
                    c.pump.start();
                } catch (Throwable t2) {
                    sink.log("TCP connect fail " + k + " " + t2);
                    byte[] rst = Packet.buildTcp(c.dstIp, c.appIp, c.dstPort, c.appPort,
                            c.mySeq, c.expectSeq, Packet.RST | Packet.ACK, 0, null);
                    sink.write(rst);
                    close(k, c, false);
                }
            }
        }, "eta-tcp-open-" + p.dstPort);
        t.setDaemon(true);
        t.start();
    }

    private void pump(Conn c, String k) {
        byte[] buf = new byte[16384];
        while (c.alive) {
            int n;
            try {
                n = c.fromServer.read(buf);
            } catch (Throwable t) {
                break;
            }
            if (n < 0) break;
            if (n == 0) continue;

            TokenBucket tb = sink.bucketFor(c.uid, false);
            if (tb != null && !tb.acquire(n, 3000)) continue;

            byte[] pay = new byte[n];
            System.arraycopy(buf, 0, pay, 0, n);
            final byte[] seg = Packet.buildTcp(c.dstIp, c.appIp, c.dstPort, c.appPort,
                    c.mySeq, c.expectSeq, Packet.ACK | Packet.PSH, 65535, pay);
            c.mySeq += n;

            int sh = sink.shape(c.uid, false);
            if (sh < 0) continue;
            if (sh > 0) {
                sink.schedule(new Runnable() {
                    @Override public void run() { sink.write(seg); }
                }, sh);
            } else {
                sink.write(seg);
            }
        }
        if (c.alive) {
            byte[] fin = Packet.buildTcp(c.dstIp, c.appIp, c.dstPort, c.appPort,
                    c.mySeq, c.expectSeq, Packet.FIN | Packet.ACK, 65535, null);
            c.mySeq += 1;
            sink.write(fin);
        }
        close(k, c, false);
    }

    private void close(String k, Conn c, boolean kill) {
        if (!c.alive) return;
        c.alive = false;
        conns.remove(k);
        if (kill) {
            byte[] rst = Packet.buildTcp(c.dstIp, c.appIp, c.dstPort, c.appPort,
                    c.mySeq, c.expectSeq, Packet.RST | Packet.ACK, 0, null);
            sink.write(rst);
        }
        try { c.socket.close(); } catch (Throwable ignored) {}
    }

    public void closeAll() {
        for (Map.Entry<String, Conn> e : conns.entrySet()) close(e.getKey(), e.getValue(), false);
        conns.clear();
    }

    public int connCount() { return conns.size(); }
}
