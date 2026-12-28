package com.eta.limiter;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * WiFi 计费页。列出已保存的网络，可单独标成「计费 / 不计费 / 自动」。
 * 不在信号范围内的默认折叠，点标题展开。
 */
public final class WifiPage {

    private final Activity act;
    private final Handler ui = new Handler();
    private final LinearLayout root;
    private final LinearLayout inRangeBox, outRangeBox;
    private final TextView summary, outTitle;
    private final Button outToggle;


    private boolean busy;
    private boolean outShown;

    public WifiPage(Activity a) {
        this.act = a;

        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.bg);

        ScrollView sv = new ScrollView(a);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(40));

        // 顶部卡片
        LinearLayout head = card();
        TextView title = new TextView(a);
        title.setText("WiFi 计费");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTextColor(Theme.text);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        head.addView(title);

        TextView hint = new TextView(a);
        hint.setText("需要 root 权限。已保存且有信号的 WiFi，用「开启」「关闭」改计费形态。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(Theme.sub);
        hint.setLineSpacing(dp(2), 1f);
        hint.setPadding(0, dp(8), 0, 0);
        head.addView(hint);

        summary = new TextView(a);
        summary.setText("读取中…");
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        summary.setTextColor(Theme.sub);
        summary.setPadding(0, dp(10), 0, 0);
        head.addView(summary);

        Button rf = new Button(a);
        rf.setText("重新扫描");
        rf.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        rf.setTextColor(Theme.primary);
        rf.setBackground(round(Theme.primaryBg, dp(10)));
        rf.setStateListAnimator(null);
        LinearLayout.LayoutParams rfp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        rfp.topMargin = dp(12);
        rf.setLayoutParams(rfp);
        rf.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refresh(); }
        });
        head.addView(rf);

        page.addView(head);

        // 在范围内
        page.addView(groupTitle("当前可连接"));
        inRangeBox = new LinearLayout(a);
        inRangeBox.setOrientation(LinearLayout.VERTICAL);
        inRangeBox.setPadding(dp(12), 0, dp(12), 0);
        page.addView(inRangeBox);

        // 不在范围内（折叠）
        LinearLayout outHeader = new LinearLayout(a);
        outHeader.setOrientation(LinearLayout.HORIZONTAL);
        outHeader.setGravity(Gravity.CENTER_VERTICAL);
        outHeader.setPadding(dp(24), dp(16), dp(16), dp(4));

        outTitle = new TextView(a);
        outTitle.setText("不在信号范围");
        outTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        outTitle.setTextColor(Theme.sub);
        outTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        outHeader.addView(outTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        outToggle = new Button(a);
        outToggle.setText("展开");
        outToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        outToggle.setTextColor(Theme.sub);
        outToggle.setBackground(round(Theme.bg, dp(10)));
        outToggle.setStateListAnimator(null);
        outToggle.setPadding(dp(12), dp(4), dp(12), dp(4));
        outToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                outShown = !outShown;
                outRangeBox.setVisibility(outShown ? View.VISIBLE : View.GONE);
                outToggle.setText(outShown ? "收起" : "展开");
            }
        });
        outHeader.addView(outToggle);
        page.addView(outHeader);

        outRangeBox = new LinearLayout(a);
        outRangeBox.setOrientation(LinearLayout.VERTICAL);
        outRangeBox.setPadding(dp(12), 0, dp(12), 0);
        outRangeBox.setVisibility(View.GONE);
        page.addView(outRangeBox);

        sv.addView(page);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public View getView() { return root; }

    // ---------------- 数据 ----------------

    public void refresh() {
        if (busy) return;
        busy = true;
        summary.setText("读取中…");
        new Thread(new Runnable() {
            @Override public void run() {
                final String out = Shell.script(act, "wifi_list.sh", "").trim();
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (out.startsWith("ERR")) {
                            summary.setText("没有 root 权限，无法读取。请到 KernelSU 管理器里给本应用授权。");
                            summary.setTextColor(Theme.red);
                            inRangeBox.removeAllViews();
                            outRangeBox.removeAllViews();
                            return;
                        }
                        render(out);
                    }
                });
            }
        }, "wifi-refresh").start();
    }

    private void render(String out) {
        inRangeBox.removeAllViews();
        outRangeBox.removeAllViews();

        List<String[]> in = new ArrayList<String[]>();
        List<String[]> off = new ArrayList<String[]>();
        for (String l : out.split("\n")) {
            l = l.trim();
            if (l.length() == 0) continue;
            String[] f = l.split("\\|", -1);
            if (f.length < 4) continue;
            if (f[0].trim().length() == 0) continue;
            if ("1".equals(f[3])) in.add(f); else off.add(f);
        }

        for (String[] f : in) inRangeBox.addView(row(f[0], f[1], f[2], true));
        for (String[] f : off) outRangeBox.addView(row(f[0], f[1], f[2], false));

        if (in.isEmpty()) {
            TextView t = new TextView(act);
            t.setText("没有已保存且有信号的 WiFi（先连一次让系统记住）");
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            t.setTextColor(Theme.sub);
            t.setPadding(dp(12), dp(8), 0, dp(8));
            inRangeBox.addView(t);
        }
        if (off.isEmpty()) {
            outTitle.setVisibility(View.GONE);
            outToggle.setVisibility(View.GONE);
        } else {
            outTitle.setVisibility(View.VISIBLE);
            outToggle.setVisibility(View.VISIBLE);
            outTitle.setText("不在信号范围 · " + off.size() + " 个");
        }

        summary.setText("共 " + (in.size() + off.size()) + " 个已保存网络 · 当前可连接 " + in.size() + " 个");
    }

    /** 和模块一致：左边 SSID + 「信号 -53 · 按流量计费」，右边 [开启][关闭] */
    private View row(final String ssid, String sig, final String met, boolean range) {
        LinearLayout item = new LinearLayout(act);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setBackground(round(Theme.card, dp(14)));
        item.setElevation(dp(1));
        item.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        item.setLayoutParams(lp);

        boolean on = "true".equals(met);
        boolean offFlag = "false".equals(met);
        String label = on ? "按流量计费" : (offFlag ? "不按流量计费" : "自动检测");

        LinearLayout txt = new LinearLayout(act);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(act);
        name.setText(ssid);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        name.setTextColor(range ? Theme.text : Theme.grey);
        txt.addView(name);
        TextView sgn = new TextView(act);
        sgn.setText(range ? ("信号 " + shortSig(sig) + " · " + label) : ("不在信号范围 · " + label));
        sgn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        sgn.setTextColor(range ? Theme.sub : Theme.grey);
        txt.addView(sgn);
        item.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button bOn = small("开启", on);
        bOn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { set(ssid, "1"); }
        });
        item.addView(bOn);

        View g = new View(act);
        g.setLayoutParams(new LinearLayout.LayoutParams(dp(6), 1));
        item.addView(g);

        Button bOff = small("关闭", offFlag);
        bOff.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { set(ssid, "0"); }
        });
        item.addView(bOff);
        return item;
    }

    /** -53(0:-59/1:-54) -> -53 */
    private String shortSig(String sig) {
        if (sig == null || sig.length() == 0) return "";
        int i = sig.indexOf('(');
        return i > 0 ? sig.substring(0, i) : sig;
    }

    private Button small(String t, boolean active) {
        Button b = new Button(act);
        b.setText(t);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setStateListAnimator(null);
        b.setTextColor(active ? Color.WHITE : Theme.sub);
        b.setBackground(round(active ? Theme.primary : Theme.bg, dp(9)));
        b.setPadding(dp(10), dp(5), dp(10), dp(5));
        return b;
    }

    private void set(final String ssid, final String v) {
        busy = true;
        new Thread(new Runnable() {
            @Override public void run() {
                Shell.script(act, "wifi_metered.sh", "set \"" + ssid.replace("\"", "'") + "\" " + v);
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        Toast.makeText(act, "1".equals(v) ? "已标成计费" : "已标成不计费",
                                Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
            }
        }, "wifi-set").start();
    }

    private void setAuto(final String ssid) {
        busy = true;
        new Thread(new Runnable() {
            @Override public void run() {
                Shell.exec("cmd netpolicy set metered-network \""
                        + ssid.replace("\"", "'") + "\" undefined", 15);
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        Toast.makeText(act, "已改回自动检测", Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
            }
        }, "wifi-auto").start();
    }

    // ---------------- 样式 ----------------

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(Theme.card, dp(16)));
        c.setElevation(dp(1));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(12), dp(10), dp(12), 0);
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
