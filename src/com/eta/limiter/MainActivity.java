package com.eta.limiter;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {

    public static final String PREFS = "eta_limiter";
    public static final String KEY_SELECTED = "selected";
    public static final String KEY_LIMIT = "limit:";
    public static final String KEY_ORDER = "order:";

    private static final int REQ_VPN = 0x1001;

    private SharedPreferences sp;
    private final Set<String> selected = new HashSet<String>();

    private LinearLayout userBox, sysBox;
    private TextView tvDown, tvUp, tvState, tvCount, sysTitle;
    private Switch sw;
    private View dot;
    private EditText search;
    private Button sysToggle;

    private final Map<String, Row> rows = new HashMap<String, Row>();
    private final Map<String, View> itemViews = new HashMap<String, View>();
    private final Handler ui = new Handler();
    private boolean tickerOn;
    private HotspotPage hotspotPage;
    private WifiPage wifiPage;
    private View appView, hotView, wifiView;

    private static final class Row {
        String pkg;
        String label;
        int uid;
        boolean system;
        LinearLayout box;
        LinearLayout editBox;
        EditText dl, ul, dly, jit, loss;
        TextView name, sub, mark;
        ImageView icon;
        View itemView;
        boolean expanded;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Theme.init(this);
        sp = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        loadSelected();
        setContentView(buildWithTabs());
        new Thread(new Runnable() {
            @Override public void run() {
                final java.io.File d = Shell.home(MainActivity.this);
                final boolean ok = new java.io.File(d, "bin/dev.sh").exists();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(MainActivity.this,
                                ok ? "脚本已就绪" : "脚本解压失败：" + Shell.lastError(),
                                ok ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "unpack").start();
        applyDebugIntent();
        startTicker();
        // 三百多个应用带图标，放主线程会卡一两秒，挪到后台
        new Thread(new Runnable() {
            @Override public void run() {
                loadApps();
            }
        }, "load-apps").start();
    }

    // ---------------- 配置 ----------------

    private void loadSelected() {
        selected.clear();
        String s = sp.getString(KEY_SELECTED, "");
        if (s != null) {
            for (String p : s.split("\n")) {
                if (p != null && p.trim().length() > 0) selected.add(p.trim());
            }
        }
    }

    private void saveSelected() {
        StringBuilder sb = new StringBuilder();
        for (String p : selected) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(p);
        }
        sp.edit().putString(KEY_SELECTED, sb.toString()).apply();
    }

    private void saveLimit(int uid, String dl, String ul, String dly, String jit, String loss) {
        String d = nz(dl), u = nz(ul), y = nz(dly), j = nz(jit), l = nz(loss);
        if (d.length() == 0 && u.length() == 0 && y.length() == 0 && l.length() == 0) {
            sp.edit().remove(KEY_LIMIT + uid).apply();
        } else {
            sp.edit().putString(KEY_LIMIT + uid,
                    d + "," + u + "," + y + "," + j + "," + l).apply();
        }
    }

    private String nz(String v) {
        if (v == null) return "0";
        String t = v.trim();
        return t.length() == 0 ? "0" : t;
    }

    private boolean hasLimit(int uid) {
        String v = sp.getString(KEY_LIMIT + uid, "");
        if (v == null || v.length() == 0) return false;
        for (String x : v.split(",")) if (x.length() > 0 && !"0".equals(x)) return true;
        return false;
    }

    private List<String> loadOrder(String key) {
        List<String> out = new ArrayList<String>();
        String s = sp.getString(KEY_ORDER + key, "");
        if (s != null) {
            for (String p : s.split(",")) if (p != null && p.trim().length() > 0) out.add(p.trim());
        }
        return out;
    }

    private void saveOrder(String key, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String p : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(p);
        }
        sp.edit().putString(KEY_ORDER + key, sb.toString()).apply();
    }

    private void applyDebugIntent() {
        Intent it = getIntent();
        if (it == null) return;
        String fp = it.getStringExtra("force_pkg");
        if (fp != null && fp.length() > 0) {
            selected.clear();
            selected.add(fp);
            saveSelected();
        }
        if (it.getBooleanExtra("autostart", false)) startVpn();
    }

    // ---------------- 骨架 ----------------

    private View buildWithTabs() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(Theme.bg);
        wrap.setFitsSystemWindows(true);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(4));
        bar.setClipToPadding(false);

        final Button bHot = tabBtn("热点网络", false);
        final Button bApp = tabBtn("应用限速", true);
        final Button bWifi = tabBtn("WiFi 计费", false);
        LinearLayout.LayoutParams t1 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        t1.rightMargin = dp(6);
        LinearLayout.LayoutParams t2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        t2.rightMargin = dp(6);
        bar.addView(bHot, t1);
        bar.addView(bApp, t2);
        bar.addView(bWifi, new LinearLayout.LayoutParams(0, dp(42), 1f));
        wrap.addView(bar);

        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);

        hotspotPage = new HotspotPage(this);
        hotView = hotspotPage.getView();
        wifiPage = new WifiPage(this);
        wifiView = wifiPage.getView();
        appView = build();

        holder.addView(hotView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.addView(appView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.addView(wifiView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        hotView.setVisibility(View.GONE);
        wifiView.setVisibility(View.GONE);

        bHot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hotView.setVisibility(View.VISIBLE);
                appView.setVisibility(View.GONE);
                wifiView.setVisibility(View.GONE);
                styleTab(bHot, true); styleTab(bApp, false); styleTab(bWifi, false);
                hotspotPage.refresh();
            }
        });
        bApp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hotView.setVisibility(View.GONE);
                appView.setVisibility(View.VISIBLE);
                wifiView.setVisibility(View.GONE);
                styleTab(bHot, false); styleTab(bApp, true); styleTab(bWifi, false);
            }
        });
        bWifi.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hotView.setVisibility(View.GONE);
                appView.setVisibility(View.GONE);
                wifiView.setVisibility(View.VISIBLE);
                styleTab(bHot, false); styleTab(bApp, false); styleTab(bWifi, true);
                wifiPage.refresh();
            }
        });

        wrap.addView(holder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (getIntent() != null && getIntent().getBooleanExtra("open_hot", false)) {
            hotView.setVisibility(View.VISIBLE);
            appView.setVisibility(View.GONE);
            wifiView.setVisibility(View.GONE);
            styleTab(bHot, true); styleTab(bApp, false); styleTab(bWifi, false);
        }
        hotspotPage.refresh();
        return wrap;
    }

    private Button tabBtn(String t, boolean on) {
        Button b = new Button(this);
        b.setText(t);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setStateListAnimator(null);
        b.setPadding(0, dp(10), 0, dp(10));
        styleTab(b, on);
        return b;
    }

    private void styleTab(Button b, boolean on) {
        b.setTextColor(on ? Color.WHITE : Theme.sub);
        b.setBackground(round(on ? Theme.primary : Theme.line, dp(10), dp(10)));
    }

    private View build() {
        getWindow().setStatusBarColor(Theme.bg);
        getWindow().getDecorView().setSystemUiVisibility(Theme.sysUiFlags());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.bg);
        root.setFitsSystemWindows(true);

        // 顶部卡片
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setBackground(round(Theme.card, dp(18), dp(18)));
        head.setPadding(dp(20), dp(16), dp(20), dp(16));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(dp(12), dp(10), dp(12), 0);
        head.setLayoutParams(hlp);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("应用限速");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTextColor(Theme.text);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        dot = new View(this);
        dot.setBackground(circle(Theme.grey));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dlp.rightMargin = dp(6);
        titleRow.addView(dot, dlp);

        tvState = new TextView(this);
        tvState.setText("未运行");
        tvState.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvState.setTextColor(Theme.sub);
        titleRow.addView(tvState);

        sw = new Switch(this);
        sw.setShowText(false);
        sw.setPadding(0, 0, 0, 0);
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton v, boolean on) {
                if (on != LimiterVpnService.runningFlag) {
                    if (on) startVpn(); else stopVpn();
                }
            }
        });
        titleRow.addView(sw);
        head.addView(titleRow);

        // 速度
        LinearLayout speedRow = new LinearLayout(this);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srp.topMargin = dp(14);
        speedRow.setLayoutParams(srp);

        LinearLayout dBox = new LinearLayout(this);
        dBox.setOrientation(LinearLayout.VERTICAL);
        dBox.addView(label("↓ 下载"));
        tvDown = big();
        tvDown.setText("--");
        dBox.addView(tvDown);
        speedRow.addView(dBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout uBox = new LinearLayout(this);
        uBox.setOrientation(LinearLayout.VERTICAL);
        uBox.addView(label("↑ 上传"));
        tvUp = big();
        tvUp.setText("--");
        uBox.addView(tvUp);
        speedRow.addView(uBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        head.addView(speedRow);
        root.addView(head);

        // 计数
        tvCount = new TextView(this);
        tvCount.setText("已限速 0 个应用");
        tvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvCount.setTextColor(Theme.sub);
        tvCount.setPadding(dp(24), dp(14), dp(24), dp(4));
        root.addView(tvCount);

        TextView tip = new TextView(this);
        tip.setText("只接管你填了速率的应用，其他应用完全不受影响。填任意一项点「确定」即生效；"
                + "限速开着时改数值也会立刻生效。\n"
                + "不需要 root，但开启时会申请系统 VPN 授权，同一时间只能有一条 VPN。");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tip.setTextColor(Theme.sub);
        tip.setLineSpacing(dp(2), 1f);
        tip.setPadding(dp(24), 0, dp(24), dp(8));
        root.addView(tip);

        // 搜索
        search = new EditText(this);
        search.setHint("搜索应用名或包名");
        search.setHintTextColor(Theme.grey);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        search.setTextColor(Theme.text);
        search.setSingleLine(true);
        search.setBackground(round(Theme.inputBg, dp(12), dp(12)));
        search.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(dp(12), 0, dp(12), dp(8));
        root.addView(search, slp);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { filter(s.toString()); }
        });

        // 列表
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), 0, dp(12), dp(40));

        list.addView(groupHeader("用户应用"));
        userBox = new LinearLayout(this);
        userBox.setOrientation(LinearLayout.VERTICAL);
        list.addView(userBox);

        LinearLayout sysRow = new LinearLayout(this);
        sysRow.setOrientation(LinearLayout.HORIZONTAL);
        sysRow.setGravity(Gravity.CENTER_VERTICAL);
        sysRow.setPadding(dp(12), dp(16), dp(12), dp(6));
        sysTitle = new TextView(this);
        sysTitle.setText("系统应用");
        sysTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sysTitle.setTextColor(Theme.sub);
        sysTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        sysRow.addView(sysTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sysToggle = new Button(this);
        sysToggle.setText("展开");
        sysToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sysToggle.setTextColor(Theme.primary);
        sysToggle.setBackground(round(Theme.primaryBg, dp(10), dp(10)));
        sysToggle.setPadding(dp(14), dp(6), dp(14), dp(6));
        sysToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean show = sysBox.getVisibility() != View.VISIBLE;
                if (show) buildSys();
                sysBox.setVisibility(show ? View.VISIBLE : View.GONE);
                sysToggle.setText(show ? "收起" : "展开");
            }
        });
        sysRow.addView(sysToggle);
        list.addView(sysRow);

        TextView sysWarn = new TextView(this);
        sysWarn.setText("改系统应用有风险：界面、电话、设置这类被限速或加延迟，可能导致"
                + "界面卡死、接不了电话、通知收不到。不认识的应用别选。");
        sysWarn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        sysWarn.setTextColor(Theme.amber);
        sysWarn.setLineSpacing(dp(2), 1f);
        sysWarn.setPadding(dp(12), 0, dp(12), dp(6));
        list.addView(sysWarn);

        sysBox = new LinearLayout(this);
        sysBox.setOrientation(LinearLayout.VERTICAL);
        sysBox.setVisibility(View.GONE);
        list.addView(sysBox);

        setupDrag(userBox, "user");
        setupDrag(sysBox, "sys");

        sv.addView(list);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private TextView label(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        v.setTextColor(Theme.sub);
        return v;
    }

    private TextView big() {
        TextView v = new TextView(this);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        v.setTextColor(Theme.text);
        v.setTypeface(null, android.graphics.Typeface.BOLD);
        return v;
    }

    private View groupHeader(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        v.setTextColor(Theme.sub);
        v.setTypeface(null, android.graphics.Typeface.BOLD);
        v.setPadding(dp(12), dp(16), dp(12), dp(6));
        return v;
    }

    // ---------------- 列表 ----------------

    private final java.util.List<ApplicationInfo> sysApps = new ArrayList<ApplicationInfo>();
    private boolean sysBuilt;

    /** 系统应用懒加载：展开时才建视图。 */
    private void buildSys() {
        if (sysBuilt) return;
        sysBuilt = true;
        sysBox.removeAllViews();
        PackageManager pm = getPackageManager();
        for (ApplicationInfo ai : sysApps) sysBox.addView(buildRow(ai, pm, true));
    }

    private void loadApps() {
        // 可能在后台线程调用，UI 操作要回主线程
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runOnUiThread(new Runnable() {
                @Override public void run() { loadApps(); }
            });
            return;
        }
        userBox.removeAllViews();
        sysBox.removeAllViews();
        rows.clear();
        itemViews.clear();

        PackageManager pm = getPackageManager();
        List<ApplicationInfo> user = new ArrayList<ApplicationInfo>();
        List<ApplicationInfo> sys = new ArrayList<ApplicationInfo>();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if (ai.packageName.equals(getPackageName())) continue;
            if (isSystemApp(ai)) sys.add(ai);
            else user.add(ai);
        }

        List<String> uo = loadOrder("user");
        List<String> so = loadOrder("sys");
        sortBy(user, pm, uo);
        sortBy(sys, pm, so);

        for (ApplicationInfo ai : user) userBox.addView(buildRow(ai, pm, false));
        // 系统应用三百多个，每行都要解码图标，一口气全建会卡好几秒。
        // 先存起来，点「展开」时才建。
        sysApps.clear();
        sysApps.addAll(sys);
        sysBuilt = false;
        if (sysBox.getVisibility() == View.VISIBLE) buildSys();
        // 视图建好后再统一挂上去，减少中间布局次数
        sysTitle.setText("系统应用 · " + sys.size() + " 个");
        updateCount();
    }

    /**
     * 判断是不是系统应用。FLAG_SYSTEM 在本机 ROM 上对 /product、/system_ext
     * 里的包不置位，所以再按安装路径兜底。
     */
    private boolean isSystemApp(ApplicationInfo ai) {
        if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) return true;
        String dir = ai.sourceDir;
        if (dir == null) return false;
        return dir.startsWith("/system/") || dir.startsWith("/product/")
                || dir.startsWith("/vendor/") || dir.startsWith("/apex/")
                || dir.startsWith("/system_ext/") || dir.startsWith("/odm/");
    }

    private void sortBy(List<ApplicationInfo> list, final PackageManager pm, final List<String> order) {
        Collections.sort(list, new Comparator<ApplicationInfo>() {
            @Override public int compare(ApplicationInfo a, ApplicationInfo b) {
                boolean la = hasLimit(a.uid), lb = hasLimit(b.uid);
                if (la != lb) return la ? -1 : 1;
                int ia = order.indexOf(a.packageName), ib = order.indexOf(b.packageName);
                if (ia >= 0 && ib >= 0) return ia - ib;
                if (ia >= 0) return -1;
                if (ib >= 0) return 1;
                return String.valueOf(a.loadLabel(pm))
                        .compareToIgnoreCase(String.valueOf(b.loadLabel(pm)));
            }
        });
    }

    private View buildRow(ApplicationInfo ai, PackageManager pm, boolean system) {
        final Row r = new Row();
        r.pkg = ai.packageName;
        r.uid = ai.uid;
        r.system = system;
        r.label = String.valueOf(ai.loadLabel(pm));

        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setBackground(round(Theme.card, dp(14), dp(14)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(8);
        item.setLayoutParams(ilp);
        r.box = item;
        r.itemView = item;

        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(14), dp(12), dp(14), dp(12));
        line.setClickable(true);
        line.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleExpand(r); }
        });
        // 长按拖动排序
        line.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                ClipData d = ClipData.newPlainText("pkg", r.pkg);
                v.startDragAndDrop(d, new View.DragShadowBuilder(v), r.pkg, 0);
                return true;
            }
        });

        r.icon = new ImageView(this);
        try { r.icon.setImageDrawable(ai.loadIcon(pm)); } catch (Throwable ignored) {}
        LinearLayout.LayoutParams icp = new LinearLayout.LayoutParams(dp(38), dp(38));
        icp.rightMargin = dp(12);
        line.addView(r.icon, icp);

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        r.name = new TextView(this);
        r.name.setText(r.label);
        r.name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        r.name.setTextColor(Theme.text);
        txt.addView(r.name);
        r.sub = new TextView(this);
        r.sub.setText(ai.packageName);
        r.sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        r.sub.setTextColor(Theme.sub);
        txt.addView(r.sub);
        line.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        r.mark = new TextView(this);
        r.mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        r.mark.setPadding(dp(8), dp(3), dp(8), dp(3));
        r.mark.setVisibility(View.GONE);
        line.addView(r.mark);
        item.addView(line);

        // 展开区：两行（速率 / 延迟抖动丢包 + 确定）
        LinearLayout eb = new LinearLayout(this);
        eb.setOrientation(LinearLayout.VERTICAL);
        eb.setPadding(dp(64), 0, dp(14), dp(12));
        eb.setVisibility(View.GONE);
        r.editBox = eb;

        LinearLayout line1 = new LinearLayout(this);
        line1.setOrientation(LinearLayout.HORIZONTAL);
        line1.setGravity(Gravity.BOTTOM);
        r.dl = rateInput("");
        line1.addView(labeled("下载 MB/s", r.dl),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        line1.addView(gap);
        r.ul = rateInput("");
        line1.addView(labeled("上传 MB/s", r.ul),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams l1p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        l1p.topMargin = dp(4);
        line1.setLayoutParams(l1p);
        eb.addView(line1);

        LinearLayout line2 = new LinearLayout(this);
        line2.setOrientation(LinearLayout.HORIZONTAL);
        line2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams l2p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        l2p.topMargin = dp(8);
        line2.setLayoutParams(l2p);

        line2.setGravity(Gravity.BOTTOM);
        r.dly = rateInput("");
        line2.addView(labeled("延迟 ms", r.dly),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(dp(6), 1));
        line2.addView(gap);
        r.jit = rateInput("");
        line2.addView(labeled("抖动 ms", r.jit),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(dp(6), 1));
        line2.addView(gap);
        r.loss = rateInput("");
        line2.addView(labeled("丢包 %", r.loss),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        eb.addView(line2);

        LinearLayout line3 = new LinearLayout(this);
        line3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams l3p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        l3p.topMargin = dp(10);
        line3.setLayoutParams(l3p);

        Button ok = new Button(this);
        ok.setText("确定");
        ok.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        ok.setTextColor(Color.WHITE);
        ok.setBackground(round(Theme.primary, dp(8), dp(8)));
        ok.setStateListAnimator(null);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { commit(r); }
        });
        line3.addView(ok, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        View g3 = new View(this);
        g3.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        line3.addView(g3);

        Button clr = new Button(this);
        clr.setText("取消限速");
        clr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clr.setTextColor(Theme.btnSecondaryText);
        clr.setBackground(round(Theme.btnSecondary, dp(8), dp(8)));
        clr.setStateListAnimator(null);
        clr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                r.dl.setText(""); r.ul.setText(""); r.dly.setText("");
                r.jit.setText(""); r.loss.setText("");
                commit(r);
            }
        });
        line3.addView(clr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        eb.addView(line3);

        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbp.topMargin = dp(8);
        View pb = presetBar(r.dl, r.ul, r.dly, r.jit, r.loss);
        pb.setLayoutParams(pbp);
        eb.addView(pb);

        String limit = sp.getString(KEY_LIMIT + r.uid, "");
        if (limit != null && limit.indexOf(',') > 0) {
            String[] p = limit.split(",");
            if (p.length >= 1 && !"0".equals(p[0])) r.dl.setText(p[0]);
            if (p.length >= 2 && !"0".equals(p[1])) r.ul.setText(p[1]);
            if (p.length >= 3 && !"0".equals(p[2])) r.dly.setText(p[2]);
            if (p.length >= 4 && !"0".equals(p[3])) r.jit.setText(p[3]);
            if (p.length >= 5 && !"0".equals(p[4])) r.loss.setText(p[4]);
        }

        item.addView(eb);
        rows.put(r.pkg, r);
        itemViews.put(r.pkg, item);
        refreshRow(r);
        return item;
    }

    /** 预设档位，和模块页面一致。{名称, 下载 mbit, 上传 mbit, 延迟, 抖动, 丢包} */
    private static final String[][] PRESETS = {
            {"轻度", "6", "4", "0", "0", "0"},
            {"游戏", "4", "2", "0", "0", "0"},
            {"弱网", "2", "1", "80", "20", "0"},
            {"极限", "1", "0.5", "150", "0", "0"},
            {"高延迟", "10", "5", "300", "50", "0"},
    };

    /** mbit -> MB/s，6 -> 0.75 */
    private static String mbitToS(String mbit) {
        try {
            double v = Double.parseDouble(mbit) / 8.0;
            if (v <= 0) return "0";
            if (Math.abs(v - Math.rint(v)) < 0.001) return String.valueOf((long) Math.rint(v));
            String r = String.format(Locale.US, "%.3f", v);
            while (r.endsWith("0")) r = r.substring(0, r.length() - 1);
            if (r.endsWith(".")) r = r.substring(0, r.length() - 1);
            return r;
        } catch (Throwable t) {
            return "0";
        }
    }

    /**
     * 预设条：横向滑动 + 描边胶囊。
     * 和「确定」那种实心按钮区分开——预设是快捷填充，属于次级操作。
     */
    private View presetBar(final EditText dl, final EditText ul,
                           final EditText dly, final EditText jit, final EditText loss) {
        android.widget.HorizontalScrollView sv = new android.widget.HorizontalScrollView(MainActivity.this);
        sv.setHorizontalScrollBarEnabled(false);

        final LinearLayout bar = new LinearLayout(MainActivity.this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(2), 0, dp(2));

        for (int i = 0; i < PRESETS.length; i++) {
            final String[] p = PRESETS[i];
            final Button b = new Button(MainActivity.this);
            b.setText(p[0]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            b.setStateListAnimator(null);
            b.setAllCaps(false);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinimumHeight(0);
            b.setPadding(dp(12), dp(6), dp(12), dp(6));
            b.setTextColor(Theme.chipText);
            b.setBackground(chip(false));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dl.setText(mbitToS(p[1]));
                    ul.setText(mbitToS(p[2]));
                    dly.setText(p[3]);
                    jit.setText(p[4]);
                    loss.setText(p[5]);
                    for (int k = 0; k < bar.getChildCount(); k++) {
                        View c = bar.getChildAt(k);
                        if (c instanceof Button) {
                            Button cb = (Button) c;
                            cb.setTextColor(Theme.chipText);
                            cb.setBackground(chip(false));
                        }
                    }
                    b.setTextColor(Color.WHITE);
                    b.setBackground(chip(true));
                    Toast.makeText(MainActivity.this, "已填入「" + p[0] + "」，点确定生效",
                            Toast.LENGTH_SHORT).show();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = i < PRESETS.length - 1 ? dp(8) : 0;
            bar.addView(b, lp);
        }
        sv.addView(bar);
        return sv;
    }

    /** 胶囊底：未选是透明+灰描边，选中是实心主色 */
    private GradientDrawable chip(boolean active) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(15));
        if (active) {
            g.setColor(Theme.primary);
        } else {
            g.setColor(Theme.card);
            g.setStroke(dp(1), Theme.chipBorder);
        }
        return g;
    }

    /** 输入框 + 上方小标签，填了值也看得出这是什么 */
    private View labeled(String label, EditText e) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        t.setTextColor(Theme.sub);
        t.setPadding(dp(2), 0, 0, dp(3));
        box.addView(t);
        box.addView(e, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private EditText rateInput(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Theme.grey);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        e.setTextColor(Theme.text);
        e.setBackground(round(Theme.inputBg, dp(8), dp(8)));
        e.setPadding(dp(10), dp(9), dp(10), dp(9));
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        return e;
    }

    private void toggleExpand(Row r) {
        r.expanded = !r.expanded;
        r.editBox.setVisibility(r.expanded ? View.VISIBLE : View.GONE);
    }

    /** 点「确定」才写入 */
    private void commit(Row r) {
        String d = r.dl.getText().toString().trim();
        String u = r.ul.getText().toString().trim();
        String y = r.dly.getText().toString().trim();
        String j = r.jit.getText().toString().trim();
        String l = r.loss.getText().toString().trim();
        if ((d.length() > 0 && !valid(d)) || (u.length() > 0 && !valid(u))
                || (y.length() > 0 && !valid(y)) || (j.length() > 0 && !valid(j))
                || (l.length() > 0 && !valid(l))) {
            Toast.makeText(this, "数值要填正数，比如 0.5", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean wasSelected = selected.contains(r.pkg);
        saveLimit(r.uid, d, u, y, j, l);
        boolean any = d.length() > 0 || u.length() > 0 || y.length() > 0 || l.length() > 0;
        if (any) {
            if (!selected.contains(r.pkg)) {
                selected.add(r.pkg);
                saveSelected();
            }
            StringBuilder sb = new StringBuilder(r.label + " 已设为 ");
            if (d.length() > 0) sb.append("↓").append(d).append("MB/s ");
            if (u.length() > 0) sb.append("↑").append(u).append("MB/s ");
            if (y.length() > 0) sb.append("延迟").append(y).append("ms ");
            if (l.length() > 0) sb.append("丢包").append(l).append("%");
            appendEffect(sb, !wasSelected);
            Toast.makeText(this, sb.toString().trim(), Toast.LENGTH_SHORT).show();
        } else {
            if (selected.contains(r.pkg)) {
                selected.remove(r.pkg);
                saveSelected();
            }
            StringBuilder sb = new StringBuilder(r.label + " 已取消限速");
            appendEffect(sb, wasSelected);
            Toast.makeText(this, sb.toString(), Toast.LENGTH_SHORT).show();
        }
        r.editBox.setVisibility(View.GONE);
        r.expanded = false;
        refreshRow(r);
        updateCount();
    }

    /**
     * 运行中：数值改动直接热更新；但接管名单（新加 / 移除应用）在 tun 建立时就固定了，
     * 改不了，必须重连。
     */
    private void appendEffect(StringBuilder sb, boolean listChanged) {
        if (!LimiterVpnService.runningFlag) {
            sb.append(" · 开启限速后生效");
            return;
        }
        LimiterVpnService.reloadLimits();
        if (listChanged) {
            sb.append(" · 接管名单变了，要关掉再开一次限速才完全生效");
        } else {
            sb.append(" · 已实时生效");
        }
    }

    /**
     * 空串不校验；填了就必须是 >= 0 的数。
     * 0 是合法值：延迟 0、抖动 0、丢包 0 都表示「不限」，不能当错误拦下来。
     */
    private boolean valid(String s) {
        if (s == null || s.trim().length() == 0) return true;
        try {
            return Double.parseDouble(s.trim()) >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 三种状态：
     *   没填       普通白底
     *   填了但没生效（VPN 没开，或刚加进来还没重开）  琥珀色「待生效」
     *   填了且正在接管                                  红色「限速中」
     */
    private void refreshRow(Row r) {
        boolean configured = hasLimit(r.uid);
        boolean active = configured && LimiterVpnService.runningFlag
                && LimiterVpnService.allowedSet.contains(r.pkg);

        int bg, fg;
        if (active) { bg = Theme.redBg; fg = Theme.red; }
        else if (configured) { bg = Theme.amberBg; fg = Theme.amber; }
        else { bg = Theme.card; fg = Theme.text; }

        r.box.setBackground(round(bg, dp(14), dp(14)));
        r.name.setTextColor(fg);

        if (configured) {
            String v = sp.getString(KEY_LIMIT + r.uid, "");
            String[] p = v == null ? new String[0] : v.split(",");
            StringBuilder sb = new StringBuilder(r.pkg);
            if (p.length >= 1 && !"0".equals(p[0])) sb.append(" · ↓").append(p[0]).append(" MB/s");
            if (p.length >= 2 && !"0".equals(p[1])) sb.append(" ↑").append(p[1]).append(" MB/s");
            if (p.length >= 3 && !"0".equals(p[2])) sb.append(" 延迟").append(p[2]).append("ms");
            if (p.length >= 5 && !"0".equals(p[4])) sb.append(" 丢包").append(p[4]).append("%");
            r.sub.setText(sb.toString());
            r.sub.setTextColor(fg);
            r.mark.setText(active ? "限速中" : "待生效");
            r.mark.setTextColor(fg);
            r.mark.setBackground(round(active ? Theme.redBg : Theme.amberBg, dp(8), dp(8)));
            r.mark.setVisibility(View.VISIBLE);
        } else {
            r.sub.setText(r.pkg);
            r.sub.setTextColor(Theme.sub);
            r.mark.setVisibility(View.GONE);
        }
        android.util.Log.i("EtaLimiterUI", r.pkg + " configured=" + configured
                + " running=" + LimiterVpnService.runningFlag
                + " allowed=" + LimiterVpnService.allowedSet.contains(r.pkg)
                + " badge=" + (r.mark.getVisibility() == View.VISIBLE ? r.mark.getText() : "-"));
    }

    private void updateCount() {
        if (tvCount == null) return;
        int n = 0, act = 0;
        for (Row r : rows.values()) {
            if (hasLimit(r.uid)) {
                n++;
                if (LimiterVpnService.runningFlag && LimiterVpnService.allowedSet.contains(r.pkg)) act++;
            }
        }
        if (LimiterVpnService.runningFlag) {
            tvCount.setText("已配置 " + n + " 个 · 正在限速 " + act + " 个 · 点应用展开设置");
        } else {
            tvCount.setText(n == 0
                    ? "还没有配置任何应用 · 点应用展开设置"
                    : "已配置 " + n + " 个，限速未启动 · 打开右上角开关生效");
        }
    }

    private void filter(String q) {
        String k = q == null ? "" : q.trim().toLowerCase(Locale.US);
        for (Row r : rows.values()) {
            boolean show = k.length() == 0
                    || r.pkg.toLowerCase(Locale.US).contains(k)
                    || (r.label != null && r.label.toLowerCase(Locale.US).contains(k));
            r.box.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (k.length() > 0 && sysBox.getVisibility() != View.VISIBLE) {
            sysBox.setVisibility(View.VISIBLE);
            sysToggle.setText("收起");
        }
    }

    // ---------------- 拖动排序 ----------------

    private void setupDrag(LinearLayout container, final String orderKey) {
        container.setOnDragListener(new View.OnDragListener() {
            @Override public boolean onDrag(View v, DragEvent e) {
                Object local = e.getLocalState();
                if (!(local instanceof String)) return false;
                String pkg = (String) local;
                View src = itemViews.get(pkg);
                if (src == null) return false;

                switch (e.getAction()) {
                    case DragEvent.ACTION_DRAG_STARTED:
                        return true;
                    case DragEvent.ACTION_DRAG_LOCATION: {
                        int idx = indexAtY(container, e.getY());
                        int cur = container.indexOfChild(src);
                        if (idx >= 0 && idx != cur) {
                            container.removeView(src);
                            container.addView(src, idx);
                        }
                        return true;
                    }
                    case DragEvent.ACTION_DROP: {
                        List<String> order = new ArrayList<String>();
                        for (int i = 0; i < container.getChildCount(); i++) {
                            View c = container.getChildAt(i);
                            for (Row r : rows.values()) {
                                if (r.itemView == c) { order.add(r.pkg); break; }
                            }
                        }
                        saveOrder(orderKey, order);
                        Toast.makeText(MainActivity.this, "顺序已保存", Toast.LENGTH_SHORT).show();
                        return true;
                    }
                    default:
                        return true;
                }
            }
        });
    }

    private int indexAtY(LinearLayout container, float y) {
        for (int i = 0; i < container.getChildCount(); i++) {
            View c = container.getChildAt(i);
            if (y < c.getTop() + c.getHeight() / 2f) return i;
        }
        return container.getChildCount() - 1;
    }

    // ---------------- 启停 ----------------

    private void startVpn() {
        if (selected.isEmpty()) {
            Toast.makeText(this, "先给某个应用填上速率并点确定", Toast.LENGTH_SHORT).show();
            if (sw != null) sw.setChecked(false);
            return;
        }
        Intent prep = VpnService.prepare(this);
        if (prep != null) startActivityForResult(prep, REQ_VPN);
        else doStart();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_VPN) {
            if (res == RESULT_OK) doStart();
            else {
                Toast.makeText(this, "没有授权 VPN", Toast.LENGTH_SHORT).show();
                if (sw != null) sw.setChecked(false);
            }
        }
    }

    private void doStart() {
        Intent i = new Intent(this, LimiterVpnService.class);
        i.setAction(LimiterVpnService.ACTION_START);
        if (getIntent() != null) {
            String fl = getIntent().getStringExtra("force_limit");
            if (fl != null) i.putExtra("force_limit", fl);
        }
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);

        ui.postDelayed(new Runnable() {
            @Override public void run() {
                syncState();
                if (LimiterVpnService.runningFlag) {
                    Toast.makeText(MainActivity.this,
                            "限速已开启 · 正在接管 " + selected.size() + " 个应用",
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this, "开启失败，看一下是不是没有 VPN 授权",
                            Toast.LENGTH_SHORT).show();
                    if (sw != null) sw.setChecked(false);
                }
            }
        }, 1200);
    }

    private void stopVpn() {
        Intent i = new Intent(this, LimiterVpnService.class);
        i.setAction(LimiterVpnService.ACTION_STOP);
        startService(i);
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                syncState();
                Toast.makeText(MainActivity.this, "限速已停止", Toast.LENGTH_SHORT).show();
            }
        }, 600);
    }

    // ---------------- 状态 ----------------

    private void startTicker() {
        if (tickerOn) return;
        tickerOn = true;
        ui.post(new Runnable() {
            @Override public void run() {
                syncState();
                ui.postDelayed(this, 500);
            }
        });
    }

    private boolean lastRun;

    private void syncState() {
        boolean run = LimiterVpnService.runningFlag;
        if (run != lastRun) {
            lastRun = run;
            for (Row r : rows.values()) refreshRow(r);
            updateCount();
        }
        tvDown.setText(run ? fmt(LimiterVpnService.rateDown) : "--");
        tvUp.setText(run ? fmt(LimiterVpnService.rateUp) : "--");
        tvState.setText(run ? "运行中" : "未运行");
        dot.setBackground(circle(run ? Theme.green : Theme.grey));
        if (sw != null && sw.isChecked() != run) sw.setChecked(run);
    }

    private String fmt(long bps) {
        if (bps < 1024) return bps + " B/s";
        double kb = bps / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB/s", kb);
        return String.format(Locale.US, "%.2f MB/s", kb / 1024.0);
    }

    // ---------------- 绘图 ----------------

    private GradientDrawable round(int color, int r1, int r2) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Math.max(r1, r2));
        return g;
    }

    private GradientDrawable circle(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
