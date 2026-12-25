package com.skyworth.car.camerahubdvr;

import android.app.Activity;
import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.skyworth.car.camerahubdvr.model.Capabilities;
import com.skyworth.car.camerahubdvr.model.DvrState;
import com.skyworth.car.camerahubdvr.model.DvrStats;
import com.skyworth.car.camerahubdvr.model.EventLogItem;
import com.skyworth.car.camerahubdvr.service.DvrController;
import com.skyworth.car.camerahubdvr.util.Prefs;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Camera Hub DVR 主界面（车机横屏单页）：
 * 顶部连接/能力信息、运行状态卡片、操作区、事件日志。
 */
public class MainActivity extends Activity implements DvrController.Listener {

    private static final int MAX_LOG_ITEMS = 200;

    private TextView statusPill;
    private TextView productText;
    private TextView capsText;
    private View recordDot;
    private TextView recordStateText;
    private TextView urgentTag;
    private TextView recordStatsText;
    private TextView pushStateText;
    private TextView pushStatsText;
    private TextView snapshotText;
    private TextView statusText;
    private SurfaceView previewSurface;
    private TextView previewOverlayText;
    private TextView previewStateText;
    private TextView previewStatsText;
    private Button btnConfigure;
    private Button btnStart;
    private Button btnStop;
    private Button btnUrgent;
    private Button btnSnapshot;
    private Button btnRefresh;
    private Button btnPushStart;
    private Button btnPushStop;
    private EditText pushUrlEdit;
    private EditText pushParamsEdit;
    private ScrollView logScroll;
    private TextView logText;

    private Prefs prefs;
    private DvrController controller;

    private final SimpleDateFormat timeFormat =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private final List<String> logLines = new ArrayList<>();

    // 界面状态
    private boolean connected;
    private Capabilities capabilities;
    private DvrState dvrState = DvrState.IDLE;
    private boolean urgent;
    private int segments = -1;
    private int frames = -1;
    private long bytes = -1;
    private String pushState = "idle";
    private long pushFramesSent = -1;
    private long pushReconnects = -1;
    private long pushDropped = -1;
    private String snapshotPath = "";
    private String pendingAction;

    // 预览状态（dvr.preview 事件 + stats.preview）
    private boolean previewSurfaceReady;
    private boolean previewBound;
    private String previewState = "IDLE";
    private String previewMessage = "";
    private int previewWidth;
    private int previewHeight;
    private int previewFps;
    private boolean previewActive;
    private long previewFramesProduced = -1;
    private long previewFramesRendered = -1;
    private long previewDropped = -1;
    private long previewErrors = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = new Prefs(this);
        bindViews();
        pushUrlEdit.setText(prefs.getPushUrl());
        pushParamsEdit.setText(prefs.getPushParams());
        bindActions();
        setupPreviewSurface();

        controller = new DvrController(this);
        controller.start();

        updateHeader();
        updateStatus();
        updateButtons();
    }

    private void setupPreviewSurface() {
        previewSurface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                previewSurfaceReady = true;
                previewBound = false;
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                attachPreviewIfPossible();
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                previewSurfaceReady = false;
                previewBound = false;
                if (controller != null) {
                    controller.clearDvrSurface();
                }
                previewState = "IDLE";
                previewMessage = "";
                updatePreviewUi();
            }
        });
        previewSurface.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 点击预览区域可重试绑定（例如首次 ERROR 后）
                previewBound = false;
                attachPreviewIfPossible();
            }
        });
    }

    private void attachPreviewIfPossible() {
        if (!connected || !previewSurfaceReady || previewBound || controller == null) {
            return;
        }
        Surface surface = previewSurface.getHolder().getSurface();
        if (surface == null || !surface.isValid()) {
            return;
        }
        previewBound = true;
        previewState = "CONNECTING";
        previewMessage = "";
        updatePreviewUi();
        controller.setDvrSurface(surface);
    }

    @Override
    protected void onPause() {
        super.onPause();
        prefs.setPushUrl(pushUrlEdit.getText().toString().trim());
        prefs.setPushParams(pushParamsEdit.getText().toString().trim());
    }

    @Override
    protected void onDestroy() {
        if (controller != null) {
            controller.stop();
            controller = null;
        }
        super.onDestroy();
    }

    private void bindViews() {
        statusPill = findViewById(R.id.statusPill);
        productText = findViewById(R.id.productText);
        capsText = findViewById(R.id.capsText);
        recordDot = findViewById(R.id.recordDot);
        recordStateText = findViewById(R.id.recordStateText);
        urgentTag = findViewById(R.id.urgentTag);
        recordStatsText = findViewById(R.id.recordStatsText);
        pushStateText = findViewById(R.id.pushStateText);
        pushStatsText = findViewById(R.id.pushStatsText);
        snapshotText = findViewById(R.id.snapshotText);
        statusText = findViewById(R.id.statusText);
        previewSurface = findViewById(R.id.previewSurface);
        previewOverlayText = findViewById(R.id.previewOverlayText);
        previewStateText = findViewById(R.id.previewStateText);
        previewStatsText = findViewById(R.id.previewStatsText);
        btnConfigure = findViewById(R.id.btnConfigure);
        btnStart = findViewById(R.id.btnStart);
        btnStop = findViewById(R.id.btnStop);
        btnUrgent = findViewById(R.id.btnUrgent);
        btnSnapshot = findViewById(R.id.btnSnapshot);
        btnRefresh = findViewById(R.id.btnRefresh);
        btnPushStart = findViewById(R.id.btnPushStart);
        btnPushStop = findViewById(R.id.btnPushStop);
        pushUrlEdit = findViewById(R.id.pushUrlEdit);
        pushParamsEdit = findViewById(R.id.pushParamsEdit);
        logScroll = findViewById(R.id.logScroll);
        logText = findViewById(R.id.logText);
    }

    private void bindActions() {
        btnConfigure.setOnClickListener(v -> controller.configureDvr(prefs.getConfigJson()));
        btnStart.setOnClickListener(v -> controller.startRecording());
        btnStop.setOnClickListener(v -> controller.stopRecording());
        btnUrgent.setOnClickListener(v -> controller.startUrgent());
        btnSnapshot.setOnClickListener(v -> controller.snapshot());
        btnRefresh.setOnClickListener(v -> {
            controller.refreshStats();
            setStatusMessage(getString(R.string.status_stats_refreshed), R.color.text_secondary);
        });
        btnPushStart.setOnClickListener(v -> {
            String url = pushUrlEdit.getText().toString().trim();
            if (url.isEmpty()) {
                String msg = getString(R.string.toast_push_url_empty);
                setStatusMessage(getString(R.string.status_error, msg), R.color.red);
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                return;
            }
            String params = pushParamsEdit.getText().toString().trim();
            if (params.isEmpty()) {
                params = "{}";
            }
            prefs.setPushUrl(url);
            prefs.setPushParams(params);
            controller.startPush(url, params);
        });
        btnPushStop.setOnClickListener(v -> controller.stopPush());
    }

    // ---------------------------------------------------------------------
    // DvrController.Listener（主线程回调）
    // ---------------------------------------------------------------------

    @Override
    public void onConnected(String capabilitiesJson) {
        connected = true;
        capabilities = Capabilities.parse(capabilitiesJson);
        updateHeader();
        updateButtons();
        setStatusMessage(getString(R.string.status_connected), R.color.green);
        previewBound = false;
        attachPreviewIfPossible();
    }

    @Override
    public void onDisconnected(String reason) {
        connected = false;
        capabilities = null;
        urgent = false;
        pushState = "idle";
        previewBound = false;
        previewState = "DISCONNECTED";
        previewMessage = reason == null ? "" : reason;
        updateHeader();
        updateStatus();
        updateButtons();
        setStatusMessage(getString(R.string.status_disconnected,
                reason == null ? "" : reason), R.color.amber);
    }

    @Override
    public void onDvrState(DvrState state, boolean urgent, int segments, int frames) {
        dvrState = state == null ? DvrState.ERROR : state;
        this.urgent = urgent;
        if (segments >= 0) {
            this.segments = segments;
        }
        if (frames >= 0) {
            this.frames = frames;
        }
        updateStatus();
        updateButtons();
    }

    @Override
    public void onPushState(String state) {
        pushState = (state == null || state.isEmpty()) ? "idle" : state;
        updateStatus();
        updateButtons();
    }

    @Override
    public void onSnapshot(String path) {
        if (path != null && !path.isEmpty()) {
            snapshotPath = path;
            updateStatus();
        }
    }

    @Override
    public void onPreview(String state, String message, int width, int height, int fps) {
        previewState = (state == null || state.isEmpty()) ? "UNKNOWN" : state;
        previewMessage = message == null ? "" : message;
        if (width > 0) {
            previewWidth = width;
        }
        if (height > 0) {
            previewHeight = height;
        }
        if (fps > 0) {
            previewFps = fps;
        }
        if ("ERROR".equalsIgnoreCase(previewState)) {
            previewBound = false;
        }
        updatePreviewUi();
    }

    @Override
    public void onStats(DvrStats stats) {
        if (stats == null) {
            return;
        }
        segments = stats.segments;
        frames = (int) Math.min(Integer.MAX_VALUE, stats.frames);
        bytes = stats.bytes;
        String ps = stats.pushState;
        if (ps != null && !ps.isEmpty()
                && !"idle".equalsIgnoreCase(ps)
                && !"STOPPED".equalsIgnoreCase(ps)) {
            pushState = ps;
        }
        pushFramesSent = stats.pushFramesSent;
        pushReconnects = stats.pushReconnects;
        pushDropped = stats.pushDropped;
        previewActive = stats.previewActive;
        if (stats.previewWidth > 0) {
            previewWidth = stats.previewWidth;
        }
        if (stats.previewHeight > 0) {
            previewHeight = stats.previewHeight;
        }
        if (stats.previewFps > 0) {
            previewFps = stats.previewFps;
        }
        previewFramesProduced = stats.previewFramesProduced;
        previewFramesRendered = stats.previewFramesRendered;
        previewDropped = stats.previewDropped;
        previewErrors = stats.previewErrors;
        updateStatus();
        updateButtons();
    }

    @Override
    public void onEventLog(EventLogItem item) {
        if (item == null) {
            return;
        }
        String line = timeFormat.format(new Date(item.timeMs))
                + " " + item.name + " " + item.json;
        logLines.add(line);
        while (logLines.size() > MAX_LOG_ITEMS) {
            logLines.remove(0);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < logLines.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(logLines.get(i));
        }
        logText.setText(sb);
        logScroll.post(new Runnable() {
            @Override
            public void run() {
                logScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    @Override
    public void onActionStart(String action) {
        pendingAction = action;
        updateButtons();
        setStatusMessage(getString(R.string.status_running, actionLabel(action)),
                R.color.text_secondary);
    }

    @Override
    public void onActionEnd(String action, boolean success, String message) {
        pendingAction = null;
        String label = actionLabel(action);
        if (success) {
            if (DvrController.ACTION_SNAPSHOT.equals(action)) {
                setStatusMessage(getString(R.string.status_snapshot_ok, message), R.color.green);
                Toast.makeText(this, R.string.toast_snapshot_ok, Toast.LENGTH_SHORT).show();
            } else {
                String text = getString(R.string.status_action_ok, label);
                setStatusMessage(text, R.color.green);
                Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
            }
        } else {
            setStatusMessage(getString(R.string.status_error, message), R.color.red);
            Toast.makeText(this, getString(R.string.status_error, message), Toast.LENGTH_LONG).show();
        }
        updateButtons();
    }

    // ---------------------------------------------------------------------
    // UI 刷新
    // ---------------------------------------------------------------------

    private void updateHeader() {
        statusPill.setText(connected ? R.string.service_connected : R.string.service_disconnected);
        statusPill.setBackgroundResource(connected ? R.drawable.bg_pill_ok : R.drawable.bg_pill_off);
        statusPill.setTextColor(getColor(connected ? R.color.pill_ok_text : R.color.pill_off_text));
        if (capabilities != null) {
            productText.setText("产品: " + capabilities.productId);
            capsText.setText("能力: 预览" + mark(capabilities.dvrPreview)
                    + " DVR" + mark(capabilities.dvrRecord)
                    + " 推流" + mark(capabilities.dvrPush)
                    + " 音频" + mark(capabilities.dvrAudio)
                    + " DMS" + mark(capabilities.dmsDetect));
        } else {
            productText.setText(R.string.product_unknown);
            capsText.setText(R.string.caps_unknown);
        }
    }

    private void updateStatus() {
        recordStateText.setText(dvrState.label);
        recordDot.setBackgroundResource(dotRes(dvrState));
        urgentTag.setVisibility(urgent ? View.VISIBLE : View.GONE);

        recordStatsText.setText("段数: " + fmtCount(segments)
                + "    帧数: " + fmtCount(frames)
                + "    占用: " + fmtBytes(bytes));

        pushStateText.setText(pushState == null || pushState.isEmpty() ? "idle" : pushState);
        pushStatsText.setText("已发送: " + fmtCount(pushFramesSent)
                + "    重连: " + fmtCount(pushReconnects)
                + "    丢弃: " + fmtCount(pushDropped));

        snapshotText.setText(snapshotPath.isEmpty() ? "--" : snapshotPath);
        updatePreviewUi();
    }

    private void updatePreviewUi() {
        String state = previewState == null || previewState.isEmpty() ? "IDLE" : previewState;
        boolean running = "RUNNING".equalsIgnoreCase(state);
        boolean error = "ERROR".equalsIgnoreCase(state);

        if (running) {
            previewOverlayText.setVisibility(View.GONE);
        } else {
            previewOverlayText.setVisibility(View.VISIBLE);
            String overlay;
            if (error) {
                overlay = previewMessage.isEmpty() ? "预览失败" : previewMessage;
            } else if ("DISCONNECTED".equalsIgnoreCase(state)) {
                overlay = "服务未连接";
            } else if ("CONNECTING".equalsIgnoreCase(state)) {
                overlay = "正在绑定预览 Surface...";
            } else {
                overlay = "等待预览...";
            }
            previewOverlayText.setText(overlay);
        }

        StringBuilder stateText = new StringBuilder("预览: ").append(state);
        if (running && previewWidth > 0 && previewHeight > 0) {
            stateText.append(' ').append(previewWidth).append('x').append(previewHeight);
            if (previewFps > 0) {
                stateText.append('@').append(previewFps);
            }
        } else if (error && !previewMessage.isEmpty()) {
            stateText.append(" · ").append(previewMessage);
        }
        previewStateText.setText(stateText.toString());
        previewStateText.setTextColor(getColor(
                running ? R.color.green : (error ? R.color.red : R.color.text_secondary)));

        previewStatsText.setText("帧: " + fmtPair(previewFramesProduced, previewFramesRendered)
                + "    丢弃: " + fmtCount(previewDropped)
                + "    错误: " + fmtCount(previewErrors));
    }

    private static String fmtPair(long produced, long rendered) {
        if (produced < 0 && rendered < 0) {
            return "--";
        }
        return Math.max(produced, 0) + "/" + Math.max(rendered, 0);
    }

    private void updateButtons() {
        boolean idleAction = pendingAction == null;
        boolean canControl = connected && idleAction;
        boolean idleState = dvrState == DvrState.IDLE || dvrState == DvrState.ERROR;
        boolean pushActive = isPushActive();

        btnConfigure.setEnabled(canControl && idleState);
        btnStart.setEnabled(canControl && idleState);
        btnStop.setEnabled(canControl && dvrState == DvrState.RECORDING);
        btnUrgent.setEnabled(canControl && (idleState || dvrState == DvrState.RECORDING));
        btnSnapshot.setEnabled(canControl && dvrState == DvrState.RECORDING);
        btnRefresh.setEnabled(canControl);
        btnPushStart.setEnabled(canControl && !pushActive);
        btnPushStop.setEnabled(canControl && pushActive);
    }

    private void setStatusMessage(String text, int colorRes) {
        statusText.setText(text);
        statusText.setTextColor(getColor(colorRes));
    }

    private boolean isPushActive() {
        return pushState != null && !pushState.isEmpty()
                && !"STOPPED".equalsIgnoreCase(pushState)
                && !"idle".equalsIgnoreCase(pushState);
    }

    private String actionLabel(String action) {
        if (DvrController.ACTION_CONFIGURE.equals(action)) {
            return getString(R.string.action_configure);
        }
        if (DvrController.ACTION_START.equals(action)) {
            return getString(R.string.action_start);
        }
        if (DvrController.ACTION_STOP.equals(action)) {
            return getString(R.string.action_stop);
        }
        if (DvrController.ACTION_URGENT.equals(action)) {
            return getString(R.string.action_urgent);
        }
        if (DvrController.ACTION_SNAPSHOT.equals(action)) {
            return getString(R.string.action_snapshot);
        }
        if (DvrController.ACTION_PUSH_START.equals(action)) {
            return getString(R.string.action_push_start);
        }
        if (DvrController.ACTION_PUSH_STOP.equals(action)) {
            return getString(R.string.action_push_stop);
        }
        return action == null ? "" : action;
    }

    private static int dotRes(DvrState state) {
        switch (state) {
            case RECORDING:
            case ERROR:
                return R.drawable.dot_red;
            case PREPARING:
            case STOPPING:
                return R.drawable.dot_amber;
            case IDLE:
            default:
                return R.drawable.dot_gray;
        }
    }

    private static String mark(boolean enabled) {
        return enabled ? "✓" : "✗";
    }

    private static String fmtCount(long value) {
        return value < 0 ? "--" : String.valueOf(value);
    }

    private static String fmtBytes(long value) {
        if (value < 0) {
            return "--";
        }
        return String.format(Locale.US, "%.1f MB", value / 1048576.0);
    }
}
