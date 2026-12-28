package com.eta.limiter;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * 把 assets/mod 里的 shell 脚本解压到应用私有目录，并用 root 执行。
 * 移植自 KernelSU 模块 eta_hotspot_qos 的热点限速脚本。
 */
public final class Shell {

    private static final String TAG = "EtaLimiterShell";
    private static File MOD;
    private static Boolean ROOT_OK;
    private static volatile String LAST_ERR = "";

    /** 解压后的脚本目录；首次调用会从 assets 解开。 */
    public static synchronized File home(Context ctx) {
        if (MOD != null && MOD.exists()) return MOD;
        // 装着 Eta 网络控制模块时，直接用模块的目录：
        // 配置、state、tc 规则本来就是一套东西，各用各的会互相覆盖。
        File module = new File("/data/adb/modules/eta_hotspot_qos");
        if (new File(module, "bin/dev.sh").exists() && new File(module, "config.sh").exists()) {
            MOD = module;
            note(ctx, "using module dir " + module);
            return module;
        }

        // 用外部私有目录：/sdcard/Android/data/<pkg>/files/mod
        // 好处是 root 也能直接读写，出问题能 cat 配置，不像 /data/data 那样被 SELinux 挡住
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        File dir = new File(base, "mod");
        File ok = new File(dir, ".ok");
        try {
            // 目录可能被 root 身份建过（之前 chmod 那步），owner 是 root 时 App 写不进去。
            // 用 root 无条件删干净，再让 App 自己建，owner 才对。
            if (!ok.exists()) {
                exec("rm -rf " + dir.getAbsolutePath());
                dir.mkdirs();
                unpack(ctx.getAssets(), "mod", dir);
                ok.createNewFile();
            }
            new File(dir, "state").mkdirs();
            exec("chmod -R 755 " + dir.getAbsolutePath());
            new File(dir, "state").mkdirs();
            MOD = dir;
            note(ctx, "unpack ok -> " + dir);
        } catch (Throwable t) {
            LAST_ERR = t.toString();
            Log.e(TAG, "解压脚本失败", t);
            note(ctx, "unpack FAIL " + t);
        }
        return dir;
    }

    /** 写一行到外部私有目录，root 可以直接读，绕过 logcat 被吞。 */
    private static void note(android.content.Context ctx, String s) {
        try {
            java.io.File d = ctx.getExternalFilesDir(null);
            if (d == null) return;
            java.io.FileOutputStream f = new java.io.FileOutputStream(
                    new java.io.File(d, "shell.log"), true);
            f.write((s + "\n").getBytes("UTF-8"));
            f.close();
        } catch (Throwable ignored) {}
    }

    public static String lastError() { return LAST_ERR; }

    private static void unpack(AssetManager am, String path, File dest) throws Exception {
        String[] names = am.list(path);
        if (names == null || names.length == 0) {
            // 是文件
            InputStream in = am.open(path);
            File out = new File(dest, new File(path).getName());
            FileOutputStream fo = new FileOutputStream(out);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
            fo.close();
            in.close();
            return;
        }
        for (String name : names) {
            String child = path + "/" + name;
            File cd = new File(dest, name);
            String[] sub = am.list(child);
            if (sub != null && sub.length > 0) {
                if (!cd.exists()) cd.mkdirs();
                unpack(am, child, cd);
            } else {
                if (!cd.getParentFile().exists()) cd.getParentFile().mkdirs();
                unpack(am, child, dest);
            }
        }
    }

    /** root 是否可用（会弹一次授权）。 */
    public static synchronized boolean hasRoot() {
        if (ROOT_OK != null) return ROOT_OK;
        String out = exec("id -u").trim();
        ROOT_OK = "0".equals(out);
        return ROOT_OK;
    }

    /** 用 root 执行一条命令，返回合并后的输出。 */
    public static String exec(String cmd) {
        return exec(cmd, 20);
    }

    /** KSU / Magisk 的 su 不一定在 PATH 里，逐个试。 */
    private static final String[] SU_PATHS = {
            "/system/bin/su", "/debug_ramdisk/su", "/data/adb/ksu/bin/su",
            "/data/adb/magisk/su", "/sbin/su", "su"
    };

    private static Process startSu(String cmd) throws java.io.IOException {
        java.io.IOException last = null;
        for (String su : SU_PATHS) {
            try {
                return Runtime.getRuntime().exec(new String[]{su, "-c", cmd});
            } catch (java.io.IOException e) {
                last = e;
            }
        }
        throw last == null ? new java.io.IOException("no su") : last;
    }

    public static String exec(String cmd, int timeoutSec) {
        Process p = null;
        try {
            p = startSu(cmd);
            final Process fp = p;
            final ByteArrayOutputStream bo = new ByteArrayOutputStream();
            Thread t1 = pump(fp.getInputStream(), bo);
            final ByteArrayOutputStream be = new ByteArrayOutputStream();
            Thread t2 = pump(fp.getErrorStream(), be);
            boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return "ERR 超时";
            }
            t1.join(1000);
            t2.join(1000);
            String out = bo.toString("UTF-8");
            String err = be.toString("UTF-8");
            if (err.trim().length() > 0 && out.trim().length() == 0) out = err;
            Log.i(TAG, "exec -> " + out.trim().replace('\n', ' '));
            return out;
        } catch (Throwable t) {
            return "ERR " + t;
        } finally {
            try { if (p != null) p.destroy(); } catch (Throwable ignored) {}
        }
    }

    private static Thread pump(final InputStream in, final ByteArrayOutputStream bo) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    byte[] b = new byte[4096];
                    int n;
                    while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                } catch (Throwable ignored) {}
            }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    /**
     * 一条 su 里连着跑多个脚本，用 @@@ 分隔输出。
     * 每次 su 都要过一遍授权，合并能省一半时间。
     */
    public static String[] batch(Context ctx, String[][] tasks) {
        File dir = home(ctx);
        // 必须 export，否则只是当前 shell 的局部变量，子进程拿不到，
        // 脚本会回落到默认路径 /data/adb/modules/eta_hotspot_qos（已卸载就全空）
        StringBuilder cmd = new StringBuilder("export MODDIR=" + dir.getAbsolutePath());
        for (String[] t : tasks) {
            cmd.append("; echo '@@@'; /system/bin/sh ")
               .append(dir.getAbsolutePath()).append("/bin/").append(t[0])
               .append(t.length > 1 && t[1].length() > 0 ? " " + t[1] : "");
        }
        String out = exec(cmd.toString(), 30);
        note(ctx, "batch => " + out.trim().replace('\n', ' '));
        return out.split("@@@", -1);
    }

    /** 带 MODDIR 前缀执行某个脚本。 */
    public static String script(Context ctx, String script, String args) {
        File dir = home(ctx);
        String cmd = "MODDIR=" + dir.getAbsolutePath()
                + " /system/bin/sh " + dir.getAbsolutePath() + "/bin/" + script
                + (args == null || args.length() == 0 ? "" : " " + args);
        String out = exec(cmd);
        note(ctx, script + " " + args + " => " + out.trim().replace('\n', ' '));
        return out;
    }
}
