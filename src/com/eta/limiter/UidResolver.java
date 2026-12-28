package com.eta.limiter;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.Build;

import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * 把一个连接（协议 + 本地地址 + 远端地址）反查成发起它的 uid。
 * Android 10+ 才有 ConnectivityManager.getConnectionOwnerUid。
 * 查不到返回 -1。
 */
public final class UidResolver {

    private final ConnectivityManager cm;

    public UidResolver(Context ctx) {
        cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    public boolean available() {
        return cm != null && Build.VERSION.SDK_INT >= 29;
    }

    /**
     * @param protocol 6 = TCP, 17 = UDP
     * @param local    手机这一侧的地址（tun 里看到的源地址 + 源端口）
     * @param remote   目标地址 + 目标端口
     */
    public int lookup(int protocol, InetSocketAddress local, InetSocketAddress remote) {
        if (!available()) return -1;
        try {
            return cm.getConnectionOwnerUid(protocol, local, remote);
        } catch (Throwable t) {
            return -1;
        }
    }

    public int lookup(int protocol, byte[] srcIp, int srcPort, byte[] dstIp, int dstPort) {
        try {
            InetAddress l = InetAddress.getByAddress(srcIp);
            InetAddress r = InetAddress.getByAddress(dstIp);
            return lookup(protocol, new InetSocketAddress(l, srcPort), new InetSocketAddress(r, dstPort));
        } catch (Throwable t) {
            return -1;
        }
    }
}
