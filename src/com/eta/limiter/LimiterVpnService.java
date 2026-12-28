package com.eta.limiter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本地 VPN：只接管被选中的应用，tun 里读到的包在用户态转发并按 uid 限速。
 * 不碰 iptables、不碰 tc、不碰 skb->mark，因此不会影响系统路由。
 */
public class LimiterVpnService extends VpnService {

    private static final String TAG = "EtaLimiter";
    public static final String ACTION_START = "com.eta.limiter.START";
    public static final String ACTION_STOP = "com.eta.limiter.STOP";
    private static final String CHANNEL = "eta_limiter";
    private static final int NOTIF_ID = 0x1e01;
    private static final String TUN_IP = "10.8.0.1";
    private static final String TUN_IP6 = "fd00:1e:7a1::1";
    private static final int MB = 1024 * 1024;

    /** 供界面读取的实时速率（字节/秒），每秒刷新一次。 */
    public static volatile long rateDown;
    public static volatile long rateUp;
    public static volatile boolean runningFlag;

    private static volatile LimiterVpnService INSTANCE;

    /** 本次 tun 实际接管的应用包名，界面用来区分「已配置」和「正在限速」。 */
    public static volatile java.util.Set<String> allowedSet =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /** 界面改完速率后调这个，不用重连 VPN 就能生效。 */
    public static void reloadLimits() {
        LimiterVpnService s = INSTANCE;
        if (s != null) {
            s.loadLimits();
            s.dlog("配置已热更新");
        }
    }

    private long accDown;
    private long accUp;
    private Thread statThread;

    private Thread worker;
    private ParcelFileDescriptor tun;
    private volatile boolean running;
    private int pktDbg;
    private int forceDl;
    private int forceUl;
    private int forceDly;
    private int forceJit;
    private int forceLoss;
    private int tcpDbg;
    private UdpForwarder udp;
    private TcpForwarder tcp;
    private UidResolver uidResolver;

    private final Map<String, Integer> uidCache = new ConcurrentHashMap<String, Integer>();
    private final Map<Integer, TokenBucket[]> buckets = new ConcurrentHashMap<Integer, TokenBucket[]>();
    private final Map<Integer, int[]> limits = new ConcurrentHashMap<Integer, int[]>();
    private java.util.concurrent.ScheduledExecutorService sched;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent == null ? ACTION_START : intent.getAction();
        dlog("onStartCommand act=" + act);
        if (ACTION_STOP.equals(act)) {
            stopVpn();
            return START_NOT_STICKY;
        }
        applyForceFromIntent(intent);
        if (running) {
            dlog("已在运行，热更新配置");
            applyForceFromIntent(intent);
            loadLimits();
            return START_STICKY;
        }
        try {
            startVpn();
        } catch (Throwable t) {
            dlog("startVpn 异常: " + t);
        }
        return START_STICKY;
    }

    /** 同时写 logcat 和 files/limiter.log，后者 root 可直接读，绕过 MIUI 日志限制。 */
    private void dlog(String s) {
        Log.i(TAG, s);
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) dir = getFilesDir();
            java.io.FileOutputStream f = new java.io.FileOutputStream(
                    new java.io.File(dir, "limiter.log"), true);
            f.write((System.currentTimeMillis() + " " + s + "\n").getBytes("UTF-8"));
            f.close();
        } catch (Throwable ignored) {}
    }

    private void applyForceFromIntent(Intent intent) {
        if (intent == null) return;
        String fl = intent.getStringExtra("force_limit");
        if (fl == null || fl.indexOf(',') <= 0) return;
        try {
            String[] q = fl.split(",");
            forceDl = (int) (Double.parseDouble(q[0]) * MB);
            forceUl = (int) (Double.parseDouble(q[1]) * MB);
            if (q.length > 2) forceDly = (int) Double.parseDouble(q[2]);
            if (q.length > 3) forceJit = (int) Double.parseDouble(q[3]);
            if (q.length > 4) forceLoss = (int) Double.parseDouble(q[4]);
            dlog("强制限速 dl=" + forceDl + "B/s ul=" + forceUl + "B/s dly=" + forceDly
                    + " jit=" + forceJit + " loss=" + forceLoss + "%");
        } catch (Throwable ignored) {}
    }

    private void startVpn() {
        if (running) return;

        ArrayList<String> pkgs = selectedPackages();
        dlog("选中应用 " + pkgs.size() + " 个: " + pkgs);
        if (pkgs.isEmpty()) {
            dlog("没有选中任何应用，不建立 VPN");
            stopSelf();
            return;
        }

        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, buildNotification(pkgs.size()),
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, buildNotification(pkgs.size()));
            }
            dlog("startForeground ok");
        } catch (Throwable t) {
            dlog("startForeground 失败: " + t);
        }
        loadLimits();
        uidResolver = new UidResolver(this);

        try {
            Builder b = new Builder();
            b.setSession("Eta 应用限速");
            b.addAddress(TUN_IP, 32);
            b.addAddress(TUN_IP6, 128);
            b.addRoute("0.0.0.0", 0);
            b.addRoute("::", 0);
            b.addDnsServer("223.5.5.5");
            b.addDnsServer("119.29.29.29");
            b.setMtu(1500);
            for (String p : pkgs) {
                try {
                    b.addAllowedApplication(p);
                } catch (Throwable t) {
                    Log.w(TAG, "跳过应用 " + p + ": " + t);
                }
            }
            tun = b.establish();
            if (tun == null) {
                dlog("establish 失败");
                stopVpn();
                return;
            }
        } catch (Throwable t) {
            dlog("建 tun 失败: " + t);
            stopVpn();
            return;
        }

        running = true;
        udp = new UdpForwarder(tun, sink);
        tcp = new TcpForwarder(tun, tcpSink);

        worker = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "eta-tun-reader");
        worker.setDaemon(true);
        worker.start();

        allowedSet = new java.util.HashSet<String>(pkgs);
        sched = java.util.concurrent.Executors.newScheduledThreadPool(2);
        INSTANCE = this;
        runningFlag = true;
        statThread = new Thread(new Runnable() {
            @Override public void run() {
                while (running) {
                    try { Thread.sleep(1000); } catch (Throwable ignored) { break; }
                    rateDown = accDown;
                    rateUp = accUp;
                    accDown = 0;
                    accUp = 0;
                }
            }
        }, "eta-stat");
        statThread.setDaemon(true);
        statThread.start();
        dlog("VPN 已启动，接管 " + pkgs.size() + " 个应用");
    }

    private void loop() {
        byte[] buf = new byte[32768];
        FileInputStream in;
        try {
            in = new FileInputStream(tun.getFileDescriptor());
        } catch (Throwable t) {
            Log.e(TAG, "读 tun 失败", t);
            return;
        }
        while (running) {
            int n;
            try {
                n = in.read(buf);
            } catch (Throwable t) {
                if (running) Log.w(TAG, "tun 读异常 " + t);
                break;
            }
            if (n <= 0) continue;
            accUp += n;
            Packet p = Packet.parse(buf, 0, n);
            if (pktDbg < 40) {
                pktDbg++;
                if (p == null) {
                    dlog("PKT unparsed len=" + n + " v=" + ((buf[0] >> 4) & 0xF) + " proto=" + (buf[9] & 0xFF));
                } else {
                    dlog("PKT proto=" + p.protocol + " " + p.srcIpString() + ":" + p.srcPort
                            + " > " + p.dstIpString() + ":" + p.dstPort + " len=" + p.payloadLength);
                }
            }
            if (p == null) continue;
            try {
                if (p.protocol == Packet.PROTO_UDP) {
                    p.uid = resolveUid(p);
                    udp.handle(p);
                } else if (p.protocol == Packet.PROTO_TCP) {
                    if (tcpDbg < 6) { tcpDbg++; dlog("TCP dispatch flags=0x" + Integer.toHexString(p.flags) + " :" + p.dstPort); }
                    p.uid = resolveUid(p);
                    tcp.handle(p);
                }
            } catch (Throwable t) {
                Log.w(TAG, "处理包异常 " + t);
            }
        }
        try { in.close(); } catch (Throwable ignored) {}
    }

    private int resolveUid(Packet p) {
        String k = p.protocol + "|" + p.srcPort + "|" + p.dstIpString() + ":" + p.dstPort;
        Integer c = uidCache.get(k);
        if (c != null) return c;
        int uid = uidResolver.lookup(p.protocol, p.srcIp, p.srcPort, p.dstIp, p.dstPort);
        if (uid < 0) uid = -1;
        if (uidCache.size() > 4096) uidCache.clear();
        uidCache.put(k, uid);
        return uid;
    }

    private TokenBucket bucketFor(int uid, boolean upload) {
        if (uid < 0) return null;
        int rate;
        if (forceDl > 0 || forceUl > 0) {
            rate = upload ? forceUl : forceDl;
            if (rate <= 0) return null;
        } else {
            int[] lim = limits.get(uid);
            if (lim == null) return null;
            rate = upload ? lim[1] : lim[0];   // bytes/sec
            if (rate <= 0) return null;
        }
        TokenBucket[] pair = buckets.get(uid);
        if (pair == null) {
            pair = new TokenBucket[2];
            buckets.put(uid, pair);
        }
        int idx = upload ? 1 : 0;
        if (pair[idx] == null) pair[idx] = new TokenBucket(rate);
        return pair[idx];
    }

    private void loadLimits() {
        limits.clear();
        buckets.clear();
        SharedPreferences sp = getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE);
        Map<String, ?> all = sp.getAll();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("limit:")) continue;
            int uid;
            try {
                uid = Integer.parseInt(key.substring(6));
            } catch (Throwable t) {
                continue;
            }
            String v = String.valueOf(e.getValue());
            String[] parts = v.split(",");
            if (parts.length < 2) continue;
            int dl = 0, ul = 0, dly = 0, jit = 0, loss = 0;
            try {
                // 前两位是 MB/s（日常网速单位），转成 bytes/sec；后三位是 ms / ms / %
                dl = (int) (Double.parseDouble(parts[0]) * MB);
                ul = (int) (Double.parseDouble(parts[1]) * MB);
                if (parts.length > 2) dly = (int) Double.parseDouble(parts[2]);
                if (parts.length > 3) jit = (int) Double.parseDouble(parts[3]);
                if (parts.length > 4) loss = (int) Double.parseDouble(parts[4]);
            } catch (Throwable ignored) {}
            if (dl > 0 || ul > 0 || dly > 0 || loss > 0) limits.put(uid, new int[]{dl, ul, dly, jit, loss});
        }
    }

    private ArrayList<String> selectedPackages() {
        ArrayList<String> out = new ArrayList<String>();
        SharedPreferences sp = getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE);
        String s = sp.getString(MainActivity.KEY_SELECTED, "");
        if (s == null || s.length() == 0) return out;
        for (String p : s.split("\n")) {
            if (p != null && p.trim().length() > 0) out.add(p.trim());
        }
        return out;
    }

    /**
     * 返回这条包该怎么处理：-1 = 丢弃（命中了丢包率），>=0 = 延迟多少毫秒。
     */
    public int shape(int uid, boolean upload) {
        int dly, jit, loss;
        if (forceDl > 0 || forceUl > 0 || forceDly > 0 || forceLoss > 0) {
            dly = forceDly; jit = forceJit; loss = forceLoss;
        } else {
            int[] l = uid < 0 ? null : limits.get(uid);
            if (l == null) return 0;
            dly = l[2]; jit = l[3]; loss = l[4];
        }
        if (loss > 0 && Math.random() * 100 < loss) return -1;
        int d = dly;
        if (jit > 0) d += (int) (Math.random() * jit);
        return d < 0 ? 0 : d;
    }

    public void schedule(Runnable r, long delayMs) {
        try {
            if (sched != null) sched.schedule(r, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {}
    }

    private final UdpForwarder.Sink sink = new UdpForwarder.Sink() {
        @Override public void write(byte[] pkt) { writeToTun(pkt); }
        @Override public boolean protect(java.net.DatagramSocket s) { return LimiterVpnService.this.protect(s); }
        @Override public TokenBucket bucketFor(int uid, boolean upload) { return LimiterVpnService.this.bucketFor(uid, upload); }
        @Override public void log(String s) { dlog(s); }
        @Override public int shape(int uid, boolean upload) { return LimiterVpnService.this.shape(uid, upload); }
        @Override public void schedule(Runnable r, long delayMs) { LimiterVpnService.this.schedule(r, delayMs); }
    };

    private final TcpForwarder.Sink tcpSink = new TcpForwarder.Sink() {
        @Override public void write(byte[] pkt) { writeToTun(pkt); }
        @Override public boolean protect(java.net.Socket s) { return LimiterVpnService.this.protect(s); }
        @Override public TokenBucket bucketFor(int uid, boolean upload) { return LimiterVpnService.this.bucketFor(uid, upload); }
        @Override public void log(String s) { dlog(s); }
        @Override public int shape(int uid, boolean upload) { return LimiterVpnService.this.shape(uid, upload); }
        @Override public void schedule(Runnable r, long delayMs) { LimiterVpnService.this.schedule(r, delayMs); }
    };

    private FileOutputStream tunOut;

    private synchronized void writeToTun(byte[] pkt) {
        try {
            if (tunOut == null) tunOut = new FileOutputStream(tun.getFileDescriptor());
            tunOut.write(pkt);
            accDown += pkt.length;
        } catch (Throwable t) {
            Log.w(TAG, "写 tun 失败 " + t);
        }
    }

    private Notification buildNotification(int n) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "应用限速", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent i = new Intent(this, MainActivity.class);
        int pf = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, pf);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle("Eta 应用限速")
                .setContentText("正在接管 " + n + " 个应用的流量")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setOngoing(true)
                .setContentIntent(pi);
        return b.build();
    }

    private void stopVpn() {
        running = false;
        runningFlag = false;
        if (INSTANCE == this) INSTANCE = null;
        allowedSet = new java.util.HashSet<String>();
        try { if (sched != null) sched.shutdownNow(); } catch (Throwable ignored) {}
        sched = null;
        rateDown = 0;
        rateUp = 0;
        accDown = 0;
        accUp = 0;
        if (udp != null) udp.closeAll();
        if (tcp != null) tcp.closeAll();
        try { if (tun != null) tun.close(); } catch (Throwable ignored) {}
        tun = null;
        tunOut = null;
        uidCache.clear();
        buckets.clear();
        stopForeground(true);
        stopSelf();
        Log.i(TAG, "VPN 已停止");
    }

    @Override
    public void onRevoke() {
        stopVpn();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopVpn();
        super.onDestroy();
    }
}
