package com.eta.limiter;

import android.app.AlertDialog;
import android.app.Activity;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 热点网络控制页。脚本来自 KernelSU 模块 eta_hotspot_qos，用 root 执行。
 */
public final class HotspotPage {

    private final Activity act;
    private final Handler ui = new Handler();
    private final LinearLayout root;
    private final LinearLayout list;
    private final TextView sub, stat, empty;
    private final Switch swHot, swVpn;
    private Button btnVpnAll, btnVpnSome;
    private final TextView vpnSub;


    private boolean busy;
    private boolean hotspotOn;
    private boolean vpnOn;
    private String vpnMode = "all";
    private final java.util.Set<String> vpnDevs = new java.util.HashSet<String>();

    public HotspotPage(Activity a) {
        this.act = a;

        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.bg);

        ScrollView sv = new ScrollView(a);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(40));

        // ---------- 顶部 ----------
        LinearLayout head = card();
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(a);
        title.setText("热点网络");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTextColor(Theme.text);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        swHot = new Switch(a);
        swHot.setShowText(false);
        swHot.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton v, boolean on) {
                if (!busy && on != hotspotOn) toggleHotspot(on);
            }
        });
        row.addView(swHot);
        head.addView(row);

        sub = new TextView(a);
        sub.setText("读取中…");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setTextColor(Theme.sub);
        sub.setPadding(0, dp(6), 0, 0);
        head.addView(sub);

        stat = new TextView(a);
        stat.setText("");
        stat.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        stat.setTextColor(Theme.sub);
        stat.setPadding(0, dp(4), 0, 0);
        head.addView(stat);

        Button rf = btn("刷新设备", Theme.primaryBg, Theme.primary);
        LinearLayout.LayoutParams rfp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        rfp.topMargin = dp(12);
        rf.setLayoutParams(rfp);
        rf.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refresh(); }
        });
        head.addView(rf);
        page.addView(head);

        // ---------- 设备 ----------
        page.addView(groupTitle("已连接设备"));

        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), 0, dp(12), 0);
        page.addView(list);

        empty = new TextView(a);
        empty.setText("还没有客户端。开热点、等设备连上，再点「刷新设备」。");
        empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        empty.setTextColor(Theme.sub);
        empty.setLineSpacing(dp(2), 1f);
        empty.setPadding(dp(20), dp(6), dp(20), dp(10));

        // ---------- 更多 ----------
        page.addView(groupTitle("更多设置"));

        LinearLayout more = card();

        LinearLayout vpnRow = settingRow("共享本机 VPN", "让连热点的设备走手机 VPN 出口");
        vpnSub = (TextView) vpnRow.getTag();
        swVpn = new Switch(a);
        swVpn.setShowText(false);
        swVpn.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton v, boolean on) {
                if (!busy && on != vpnOn) toggleVpn(on);
            }
        });
        vpnRow.addView(swVpn);
        more.addView(vpnRow);

        // 全部设备 / 仅选中设备
        LinearLayout modeBar = new LinearLayout(act);
        modeBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mbp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        mbp.setMargins(dp(16), dp(4), dp(16), dp(8));
        modeBar.setLayoutParams(mbp);

        btnVpnAll = modeButton("全部设备");
        btnVpnSome = modeButton("仅选中设备");
        modeBar.addView(btnVpnAll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        View mg = new View(act);
        mg.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        modeBar.addView(mg);
        modeBar.addView(btnVpnSome, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        more.addView(modeBar);

        btnVpnAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setVpnMode("all"); }
        });
        btnVpnSome.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setVpnMode("some"); }
        });

        TextView vpnNote = new TextView(act);
        vpnNote.setText("手机要已经连着 VPN。如果 VPN 软件用的是「部分应用代理」而不是全局模式，"
                + "要在它的应用列表里勾上 KernelSU，否则热点流量进不了隧道，共享会失败。"
                + "「仅选中设备」模式还要在下面每台设备里打开「走 VPN」。");
        vpnNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        vpnNote.setTextColor(Theme.sub);
        vpnNote.setLineSpacing(dp(2), 1f);
        vpnNote.setPadding(dp(16), 0, dp(16), dp(12));
        more.addView(vpnNote);

        View div1 = divider();
        more.addView(div1);

        LinearLayout allRow = new LinearLayout(a);
        allRow.setOrientation(LinearLayout.HORIZONTAL);
        allRow.setGravity(Gravity.CENTER_VERTICAL);
        allRow.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout allTxt = new LinearLayout(a);
        allTxt.setOrientation(LinearLayout.VERTICAL);
        TextView allT = new TextView(a);
        allT.setText("全部设备套用限速");
        allT.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        allT.setTextColor(Theme.text);
        allTxt.addView(allT);
        TextView allS = new TextView(a);
        allS.setText("一次给所有设备设同一组参数");
        allS.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        allS.setTextColor(Theme.sub);
        allTxt.addView(allS);
        allRow.addView(allTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button allB = btn("设置", Theme.primaryBg, Theme.primary);
        allB.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { askAllLimit(); }
        });
        allRow.addView(allB, new LinearLayout.LayoutParams(dp(64), dp(34)));
        more.addView(allRow);

        page.addView(more);


        TextView tip = new TextView(a);
        tip.setText("需要 root 权限，没有 root 这些功能都用不了。"
                + "限速单位 MB/s（1 MB/s = 8 Mbit/s）。设备按 MAC 记，换 IP 不会丢。"
                + "共享 VPN 需要手机已经连着 VPN。");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tip.setTextColor(Theme.sub);
        tip.setLineSpacing(dp(2), 1f);
        tip.setPadding(dp(24), dp(10), dp(24), 0);
        page.addView(tip);

        sv.addView(page);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public View getView() { return root; }

    // ---------------- 卡片与控件 ----------------

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(Theme.card, dp(16)));
        c.setElevation(dp(1));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(12), dp(8), dp(12), 0);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView groupTitle(String t) {
        TextView v = new TextView(act);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        v.setTextColor(Theme.sub);
        v.setTypeface(null, android.graphics.Typeface.BOLD);
        v.setPadding(dp(24), dp(14), dp(24), dp(2));
        return v;
    }

    private LinearLayout settingRow(String title, String hint) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout txt = new LinearLayout(act);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(act);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTextColor(Theme.text);
        txt.addView(t);
        TextView s = new TextView(act);
        s.setText(hint);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        s.setTextColor(Theme.sub);
        txt.addView(s);
        row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setTag(s);
        return row;
    }

    private View divider() {
        View v = new View(act);
        v.setBackgroundColor(Theme.line);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.setMargins(dp(16), 0, dp(16), 0);
        v.setLayoutParams(lp);
        return v;
    }

    /** 状态徽标，统一尺寸和圆角，「限速中」「走 VPN」属于同一级 */
    private TextView badge(String t, int fg, int bg) {
        TextView v = new TextView(act);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        v.setTextColor(fg);
        v.setBackground(round(bg, dp(6)));
        v.setPadding(dp(7), dp(3), dp(7), dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(4);
        v.setLayoutParams(lp);
        return v;
    }

    private Button modeButton(String t) {
        Button b = new Button(act);
        b.setText(t);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setStateListAnimator(null);
        b.setTextColor(Theme.sub);
        b.setBackground(round(Theme.card, dp(8)));
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    private Button btn(String text, int bg, int fg) {
        Button b = new Button(act);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTextColor(fg);
        b.setBackground(roundEdged(bg, dp(8), bg == Theme.btnSecondary));
        b.setStateListAnimator(null);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    /** 次级按钮加一圈细边框，不然和白色卡片分不开 */
    private GradientDrawable roundEdged(int color, int r, boolean border) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        if (border) g.setStroke(dp(1), Theme.btnBorder);
        return g;
    }

    private Button solidBtn(String text, int color) {
        Button b = btn(text, color, Color.WHITE);
        return b;
    }

    // ---------------- 刷新 ----------------

    public void refresh() {
        if (busy) return;
        busy = true;
        sub.setText("读取中…");
        new Thread(new Runnable() {
            @Override public void run() {
                // 第一批：热点状态 + 设备列表，这两个最快，先上图
                // vpn_share.sh status 必须和设备列表同一批：
                // 否则设备行用的 vpnDevs 还是旧的，「走 VPN」要点两次才变
                String[] r1 = Shell.batch(act, new String[][]{
                        {"hotspot.sh", "status"},
                        {"vpn_share.sh", "status"},
                        {"dev.sh", "list"}
                });
                if (r1.length > 0 && r1[0].trim().startsWith("ERR")) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            busy = false;
                            sub.setText("没有 root 权限，这些功能都用不了。请到 KernelSU 管理器里给本应用授权后重试。");
                            sub.setTextColor(Theme.red);
                        }
                    });
                    return;
                }
                final int b1 = (r1.length > 0 && r1[0].trim().length() == 0) ? 1 : 0;
                ui.post(new Runnable() {
                    @Override public void run() {
                        try {
                            applyStatus(get(r1, b1));
                            applyVpn(get(r1, b1 + 1));          // 先更新白名单
                            applyDevices(parseDevices(get(r1, b1 + 2)));  // 再建列表
                        } catch (Throwable ignored) {}
                    }
                });

                ui.post(new Runnable() {
                    @Override public void run() { busy = false; }
                });
            }
        }, "hotspot-refresh").start();
    }

    private String get(String[] r, int i) {
        return (i >= 0 && i < r.length && r[i] != null) ? r[i].trim() : "";
    }

    private void applyStatus(String st) {
        st = st == null ? "" : st.trim();
        hotspotOn = st.startsWith("on");
        if (swHot.isChecked() != hotspotOn) swHot.setChecked(hotspotOn);
        if (hotspotOn) {
            // "on iface=wlan2 ip=10.x/24 nat=1" 是空格分隔的一行，不能按行解析
            Map<String, String> m = kvInline(st);
            String iface = m.containsKey("iface") ? m.get("iface") : "-";
            String ip = m.containsKey("ip") ? m.get("ip") : "-";
            sub.setText("● 已开启 · " + iface + " · " + ip);
            sub.setTextColor(Theme.green);
        } else {
            sub.setText("○ 未开启");
            sub.setTextColor(Theme.sub);
        }
    }

    private List<String[]> parseDevices(String out) {
        List<String[]> rows = new ArrayList<String[]>();
        for (String l : out.split("\n")) {
            l = l.trim();
            if (l.length() == 0 || l.startsWith("#")) continue;
            String[] f = l.split("\\|");
            if (f.length < 14) continue;
            rows.add(f);
        }
        return rows;
    }

    private void applyDevices(List<String[]> rows) {
        list.removeAllViews();
        int online = 0, limited = 0;
        for (String[] f : rows) {
            if (!"offline".equals(f[2])) online++;
            if ("limited".equals(f[2])) limited++;
            list.addView(buildRow(f));
        }
        if (rows.isEmpty()) list.addView(empty);
        stat.setText(rows.isEmpty() ? "" : (online + " 台在线 · " + limited + " 台已限速"));
    }

    private void applyVpn(String out) {
        Map<String, String> m = kv(out);
        vpnOn = "1".equals(m.get("enabled"));
        if (swVpn.isChecked() != vpnOn) swVpn.setChecked(vpnOn);

        vpnMode = m.containsKey("mode") ? m.get("mode") : "all";
        String devs = m.containsKey("devs") ? m.get("devs") : "";
        vpnDevs.clear();
        for (String d : devs.split(";")) {
            String t = d.trim();
            if (t.length() > 0) vpnDevs.add(t.toLowerCase(java.util.Locale.US));
        }
        styleMode("all".equals(vpnMode));
        String vif = m.containsKey("vpn_if") ? m.get("vpn_if") : "none";
        String fw = m.containsKey("fw_rules") ? m.get("fw_rules") : "0";
        String nat = m.containsKey("nat_rules") ? m.get("nat_rules") : "0";
        vpnSub.setText(vpnOn
                ? "已开启 · 出口 " + vif + " · 规则 " + fw + "/" + nat
                : "让连热点的设备走手机 VPN");
        vpnSub.setTextColor(vpnOn ? Theme.green : Theme.sub);
    }

    /** 列出所有已保存的 WiFi，点一下循环切换 自动 → 计费 → 不计费。 */
    private Map<String, String> kvInline(String line) {
        Map<String, String> m = new HashMap<String, String>();
        for (String part : line.split("\\s+")) {
            int i = part.indexOf('=');
            if (i > 0) m.put(part.substring(0, i), part.substring(i + 1));
        }
        return m;
    }

    private Map<String, String> kv(String out) {
        Map<String, String> m = new HashMap<String, String>();
        for (String l : out.split("\n")) {
            int i = l.indexOf('=');
            if (i > 0) m.put(l.substring(0, i).trim(), l.substring(i + 1).trim());
        }
        return m;
    }

    // ---------------- 单台设备 ----------------

    private View buildRow(final String[] f) {
        final String mac = f[0];
        String ip = f[1];
        String state = f[2];
        final String name = f[12];
        final boolean blocked = "1".equals(f[13]);
        final boolean limited = "limited".equals(state);

        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(8);
        wrap.setLayoutParams(wlp);
        GradientDrawable cardBg = round(Theme.card, dp(14));
        if (limited) {
            cardBg.setStroke(dp(1), Theme.red);          // 限速：红框
        } else if (blocked) {
            cardBg.setStroke(dp(1), Theme.red);
        }
        wrap.setBackground(cardBg);
        wrap.setElevation(dp(1));

        // 左侧色条
        View bar = new View(act);
        int barColor = blocked ? Theme.red : (limited ? Theme.amber : Theme.green);
        bar.setBackground(round(barColor, dp(2)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(4),
                ViewGroup.LayoutParams.MATCH_PARENT);
        blp.setMargins(dp(0), dp(10), 0, dp(10));
        wrap.addView(bar, blp);

        LinearLayout item = new LinearLayout(act);
        item.setOrientation(LinearLayout.VERTICAL);

        LinearLayout line = new LinearLayout(act);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(12), dp(12), dp(14), dp(12));

        LinearLayout txt = new LinearLayout(act);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(act);
        String show = (name != null && name.length() > 0 && !name.equals(mac)) ? name : mac;
        t1.setText(show);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t1.setTextColor(limited ? Theme.red : Theme.text);
        txt.addView(t1);

        TextView t2 = new TextView(act);
        StringBuilder sb = new StringBuilder(ip);
        if (!"-".equals(ip)) sb.append(" · ").append(mac);
        if ("offline".equals(state)) sb.append(" · 离线");
        t2.setText(sb.toString());
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t2.setTextColor(limited ? Theme.red : Theme.sub);
        txt.addView(t2);

        // 第三行：速率 / 拉黑 / 走 VPN 都写在这儿
        final boolean inVpnRow = vpnDevs.contains(mac.toLowerCase(java.util.Locale.US));
        if (limited) {
            String d = mb(f[3]), u = mb(f[5]);
            StringBuilder sp = new StringBuilder();
            if (!"-".equals(d)) sp.append("↓ ").append(d);
            if (!"-".equals(u)) sp.append(sp.length() > 0 ? "   " : "").append("↑ ").append(u);
            if (sp.length() > 0) {
                TextView t3 = new TextView(act);
                t3.setText(sp.toString());
                t3.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                t3.setTextColor(Theme.red);
                t3.setPadding(0, dp(3), 0, 0);
                txt.addView(t3);
            }
        }

        line.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 右侧徽标：限速中 / 走 VPN / 已拉黑，同一级并排
        LinearLayout badges = new LinearLayout(act);
        badges.setOrientation(LinearLayout.HORIZONTAL);
        if (limited) badges.addView(badge("限速中", Theme.red, Theme.redBg));
        if (blocked) badges.addView(badge("已拉黑", Theme.red, Theme.redBg));
        if (inVpnRow) badges.addView(badge("走 VPN", Theme.primary, Theme.primaryBg));
        if (badges.getChildCount() > 0) line.addView(badges);
        item.addView(line);

        // 展开区
        final LinearLayout eb = new LinearLayout(act);
        eb.setOrientation(LinearLayout.VERTICAL);
        eb.setPadding(dp(16), 0, dp(16), dp(14));
        eb.setVisibility(View.GONE);

        eb.addView(sectionLabel("限速"));

        LinearLayout r1 = new LinearLayout(act);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        final EditText dl = input("下载 MB/s", f[3]);
        final EditText ul = input("上传 MB/s", f[5]);
        r1.addView(dl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(gap(dp(8)));
        r1.addView(ul, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        eb.addView(r1);

        LinearLayout r2 = new LinearLayout(act);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2p.topMargin = dp(8);
        r2.setLayoutParams(r2p);
        final EditText dly = input("延迟 ms", f[7]);
        final EditText jit = input("抖动 ms", f[8]);
        final EditText loss = input("丢包 %", f[9]);
        r2.addView(dly, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r2.addView(gap(dp(6)));
        r2.addView(jit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r2.addView(gap(dp(6)));
        r2.addView(loss, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        eb.addView(r2);

        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbp.topMargin = dp(8);
        View pb = presetBar(dl, ul, dly, jit, loss);
        pb.setLayoutParams(pbp);
        eb.addView(pb);

        LinearLayout r3 = new LinearLayout(act);
        r3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r3p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        r3p.topMargin = dp(10);
        r3.setLayoutParams(r3p);

        Button ok = solidBtn("确定", Theme.primary);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setDevice(mac, dl.getText().toString(), ul.getText().toString(),
                        dly.getText().toString(), jit.getText().toString(), loss.getText().toString());
            }
        });
        r3.addView(ok, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        r3.addView(gap(dp(8)));

        Button clr = btn("不限速", Theme.bg, Theme.sub);
        clr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { clearDevice(mac); }
        });
        r3.addView(clr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        eb.addView(r3);

        LinearLayout vpnRow2 = new LinearLayout(act);
        vpnRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams vp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        vp2.topMargin = dp(6);
        vpnRow2.setLayoutParams(vp2);
        Button bVpn = btn(inVpnRow ? "走 VPN ✓" : "走 VPN",
                inVpnRow ? Theme.primaryBg : Theme.btnSecondary,
                inVpnRow ? Theme.primary : Theme.btnSecondaryText);
        bVpn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleVpnDev(mac, !inVpnRow); }
        });
        vpnRow2.addView(bVpn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        eb.addView(vpnRow2);

        eb.addView(sectionLabel("操作"));

        LinearLayout r4 = new LinearLayout(act);
        r4.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r4p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        r4.setLayoutParams(r4p);

        Button bName = btn("备注", Theme.bg, Theme.text);
        bName.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { askName(mac, name); }
        });
        r4.addView(bName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        r4.addView(gap(dp(8)));

        Button bBlock = btn(blocked ? "解除拉黑" : "拉黑",
                blocked ? Theme.bg : Theme.redBg,
                blocked ? Theme.text : Theme.red);
        bBlock.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleBlock(mac, blocked); }
        });
        r4.addView(bBlock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        eb.addView(r4);

        LinearLayout r5 = new LinearLayout(act);
        r5.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r5p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        r5p.topMargin = dp(8);
        r5.setLayoutParams(r5p);

        Button bKick = btn("踢下线", Theme.amberBg, Theme.amber);
        bKick.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { kick(mac); }
        });
        r5.addView(bKick, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        r5.addView(gap(dp(8)));

        Button bDel = btn("删除设备", Theme.redBg, Theme.red);
        bDel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { forget(mac); }
        });
        r5.addView(bDel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        eb.addView(r5);

        item.addView(eb);
        wrap.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        line.setClickable(true);
        line.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                eb.setVisibility(eb.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            }
        });
        return wrap;
    }

    private TextView sectionLabel(String t) {
        TextView v = new TextView(act);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        v.setTextColor(Theme.sub);
        v.setTypeface(null, android.graphics.Typeface.BOLD);
        v.setPadding(0, dp(8), 0, dp(6));
        return v;
    }

    private View gap(int w) {
        View v = new View(act);
        v.setLayoutParams(new LinearLayout.LayoutParams(w, 1));
        return v;
    }

    // ---------------- 操作 ----------------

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
        android.widget.HorizontalScrollView sv = new android.widget.HorizontalScrollView(act);
        sv.setHorizontalScrollBarEnabled(false);

        final LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(2), 0, dp(2));

        for (int i = 0; i < PRESETS.length; i++) {
            final String[] p = PRESETS[i];
            final Button b = new Button(act);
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
                    Toast.makeText(act, "已填入「" + p[0] + "」，点确定生效",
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
            g.setColor(0x00FFFFFF);
            g.setStroke(dp(1), Theme.chipBorder);
        }
        return g;
    }

    private void setDevice(final String mac, String dl, String ul,
                           String dly, String jit, String loss) {
        String d = toMbit(dl), u = toMbit(ul);
        String args = "set " + mac + " " + d + " " + d + " " + u + " " + u
                + " " + nzInt(dly) + " " + nzInt(jit) + " " + nzInt(loss);
        runOp("dev.sh", args, "已应用");
    }

    private void clearDevice(final String mac) {
        runOp("dev.sh", "clear " + mac, "已取消限速");
    }

    private void toggleBlock(final String mac, final boolean blocked) {
        runOp("block.sh", (blocked ? "del " : "add ") + mac, blocked ? "已解除拉黑" : "已拉黑");
    }

    private void kick(final String mac) {
        runOp("block.sh", "kick " + mac, "已踢下线");
    }

    private void forget(final String mac) {
        new AlertDialog.Builder(act)
                .setTitle("删除这台设备？")
                .setMessage("会同时清掉限速规则、备注名和拉黑状态。")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        runOp("dev.sh", "forget " + mac, "已删除");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void askName(final String mac, String cur) {
        final EditText e = new EditText(act);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        if (cur != null && cur.length() > 0 && !cur.equals(mac)) e.setText(cur);
        e.setHint("比如 客厅电视");
        new AlertDialog.Builder(act)
                .setTitle("给这台设备起个名字")
                .setView(e)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String v = e.getText().toString().trim();
                        if (v.length() == 0) {
                            runOp("dev.sh", "name " + mac + " \"\"", "已清除名字");
                        } else {
                            runOp("dev.sh", "name " + mac + " \"" + v.replace("\"", "'") + "\"", "已备注");
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void askAllLimit() {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);

        final EditText dl = plain("下载 MB/s");
        final EditText ul = plain("上传 MB/s");
        box.addView(dl);
        box.addView(ul);

        new AlertDialog.Builder(act)
                .setTitle("全部设备套用限速")
                .setMessage("对当前列表里所有设备生效，已有规则会被覆盖。")
                .setView(box)
                .setPositiveButton("应用", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String a = toMbit(dl.getText().toString());
                        String b = toMbit(ul.getText().toString());
                        runOp("dev.sh", "all " + a + " " + a + " " + b + " " + b + " 0 0 0", "已套用");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void styleMode(boolean all) {
        if (btnVpnAll == null || btnVpnSome == null) return;
        // 未选中不能再用 Theme.card —— 和白色卡片同色就隐身了
        btnVpnAll.setTextColor(all ? Color.WHITE : Theme.btnSecondaryText);
        btnVpnAll.setBackground(all
                ? round(Theme.primary, dp(8))
                : roundEdged(Theme.btnSecondary, dp(8), true));
        btnVpnSome.setTextColor(all ? Theme.btnSecondaryText : Color.WHITE);
        btnVpnSome.setBackground(all
                ? roundEdged(Theme.btnSecondary, dp(8), true)
                : round(Theme.primary, dp(8)));
    }

    private void setVpnMode(final String mode) {
        busy = true;
        Toast.makeText(act, "切换中…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                Shell.script(act, "set_cfg.sh", "VPN_MODE=" + mode);
                Shell.script(act, "vpn_share.sh", "apply");
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        Toast.makeText(act,
                                "all".equals(mode) ? "已切到全部设备" : "已切到仅选中设备",
                                Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
            }
        }, "vpn-mode").start();
    }

    private void toggleVpnDev(final String mac, final boolean on) {
        busy = true;
        new Thread(new Runnable() {
            @Override public void run() {
                final String out = Shell.script(act, "vpn_share.sh",
                        (on ? "devon " : "devoff ") + mac).trim();
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        Toast.makeText(act, on ? "已加入 VPN 白名单" : "已移出 VPN 白名单",
                                Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
            }
        }, "vpn-dev").start();
    }

    private void toggleVpn(final boolean on) {
        busy = true;
        Toast.makeText(act, on ? "正在开启共享…" : "正在关闭…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final String out = Shell.script(act, "vpn_share.sh", on ? "on" : "off").trim();
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        Toast.makeText(act, lastLine(out), Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
            }
        }, "vpn-share").start();
    }

    /** 跑一条脚本命令，完事刷新。 */
    private void runOp(final String script, final String args, final String okMsg) {
        busy = true;
        Toast.makeText(act, "处理中…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final String out = Shell.script(act, script, args).trim();
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        String last = lastLine(out);
                        Toast.makeText(act, last.startsWith("OK") || last.length() == 0 ? okMsg : last,
                                Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
            }
        }, "hs-op").start();
    }

    /**
     * 乐观判定：点下去立刻改界面，真正的 start-softap / stop-softap 丢后台，
     * 然后用 status 轮询确认。cmd wifi 本身要 3~5 秒，不能让按钮干等着。
     */
    private void toggleHotspot(final boolean on) {
        busy = true;
        hotspotOn = on;
        if (swHot.isChecked() != on) swHot.setChecked(on);
        sub.setText(on ? "正在开启热点…" : "正在关闭热点…");
        sub.setTextColor(Theme.amber);

        new Thread(new Runnable() {
            @Override public void run() {
                java.io.File dir = Shell.home(act);
                // 加 ( ... & ) 让 su 立刻返回，不等 start-softap 结束
                String cmd = "export MODDIR=" + dir.getAbsolutePath()
                        + "; ( /system/bin/sh " + dir.getAbsolutePath()
                        + "/bin/hotspot.sh " + (on ? "on" : "off") + " >/dev/null 2>&1 & )";
                Shell.exec(cmd, 8);

                boolean ok = false;
                for (int i = 0; i < 14; i++) {
                    try { Thread.sleep(700); } catch (Throwable ignored) { break; }
                    String st = Shell.script(act, "hotspot.sh", "status").trim();
                    if (st.startsWith(on ? "on" : "off")) { ok = true; break; }
                }
                final boolean done = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        Toast.makeText(act,
                                done ? (on ? "热点已开启" : "热点已关闭")
                                     : (on ? "开启较慢，稍后再点刷新" : "关闭较慢，稍后再点刷新"),
                                Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
            }
        }, "hotspot-toggle").start();
    }

    // ---------------- 单位与工具 ----------------

    private EditText input(String hint, String val) {
        EditText e = plain(hint);
        if (val != null && val.length() > 0 && !"0".equals(val)) {
            String shown = mbitToMb(val);
            if (!"-".equals(shown)) e.setText(shown);
        }
        return e;
    }

    private EditText plain(String hint) {
        EditText e = new EditText(act);
        e.setHint(hint);
        e.setHintTextColor(Theme.grey);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        e.setTextColor(Theme.text);
        e.setBackground(round(Theme.inputBg, dp(8)));
        e.setPadding(dp(10), dp(9), dp(10), dp(9));
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        return e;
    }

    private String toMbit(String mb) {
        if (mb == null || mb.trim().length() == 0) return "0";
        try {
            double v = Double.parseDouble(mb.trim()) * 8;
            if (v <= 0) return "0";
            return trim(v) + "mbit";
        } catch (Throwable t) {
            return "0";
        }
    }

    private String mbitToMb(String mbit) {
        if (mbit == null || mbit.length() == 0) return "-";
        String num = mbit.replaceAll("[^0-9.]", "");
        if (num.length() == 0) return "-";
        try {
            double v = Double.parseDouble(num);
            boolean k = mbit.toLowerCase(Locale.US).contains("kbit");
            double mb = (k ? v / 1000.0 : v) / 8.0;
            if (mb <= 0) return "-";
            return trim(mb);
        } catch (Throwable t) {
            return "-";
        }
    }

    private String mb(String mbit) {
        String v = mbitToMb(mbit);
        return "-".equals(v) ? "-" : v + " MB/s";
    }

    private String trim(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.001) return String.valueOf((long) Math.rint(v));
        return String.format(Locale.US, "%.2f", v).replaceAll("0+$", "").replaceAll("[.]$", "");
    }

    private String nzInt(String s) {
        if (s == null) return "0";
        String t = s.trim();
        if (t.length() == 0) return "0";
        try {
            return String.valueOf((int) Double.parseDouble(t));
        } catch (Throwable e) {
            return "0";
        }
    }

    private String lastLine(String s) {
        if (s == null) return "";
        String[] ls = s.trim().split("\n");
        return ls.length == 0 ? s : ls[ls.length - 1];
    }

    private GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        return g;
    }

    private int dp(int v) {
        return (int) (v * act.getResources().getDisplayMetrics().density + 0.5f);
    }
}
