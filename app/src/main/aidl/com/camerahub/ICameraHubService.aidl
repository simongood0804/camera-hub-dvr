package com.camerahub;

import com.camerahub.ICameraHubCallback;
import android.view.Surface;

// 方法声明顺序必须与设备端 camerahub_aidl_interface-cpp.so 的 transaction code 严格一致，
// 不可调整顺序（2026-12-24 设备 build：32 个方法，详见 docs/20-dvr-app-design.md §2.3）。
interface ICameraHubService {
    String getCapabilities();
    void registerCallback(ICameraHubCallback callback);
    void unregisterCallback(ICameraHubCallback callback);
    int setDvrSurface(in Surface surface);
    int clearDvrSurface();
    int configureDvr(String json);
    int startRecording();
    int stopRecording();
    int startUrgent();
    String snapshot();
    int startPush(String url, String json);
    int stopPush();
    int wormUp();
    int wormDown();
    int getDvrState();
    String getStats();
    int startDms(String paramsJson, boolean mockAlg);
    int stopDms();
    int setDmsSurface(int surfaceId);
    int setDmsDisplaySurface(in Surface surface);
    int getDmsState();
    int setAvmSurface(int surfaceId);
    int setAvmDisplaySurface(in Surface surface);
    int setAvmViewMode(int mode);
    int setAvmTouch(int action, float x, float y);
    int setAvmCarModel(String json);
    int setAvmCalibration(String json);
    int setAvmExtras(String json);
    int setAvmMock(boolean mock);
    int setCallLog(String path);
    String getAvmState();
    String getLastError();
}
