package com.skyworth.car.camerahubdvr.service;

import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.util.Log;

import com.camerahub.ICameraHubCallback;
import com.camerahub.ICameraHubService;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * camera-hub 服务连接层：
 * - 通过反射 ServiceManager 获取 Binder 服务（隐藏 API，普通 SDK 不可直接编译）；
 * - linkToDeath 监听服务重启，断开后按 1s/2s/5s 退避自动重连；
 * - 注册 ICameraHubCallback 并将回调事件投递到主线程；
 * - 控制方法的实际调用由 DvrController 在后台线程执行。
 */
public class CameraHubClient {

    private static final String TAG = "CameraHubDvr";
    public static final String SERVICE_NAME = "camerahub";
    private static final int[] RETRY_DELAYS_MS = {1000, 2000, 5000};

    public interface Listener {
        void onConnected(String capabilitiesJson);

        void onDisconnected(String reason);

        void onEvent(String name, String json);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private Listener listener;
    private volatile ICameraHubService service;
    private IBinder binder;
    private ICameraHubCallback callback;
    private boolean started;
    private boolean released;
    private int retryIndex;

    private final Runnable connectRunnable = new Runnable() {
        @Override
        public void run() {
            if (released) {
                return;
            }
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    doConnect();
                }
            });
        }
    };

    private final IBinder.DeathRecipient deathRecipient = new IBinder.DeathRecipient() {
        @Override
        public void binderDied() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    handleDeath();
                }
            });
        }
    };

    public void start(Listener listener) {
        this.listener = listener;
        this.started = true;
        this.released = false;
        this.retryIndex = 0;
        mainHandler.removeCallbacks(connectRunnable);
        mainHandler.post(connectRunnable);
    }

    public void release() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                released = true;
                started = false;
                mainHandler.removeCallbacks(connectRunnable);
                listener = null;
                worker.execute(new Runnable() {
                    @Override
                    public void run() {
                        cleanup();
                    }
                });
                worker.shutdown();
            }
        });
    }

    public ICameraHubService getService() {
        return service;
    }

    public boolean isConnected() {
        return service != null;
    }

    private void doConnect() {
        if (released) {
            return;
        }
        IBinder b = resolveBinder();
        if (b == null) {
            onConnectFailed("camerahub 服务未找到");
            return;
        }
        ICameraHubService svc = ICameraHubService.Stub.asInterface(b);
        if (svc == null) {
            onConnectFailed("ICameraHubService 转换失败");
            return;
        }

        ICameraHubCallback cb = new ICameraHubCallback.Stub() {
            @Override
            public void onEvent(final String name, final String json) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!released && listener != null) {
                            listener.onEvent(name, json);
                        }
                    }
                });
            }
        };

        try {
            b.linkToDeath(deathRecipient, 0);
        } catch (RemoteException e) {
            onConnectFailed("linkToDeath 失败: " + e.getMessage());
            return;
        }

        try {
            svc.registerCallback(cb);
            String caps = svc.getCapabilities();
            synchronized (this) {
                this.binder = b;
                this.callback = cb;
                this.service = svc;
                this.retryIndex = 0;
            }
            final String capsJson = caps == null ? "" : caps;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (!released && listener != null) {
                        listener.onConnected(capsJson);
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "connect camerahub failed", t);
            try {
                b.unlinkToDeath(deathRecipient, 0);
            } catch (Throwable ignored) {
                // binder 可能已死亡
            }
            onConnectFailed("注册回调失败: " + t.getMessage());
        }
    }

    private void onConnectFailed(final String reason) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (released) {
                    return;
                }
                if (listener != null) {
                    listener.onDisconnected(reason);
                }
                scheduleRetry();
            }
        });
    }

    private void handleDeath() {
        if (released) {
            return;
        }
        cleanup();
        retryIndex = 0;
        if (listener != null) {
            listener.onDisconnected("服务已断开");
        }
        scheduleRetry();
    }

    private void scheduleRetry() {
        if (released || !started) {
            return;
        }
        int delay = RETRY_DELAYS_MS[Math.min(retryIndex, RETRY_DELAYS_MS.length - 1)];
        retryIndex++;
        mainHandler.removeCallbacks(connectRunnable);
        mainHandler.postDelayed(connectRunnable, delay);
    }

    private synchronized void cleanup() {
        if (callback != null && service != null) {
            try {
                service.unregisterCallback(callback);
            } catch (Throwable ignored) {
                // 服务已死亡时注销会失败，忽略
            }
        }
        if (binder != null) {
            try {
                binder.unlinkToDeath(deathRecipient, 0);
            } catch (Throwable ignored) {
                // ignore
            }
        }
        callback = null;
        binder = null;
        service = null;
    }

    /**
     * 通过反射获取 camerahub 的 Binder。
     */
    private static IBinder resolveBinder() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getDeclaredMethod("getService", String.class);
            Object result = get.invoke(null, SERVICE_NAME);
            return result instanceof IBinder ? (IBinder) result : null;
        } catch (Throwable t) {
            Log.w(TAG, "resolve camerahub binder failed", t);
            return null;
        }
    }
}
