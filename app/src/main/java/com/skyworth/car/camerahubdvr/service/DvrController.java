package com.skyworth.car.camerahubdvr.service;

import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.util.Log;
import android.view.Surface;

import com.camerahub.ICameraHubService;
import com.skyworth.car.camerahubdvr.model.DvrState;
import com.skyworth.car.camerahubdvr.model.DvrStats;
import com.skyworth.car.camerahubdvr.model.EventLogItem;
import com.skyworth.car.camerahubdvr.util.JsonUtil;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * DVR 业务封装：
 * - 所有控制方法在单线程后台执行器上调用（stopRecording/stopPush 可能阻塞至约 10s）；
 * - 事件解析与分发在主线程进行；
 * - 连接期间每秒轮询 getStats() 刷新计数。
 */
public class DvrController implements CameraHubClient.Listener {

    private static final String TAG = "CameraHubDvr";
    private static final long STATS_POLL_INTERVAL_MS = 1000L;

    public static final String ACTION_CONFIGURE = "configure";
    public static final String ACTION_START = "start";
    public static final String ACTION_STOP = "stop";
    public static final String ACTION_URGENT = "urgent";
    public static final String ACTION_SNAPSHOT = "snapshot";
    public static final String ACTION_PUSH_START = "push_start";
    public static final String ACTION_PUSH_STOP = "push_stop";

    public interface Listener {
        void onConnected(String capabilitiesJson);

        void onDisconnected(String reason);

        /**
         * @param segments -1 表示事件未携带，保持原值
         * @param frames   -1 表示事件未携带，保持原值
         */
        void onDvrState(DvrState state, boolean urgent, int segments, int frames);

        void onPushState(String state);

        void onSnapshot(String path);

        void onPreview(String state, String message, int width, int height, int fps);

        void onStats(DvrStats stats);

        void onEventLog(EventLogItem item);

        void onActionStart(String action);

        void onActionEnd(String action, boolean success, String message);
    }

    private interface BinderCall {
        int call(ICameraHubService svc) throws RemoteException;
    }

    private final CameraHubClient client = new CameraHubClient();
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private volatile boolean connected;
    private volatile boolean stopped;
    private DvrStats lastStats;

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (stopped) {
                return;
            }
            if (connected) {
                refreshStats();
            }
            mainHandler.postDelayed(this, STATS_POLL_INTERVAL_MS);
        }
    };

    public DvrController(Listener listener) {
        this.listener = listener;
    }

    public void start() {
        stopped = false;
        client.start(this);
        mainHandler.removeCallbacks(pollRunnable);
        mainHandler.postDelayed(pollRunnable, STATS_POLL_INTERVAL_MS);
    }

    public void stop() {
        stopped = true;
        mainHandler.removeCallbacks(pollRunnable);
        client.release();
        worker.shutdown();
    }

    // ---------------------------------------------------------------------
    // 控制方法（内部投递到后台单线程执行）
    // ---------------------------------------------------------------------

    public void configureDvr(final String json) {
        runAction(ACTION_CONFIGURE, new BinderCall() {
            @Override
            public int call(ICameraHubService svc) throws RemoteException {
                return svc.configureDvr(json == null ? "{}" : json);
            }
        });
    }

    public void startRecording() {
        runAction(ACTION_START, new BinderCall() {
            @Override
            public int call(ICameraHubService svc) throws RemoteException {
                return svc.startRecording();
            }
        });
    }

    public void stopRecording() {
        runAction(ACTION_STOP, new BinderCall() {
            @Override
            public int call(ICameraHubService svc) throws RemoteException {
                return svc.stopRecording();
            }
        });
    }

    public void startUrgent() {
        runAction(ACTION_URGENT, new BinderCall() {
            @Override
            public int call(ICameraHubService svc) throws RemoteException {
                return svc.startUrgent();
            }
        });
    }

    public void startPush(final String url, final String json) {
        runAction(ACTION_PUSH_START, new BinderCall() {
            @Override
            public int call(ICameraHubService svc) throws RemoteException {
                return svc.startPush(url, json == null ? "{}" : json);
            }
        });
    }

    public void stopPush() {
        runAction(ACTION_PUSH_STOP, new BinderCall() {
            @Override
            public int call(ICameraHubService svc) throws RemoteException {
                return svc.stopPush();
            }
        });
    }

    /**
     * 绑定预览输出 Surface（新增接口 setDvrSurface(Surface)）。
     * Surface 生命周期由 UI 层（SurfaceView）控制，不占用 pendingAction。
     */
    public void setDvrSurface(final Surface surface) {
        if (stopped) {
            return;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                ICameraHubService svc = client.getService();
                if (svc == null) {
                    notifyPreview("ERROR", "服务未连接", 0, 0, 0);
                    return;
                }
                if (surface == null || !surface.isValid()) {
                    notifyPreview("ERROR", "Surface 无效", 0, 0, 0);
                    return;
                }
                try {
                    int rc = svc.setDvrSurface(surface);
                    if (rc != 0) {
                        String detail = readLastError(svc);
                        notifyPreview("ERROR",
                                describeError(rc) + (detail.isEmpty() ? "" : " · " + detail),
                                0, 0, 0);
                    }
                } catch (Throwable t) {
                    notifyPreview("ERROR", "调用异常: " + t, 0, 0, 0);
                }
            }
        });
    }

    /**
     * 解除预览输出 Surface。
     */
    public void clearDvrSurface() {
        if (stopped) {
            return;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                ICameraHubService svc = client.getService();
                if (svc == null) {
                    return;
                }
                try {
                    svc.clearDvrSurface();
                } catch (Throwable t) {
                    Log.w(TAG, "clearDvrSurface failed", t);
                }
            }
        });
    }

    public void snapshot() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listener.onActionStart(ACTION_SNAPSHOT);
            }
        });
        worker.execute(new Runnable() {
            @Override
            public void run() {
                ICameraHubService svc = client.getService();
                if (svc == null) {
                    finishAction(ACTION_SNAPSHOT, false, "服务未连接");
                    return;
                }
                try {
                    String path = svc.snapshot();
                    if (path != null && !path.isEmpty()) {
                        final String snapshotPath = path;
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                listener.onSnapshot(snapshotPath);
                            }
                        });
                        finishAction(ACTION_SNAPSHOT, true, snapshotPath);
                    } else {
                        String err = readLastError(svc);
                        finishAction(ACTION_SNAPSHOT, false,
                                "抓拍失败" + (err.isEmpty() ? "" : ": " + err));
                    }
                } catch (RemoteException e) {
                    finishAction(ACTION_SNAPSHOT, false, "服务通信失败: " + e.getMessage());
                } catch (Throwable t) {
                    finishAction(ACTION_SNAPSHOT, false, "调用异常: " + t);
                }
            }
        });
    }

    public void refreshStats() {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                ICameraHubService svc = client.getService();
                if (svc == null) {
                    return;
                }
                try {
                    String json = svc.getStats();
                    if (json == null || json.isEmpty()) {
                        return;
                    }
                    final DvrStats stats = DvrStats.parse(json);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            lastStats = stats;
                            listener.onStats(stats);
                        }
                    });
                } catch (RemoteException e) {
                    Log.w(TAG, "getStats failed", e);
                }
            }
        });
    }

    private void runAction(final String action, final BinderCall body) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listener.onActionStart(action);
            }
        });
        worker.execute(new Runnable() {
            @Override
            public void run() {
                ICameraHubService svc = client.getService();
                if (svc == null) {
                    finishAction(action, false, "服务未连接");
                    return;
                }
                try {
                    int rc = body.call(svc);
                    if (rc == 0) {
                        finishAction(action, true, "");
                    } else {
                        String detail = readLastError(svc);
                        finishAction(action, false,
                                describeError(rc) + (detail.isEmpty() ? "" : " · " + detail));
                    }
                } catch (RemoteException e) {
                    finishAction(action, false, "服务通信失败: " + e.getMessage());
                } catch (Throwable t) {
                    finishAction(action, false, "调用异常: " + t);
                }
            }
        });
    }

    private void finishAction(final String action, final boolean success, final String message) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listener.onActionEnd(action, success, message);
            }
        });
    }

    private void notifyPreview(final String state, final String message,
                               final int width, final int height, final int fps) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!stopped) {
                    listener.onPreview(state, message, width, height, fps);
                }
            }
        });
    }

    private static String readLastError(ICameraHubService svc) {
        try {
            String err = svc.getLastError();
            return err == null ? "" : err.trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ---------------------------------------------------------------------
    // CameraHubClient.Listener（均回调于主线程）
    // ---------------------------------------------------------------------

    @Override
    public void onConnected(String capabilitiesJson) {
        connected = true;
        listener.onConnected(capabilitiesJson);
        alignState();
    }

    @Override
    public void onDisconnected(String reason) {
        connected = false;
        listener.onDisconnected(reason);
    }

    @Override
    public void onEvent(String name, String json) {
        if (!isDvrEvent(name)) {
            return;
        }
        listener.onEventLog(new EventLogItem(System.currentTimeMillis(), name, json));
        JSONObject obj = JsonUtil.parseObject(json);
        if ("dvr.state".equals(name)) {
            DvrState state = DvrState.fromName(JsonUtil.optString(obj, "state", ""));
            if (state != null) {
                boolean urgent = JsonUtil.optBoolean(obj, "urgent", false);
                int segments = obj.has("segments") ? JsonUtil.optInt(obj, "segments", 0) : -1;
                int frames = obj.has("frames") ? JsonUtil.optInt(obj, "frames", 0) : -1;
                listener.onDvrState(state, urgent, segments, frames);
            }
        } else if ("dvr.snapshot".equals(name)) {
            String path = JsonUtil.optString(obj, "path", "");
            if (!path.isEmpty()) {
                listener.onSnapshot(path);
            }
        } else if ("dvr.preview".equals(name)) {
            listener.onPreview(
                    JsonUtil.optString(obj, "state", ""),
                    JsonUtil.optString(obj, "message", ""),
                    JsonUtil.optInt(obj, "width", 0),
                    JsonUtil.optInt(obj, "height", 0),
                    JsonUtil.optInt(obj, "fps", 0));
        } else if ("dvr.push".equals(name)) {
            String state = JsonUtil.optString(obj, "state", "");
            if (!state.isEmpty()) {
                listener.onPushState(state);
            }
        } else if ("stats".equals(name)) {
            if (lastStats == null) {
                lastStats = new DvrStats();
            }
            lastStats.updateFromPushEvent(json);
            listener.onStats(lastStats);
        }
    }

    private static boolean isDvrEvent(String name) {
        if (name == null) {
            return false;
        }
        return name.startsWith("dvr.") || "stats".equals(name);
    }

    /**
     * 重连后先用 getStats()/getDvrState() 对齐当前状态。
     */
    private void alignState() {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                ICameraHubService svc = client.getService();
                if (svc == null) {
                    return;
                }
                String statsJson = null;
                int stateCode = -1;
                try {
                    statsJson = svc.getStats();
                    stateCode = svc.getDvrState();
                } catch (RemoteException e) {
                    Log.w(TAG, "align state failed", e);
                    return;
                }
                final String sj = statsJson;
                final int code = stateCode;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!connected) {
                            return;
                        }
                        if (sj != null && !sj.isEmpty()) {
                            DvrStats stats = DvrStats.parse(sj);
                            lastStats = stats;
                            listener.onStats(stats);
                            listener.onDvrState(DvrState.fromCode(stats.dvrState), false,
                                    stats.segments,
                                    (int) Math.min(Integer.MAX_VALUE, stats.frames));
                        } else if (code >= 0) {
                            listener.onDvrState(DvrState.fromCode(code), false, -1, -1);
                        }
                    }
                });
            }
        });
    }

    /**
     * HubError 错误码 -> 界面提示。
     */
    public static String describeError(int code) {
        switch (code) {
            case 0:
                return "成功";
            case -1:
                return "INVALID_ARG(-1) 参数非法（JSON/URL 为空、未 configure 就 start、坐标越界）";
            case -2:
                return "NOT_READY(-2) 服务/算法未就绪";
            case -3:
                return "BUSY(-3) 状态不允许（已在录制/推流/运行中）";
            case -4:
                return "UNSUPPORTED(-4) 当前产品/算法不支持";
            case -5:
                return "IO(-5) 存储/文件失败";
            case -6:
                return "TIMEOUT(-6) 超时";
            case -7:
                return "STATE(-7) 状态错误（未录制却 stop 等）";
            case -8:
                return "INTERNAL(-8) 内部错误";
            case -9:
                return "PERM(-9) 无权限";
            default:
                return "未知错误(" + code + ")";
        }
    }
}
