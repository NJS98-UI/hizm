package com.seagull.licadmin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 海鸥授权管理端（批次 E3）。
 *
 * 界面全代码搭建（工程里没有 res/，也就不需要 R 类）：一个 Activity 两种身份 ——
 * 没存密码时是登录页，存了就是工作台。所有网络动作都在单线程池里跑，UI 线程只渲染。
 *
 * 能用它做的事（对应 LICENSE-PLAN §5 的 13 个 admin 动作里的 11 个）：
 *   看统计 / 设备列表（搜索、按状态过滤）/ 看谁离线 / 发年卡与永久码 /
 *   撤销与恢复 / 解绑 / 拉黑与解除 / 备注 / 导出 CSV。
 */
public final class AdminActivity extends Activity {

    private static final int MODE_DEVICES = 0;
    private static final int MODE_CODES = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<String> items = new ArrayList<>();

    private ArrayAdapter<String> adapter;
    private TextView statusBar;
    private ListView list;
    private JSONArray rows = new JSONArray();
    /** 与列表第 i 行**一一对应**的记录：rows 里有非对象元素时会被跳过，
     *  直接用 rows.get(i) 就会打开另一台设备。显示用 shown，别用 rows。 */
    private JSONArray shown = new JSONArray();

    private int mode = MODE_DEVICES;
    private String query = "";
    private String filter = "";
    private boolean busy;

    private interface Step { String run() throws Exception; }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Api.pw(this).isEmpty()) showLogin(); else showMain();
    }

    /* ========================= 登录 ========================= */

    private void showLogin() {
        LinearLayout v = column();
        v.setPadding(dp(20), dp(24), dp(20), dp(20));

        v.addView(title("海鸥授权管理"));
        v.addView(note("给作者自己用的后台。只保存服务器地址和管理员密码，"
                + "不含任何 Cloudflare 令牌。"));
        v.addView(gap(12));

        final EditText etServer = input("服务器地址", Api.server(this), false);
        v.addView(etServer);
        v.addView(gap(10));

        final EditText etPw = input("管理员密码", "", true);
        v.addView(etPw);
        v.addView(gap(16));

        Button go = button("登录", new View.OnClickListener() {
            @Override public void onClick(View x) { login(etServer, etPw); }
        });
        v.addView(go);
        v.addView(gap(10));
        v.addView(note("密码错同一 IP 连错 5 次会锁 15 分钟。忘记密码只能由持有 "
                + "ADMIN_TOKEN 的人在电脑上重建（admin/setpw）。"));
        setContentView(v);
    }

    private void login(EditText etServer, EditText etPw) {
        String pw = etPw.getText().toString().trim();
        if (pw.length() < 4) { toast("先输管理员密码"); return; }
        Api.setServer(this, etServer.getText().toString());
        Api.setPw(this, pw);
        if (busy) return;
        busy = true;
        io.execute(new Runnable() {
            @Override public void run() {
                String err = null;
                try {
                    Api.admin(AdminActivity.this, "stats", null);
                } catch (Exception e) {
                    err = errMsg(e);
                }
                final String e2 = err;
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (e2 == null) {
                            toast("已登录");
                            showMain();
                        } else {
                            Api.logout(AdminActivity.this);
                            toast(e2);
                        }
                    }
                });
            }
        });
    }

    /* ========================= 工作台 ========================= */

    private void showMain() {
        LinearLayout v = column();

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(6), dp(6));
        TextView t = title("授权管理");
        bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(button("刷新", new View.OnClickListener() {
            @Override public void onClick(View x) { load(); }
        }));
        bar.addView(button("发码", new View.OnClickListener() {
            @Override public void onClick(View x) { issueDialog(); }
        }));
        bar.addView(button("⋯", new View.OnClickListener() {
            @Override public void onClick(View x) { moreDialog(); }
        }));
        v.addView(bar);

        statusBar = note("加载中…");
        statusBar.setPadding(dp(14), 0, dp(14), dp(8));
        v.addView(statusBar);

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(dp(10), 0, dp(10), 0);

        Button bDev = button("设备", new View.OnClickListener() {
            @Override public void onClick(View x) { if (mode != MODE_DEVICES) { mode = MODE_DEVICES; load(); } }
        });
        Button bCode = button("激活码", new View.OnClickListener() {
            @Override public void onClick(View x) { if (mode != MODE_CODES) { mode = MODE_CODES; load(); } }
        });
        tools.addView(bDev);
        tools.addView(bCode);

        final Spinner sp = new Spinner(this);
        ArrayAdapter<String> sa = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"全部", "活跃", "过期", "撤销", "停用"});
        sp.setAdapter(sa);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View w, int pos, long id) {
                String f = pos == 1 ? "active" : pos == 2 ? "expired"
                        : pos == 3 ? "revoked" : pos == 4 ? "paused" : "";
                if (!f.equals(filter)) { filter = f; load(); }
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tools.addView(sp, slp);
        v.addView(tools);

        TextView hint = note("点设备看详情 · 长按直接授权 / 停用 / 恢复");
        hint.setPadding(dp(14), dp(6), dp(14), 0);
        v.addView(hint);

        final EditText search = input("搜指纹 / 激活码 / 备注", "", false);
        search.setSingleLine(true);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView tv, int action, android.view.KeyEvent e) {
                if (action == EditorInfo.IME_ACTION_SEARCH) {
                    query = tv.getText().toString().trim();
                    load();
                    return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp2.setMargins(dp(12), dp(8), dp(12), dp(8));
        v.addView(search, slp2);

        list = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            @Override public View getView(int pos, View reuse, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, reuse, parent);
                t.setTextSize(14f);
                t.setTextColor(Color.parseColor("#1A1A1A"));
                t.setPadding(dp(14), dp(10), dp(14), dp(10));
                return t;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View w, int pos, long id) {
                // 占位行「（空）没有匹配的记录」不是设备，点它什么都不该发生
                if (items.isEmpty() || shown.length() == 0) return;
                JSONObject o = shown.optJSONObject(pos);
                if (o == null) return;
                if (mode == MODE_DEVICES) deviceDialog(o); else codeDialog(o);
            }
        });
        // 长按 = 快捷操作（直接授权 / 停用恢复），点按才是看详情。
        // 两者要不一样，否则作者长按了也以为自己只是打开了详情。
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> p, View w, int pos, long id) {
                if (items.isEmpty() || shown.length() == 0) return false;
                JSONObject o = shown.optJSONObject(pos);
                if (o == null) return false;
                if (mode == MODE_DEVICES) quickDialog(o); else codeDialog(o);
                return true;
            }
        });
        v.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(v);
        load();
    }

    /* ========================= 拉列表 ========================= */

    private void load() {
        if (busy) return;
        busy = true;
        if (statusBar != null) statusBar.setText("加载中…");
        io.execute(new Runnable() {
            @Override public void run() {
                String err = null;
                String stats = "";
                JSONArray data = new JSONArray();
                JSONArray kept = new JSONArray();
                final List<String> lines = new ArrayList<>();
                try {
                    JSONObject st = Api.admin(AdminActivity.this, "stats", null);
                    stats = Fmt.stats(st.optInt("devices"), st.optInt("active"),
                            st.optInt("trials"), st.optInt("expired"), st.optInt("revoked"));
                    JSONObject body = new JSONObject();
                    if (!query.isEmpty()) body.put("q", query);
                    if (!filter.isEmpty()) body.put("status", filter);
                    body.put("limit", 200);
                    data = Api.adminList(AdminActivity.this,
                            mode == MODE_DEVICES ? "list.devices" : "list.codes", body);
                    long now = System.currentTimeMillis() / 1000L;
                    for (int i = 0; i < data.length(); i++) {
                        JSONObject o = data.optJSONObject(i);
                        if (o == null) continue;
                        kept.put(o);
                        if (mode == MODE_DEVICES) {
                            lines.add(Fmt.deviceRow(o.optString("fp"), o.optString("kind"),
                                    o.optString("status"), o.optLong("expiresAt"),
                                    o.optLong("lastSeen"), o.optString("hw"),
                                    o.optString("code"), o.optString("notes"), now));
                        } else {
                            lines.add(Fmt.codeRow(o.optString("code"), o.optString("kind"),
                                    o.optString("status"), o.optString("boundFp"),
                                    o.optInt("rebindsUsed"), o.optString("note")));
                        }
                    }
                } catch (Exception e) {
                    err = errMsg(e);
                }
                final String fStats = stats, fErr = err;
                final JSONArray fData = data, fKept = kept;
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (fErr != null) {
                            if (statusBar != null) statusBar.setText("连不上：" + fErr);
                            return;
                        }
                        if (statusBar != null) statusBar.setText(fStats);
                        rows = fData;
                        shown = fKept;
                        items.clear();
                        items.addAll(lines);
                        if (items.isEmpty()) items.add("（空）没有匹配的记录");
                        adapter.notifyDataSetChanged();
                    }
                });
            }
        });
    }

    /* ========================= 设备 ========================= */

    /**
     * 可滚动的操作弹窗：详情 + 一排按钮，全在一个滚动容器里。
     *
     * 不用 AlertDialog 的 {@code setMessage() + setItems()}：那两个走布局里两个独立区块
     * （messagePanel / listPanel），外层不会一起滚。车机屏小、一台设备的动作有八九条，
     * 详情一长，下面的按钮就被顶出可视区 —— 点不到就等于「点进设备却管理不了」。
     */
    private void actionDialog(String title, String detail, String[] labels, final Pick pick) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = box();
        int pad = dp(18);
        body.setPadding(pad, dp(4), pad, 0);

        TextView info = new TextView(this);
        info.setText(detail);
        info.setTextSize(13f);
        info.setTextColor(Color.parseColor("#333333"));
        info.setLineSpacing(0f, 1.25f);
        body.addView(info);

        final AlertDialog[] host = new AlertDialog[1];
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            Button b = button(labels[i], new View.OnClickListener() {
                @Override public void onClick(View x) {
                    if (host[0] != null) host[0].dismiss();
                    pick.on(idx);
                }
            });
            b.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            body.addView(b);
        }
        scroll.addView(body);

        host[0] = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(scroll)
                .setNegativeButton("关闭", null)
                .create();
        host[0].show();
    }

    /** {@link #actionDialog} 的按钮回执（第几个动作）。 */
    private interface Pick { void on(int which); }

    /** 长按快捷操作：只放作者最常用的三件事，不重复详情页那一长串。 */
    private void quickDialog(final JSONObject d) {
        final String fp = d.optString("fp");
        if (fp.isEmpty()) return;
        final boolean paused = "paused".equals(d.optString("status"));
        long now = System.currentTimeMillis() / 1000L;
        String head = "指纹  " + fp + "\n"
                + Fmt.kind(d.optString("kind")) + " · " + Fmt.status(d.optString("status"))
                + " · " + Fmt.left(d.optLong("expiresAt"), now);
        final String[] labels = {
                "直接授权…",
                paused ? "恢复这台（解除停用）" : "停用这台（可恢复）",
                "查看详情与全部操作"
        };
        actionDialog("快捷操作", head, labels, new Pick() {
            @Override public void on(int i) {
                if (i == 0) grantDialog(fp);
                else if (i == 1) fpAct(paused ? "resume" : "pause", fp, paused ? "已恢复" : "已停用");
                else deviceDialog(d);
            }
        });
    }

    private void deviceDialog(JSONObject d) {
        final String fp = d.optString("fp");
        final String code = d.optString("code", "");
        long now = System.currentTimeMillis() / 1000L;
        StringBuilder sb = new StringBuilder();
        sb.append("指纹  ").append(fp).append('\n')
          .append("类型  ").append(Fmt.kind(d.optString("kind"))).append('\n')
          .append("状态  ").append(Fmt.status(d.optString("status"))).append('\n')
          .append("到期  ").append(Fmt.left(d.optLong("expiresAt"), now)).append('\n')
          .append("在线  ").append(Fmt.ago(d.optLong("lastSeen"), now))
          .append("（").append(Fmt.offline(d.optLong("lastSeen"), now)).append("）").append('\n')
          .append("绑定码  ").append(code.isEmpty() ? "—" : Fmt.code(code)).append('\n')
          .append("硬件  ").append(empty(d.optString("hw"))).append('\n')
          .append("备注  ").append(empty(d.optString("notes")));

        final boolean paused = "paused".equals(d.optString("status"));

        final java.util.List<String> menu = new java.util.ArrayList<>();
        menu.add("直接授权…");
        menu.add(paused ? "恢复这台（解除停用）" : "停用这台（可恢复）");
        menu.add("复制指纹");
        if (!code.isEmpty()) {
            menu.add("撤销这个码");
            menu.add("解绑（释放该码，这台立刻失效）");
        }
        menu.add("加入黑名单");
        menu.add("解除黑名单");
        menu.add("编辑备注");
        menu.add("查看最近事件");
        menu.add("刷新这台");
        final String[] actions = menu.toArray(new String[0]);
        final JSONObject row = d;

        actionDialog("设备管理 · " + Fmt.kind(d.optString("kind")),
                sb.toString(), actions, new Pick() {
                    @Override public void on(int i) {
                        String a = actions[i];
                        if ("直接授权…".equals(a)) grantDialog(fp);
                        else if ("停用这台（可恢复）".equals(a)) fpAct("pause", fp, "已停用");
                        else if ("恢复这台（解除停用）".equals(a)) fpAct("resume", fp, "已恢复");
                        else if ("复制指纹".equals(a)) copy("设备指纹", fp);
                        else if ("撤销这个码".equals(a)) act("revoke", code, "已撤销该码");
                        else if ("解绑（释放该码，这台立刻失效）".equals(a)) act("unbind", code, "已解绑");
                        else if ("加入黑名单".equals(a)) fpAct("blacklist", fp, "已拉黑");
                        else if ("解除黑名单".equals(a)) fpAct("unblacklist", fp, "已解除");
                        else if ("编辑备注".equals(a)) noteDialog(fp);
                        else if ("查看最近事件".equals(a)) eventsDialog(fp);
                        else deviceDialog(row);
                    }
                });
    }

    /**
     * 直接授权：作者选一个档位，服务端就把这台机器点亮。
     *
     * 设备每 10 分钟的「心跳」会把它拉下来，所以最长 10 分钟生效；
     * 之后还可以用「停用 / 撤销」随时收回。
     */
    private void grantDialog(final String fp) {
        final String[] kinds = {"week", "month", "year", "perm"};
        String[] labels = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++) labels[i] = Fmt.grantLabel(kinds[i]);

        new AlertDialog.Builder(this)
                .setTitle("直接授权（" + fp + "）")
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface dl, int i) {
                        final String kind = kinds[i];
                        exec("授权中…", new Step() {
                            @Override public String run() throws Exception {
                                JSONObject body = new JSONObject();
                                body.put("fp", fp);
                                body.put("kind", kind);
                                Api.admin(AdminActivity.this, "grant", body);
                                return "已授权 " + Fmt.grantLabel(kind) + "（最长 10 分钟内部署到设备）";
                            }
                        });
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void noteDialog(final String fp) {
        final EditText et = input("备注（比如：闲鱼 2026-10-01 / 微信昵称）", "", false);
        LinearLayout form = box();
        form.setPadding(dp(20), dp(8), dp(20), 0);
        form.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("编辑备注")
                .setView(form)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface dl, int which) {
                        final String text = et.getText().toString().trim();
                        exec("保存中…", new Step() {
                            @Override public String run() throws Exception {
                                JSONObject body = new JSONObject();
                                body.put("fp", fp);
                                body.put("notes", text);
                                Api.admin(AdminActivity.this, "note", body);
                                return "备注已保存";
                            }
                        });
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void eventsDialog(final String fp) {
        exec("读事件…", new Step() {
            @Override public String run() throws Exception {
                JSONObject body = new JSONObject();
                body.put("fp", fp);
                final JSONObject d = Api.admin(AdminActivity.this, "get.device", body);
                final JSONArray ev = d.optJSONArray("events");
                final StringBuilder sb = new StringBuilder();
                if (ev != null) {
                    for (int i = 0; i < ev.length(); i++) {
                        JSONObject e = ev.optJSONObject(i);
                        if (e == null) continue;
                        sb.append(Fmt.ago(e.optLong("ts"), System.currentTimeMillis() / 1000L))
                          .append("  ").append(e.optString("endpoint"))
                          .append("  ").append(e.optString("result"));
                        String det = e.optString("details");
                        if (!det.isEmpty()) sb.append("  ").append(det);
                        sb.append('\n');
                    }
                }
                if (sb.length() == 0) sb.append("（没有事件记录）");
                ui.post(new Runnable() {
                    @Override public void run() {
                        new AlertDialog.Builder(AdminActivity.this)
                                .setTitle("最近事件")
                                .setMessage(sb.toString())
                                .setPositiveButton("关闭", null)
                                .show();
                    }
                });
                return null;
            }
        });
    }

    /* ========================= 激活码 ========================= */

    private void codeDialog(JSONObject c) {
        final String code = c.optString("code");
        long now = System.currentTimeMillis() / 1000L;
        StringBuilder sb = new StringBuilder();
        sb.append("码  ").append(Fmt.code(code)).append('\n')
          .append("类型  ").append(Fmt.kind(c.optString("kind"))).append('\n')
          .append("状态  ").append(Fmt.status(c.optString("status"))).append('\n')
          .append("绑定  ").append(empty(c.optString("boundFp"))).append('\n')
          .append("换绑  ").append(c.optInt("rebindsUsed")).append(" / 2 次\n")
          .append("到期  ").append(Fmt.left(c.optLong("expiresAt"), now)).append('\n')
          .append("备注  ").append(empty(c.optString("note")));

        final String[] actions = {"复制激活码", "撤销", "恢复", "解绑"};
        actionDialog("激活码管理", sb.toString(), actions, new Pick() {
            @Override public void on(int i) {
                if (i == 0) copy("激活码", Fmt.code(code));
                else if (i == 1) act("revoke", code, "已撤销");
                else if (i == 2) act("unrevoke", code, "已恢复");
                else if (i == 3) act("unbind", code, "已解绑");
            }
        });
    }

    private void issueDialog() {
        LinearLayout form = box();
        form.setPadding(dp(20), dp(8), dp(20), 0);

        final RadioGroup rg = new RadioGroup(this);
        RadioButton rYear = new RadioButton(this);
        rYear.setText("年卡（365 天，从激活时刻起算）");
        rYear.setId(1);
        RadioButton rPerm = new RadioButton(this);
        rPerm.setText("永久（expiresAt = 0）");
        rPerm.setId(2);
        rg.addView(rYear);
        rg.addView(rPerm);
        rg.check(1);
        form.addView(rg);

        final EditText etDays = input("天数（年卡用，默认 365）", "365", false);
        etDays.setInputType(InputType.TYPE_CLASS_NUMBER);
        form.addView(etDays);

        final EditText etNote = input("备注（发给谁 / 哪台车）", "", false);
        form.addView(etNote);

        new AlertDialog.Builder(this)
                .setTitle("发一条激活码")
                .setView(form)
                .setPositiveButton("生成", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface dl, int which) {
                        boolean perm = rg.getCheckedRadioButtonId() == 2;
                        int days = 365;
                        try { days = Integer.parseInt(etDays.getText().toString().trim()); } catch (Exception ignored) { }
                        if (days <= 0 || days > 3650) days = 365;
                        final String kind = perm ? "perm" : "year";
                        final int fDays = days;
                        final String note = etNote.getText().toString().trim();
                        exec("发码中…", new Step() {
                            @Override public String run() throws Exception {
                                JSONObject body = new JSONObject();
                                body.put("kind", kind);
                                body.put("days", fDays);
                                if (!note.isEmpty()) body.put("note", note);
                                JSONObject d = Api.admin(AdminActivity.this, "issue", body);
                                final String code = Fmt.code(d.optString("code"));
                                ui.post(new Runnable() {
                                    @Override public void run() {
                                        new AlertDialog.Builder(AdminActivity.this)
                                                .setTitle("新激活码")
                                                .setMessage(code + "\n\n"
                                                        + (kind.equals("perm") ? "永久" : ("年卡 " + fDays + " 天"))
                                                        + "\n在桌面「设置 → 授权 → 输入激活码」里填，连字符可省。")
                                                .setPositiveButton("复制", new android.content.DialogInterface.OnClickListener() {
                                                    @Override public void onClick(android.content.DialogInterface d2, int w) {
                                                        copy("激活码", code);
                                                    }
                                                })
                                                .setNegativeButton("关闭", null)
                                                .show();
                                    }
                                });
                                return "已生成并复制到剪贴板";
                            }
                        });
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /* ========================= 更多 ========================= */

    private void moreDialog() {
        final String[] actions = {"导出 CSV", "复制服务器地址", "更换服务器 / 重新登录"};
        new AlertDialog.Builder(this)
                .setItems(actions, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface dl, int i) {
                        if (i == 0) exportCsv();
                        else if (i == 1) copy("服务器地址", Api.server(AdminActivity.this));
                        else {
                            Api.logout(AdminActivity.this);
                            showLogin();
                        }
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void exportCsv() {
        exec("导出中…", new Step() {
            @Override public String run() throws Exception {
                final String csv = Api.exportCsv(AdminActivity.this);
                final File dir = getExternalFilesDir(null);
                final File f = new File(dir == null ? getFilesDir() : dir,
                        "seagull-license-" + System.currentTimeMillis() / 1000L + ".csv");
                FileOutputStream out = new FileOutputStream(f);
                out.write(csv.getBytes("UTF-8"));
                out.close();
                ui.post(new Runnable() {
                    @Override public void run() {
                        copy("授权台账 CSV", csv);
                        new AlertDialog.Builder(AdminActivity.this)
                                .setTitle("已导出")
                                .setMessage("共 " + csv.length() + " 字节，full CSV 已复制到剪贴板。\n文件：" + f.getAbsolutePath())
                                .setPositiveButton("知道了", null)
                                .show();
                    }
                });
                return "导出完成";
            }
        });
    }

    /* ========================= 动作 ========================= */

    private void act(final String action, final String code, final String okMsg) {
        exec("处理中…", new Step() {
            @Override public String run() throws Exception {
                JSONObject body = new JSONObject();
                body.put("code", code);
                Api.admin(AdminActivity.this, action, body);
                return okMsg;
            }
        });
    }

    private void fpAct(final String action, final String fp, final String okMsg) {
        exec("处理中…", new Step() {
            @Override public String run() throws Exception {
                JSONObject body = new JSONObject();
                body.put("fp", fp);
                Api.admin(AdminActivity.this, action, body);
                return okMsg;
            }
        });
    }

    /** 后台执行 + 完成后 toast + 重新拉列表。 */
    private void exec(String busyText, final Step step) {
        if (busy) return;
        busy = true;
        if (statusBar != null) statusBar.setText(busyText);
        io.execute(new Runnable() {
            @Override public void run() {
                String msg;
                boolean ok = true;
                try {
                    msg = step.run();
                } catch (Exception e) {
                    ok = false;
                    msg = errMsg(e);
                }
                final String m = msg;
                final boolean o = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (m != null) toast(m);
                        if (o && list != null) load();
                        else if (statusBar != null) statusBar.setText(m == null ? "" : m);
                    }
                });
            }
        });
    }

    private static String errMsg(Exception e) {
        if (e instanceof Api.Fail) {
            String m = e.getMessage();
            return m == null || m.isEmpty() ? ((Api.Fail) e).code : m;
        }
        String m = e.getMessage();
        return "网络失败：" + (m == null ? e.getClass().getSimpleName() : m);
    }

    /* ========================= 小工具 ========================= */

    private void copy(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
        toast("已复制：" + label);
    }

    private void toast(String s) {
        if (s != null && !s.isEmpty()) Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private static String empty(String s) {
        return s == null || s.isEmpty() ? "—" : s;
    }

    private int dp(int v) {
        return (int) (getResources().getDisplayMetrics().density * v + 0.5f);
    }

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setBackgroundColor(Color.parseColor("#F4F5F7"));
        v.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return v;
    }

    /** 对话框里的表单容器：透明底、自适应高度（别用 column()，那是整屏的）。 */
    private LinearLayout box() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    private TextView title(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(20f);
        t.setTextColor(Color.parseColor("#111111"));
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private TextView note(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12f);
        t.setTextColor(Color.parseColor("#666666"));
        t.setLineSpacing(0f, 1.15f);
        return t;
    }

    private EditText input(String hint, String value, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextSize(14f);
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(12), dp(2), dp(12), dp(2));
        e.setLayoutParams(lp);
        return e;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13f);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), 0, dp(2), 0);
        b.setLayoutParams(lp);
        b.setMinimumWidth(dp(56));
        b.setMinimumHeight(dp(40));
        return b;
    }

    private View gap(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h)));
        return v;
    }
}
