package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.canopus.CanopusClient;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.install.ResourceInstaller;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.theme.ThemeManager;

/**
 * 安装快应用 / 表盘页：SAF 多选本地资源 → 组成队列 → 复用已认证会话逐个推送。
 *
 * <p>支持一次多选或分多次追加；队列内可移除、上移/下移调整顺序；串行安装，
 * 上一个任务完成（收到设备确认）后立即执行下一个（可随时停止并中断分片）。
 * 安装协议来自 AstroBox 开源实现（AGPL-3.0 附加署名条款），字段号经多轮真机校准；
 * 是否真正装上取决于设备固件，页面保留完整诊断日志便于排查。
 */
public class InstallActivity extends BaseActivity {

    private static final int REQ_PICK = 3001;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;

    private TextView connState;
    /** 当前选中的安装目标设备 MAC（点击状态卡片切换）。 */
    private String selectedTargetMac = "";
    /** 在线设备 MAC / 名称列表，与设备选择弹窗选项一一对应。 */
    private final List<String> targetMacs = new ArrayList<>();
    private final List<String> targetLabels = new ArrayList<>();
    private Button pickBtn, startBtn, clearBtn, stopBtn, queueClearBtn;
    private View progressArea;
    private ProgressBar progress;
    private TextView progressText, progressCurrent;
    private TextView logView;
    private ScrollView logScroll;
    private LinearLayout queueContainer;
    private TextView queueEmpty, queueCount;

    /** 队列项：内容在选择时读入内存，避免安装阶段 SAF URI 失效。 */
    private static final class QueueItem {
        static final int TYPE_AUTO = 0;      // 普通快应用/表盘（走 ResourceInstaller）
        static final int TYPE_CANOPUS = 1;   // Canopus 模块包（tar + manifest.json）
        static final int TYPE_CORONA = 2;    // Corona 资源包（zip + corona.json）

        final Uri uri;
        final String name;
        final byte[] data;
        final int type;
        QueueItem(Uri uri, String name, byte[] data) {
            this(uri, name, data, detectType(data));
        }
        QueueItem(Uri uri, String name, byte[] data, int type) {
            this.uri = uri;
            this.name = name;
            this.data = data;
            this.type = type;
        }
        /** 按内容探测包类型。 */
        private static int detectType(byte[] d) {
            if (d == null) return TYPE_AUTO;
            // Canopus 模块包：tar ustar 魔数
            if (d.length >= 262 && "ustar".equals(new String(d, 257, 5,
                    java.nio.charset.StandardCharsets.US_ASCII))) {
                return TYPE_CANOPUS;
            }
            // Corona 资源包：zip 且含 corona.json（用解析器探测）
            if (cn.b4qaq.simplefetchdroid.canopus.CoronaPackage.inspect(d) != null) {
                return TYPE_CORONA;
            }
            return TYPE_AUTO;
        }
        String typeLabel() {
            switch (type) {
                case TYPE_CANOPUS: return "Canopus模块";
                case TYPE_CORONA: return "Corona资源包";
                default: return "快应用/表盘";
            }
        }
    }

    private final List<QueueItem> queue = new ArrayList<>();
    private volatile boolean installing = false;
    /** 用于中断"完成后等待 3 秒"及串行流程。 */
    private volatile boolean stopRequested = false;
    private volatile Thread installThread;
    /** 当前安装项的分片中止标志，停止时置位让 MassTransfer 分片循环立即中断。 */
    private volatile AtomicBoolean currentAbort;
    private final StringBuilder log = new StringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        setContentView(R.layout.activity_install);

        connState = findViewById(R.id.install_conn_state);
        pickBtn = findViewById(R.id.install_pick);
        startBtn = findViewById(R.id.install_start);
        clearBtn = findViewById(R.id.install_clear);
        stopBtn = findViewById(R.id.install_stop);
        queueClearBtn = findViewById(R.id.install_queue_clear);
        progressArea = findViewById(R.id.install_progress_area);
        progress = findViewById(R.id.install_progress);
        progressText = findViewById(R.id.install_progress_text);
        progressCurrent = findViewById(R.id.install_progress_current);
        logView = findViewById(R.id.install_log);
        logScroll = findViewById(R.id.install_log_scroll);
        queueContainer = findViewById(R.id.install_queue);
        queueEmpty = findViewById(R.id.install_queue_empty);
        queueCount = findViewById(R.id.install_queue_count);
        // 与主页日志页一致：外层 ScrollView 负责垂直滚动，TextView 不再自身滚动

        findViewById(R.id.install_back).setOnClickListener(v -> finish());
        // 点击连接状态卡片：弹出在线设备列表，切换安装目标设备
        connState.setOnClickListener(v -> showTargetDeviceDialog());
        pickBtn.setOnClickListener(v -> pickFiles());
        startBtn.setOnClickListener(v -> startInstall());
        stopBtn.setOnClickListener(v -> stopInstall());
        queueClearBtn.setOnClickListener(v -> clearQueue());
        clearBtn.setOnClickListener(v -> {
            log.setLength(0);
            refreshLog();
        });

        applySkin();
        refreshConnection();
        refreshQueue();
        appendLog(getString(R.string.install_intro));
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 主题切换后重建（与 MainActivity 一致）
        if (wantsForcedNight(prefs) != forcedNightAtCreate) {
            recreate();
            return;
        }
        refreshConnection();
    }

    @Override
    protected void onDestroy() {
        stopRequested = true; // 页面销毁时请求停止后台串行流程
        AtomicBoolean ab = currentAbort;
        if (ab != null) ab.set(true);
        Thread t = installThread;
        if (t != null) t.interrupt();
        super.onDestroy();
    }

    /**
     * 倾斜几何：与主页 applyObliqueSkin() / 设置页 applySettingsTheme() 同一套规则。
     * 背景用模糊背板、卡片切角、按钮斜切（主按钮固定蓝 0xFF3D7DFE，不扩散主题色）、
     * 进度条蓝色、文字映射 ink/dim。经典主题下不处理（视图保持 XML 原状）。
     */
    private void applySkin() {
        if (!prefs.isObliqueStyle()) return;
        try {
            final int ink = getColor(R.color.oblique_ink);
            final int dim = getColor(R.color.oblique_dim);
            final int line = getColor(R.color.oblique_line);
            final int panel = getColor(R.color.oblique_panel_frost);
            final int panel2 = getColor(R.color.oblique_panel2_frost);
            final int accent = 0xFF3D7DFE; // 倾斜几何固定蓝，不随主题色变化
            final int onAccent = getColor(R.color.oblique_on_accent);

            View root = findViewById(R.id.install_root);
            boolean customBg = ThemeManager.MODE_CUSTOM.equals(prefs.getThemeMode());
            if (customBg) ThemeManager.applyBackground(this, root);
            else root.setBackground(ThemeManager.createObliqueBackdrop(this));

            skinOblique(root, ink, dim, line, panel, panel2, accent, onAccent);
        } catch (Throwable ignored) {
        }
    }

    /** 递归几何化：卡片 → 切角面板；按钮 → 斜切（开始安装为固定蓝主按钮）；进度条 → 蓝；文字 → ink/dim。幂等。 */
    private void skinOblique(View v, int ink, int dim, int line,
                             int panel, int panel2, int accent, int onAccent) {
        if (v == null) return;
        if (v instanceof android.view.ViewGroup) {
            if ("card".equals(v.getTag())) {
                v.setBackground(new CutCornerDrawable(panel, line, dp(1), dp(16)));
            }
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                skinOblique(g.getChildAt(i), ink, dim, line, panel, panel2, accent, onAccent);
            }
        }
        if (v.getId() == R.id.install_conn_state) {
            v.setBackground(new SlantDrawable(panel2, line, dp(1)));
        }
        if (v instanceof ProgressBar) {
            ((ProgressBar) v).setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(accent));
        } else if (v instanceof Button) {
            Button b = (Button) v;
            boolean primary = b.getId() == R.id.install_start;
            b.setBackground(new SlantDrawable(primary ? accent : panel2,
                    primary ? 0 : line, primary ? 0 : dp(1)));
            b.setTextColor(primary ? onAccent : ink);
            b.setAllCaps(false);
            b.setMinHeight(0);
            b.setPadding(dp(16), b.getPaddingTop(), dp(16), b.getPaddingBottom());
        } else if (v instanceof TextView) {
            TextView t = (TextView) v;
            int c = t.getCurrentTextColor();
            if (c == 0xFF1A1B1E || c == 0xFFF5F5F8) t.setTextColor(ink);
            else if (c == 0xFF5B5E66 || c == 0xFF8E8EA6) t.setTextColor(dim);
            // 等宽日志与全屏日志页一致：保持纯黑底（XML 的 log_fs_card_bg），
            // 不套半透明几何底以免透出壁纸；文字用日志浅色。语义色（连接绿红）不改
            if (t.getId() == R.id.install_log) {
                t.setTextColor(getColor(R.color.log_fs_text));
            }
        }
    }

    /** 对动态队列行的控件单独做几何化（addView 后 XML 的 applySkin 不会覆盖到）。 */
    private void skinQueueRow(View row) {
        if (!prefs.isObliqueStyle()) return;
        try {
            final int ink = getColor(R.color.oblique_ink);
            final int dim = getColor(R.color.oblique_dim);
            final int line = getColor(R.color.oblique_line);
            final int panel2 = getColor(R.color.oblique_panel2_frost);
            final int accent = 0xFF3D7DFE;
            skinOblique(row, ink, dim, line, panel2, panel2, accent, ink);
        } catch (Throwable ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private void refreshConnection() {
        // 刷新在线设备列表与目标选择
        refreshTargets();
        DeviceSession s = getTargetSession();
        if (s == null) {
            connState.setText("⚠ " + getString(R.string.install_not_connected)
                    + "\n" + getString(R.string.install_target_prompt));
            connState.setTextColor(0xFFC62828);
        } else if (!s.isAuthed()) {
            connState.setText("⚠ " + getString(R.string.install_not_authed)
                    + "\n" + getString(R.string.install_target_prompt));
            connState.setTextColor(0xFFC62828);
        } else {
            String nm = selectedTargetName();
            connState.setText("✓ " + getString(R.string.install_authed)
                    + (nm.isEmpty() ? "" : " · " + nm)
                    + "\n" + getString(R.string.install_target_prompt));
            connState.setTextColor(0xFF2E7D32);
        }
    }

    /** 用所有在线设备刷新目标列表；selectedTargetMac 失效时回退到第一台。 */
    private void refreshTargets() {
        List<MainActivity.DeviceEntry> entries = MainActivity.getConnectedEntries();
        targetMacs.clear();
        targetLabels.clear();
        for (MainActivity.DeviceEntry e : entries) {
            targetMacs.add(e.mac);
            targetLabels.add((e.name == null || e.name.isEmpty() ? e.mac : e.name));
        }
        if (!targetMacs.contains(selectedTargetMac)) {
            selectedTargetMac = targetMacs.isEmpty() ? "" : targetMacs.get(0);
        }
    }

    /** 当前选中目标设备名称。 */
    private String selectedTargetName() {
        int idx = targetMacs.indexOf(selectedTargetMac);
        return idx >= 0 && idx < targetLabels.size() ? targetLabels.get(idx) : "";
    }

    /** 当前选中目标设备的会话（无设备时回退到活动设备会话）。 */
    private DeviceSession getTargetSession() {
        if (!selectedTargetMac.isEmpty()) {
            DeviceSession s = MainActivity.getStaticSessionFor(selectedTargetMac);
            if (s != null) return s;
        }
        return MainActivity.getStaticSession();
    }

    /** 点击连接状态卡片：弹出在线设备列表切换安装目标。 */
    private void showTargetDeviceDialog() {
        refreshTargets();
        if (targetMacs.isEmpty()) {
            toast(getString(R.string.install_not_connected));
            return;
        }
        String[] items = new String[targetLabels.size()];
        for (int i = 0; i < targetLabels.size(); i++) {
            items[i] = targetLabels.get(i) + (targetMacs.get(i).equals(selectedTargetMac)
                    ? "  [" + getString(R.string.switch_device_current_mark) + "]" : "");
        }
        new android.app.AlertDialog.Builder(this, R.style.AppTheme_Dialog_MD3_Alert)
                .setTitle(R.string.install_target_prompt)
                .setSingleChoiceItems(items, Math.max(0, targetMacs.indexOf(selectedTargetMac)),
                        (dialog, which) -> {
                            selectedTargetMac = targetMacs.get(which);
                            refreshConnection();
                            toast(getString(R.string.install_target_changed, targetLabels.get(which)));
                            dialog.dismiss();
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ==================== 文件多选与队列 ====================

    private void pickFiles() {
        if (installing) {
            Toast.makeText(this, "安装进行中，不能添加文件", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true); // 允许一次多选
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, R.string.install_no_file_app, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return;

        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            // 一次多选
            android.content.ClipData clip = data.getClipData();
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            // 单个选择（追加）
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;

        int added = 0;
        for (Uri uri : uris) {
            // 持久化读取权限，避免安装阶段 URI 失效
            try {
                getContentResolver().takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            String name = displayName(uri);
            byte[] bytes = readUri(uri);
            if (bytes == null) {
                appendLog("读取失败，已跳过：" + name);
                continue;
            }
            queue.add(new QueueItem(uri, name, bytes));
            added++;
            appendLog("已加入队列：" + name + "（" + bytes.length + " 字节）");
        }
        if (added > 0) {
            Toast.makeText(this, "已添加 " + added + " 个文件", Toast.LENGTH_SHORT).show();
        }
        refreshQueue();
    }

    /** 读取 URI 全部字节；失败返回 null。 */
    private byte[] readUri(Uri uri) {
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try { in.close(); } catch (Exception ignored) {}
            }
        }
    }

    private String displayName(Uri uri) {
        String name = "";
        try {
            android.database.Cursor c = getContentResolver().query(uri, null, null, null, null);
            if (c != null) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && c.moveToFirst()) name = c.getString(idx);
                c.close();
            }
        } catch (Exception ignored) {
        }
        if (name.isEmpty()) {
            String[] seg = uri.toString().split("/");
            name = seg[seg.length - 1];
        }
        return name;
    }

    /** 重建队列列表 UI：序号 + 名称 + 大小 + ↑/↓/✕。 */
    private void refreshQueue() {
        queueContainer.removeAllViews();
        int n = queue.size();
        queueCount.setText(String.valueOf(n));
        queueEmpty.setVisibility(n == 0 ? View.VISIBLE : View.GONE);

        for (int i = 0; i < n; i++) {
            final int idx = i;
            QueueItem item = queue.get(i);
            View row = buildQueueRow(idx, item, n);
            queueContainer.addView(row);
            skinQueueRow(row);
        }
    }

    /** 构建单行队列项（代码构建，避免为动态项单独写 layout）。 */
    private View buildQueueRow(final int idx, QueueItem item, int total) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackground(getDrawable(R.drawable.card_bg));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);
        int pad = dp(10);
        row.setPadding(pad, pad, pad, pad);

        // 第一行：序号 + 文件名 + 大小
        TextView label = new TextView(this);
        label.setText((idx + 1) + ". " + item.name + "  [" + item.typeLabel() + ", " + item.data.length + " B]");
        label.setTextColor(getColor(R.color.md_on_surface));
        label.setTextSize(12);
        label.setMaxLines(2);
        row.addView(label);

        // 第二行：↑ / ↓ / 移除
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(6);
        actions.setLayoutParams(alp);

        Button up = miniButton("↑ 上移", v -> moveQueue(idx, -1));
        up.setEnabled(idx > 0);
        Button down = miniButton("↓ 下移", v -> moveQueue(idx, 1));
        down.setEnabled(idx < total - 1);
        Button remove = miniButton("✕ 移除", v -> removeQueue(idx));

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp.rightMargin = dp(4);
        up.setLayoutParams(blp);
        down.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = dp(4);
        remove.setLayoutParams(rlp);
        actions.addView(up);
        actions.addView(down);
        actions.addView(remove);
        row.addView(actions);
        return row;
    }

    private Button miniButton(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setMinWidth(0);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setOnClickListener(l);
        return b;
    }

    private void moveQueue(int idx, int delta) {
        if (installing) return;
        int to = idx + delta;
        if (to < 0 || to >= queue.size()) return;
        QueueItem item = queue.remove(idx);
        queue.add(to, item);
        refreshQueue();
    }

    private void removeQueue(int idx) {
        if (installing) return;
        if (idx < 0 || idx >= queue.size()) return;
        queue.remove(idx);
        refreshQueue();
    }

    private void clearQueue() {
        if (installing) return;
        if (queue.isEmpty()) return;
        queue.clear();
        refreshQueue();
        appendLog("已清空队列");
    }

    // ==================== 串行安装 ====================

    private void startInstall() {
        if (installing) return;
        if (queue.isEmpty()) {
            Toast.makeText(this, "请先添加要安装的文件", Toast.LENGTH_LONG).show();
            return;
        }
        DeviceSession s = getTargetSession();
        if (s == null || !s.isAuthed()) {
            Toast.makeText(this, R.string.install_not_connected, Toast.LENGTH_LONG).show();
            refreshConnection();
            return;
        }

        installing = true;
        stopRequested = false;
        startBtn.setEnabled(false);
        pickBtn.setEnabled(false);
        queueClearBtn.setEnabled(false);
        stopBtn.setEnabled(true);
        progressArea.setVisibility(View.VISIBLE);
        progressText.setText("0%");

        final DeviceSession session = s;
        // 安装开始时读取一次发包延时（设置页可调，默认 10ms）
        final long sendDelayMs = prefs.getInstallSendDelayMs();
        // 队列快照：安装期间不允许改队列，用索引快照防止 UI 侧意外修改
        final List<QueueItem> snapshot = new ArrayList<>(queue);
        final int total = snapshot.size();

        Thread t = new Thread(() -> runQueue(session, snapshot, total, sendDelayMs), "sfd-install-queue");
        installThread = t;
        t.start();
    }

    /** 后台串行执行整个队列。 */
    private void runQueue(DeviceSession session, List<QueueItem> snapshot, int total, long sendDelayMs) {
        final int[] counts = {0, 0}; // [0]=成功 [1]=失败；用数组包装以便 lambda 引用
        for (int i = 0; i < total; i++) {
            if (stopRequested) break;
            final int index = i; // effectively final 副本，供 lambda 使用
            final QueueItem item = snapshot.get(i);

            main.post(() -> {
                if (isActivityAlive()) {
                    progressCurrent.setText(getString(R.string.install_queue_progress,
                            index + 1, total, item.name));
                    progressText.setText("0%");
                }
            });
            uiLog("==== 安装 " + (index + 1) + "/" + total + "：" + item.name + " ====");

            // 单个安装：阻塞等待 done（收到设备确认）后即继续下一个，不再固定等待
            final CountDownLatch latch = new CountDownLatch(1);
            final boolean[] ok = {false};
            final AtomicBoolean abort = new AtomicBoolean(false);
            currentAbort = abort;

            if (item.type == QueueItem.TYPE_CANOPUS || item.type == QueueItem.TYPE_CORONA) {
                // Canopus 模块 / Corona 资源包：走 CPC2 协议（同步阻塞，本线程已是后台线程）
                uiLog("检测到 " + item.typeLabel() + "，走 Canopus CPC2 通道");
                if (!session.canopusAvailable()) {
                    uiLog("✗ 设备不支持 Canopus 或未认证");
                    ok[0] = false;
                    latch.countDown();
                } else {
                    CanopusClient.Progress cb = value -> {
                        int pct = (int) Math.round(value * 100);
                        if (isActivityAlive()) main.post(() -> {
                            if (isActivityAlive()) progressText.setText(Math.max(0, Math.min(100, pct)) + "%");
                        });
                    };
                    try {
                        if (item.type == QueueItem.TYPE_CANOPUS) {
                            boolean reboot = session.installCanopusModule(item.data, cb);
                            uiLog("✓ 模块安装成功" + (reboot ? "（设备将重启）" : ""));
                        } else {
                            session.installCoronaPack(item.data, cb);
                            uiLog("✓ Corona 资源包安装成功");
                        }
                        ok[0] = true;
                    } catch (Throwable e) {
                        uiLog("✗ Canopus 安装失败: " + e.getMessage());
                        ok[0] = false;
                    }
                    main.post(() -> {
                        if (isActivityAlive()) {
                            appendLog((ok[0] ? "✓ " : "✗ ") + item.name + " " + item.typeLabel());
                            Toast.makeText(InstallActivity.this,
                                    (index + 1) + "/" + total + " " + (ok[0] ? "安装成功" : "安装失败"),
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                    latch.countDown();
                }
            } else {
                // 普通快应用 / 表盘：原 AstroBox 安装协议
                ResourceInstaller.install(session, item.name, item.data,
                        new ResourceInstaller.Callback() {
                            @Override public void log(String line) { uiLog(line); }
                            @Override public void progress(int percent) {
                                main.post(() -> {
                                    if (isActivityAlive()) {
                                        progressText.setText(Math.max(0, Math.min(100, percent)) + "%");
                                    }
                                });
                            }
                            @Override public void done(boolean success, String message) {
                                ok[0] = success;
                                latch.countDown(); // 先放行后台线程，再更新 UI
                                main.post(() -> {
                                    if (isActivityAlive()) {
                                        appendLog((success ? "✓ " : "✗ ") + message);
                                        Toast.makeText(InstallActivity.this,
                                                (index + 1) + "/" + total + " " + message,
                                                Toast.LENGTH_SHORT).show();
                                    }
                                });
                            }
                        }, abort, sendDelayMs);
            }

            // 等待本项安装结束（done 回调必然 countDown，不会永久阻塞）
            try {
                latch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                abort.set(true);
                break;
            }
            currentAbort = null;
            if (ok[0]) counts[0]++;
            else counts[1]++;

            // 上一个完成即执行下一个；仅在用户请求停止时中止队列
            if (stopRequested || i == total - 1) break;
        }

        final boolean wasStopped = stopRequested;
        final int okCount = counts[0];
        final int failCount = counts[1];
        main.post(() -> {
            installing = false;
            installThread = null;
            if (!isActivityAlive()) return;
            startBtn.setEnabled(true);
            pickBtn.setEnabled(true);
            queueClearBtn.setEnabled(true);
            stopBtn.setEnabled(false);
            progressArea.setVisibility(View.GONE);
            appendLog("==== 队列安装结束：成功 " + okCount + " / 失败 " + failCount
                    + (wasStopped ? " / 已手动停止" : "") + " ====");
            Toast.makeText(InstallActivity.this,
                    "队列完成：成功 " + okCount + "，失败 " + failCount
                            + (wasStopped ? "，已停止" : ""),
                    Toast.LENGTH_LONG).show();
        });
    }

    private void stopInstall() {
        if (!installing) return;
        stopRequested = true;
        // 立即置位中止标志：让正在进行的分片循环停下（分片被标记为已中断/错误）
        AtomicBoolean ab = currentAbort;
        if (ab != null) ab.set(true);
        Thread t = installThread;
        if (t != null) t.interrupt(); // 唤醒 await
        appendLog("已请求停止安装，正在中断当前分片发送…");
    }

    // ==================== 日志 ====================

    /** Activity 是否仍可用于 UI 更新（未被销毁/正在结束）。 */
    private boolean isActivityAlive() {
        return !isFinishing() && !isDestroyed();
    }

    private void uiLog(String line) {
        main.post(() -> {
            if (!isActivityAlive()) return;
            appendLog(line);
        });
    }

    private void appendLog(String line) {
        if (line == null) return;
        log.append(line).append('\n');
        if (log.length() > 6000) log.delete(0, log.length() - 6000);
        refreshLog();
    }

    private void refreshLog() {
        logView.setText(log.toString());
        // 日志实时追加，自动滚到底部展示最新行（与主页日志页一致：滚外层 ScrollView）
        main.post(() -> {
            if (isActivityAlive() && logScroll != null) {
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            }
        });
    }
}
