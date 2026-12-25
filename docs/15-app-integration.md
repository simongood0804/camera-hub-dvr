# 15 上层应用对接接口说明（DMS / AVM / DVR）

> 本文对上位应用（Java/Kotlin App、系统服务、C++ 客户端）说明 camera-hub 的实际对外 Binder 接口。
> 接口定义以 `api/aidl/com/camerahub/*.aidl` 为准（v1 已冻结：扁平控制方法 + 单回调 `onEvent`），
> `docs/10-api.md` §3~§7 的 `openSession/IAvmSession/IDmsSession/IDvrSession` 为早期设计草案，**未落地**，不要按草案对接。
> 参考客户端：`camera-hub-cli`（`tools/cli/main.cpp`），可用它先在设备上验证每个调用。
>
> **2026-12-24 更新**：设备推送版本已将 `ICameraHubService` 扩展为 **32 个方法**（新增 4 个 Surface 输出接口，事务码顺序见 `docs/20-dvr-app-design.md §2.3`），并新增 `dvrPreview` 能力、`preview` 统计、`dvr.preview` / `dms.preview` 事件。使用旧版 28 方法 AIDL 会因 Binder transaction code 错位导致 DVR/DMS/AVM 调用全部失败，务必按当前顺序更新。

---

## 1. 对接准备

### 1.1 AIDL 与模块依赖

| 项 | 值 |
|---|---|
| AIDL 包名 | `com.camerahub` |
| 接口 | `com.camerahub.ICameraHubService`（控制）、`com.camerahub.ICameraHubCallback`（事件，`oneway`） |
| AIDL 源 | `packages/services/Car/evs/camera-hub/api/aidl/com/camerahub/`（设备 2026-12-24 build 为 32 方法，含 `android.view.Surface` 参数） |
| Java 依赖模块 | `camerahub_aidl_interface-java` |
| C++ 依赖模块 | `camerahub_aidl_interface-cpp`（头文件 `com/camerahub/ICameraHubService.h`） |
| Binder 服务名 | `camerahub` |

App 的 `Android.bp` 参考：
```bp
android_app {
    name: "MyDvrApp",
    srcs: ["src/**/*.java"],
    libs: ["camerahub_aidl_interface-java"],   // 平台 App 用 libs；若是 static java lib 依赖可改 static_libs
    platform_apis: true,
}
```

### 1.2 获取服务

Java / Kotlin：
```java
import android.os.ServiceManager;
import com.camerahub.ICameraHubService;

ICameraHubService svc = ICameraHubService.Stub.asInterface(
        ServiceManager.getService("camerahub"));
if (svc == null) throw new IllegalStateException("camerahub service not found");
```

C++（可参考 `tools/cli/main.cpp`）：
```cpp
auto binder = android::defaultServiceManager()->getService(android::String16("camerahub"));
auto svc = com::camerahub::ICameraHubService::asInterface(binder);
```

### 1.3 SELinux

服务标签为 `system_special_native_service`（`device/coolwell/common/sepolicy/vendor/service_contexts`）。
当前只有 `system_app`、`platform_app`、`platform_special_app`、`shell`、`system_server` 域允许 `find`。
若你的 App 是其他 `sepolicy` 域（如自研 `platform_special_app` 之外的私有域），需要申请：
```
allow <your_domain> system_special_native_service:service_manager find;
allow <your_domain> <binder_device>:binder { call transfer };   # 常规 binder 调用权限
```
另外当前服务端**未做 UID/权限校验**（`PERM` 错误码保留未用），不要依赖服务端鉴权，请在 App 侧自行控制入口。

### 1.4 回调注册（事件通道）

```java
ICameraHubCallback cb = new ICameraHubCallback.Stub() {
    @Override public void onEvent(String name, String json) {
        // 运行在 binder 回调线程；不要阻塞，不要同步回调 service 方法
        handler.post(() -> dispatchEvent(name, json));
    }
};
svc.registerCallback(cb);     // 全局注册，与 DVR/DMS/AVM 是否启动无关，可注册多个回调
...
svc.unregisterCallback(cb);   // App 退出/销毁时必须注销，避免泄漏
```

注意：
- 回调是 `oneway`，服务不保证事件到达顺序与调用返回严格同步（控制方法内的状态事件通常是同步发出的，但回调在线程池中执行）。
- 事件是**全局广播**：所有已注册回调都会收到全部事件（`dvr.*`、`dms.*`、`avm.*`、`stats`），没有 session 概念，App 需按事件名过滤。
- 服务重启（init 拉起）后旧回调对象失效，App 需监听 binder 死亡并重新获取服务 + 重新注册回调。
- 事件可能在多个线程触发：控制方法调用线程、属性监听线程（500ms 轮询）、DMS 算法回调线程、推流线程。

---

## 2. 通用约定

### 2.1 返回值（`HubError`）

控制方法分两类：
- 返回 `int`：`0` 成功，负数错误码；
- 返回 `String`（如 `getStats`/`getAvmState`）：成功返回 JSON；失败返回空串，具体原因用 `String getLastError()` 获取（最近一次错误文本，非结构化）。

错误码定义（`core/base/result.h`）：

| 值 | 名称 | 含义 |
|---|---|---|
| 0 | `OK` | 成功 |
| -1 | `INVALID_ARG` | 参数非法（JSON 解析失败、url 为空、坐标越界、未 configure 就 start 等） |
| -2 | `NOT_READY` | 依赖未就绪（算法未加载、SDK 初始化失败等） |
| -3 | `BUSY` | 状态不允许（重复启动、正在录制/推流/运行） |
| -4 | `UNSUPPORTED` | 产品/算法不支持（无 AVM/DMS 算法配置、不支持的 viewMode、wormUp 等） |
| -5 | `IO` | 文件/存储失败 |
| -6 | `TIMEOUT` | 超时 |
| -7 | `STATE` | 状态错误（未在录制却 stop、未推流却 stopPush 等） |
| -8 | `INTERNAL` | 内部错误 |
| -9 | `PERM` | 无权限（预留，当前未使用） |

> `ICameraHubService` 的方法本身通常返回 `Binder Status ok`，业务错误在 `int` 出参里返回；只有 binder 通信本身失败才会抛异常/`RemoteException`（Java）。

### 2.2 `getCapabilities()`

返回能力 JSON（字符串）：
```json
{
  "productId": "tn0c",
  "cameras": [],
  "avmViewModes": [16],
  "dvrPreview": true,
  "dvrRecord": true,
  "dvrPush": true,
  "dvrAudio": true,
  "dmsDetect": true,
  "protocolVersion": "1"
}
```
- `avmViewModes`：来自 `/vendor/etc/camerahub/algorithm.json` 的 `avm.view_modes[].id`，App 只能传这些 id 给 `setAvmViewMode`。
- `dvrPreview`：2026-12-24 build 新增，表示支持通过 `setDvrSurface(Surface)` 输出预览。
- 当前 `cameras` 为空数组（未暴露相机列表），各能力位固定为 `true`。

---

## 3. 回调事件总表

`ICameraHubCallback.onEvent(String name, String json)` 中 `json` 均为 JSON 对象字符串。

| 事件名 | 触发时机 | payload 示例 / 字段 |
|---|---|---|
| `dvr.configured` | `configureDvr` 成功 | `{"ok":true}` |
| `dvr.state` | DVR 录制状态变化 | `{"state":"PREPARING"}`、`{"state":"PREPARING","urgent":true}`、`{"state":"RECORDING"}`、`{"state":"RECORDING","urgent":true}`、`{"state":"STOPPING"}`、`{"state":"IDLE","segments":2,"frames":750}`、`{"state":"ERROR"}` |
| `dvr.snapshot` | `snapshot()` 成功保存抓拍图 | `{"path":"/sdcard/dvr/capture_path/20261222_...png"}` |
| `dvr.push` | 推流开始/停止 | `{"state":"STREAMING"}`、`{"state":"STOPPED"}` |
| `dvr.diagnostic` | `camera_map.dvr.diagnostic` 配置的属性变化 | `{"key":"<配置键>","property":"persist.xxx","value":"1"}` |
| `dvr.preview` | DVR 预览输出状态变化（`setDvrSurface` / `clearDvrSurface` / 渲染异常） | `{"state":"RUNNING","width":2560,"height":1600,"fps":25,"surfaceWidth":759,"surfaceHeight":324}`、`{"state":"ERROR","message":"..."}`、`{"state":"IDLE"}` |
| `stats` | 推流过程统计（由推流回调触发，非固定周期） | `{"state":"CONNECTING\|STREAMING\|...","connected":true,"frames_sent":25,"total_sent":25,"dropped":0,"reconnects":0}` |
| `dms.state` | DMS 算法状态变化 | `{"state":"RUNNING"}`、`{"state":"IDLE"}`、`{"state":"ERROR"}` |
| `dms.preview` | DMS 预览输出状态变化（`setDmsDisplaySurface`） | `{"state":"RUNNING","width":...,"height":...,"fps":...}`、`{"state":"IDLE"}` 等 |
| `dms.result` | DMS 算法上报检测结果 | `{"timestampMs":1766376000000,"resultCode":0,"payload":{...}}` |
| `dms.trigger` | 触发属性 `persist.sys.addw.state` / `persist.sys.ddaw.state` / `sys.special.uuid` 变化 | `{"addw":"true","ddaw":"false","uuid":"..."}`（只含已知的键） |
| `avm.event` | AVM 视图/触控/算法切换/输出 Surface 变化 | `{"event":"viewMode","mode":16}`、`{"event":"touch"}`、`{"event":"algorithmChanged","value":"avm_algorithm_falcon"}`、`{"event":"displaySurface","state":"RUNNING"}` / `{"event":"displaySurface","state":"CLEARED"}` |

---

## 4. DVR 接口（预览/录制/抓拍/推流）

### 4.1 方法一览

| 方法 | 返回 | 说明 |
|---|---|---|
| `int configureDvr(String json)` | 0 / INVALID_ARG / BUSY / 存储初始化错误 | 合并配置到 `record_policy` 基础策略并初始化存储；录制中返回 `BUSY`；成功后发 `dvr.configured` |
| `int startRecording()` | 0 / INVALID_ARG（未 configure）/ BUSY（已录制）/ 其他 | 开始常规录制；事件 `PREPARING → RECORDING`，失败 `ERROR` |
| `int stopRecording()` | 0 / STATE（未在录制） | 结束当前录制（等待收尾，最长阻塞约 10s）；事件 `STOPPING → IDLE{segments,frames}` |
| `int startUrgent()` | 0 / INVALID_ARG / BUSY... | 急录：未录制时按急录启动（事件带 `"urgent":true`）；已在录制时把当前录制标为急录并立即返回 |
| `String snapshot()` | 图片绝对路径 / 空串（失败查 `getLastError`） | 抓拍一张 PNG 存到 `capture_dir`；同时发 `dvr.snapshot` |
| `int startPush(String url, String json)` | 0 / INVALID_ARG / BUSY / 其他 | 独立推流（与录制互不影响），`url` 必填；成功后发 `dvr.push STREAMING`，过程发 `stats` |
| `int stopPush()` | 0 / STATE（未在推流） | 停止推流；事件 `dvr.push STOPPED` |
| `int setDvrSurface(Surface surface)` | 0 / INVALID_ARG / 其他 | 绑定 DVR 预览输出 `android.view.Surface`（2026-12-24 新增）；渲染成功/失败通过 `dvr.preview` 上报 |
| `int clearDvrSurface()` | 0 | 解除 DVR 预览输出 Surface（2026-12-24 新增） |
| `int wormUp()` | `UNSUPPORTED` | 当前版本未实现 WORM 预热 |
| `int wormDown()` | 0 | 空实现 |
| `int getDvrState()` | 状态码 | 0=IDLE、1=PREPARING、2=RECORDING、3=STOPPING、4=ERROR |
| `String getStats()` | JSON 字符串 | 见 §4.5 |

### 4.2 `configureDvr(json)` 配置格式

服务端以 `/vendor/etc/camerahub/record_policy.json` 为基础，`json` 中的**顶层键覆盖**基础配置；传 `""` 或 `"{}"` 表示全部使用基础配置。示例：

```java
String cfg = "{"
  + "\"segment_seconds\": 300,"
  + "\"record_dir\": \"/sdcard/dvr/record_path/\","
  + "\"urgent_dir\": \"/sdcard/dvr/urgent_record_path/\","
  + "\"capture_dir\": \"/sdcard/dvr/capture_path/\","
  + "\"output\": {\"width\": 2560, \"height\": 1600, \"fps\": 25},"
  + "\"bitrate_kbps\": 8000,"
  + "\"storage_limit_mb\": 2048,"
  + "\"min_free_mb\": 256,"
  + "\"keep_urgent\": true,"
  + "\"file_prefix\": \"dvr\","
  + "\"watermark\": {\"time\": true, \"speed\": true, \"gear\": true, \"turn_signal\": true, \"light\": true}"
  + "}";
int rc = svc.configureDvr(cfg);
```

字段说明（与 `config/dvr/record_policy.json` 一致）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `segment_seconds` | int | 单段时长（秒），到时自动切段 |
| `max_segment_files` | int | 最大分段文件数（0=不限，由容量策略控制） |
| `record_dir` | string | 常规录像目录 |
| `urgent_dir` | string | 急录目录 |
| `capture_dir` | string | 抓拍目录 |
| `output.width/height/fps` | int | 录制分辨率/帧率（默认 2560x1600@25） |
| `bitrate_kbps` | int | 码率 kbps（可选） |
| `storage_limit_mb` | int | 录像占用上限 |
| `min_free_mb` | int | 最低剩余空间 |
| `keep_urgent` | bool | 清理时保留急录 |
| `file_prefix` | string | 文件名前缀 |
| `watermark` | object | OSD 水印开关（time/speed/gear/turn_signal/light） |
| `product` | string | 产品名（配置里给出时 `getCapabilities().productId` 使用） |

> 具体存储行为由 `StorageManager` 按上述策略执行；非法 JSON 返回 `INVALID_ARG`。

### 4.3 状态机与事件时序

```
IDLE(0) --configureDvr OK--> (configured, 仍为 IDLE)
IDLE --startRecording/startUrgent--> PREPARING(1) --> RECORDING(2)
RECORDING --stopRecording--> STOPPING(3) --> IDLE(0)   // 事件带 segments/frames
任意态 --启动失败--> ERROR(4)
```

推荐时序：
```java
svc.configureDvr(cfg);            // 等待 dvr.configured（或直接看返回值）
svc.startRecording();             // 等 dvr.state RECORDING
// ...
String path = svc.snapshot();     // 直接拿到路径；也会收到 dvr.snapshot
svc.startPush("rtsp://...", "{\"width\":1280,\"height\":720,\"fps\":25,\"bitrate\":2000000}");
// ...
svc.stopPush();
svc.stopRecording();              // 最多等待约 10s，收 IDLE 事件后即结束
```

`startPush` 的 `json` 可选字段（均可省略）：`width`、`height`、`fps`、`bitrate`（单位 bps）。默认 1280x720@25。

### 4.4 诊断事件

`/vendor/etc/camerahub/camera_map.json` 中 `dvr.diagnostic` 可配置 `{"<key>": "<property名>"}`；
对应属性变化时会收到 `dvr.diagnostic` 事件（首次读取为初始快照，不触发事件）。

### 4.5 `getStats()` 返回

```json
{
  "dvr": {"state": 2, "segments": 1, "urgentSegments": 0, "frames": 750,
          "bytes": 12345678, "snapshots": 1, "deleted": 0, "active": true},
  "push": {"state": "STREAMING", "framesSent": 120, "totalSent": 120,
           "reconnects": 0, "active": true},
  "preview": {"active": true, "width": 2560, "height": 1600, "fps": 25,
              "framesProduced": 100, "framesRendered": 100, "dropped": 0, "errors": 0},
  "dmsState": 0,
  "avmViewMode": 16
}
```
`dvr.state` 为 §4.1 的状态码；`push.state` 为推流状态字符串；`preview` 为 2026-12-24 新增的预览统计；`dmsState` 见 §5.1；`avmViewMode` 为最近一次成功的 viewMode（未设置时为 -1）。

---

## 5. DMS 接口（检测 + 事件）

### 5.1 方法一览

| 方法 | 返回 | 说明 |
|---|---|---|
| `int startDms(String paramsJson, boolean mockAlg)` | 0 / BUSY（已在运行）/ UNSUPPORTED（无算法配置）/ 其他 | 加载 DMS 算法 so（按 `persist.sys.dms.algorithm` 或配置默认选择）、初始化、启动；成功后发 `dms.state RUNNING` |
| `int stopDms()` | 0 | 停止并卸载算法；若之前在运行会发 `dms.state IDLE` |
| `int setDmsSurface(int surfaceId)` | 0 | 保存 DMS 预览输出 surfaceId（`*_surfaceId` 见 §7 注意事项） |
| `int setDmsDisplaySurface(Surface surface)` | 0 / 其他 | 绑定 DMS 预览输出 `android.view.Surface`（2026-12-24 新增，事件 `dms.preview`） |
| `int getDmsState()` | 状态码 | 0=IDLE、1=RUNNING、2=ERROR |

`startDms` 两次调用之间必须先 `stopDms`，否则返回 `BUSY`。

### 5.2 `paramsJson` 与触发属性

- `paramsJson` 为**透传**给 DMS 算法的参数 JSON（`dms_set_params`），格式由算法 so 决定；App 不需要传时传 `"{}"` 或 `""`。
- 服务自身还会向算法透传两类数据：
  1. **车辆信号**（每次 VHAL 信号变化时以 `dms_set_params` 下发）：
     ```json
     {"gear":"P","gearValid":true,"speed":0.0,"speedValid":true,
      "turnSignal":"off","light":"off","doorFl":0,"steerAngle":0.00}
     ```
  2. **触发属性变化**（`persist.sys.addw.state`、`persist.sys.ddaw.state`、`sys.special.uuid`），聚合后下发并广播 `dms.trigger` 事件：
     ```json
     {"addw":"false","ddaw":"false","uuid":""}
     ```
- `persist.sys.dms.algorithm` 变化时，若 DMS 正在运行且非 mock，服务会自动重启算法（事件序列 `dms.state IDLE` → `RUNNING` 或 `ERROR`）。

### 5.3 `dms.result` 事件

```json
{
  "timestampMs": 1766376000123,
  "resultCode": 0,
  "payload": {"seq": 1, "event": "distraction", "code": 0}
}
```
- `timestampMs`：算法产出结果的时间戳（ms）。
- `resultCode`：算法返回码（0 正常）。
- `payload`：算法上报的 `payload_json`（不是合法 JSON 对象或为空时为 `{}`）。

**结果写回车辆属性**：若 `vehicle_signals.json` 配置了 `dms_outputs`（如 `state`、`valid` 等），服务会把 `payload` 中的同名整型字段（缺省时 `state`=`resultCode`、`valid`=1）写回对应属性（`VehicleSignalHub::write`），详见 `docs/06-vehicle.md`。

### 5.4 示例

```java
svc.registerCallback(cb);
int rc = svc.startDms("{}", false);      // mock 算法传 true 便于无真实算法验证
// 等待 dms.state RUNNING，之后持续收到 dms.result
// 退出时：
svc.stopDms();
```

CLI 验证：
```bash
camera-hub-cli --callbacks dms start --params '{}' --mock-alg
camera-hub-cli dms state
camera-hub-cli --callbacks dms stop
```

---

## 6. AVM 接口（环视显示 + 交互）

### 6.1 方法一览

| 方法 | 返回 | 说明 |
|---|---|---|
| `int setAvmSurface(int surfaceId)` | 0 / 算法加载错误 | 绑定/清除显示输出 surface 记录（保存 surfaceId 并**懒加载** AVM 算法） |
| `int setAvmDisplaySurface(Surface surface)` | 0 / 其他 | 绑定 AVM 实际显示输出 `android.view.Surface`（2026-12-24 新增，事件 `avm.event displaySurface`） |
| `int setAvmViewMode(int mode)` | 0 / UNSUPPORTED（mode 不在 `view_modes`）/ 其他 | 切换视图；成功发 `avm.event {"event":"viewMode","mode":N}` |
| `int setAvmTouch(int action, float x, float y)` | 0 / INVALID_ARG / 其他 | 触控透传给算法；成功发 `avm.event {"event":"touch"}` |
| `int setAvmCarModel(String json)` | 0 / 其他 | 车模配置，JSON 原样透传算法 `avm_set_car_model` |
| `int setAvmCalibration(String json)` | 0 / 其他 | 标定参数，JSON 原样透传算法 `avm_set_calibration` |
| `int setAvmExtras(String json)` | 0 / 其他 | 预留扩展；**当前实现与 `setAvmCarModel` 走同一通道** |
| `int setAvmMock(boolean mock)` | 0 | 切 mock 算法（`/system/lib64/libcamerahub_mock_avm.so`），若已加载会先卸载，下次调用重新加载 |
| `int setCallLog(String path)` | 0 | 调试用：设置算法调用日志文件（对 AVM/DMS 生效，便于验证 mock so 的调用序列） |
| `String getAvmState()` | JSON 字符串 | 见 §6.4 |
| `String getLastError()` | 文本 | 最近一次错误信息（所有模块共用） |

### 6.2 参数约定

- `setAvmViewMode(mode)`：`mode` 必须是 `getCapabilities().avmViewModes` 里的值（`algorithm.json` 的 `avm.view_modes[].id`，例如当前产品缺省只有 `16` = `2d_front`）。不支持返回 `UNSUPPORTED`。
- `setAvmTouch(action, x, y)`：
  - `action`：`0`=DOWN、`1`=MOVE、`2`=UP、`3`=CANCEL；
  - `x`、`y`：归一化坐标，范围 `[0.0, 1.0]`，越界返回 `INVALID_ARG`。
- `setAvmCarModel(json)` / `setAvmCalibration(json)`：服务不解析内容，原样传给算法 so；JSON 格式以对应算法产品定义为准（例如 `{"model":"...","color":"...","transparent":false}` 之类，具体键值请与算法供应商确认）。传非法字符串不影响服务，由算法返回错误码。
- AVM 算法**懒加载**：首次调用 `setAvmSurface` / `setAvmViewMode` / `setAvmTouch` / `setAvmCarModel` / `setAvmCalibration` / `setAvmExtras` 时加载，路径按 `persist.sys.avm.algorithm` → `algorithm.json` 的 `property_value_map` → `default` → 第一个 module 选择；没有配置时返回 `UNSUPPORTED`。
- 车辆信号由服务自动订阅并推给算法（`avm_vehicle_signals`），App 无需也不能传：
  ```json
  {"gear":"P","gearValid":true,"speed":0.0,"speedValid":true,
   "turnSignal":"off","light":"off","doorFl":0,"steerAngle":0.00}
  ```
- `persist.sys.avm.algorithm` 变化时：若算法已加载，会卸载并按新值重新加载、恢复之前的 `viewMode`，广播 `avm.event {"event":"algorithmChanged","value":"avm_algorithm_x"}`。

### 6.3 事件

| 事件 | payload |
|---|---|
| 视图切换成功 | `{"event":"viewMode","mode":16}` |
| 触控调用成功 | `{"event":"touch"}` |
| 算法属性切换 | `{"event":"algorithmChanged","value":"avm_algorithm_falcon"}` |

### 6.4 `getAvmState()` 返回

```json
{
  "viewMode": 16,
  "is3d": false,
  "ready": true,
  "loaded": true,
  "mock": false,
  "surfaceId": -1,
  "vehicleSignals": {"gear": "P", "speed": 0.0}
}
```
- `ready`：至少成功切过一次视图；`loaded`：算法 so 已加载；`mock`：是否 mock 模式；`surfaceId`：最近一次 `setAvmSurface` 传入值（初始 -1）。

### 6.5 示例

```java
svc.getCapabilities();                       // 取 avmViewModes
svc.setAvmSurface(surfaceId);
svc.setAvmViewMode(16);                      // 事件 viewMode
svc.setAvmTouch(0, 0.5f, 0.5f);              // DOWN
svc.setAvmTouch(2, 0.5f, 0.5f);              // UP
svc.setAvmCarModel("{\"model\":\"suv\"}");
String state = svc.getAvmState();
```

CLI 验证：
```bash
camera-hub-cli --callbacks avm state
camera-hub-cli --callbacks avm set-surface 0
camera-hub-cli --callbacks avm set-view-mode 16
camera-hub-cli --callbacks avm touch 1 0.5 0.5
camera-hub-cli --callbacks avm set-car-model '{"model":"suv"}'
camera-hub-cli --callbacks avm set-calibration '{"calib":"/vendor/etc/avmconfig/..."}'
```

---

## 7. 当前实现注意事项（对接前必读）

1. **没有 session / 多实例**：服务是单实例全局状态，同一时刻只能有一个 DVR 录制、一个推流、一个 DMS 运行；多 App 同时调用会互相影响（DVR 冲突返回 `BUSY`，DMS 冲突返回 `BUSY`），请由车机侧统一由一个 App/服务管理。
2. **Surface 输出**：2026-12-24 设备版本新增 `setDvrSurface(Surface)` / `clearDvrSurface()`、`setDmsDisplaySurface(Surface)`、`setAvmDisplaySurface(Surface)`，服务端通过 DisplaySink/EGL 渲染到 App 传入的 `android.view.Surface`（对应事件 `dvr.preview` / `dms.preview` / `avm.event displaySurface`）。旧的 `setAvmSurface(int)` / `setDmsSurface(int)` 仍保留，主要保存 `surfaceId` 回显（`getAvmState` 的 `surfaceId`），不是实际出图接口。App 侧使用 `SurfaceView` 的 `SurfaceHolder.getSurface()` 绑定，Surface 销毁时必须调用 clear 接口。
3. **视频源与录制/预览链路**：2026-12-24 设备版本已包含 EVS/camera cache（logcat 中 `CH-CAMERA`、`CH-DVR`、`CH-PREVIEW`）。当前测试机上 `startRecording` 能进入 `RECORDING`，但服务端 session 启动失败：`mr_session_get_input_surface: ... GetInputSurface requires a started session`，导致 `frames=0`、`stopRecording` 返回 `STATE(-7)`；`setDvrSurface` 可进入 `dvr.preview RUNNING`，但渲染报 `preview render failed: eglCreateImageKHR failed`（`framesProduced` 增长而 `framesRendered=0, dropped/errors` 同步增长）。真实录制/预览验收前需服务端/环境侧确认这两个问题。
4. **DMS 算法 so**：当前配置里 DMS 的 `so` 路径（如 `/system/lib64/lib_wrapper_tx_eu_van233.so`）与实际打包库名（带 `_lhd`/`_rhd` 后缀、`lib_wrapper_tx_gb_van233`）不一致，真实 DMS 算法 `dlopen` 会失败；mock 不受影响。联调真实 DMS 前需先修配置或补后缀逻辑。
5. **mock 算法库**：2026-12-24 设备 `/system/lib64` 已存在 `libcamerahub_mock_avm.so` / `libcamerahub_mock_dms.so`；仍建议使用前确认与当前 build 匹配。
6. **`setCallLog`**：仅调试用途，写入算法调用的文本日志，正式 App 不要调用。
7. **App 侧建议**：控制方法尽量在后台线程调用（`stopRecording` 会阻塞等待最多 10s、`stopPush` 最多约 10s），避免阻塞主线程；回调 `onEvent` 尽快返回，业务处理切到自己的 Handler/线程。

---

## 8. 快速自测流程（上机）

```bash
adb shell getprop init.svc.camera-hub-service        # 应为 running
adb shell getprop persist.sys.camerahub.enable       # 置 0 可临时停用服务

camera-hub-cli capabilities                           # 能力/avmViewModes
camera-hub-cli --callbacks dvr configure '{}'
camera-hub-cli --callbacks dvr start-recording
camera-hub-cli --callbacks dvr snapshot
camera-hub-cli --callbacks dvr stop-recording
camera-hub-cli dvr stats

camera-hub-cli --callbacks dms start --params '{}'
camera-hub-cli --callbacks dms stop

camera-hub-cli --callbacks avm set-view-mode 16
camera-hub-cli --callbacks avm state
```
事件以 `EVENT <name> <json>` 形式打印，与 App 回调收到的 `(name, json)` 完全一致。

---

## 9. 2026-12-24 设备接口变更（32 方法）

- `ICameraHubService` 新增 4 个方法：`setDvrSurface(Surface)`、`clearDvrSurface()`、`setDmsDisplaySurface(Surface)`、`setAvmDisplaySurface(Surface)`；插入位置导致事务码整体变化，**完整顺序表见 `docs/20-dvr-app-design.md §2.3`**。
- `debug/camerahub_aidl_interface-java.jar` 仅包含 `classes.dex`（平台 `libs` 用的 dex jar），Gradle 工程应直接同步 `ICameraHubService.aidl` 源码（`android.view.Surface` 已在 SDK `framework.aidl` 声明为 parcelable）。
- 当前设备实测：App 使用 32 方法 AIDL 后 `configureDvr` 成功并收到 `dvr.configured`，`startRecording` 收到 `PREPARING → RECORDING`，`setDvrSurface(SurfaceView Surface)` 收到 `dvr.preview RUNNING`；服务重启后自动重连并重新绑定 Surface、状态对齐正常。设备侧遗留问题见 §7 第 3 条。
