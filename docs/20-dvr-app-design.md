# 20 Camera Hub DVR App 对接与实现设计文档

> 目标：创建一个 Android 工程，对接设备上的 `camera-hub` 服务（Binder 服务名 `camerahub`），
> 先实现 DVR（行车记录仪）相关功能：配置、常规录制、急录、抓拍、推流、状态与统计、事件展示。
> 接口依据：根目录 `15-app-integration.md`，并结合当前设备实测结果核对。

---

## 1. 环境核实结论（2026-12-22 / 12-24 实测）

| 项 | 实测结果 |
|---|---|
| 设备 | `5063268e`，`van233_for_arm64`，Android 10（SDK 29） |
| 服务状态 | `init.svc.camera-hub-service = running`；`service list` 中存在 `camerahub: [com.camerahub.ICameraHubService]` |
| 服务名 | `camerahub`（`ICameraHubService` descriptor 为 `com.camerahub.ICameraHubService`） |
| 2026-12-24 推送版本 | `debug/` 下 `camera-hub-service`、`camera-hub-cli`、`camerahub_aidl_interface-cpp.so` 等与设备 `/system/bin`、`/system/lib64` sha256 完全一致；接口升级为 32 方法 |
| 能力 `getCapabilities()` | `{"productId":"unknown","cameras":[],"avmViewModes":[],"dvrPreview":true,"dvrRecord":true,"dvrPush":true,"dvrAudio":true,"dmsDetect":true,"protocolVersion":"1"}` |
| 当前 DVR 状态 | `getDvrState() = 0 (IDLE)`，`getStats()` 含 `dvr`、`push`、`preview`（2026-12-24 新增）、`dmsState`、`avmViewMode` |
| 设备端 Java AIDL 库 | 设备上**不存在**；仅 `debug/camerahub_aidl_interface-java.jar`（只含 `classes.dex`，含 32 方法接口）与 `debug/arm64/*.odex/.vdex` 参考产物 |
| 设备端调试工具 | `/system/bin/camera-hub-cli` 可用（含 `dvr preview`、`dms set-display-surface`、`avm set-display-surface`） |
| 默认录制策略 | `/vendor/etc/camerahub/record_policy.json`（未变化，见 §6.1） |
| 平台签名 | 设备 `/system/framework/framework-res.apk` 证书 SHA256 = `91:2B:FC:41:...:48`，与本地 `keystore/platform.keystore`（alias `platform`，口令 `android`）一致 |
| App 安装运行 | 通过 Gradle debug 构建、`adb install -r` 到 `/data/app/...`；依赖平台签名 + `sharedUserId="android.uid.system"` 运行于 `u:r:system_app:s0`、`userId=1000`，可直接访问 `camerahub` |
| 构建环境 | `ANDROID_HOME=/home/simon/Android/Sdk`；platforms：29/31/33/36.1；build-tools：30.0.3/34.0.0/36.1.0/37.0.0；JDK 21；Gradle 缓存含 7.4/7.5/7.6/7.6.3/8.x；AGP 缓存含 7.2.2/7.4.1/8.0.1/8.1.4/8.2.0（离线可编译） |

---

## 2. AIDL 接口还原（关键）

### 2.1 问题与结论

- 本机没有 AOSP 源码中的 `api/aidl/com/camerahub/*.aidl`，设备上也没有 Java 版接口产物；
- 因此工程中需要在 `src/main/aidl/com/camerahub/` **自带一份与设备二进制兼容的 AIDL 定义**；
- 已反汇编设备 `/system/lib64/camerahub_aidl_interface-cpp.so` 中的 `BpCameraHubService` 各方法，
  核对出每个方法的 Binder transaction code（`FIRST_CALL_TRANSACTION + N`），**AIDL 中方法声明顺序必须严格按下表**，
  否则 transaction code 错位，调用会串方法。

### 2.2 `ICameraHubCallback.aidl`

```aidl
package com.camerahub;

oneway interface ICameraHubCallback {
    void onEvent(String name, String json);
}
```

### 2.3 `ICameraHubService.aidl`（顺序不可调整，2026-12-24 build = 32 方法）

| code | 顺序 | 方法声明 | 备注 |
|---|---|---|---|
| 1 | 0 | `String getCapabilities();` | |
| 2 | 1 | `void registerCallback(ICameraHubCallback callback);` | |
| 3 | 2 | `void unregisterCallback(ICameraHubCallback callback);` | |
| 4 | 3 | `int setDvrSurface(in Surface surface);` | 2026-12-24 新增 |
| 5 | 4 | `int clearDvrSurface();` | 2026-12-24 新增 |
| 6 | 5 | `int configureDvr(String json);` | |
| 7 | 6 | `int startRecording();` | |
| 8 | 7 | `int stopRecording();` | |
| 9 | 8 | `int startUrgent();` | |
| 10 | 9 | `String snapshot();` | |
| 11 | 10 | `int startPush(String url, String json);` | |
| 12 | 11 | `int stopPush();` | |
| 13 | 12 | `int wormUp();` | |
| 14 | 13 | `int wormDown();` | |
| 15 | 14 | `int getDvrState();` | |
| 16 | 15 | `String getStats();` | |
| 17 | 16 | `int startDms(String paramsJson, boolean mockAlg);` | |
| 18 | 17 | `int stopDms();` | |
| 19 | 18 | `int setDmsSurface(int surfaceId);` | |
| 20 | 19 | `int setDmsDisplaySurface(in Surface surface);` | 2026-12-24 新增 |
| 21 | 20 | `int getDmsState();` | |
| 22 | 21 | `int setAvmSurface(int surfaceId);` | |
| 23 | 22 | `int setAvmDisplaySurface(in Surface surface);` | 2026-12-24 新增 |
| 24 | 23 | `int setAvmViewMode(int mode);` | |
| 25 | 24 | `int setAvmTouch(int action, float x, float y);` | |
| 26 | 25 | `int setAvmCarModel(String json);` | |
| 27 | 26 | `int setAvmCalibration(String json);` | |
| 28 | 27 | `int setAvmExtras(String json);` | |
| 29 | 28 | `int setAvmMock(boolean mock);` | |
| 30 | 29 | `int setCallLog(String path);` | |
| 31 | 30 | `String getAvmState();` | |
| 32 | 31 | `String getLastError();` | |

说明：
- 2026-12-22 旧 28 方法版本与 2026-12-24 推送版本事务码在 code 4 之后全部错位（`configureDvr` 旧 code 4 在新服务端是 `setDvrSurface`），旧 AIDL 会导致配置返回 `INVALID_ARG`、`getStats`/`getDvrState` 调用到 `wormDown`/`wormUp`；
- 支持 `out` 的只是 C++ 侧签名（如 `int*`、`String16*`），Java AIDL 按上表默认返回值即可；
- `ICameraHubCallback` 的 `onEvent` 事务码为 1，`oneway` 语义；
- `Surface` 参数为 `android.view.Surface`，SDK `framework.aidl` 已声明为 parcelable，AIDL 源中 `import android.view.Surface;`，工程需保留 `buildFeatures { aidl true }`；
- 服务端目前未做 UID/权限校验（`PERM=-9` 保留未用），App 侧自行控制入口。

---

## 3. 工程方案

### 3.1 构建配置（建议，待确认）

| 项 | 建议值 |
|---|---|
| 工程形态 | 独立 Gradle Android 应用（单 `app` 模块） |
| 包名 / 应用名 | `com.skyworth.car.camerahubdvr` / `CameraHubDvr`（已确认） |
| Gradle / AGP | Gradle 7.5（本地缓存）+ AGP 7.4.1（与邻近 `skyavm` 一致，离线可编译） |
| compileSdk / minSdk / targetSdk | `33` / `29` / `29`（设备为 Android 10） |
| 语言 | Java（与文档示例、邻近项目一致，避免引入 Kotlin 版本风险） |
| AIDL 目录 | `app/src/main/aidl/com/camerahub/`，按 §2 定义 |
| 签名 | 复用 `platform.keystore`（复制到工程 `keystore/platform.keystore`，alias `platform`，口令 `android`） |

### 3.2 获取服务（隐藏 API 处理）

`android.os.ServiceManager` 属于隐藏 API，普通 Android SDK 不可直接编译。方案：

1. 通过反射获取：
   ```java
   Class<?> sm = Class.forName("android.os.ServiceManager");
   Method get = sm.getDeclaredMethod("getService", String.class);
   IBinder binder = (IBinder) get.invoke(null, "camerahub");
   ICameraHubService svc = ICameraHubService.Stub.asInterface(binder);
   ```
2. 用 `binder.linkToDeath(deathRecipient, 0)` 监听服务重启；服务死亡后重新获取服务并重新注册回调；
3. 服务获取失败（返回 null / binder 为 null）时展示"服务未就绪"，定时重试。

### 3.3 回调与线程模型

- `ICameraHubCallback.Stub.onEvent(name, json)` 运行在 binder 回调线程，**立即返回**，通过主线程 `Handler` 投递到 UI/状态机处理；
- 事件是全局广播，按前缀过滤：DVR 只关心 `dvr.configured`、`dvr.state`、`dvr.snapshot`、`dvr.push`、`dvr.diagnostic`、`stats`；
- 所有控制方法放到单线程后台执行器（`stopRecording`/`stopPush` 可能阻塞至 10s，禁止在主线程调用）；
- UI 状态以 `dvr.state` / `dvr.push` 事件为主，配合 1s 定时 `getStats()` 刷新计数（frames/segments/bytes/push 统计）；
- 重连后先 `getDvrState()` / `getStats()` 对齐状态，再刷新 UI。

### 3.4 签名、SELinux 与部署（重要）

- 服务标签为 `system_special_native_service`，仅 `system_app`、`platform_app`、`platform_special_app`、`shell`、`system_server` 域允许 `find`、`call`；
- 普通安装的 App 属于 `untrusted_app`，**无法访问该服务**；
- 因此 APK 必须**使用平台签名**并作为**系统应用**部署（`/system/app/CameraHubDvr/CameraHubDvr.apk`，与设备平台证书一致）；
- 部署约束：不要使用 `adb install` 覆盖系统目录应用；由用户确认后按设备流程（push 到 `/system/app/...` 并重启或按用户习惯的流程）部署；
- 若后续在系统侧调整 sepolicy 允许私有域访问，则可不依赖系统应用目录（当前不采用）。

### 3.5 工程目录（计划）

```
camera_hub_dvr/
├── docs/
│   ├── 15-app-integration.md        # 原接口文档
│   └── 20-dvr-app-design.md         # 本文档
├── settings.gradle / build.gradle / gradle.properties
├── gradle/wrapper/...
├── keystore/platform.keystore       # 平台签名（复制自 skyavm）
└── app/
    ├── build.gradle
    ├── src/main/AndroidManifest.xml
    ├── src/main/aidl/com/camerahub/ICameraHubService.aidl
    ├── src/main/aidl/com/camerahub/ICameraHubCallback.aidl
    ├── src/main/java/com/skyworth/car/camerahubdvr/
    │   ├── MainActivity.java
    │   ├── service/CameraHubClient.java     # 获取服务/重连/回调注册/反射调用
    │   ├── service/DvrController.java       # DVR 业务封装（后台执行器 + 事件分发）
    │   ├── model/DvrState.java              # 状态机枚举与解析
    │   ├── model/DvrStats.java              # getStats JSON 模型
    │   ├── model/EventLogItem.java
    │   └── util/JsonUtil.java / Prefs.java
    └── src/main/res/...                     # 车机横屏布局与资源
```

---

## 4. DVR 功能设计

### 4.1 功能清单（一期）

| 功能 | 服务接口 | 说明 |
|---|---|---|
| 能力与连接状态 | `getCapabilities()` | 展示 `productId`、能力开关（含新增 `dvrPreview`）、连接状态 |
| 配置录制策略 | `configureDvr(json)` | 默认传 `"{}"` 使用基础策略；界面支持覆盖常用字段（如 `segment_seconds`、`watermark`、`output`），非法参数返回提示 |
| 开始常规录制 | `startRecording()` | 等待 `dvr.state=RECORDING`，展示状态 |
| 停止录制 | `stopRecording()` | 后台调用，最长等待约 10s；收到 `IDLE{segments,frames}` 后刷新 |
| 急录 | `startUrgent()` | 未录制时按急录启动（事件带 `"urgent":true`）；录制中调用则标记当前为急录 |
| 抓拍 | `snapshot()` | 返回 PNG 绝对路径，同时收到 `dvr.snapshot`；界面展示最近抓拍路径 |
| 推流 | `startPush(url, json)` / `stopPush()` | 可选推流 URL 与参数（默认 1280x720@25）；展示 `dvr.push` 状态与 `stats` |
| 实时预览 | `setDvrSurface(Surface)` / `clearDvrSurface()` | UI 增加 `SurfaceView`，随 Surface 生命周期/服务重连自动绑定与解绑；解析 `dvr.preview` 事件与 `stats.preview` 计数 |
| 状态查询 | `getDvrState()` / `getStats()` / `getLastError()` | 定时刷新，失败时显示 `getLastError()` 文本 |
| 事件日志 | 全部 DVR 相关事件 | 列表展示 时间 + 事件名 + JSON，最多保留 N 条 |

### 4.2 状态机与事件

```
IDLE(0) --configureDvr OK--> IDLE（配置完成）
IDLE --startRecording--> PREPARING(1) --> RECORDING(2)
RECORDING --stopRecording--> STOPPING(3) --> IDLE(0)  (事件带 segments/frames)
任意态 --启动失败--> ERROR(4)
急录：IDLE --startUrgent--> PREPARING/RECORDING（事件带 "urgent":true）
```

事件与 UI 映射：
- `dvr.state`：`state` + 可选 `urgent` + `segments/frames`（IDLE 时）→ 更新状态标签与急录标识；
- `dvr.snapshot`：`path` → 更新最近抓拍路径；
- `dvr.preview`：`state` / `message` / `width/height/fps` → 更新预览状态与覆盖提示；
- `dvr.push`：`STREAMING` / `STOPPED` → 更新推流状态；
- `stats`：`state/connected/frames_sent/total_sent/dropped/reconnects` → 更新推流统计；轮询 `getStats()` 同时刷新 `preview` 统计（`framesProduced/framesRendered/dropped/errors`）；
- `dvr.configured`：配置成功提示；
- `dvr.diagnostic`：记录到事件日志。

### 4.3 界面设计（车机横屏，单页）

```
┌────────────────────────────────────────────────────────────────────┐
│ Camera Hub DVR        [服务:已连接] [产品:unknown] [能力:DVR✓ 推流✓] │
├────────────────────────────────────────────────────────────────────┤
│ 状态卡片                                                            │
│  录制状态: ● RECORDING (急录)    段数: 2   帧数: 750   占用: 12.3 MB  │
│  推流状态: STREAMING  已发送: 120  重连: 0  丢弃: 0                  │
│  最近抓拍: /sdcard/dvr/capture_path/20261222_xxxx.png                │
├────────────────────────────────────────────────────────────────────┤
│ 操作区                                                              │
│  [配置使用默认策略] [开始录制] [停止录制] [急录] [抓拍]                │
│  推流 URL: [____________________________] [开始推流] [停止推流]       │
│  错误信息: (getLastError / 最近错误码)                                │
├────────────────────────────────────────────────────────────────────┤
│ 事件日志（可滚动）                                                   │
│  16:32:01 dvr.state {"state":"RECORDING"}                           │
│  16:32:05 dvr.snapshot {"path":"/sdcard/dvr/capture_path/..."}      │
└────────────────────────────────────────────────────────────────────┘
```

交互约束：
- 按钮状态随 `dvr.state` 联动（PREPARING/STOPPING 期间禁用冲突按钮）；
- 所有服务调用均有结果提示：成功 toast/状态栏，失败显示 `HubError` 含义（见 §5.5）+ `getLastError()`；
- 支持"刷新统计"手动触发。

### 4.4 关键流程时序

**启动**
1. `CameraHubClient.connect()` 获取服务 → 注册回调（`linkToDeath`）；
2. `getCapabilities()` 展示能力；
3. `getDvrState()` + `getStats()` 对齐当前状态；
4. 启动后默认不自动调用 `configureDvr`，由用户点击或勾选"启动后自动配置默认策略"（可选）。

**开始录制**
`configureDvr("{}")`（如尚未配置或用户要求）→ `startRecording()` → 收到 `dvr.state PREPARING` → `RECORDING`。

**停止录制**
后台调用 `stopRecording()` → 收到 `STOPPING` → `IDLE{segments,frames}` → 刷新统计。

**抓拍**
后台调用 `snapshot()` → 返回路径 & `dvr.snapshot` 事件 → 展示路径。

**推流**
`startPush(url, json)` → `dvr.push STREAMING` → 持续 `stats` 事件 → `stopPush()` → `dvr.push STOPPED`。

**服务重启**
`binderDied` → 标记断开、清空回调 → 延迟重连（1s/2s/5s 退避）→ 重新 `registerCallback` → 重新对齐状态。

### 4.5 错误码与提示映射

| 码 | 含义 | 界面提示建议 |
|---|---|---|
| 0 | OK | 成功 |
| -1 | INVALID_ARG | 参数非法（JSON/URL 为空、未 configure 就 start、坐标越界） |
| -2 | NOT_READY | 服务/算法未就绪 |
| -3 | BUSY | 已在录制/推流/运行中 |
| -4 | UNSUPPORTED | 当前产品/算法不支持 |
| -5 | IO | 存储/文件失败 |
| -6 | TIMEOUT | 超时 |
| -7 | STATE | 状态不允许（未录制却 stop 等） |
| -8 | INTERNAL | 内部错误 |
| -9 | PERM | 无权限（保留） |
| 异常 | `RemoteException` / binder 死亡 | 服务断开，触发重连 |

### 4.6 配置项与默认策略

当前设备 `/vendor/etc/camerahub/record_policy.json`：

```json
{
  "segment_seconds": 300,
  "max_segment_files": 0,
  "record_dir": "/sdcard/dvr/record_path/",
  "urgent_dir": "/sdcard/dvr/urgent_record_path/",
  "capture_dir": "/sdcard/dvr/capture_path/",
  "output": {"width": 2560, "height": 1600, "fps": 25},
  "storage_limit_mb": 2048,
  "keep_urgent": true,
  "min_free_mb": 256,
  "file_prefix": "dvr",
  "watermark": {"time": true, "speed": false, "gear": false, "turn_signal": false, "light": false}
}
```

App 默认 `configureDvr("{}")` 全部沿用基础策略；配置面板可选覆盖 `segment_seconds`、`watermark`、`output` 等字段（JSON 顶层键覆盖）。

---

## 5. 代码分层设计

| 类 | 职责 |
|---|---|
| `CameraHubClient` | 反射获取 `ServiceManager`、绑定 `ICameraHubService`、`linkToDeath`、回调代理注册/注销、重连退避 |
| `DvrController` | 单线程后台执行器封装所有 DVR 控制接口（含 `setDvrSurface`/`clearDvrSurface`），统一处理返回码/异常；事件解析与分发（含 `dvr.preview`）；1s 轮询 `getStats()` |
| `DvrState` / `DvrStats` / `Capabilities` | 状态枚举、事件与 stats JSON 解析（含 `preview` 节点）、能力字段（含 `dvrPreview`） |
| `MainActivity` | 车机横屏 UI，按钮绑定、状态卡片、`SurfaceView` 实时预览、事件日志列表、错误提示 |
| `JsonUtil` | JSON 安全解析辅助 |
| `EventLogItem` | 事件日志数据结构 |

依赖最小化：仅使用 Android SDK + `org.json`，不引入第三方库（避免网络/仓库问题，利于离线编译）。

---

## 6. 验证与验收

### 6.1 CLI 对照（设备上直接可跑）

```bash
adb shell camera-hub-cli capabilities
adb shell camera-hub-cli dvr configure '{}'
adb shell camera-hub-cli dvr start-recording
adb shell camera-hub-cli dvr snapshot
adb shell camera-hub-cli dvr start-urgent
adb shell camera-hub-cli dvr stats
adb shell camera-hub-cli dvr stop-recording
```

### 6.2 上机验证清单

1. 安装后 `adb shell dumpsys package <包名> | grep userId=` 应为 `1000`（system_app），签名与平台一致；
2. `adb logcat` 中确认 `camerahub` 连接成功、回调注册成功；
3. 功能逐项验证：配置 → 开始录制 → 状态变为 RECORDING → 抓拍成功生成 PNG → 急录事件 `urgent:true` → 停止录制 → IDLE 带 segments/frames；
4. 推流验证（RTSP URL 可用时）：`dvr.push STREAMING` + `stats` 帧计数增长 → 停止后 `STOPPED`；
5. 服务重启场景（`adb shell stop/start` 或置 `persist.sys.camerahub.enable` 触发）后 App 自动重连并恢复状态；
6. 错误场景：未 configure 就 start、重复 start（BUSY）、未录制 stop（STATE）等提示正确。

---

## 7. 里程碑与待确认项

### 7.1 里程碑

| 阶段 | 内容 | 产出 |
|---|---|---|
| M1（当前） | 对接设计文档 | 本文档 |
| M2 | 创建 Gradle 工程 + AIDL + 签名配置，空壳编译 | 可编译 APK |
| M3 | 服务连接层 + DVR 控制器（后台线程/重连/回调解析） | 单元可测逻辑 |
| M4 | 车机横屏 UI（状态卡片/按钮/日志/统计） | 可交互界面 |
| M5 | 编译 APK、设备部署与联调验证 | 验收记录 |

### 7.2 待确认项

1. ~~包名 / 应用名~~ 已确认：`com.skyworth.car.camerahubdvr` / `CameraHubDvr`；
2. 是否需要在"推流"之外再提供"覆盖配置面板"（如分段时长、分辨率、水印开关）；
3. 部署路径是否为 `/system/app/CameraHubDvr/CameraHubDvr.apk`，以及用户侧部署流程（push/重启/其他）；
4. 是否需要开机自启（`BOOT_COMPLETED`）或仅手动打开；
5. targetSdk 版本（建议 29 与设备一致，避免新版本后台/存储策略差异）。

---

## 8. 参考

- `docs/15-app-integration.md`（接口文档）
- `/vendor/etc/camerahub/record_policy.json`（设备默认策略）
- `/home/simon/Desktop/projects/6125/skyavm/`（邻近 Gravity 工程配置与平台签名参考）
- `/system/lib64/camerahub_aidl_interface-cpp.so`（AIDL 事务码核对来源）

---

## 9. 2026-12-24 更新记录

- 已按 2026-12-24 设备 build 将 `app/src/main/aidl/com/camerahub/ICameraHubService.aidl` 更新为 32 方法顺序（新增 `setDvrSurface` / `clearDvrSurface` / `setDmsDisplaySurface` / `setAvmDisplaySurface`，`Surface` 参数为 `android.view.Surface`）。
- `Capabilities` 增加 `dvrPreview`；`DvrStats` 增加 `preview` 统计解析；`DvrController` 增加预览 Surface 绑定接口与 `dvr.preview` 事件分发；`MainActivity` 增加 `SurfaceView` 实时预览面板（资源 id `previewSurface` / `previewOverlayText` / `previewStateText` / `previewStatsText`）。
- 上机验证（debug APK 重新安装后）：
  - 点击“配置默认策略”成功，事件 `dvr.configured {"ok":true}`；
  - 点击“开始录制”进入 `PREPARING → RECORDING`，UI 按钮联动正常；
  - 预览自动绑定 SurfaceView，收到 `dvr.preview {"state":"RUNNING","width":2560,"height":1600,"fps":25,"surfaceWidth":759,"surfaceHeight":324}`，随后因设备 EGL 报 `preview render failed: eglCreateImageKHR failed`，`getStats().preview` 中 `framesProduced` 增长而 `framesRendered=0, dropped/errors` 同步增长；
  - 通过 `persist.sys.camerahub.enable` 重启服务：App 自动重连，`alignState()` 正确对齐为 `IDLE`，并重新绑定预览 Surface 再次收到 `dvr.preview`；
  - 设备侧录制链路仍存在 `RecordingSession::Start: mr_session_get_input_surface ... requires a started session` 错误，`stopRecording` 返回 `STATE(-7)`，需服务端/环境侧继续排查（与 App AIDL 无关）。
- 注意：`debug/camerahub_aidl_interface-java.jar` 仅为 `classes.dex`，Gradle 工程使用源码 AIDL 编译；`debug/arm64` 为平台 odex/vdex 参考产物。
