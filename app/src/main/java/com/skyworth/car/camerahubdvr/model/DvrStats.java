package com.skyworth.car.camerahubdvr.model;

import com.skyworth.car.camerahubdvr.util.JsonUtil;

import org.json.JSONObject;

/**
 * getStats() 返回及 stats 事件解析后的统计模型。
 */
public class DvrStats {

    // dvr
    public int dvrState;
    public int segments;
    public int urgentSegments;
    public long frames;
    public long bytes;
    public int snapshots;
    public int deleted;
    public boolean active;

    // push
    public String pushState = "";
    public long pushFramesSent;
    public long pushTotalSent;
    public long pushDropped;
    public long pushReconnects;
    public boolean pushActive;

    // preview
    public boolean previewActive;
    public int previewWidth;
    public int previewHeight;
    public int previewFps;
    public long previewFramesProduced;
    public long previewFramesRendered;
    public long previewDropped;
    public long previewErrors;

    // 其它
    public int dmsState;
    public int avmViewMode = -1;

    public static DvrStats parse(String json) {
        DvrStats stats = new DvrStats();
        stats.avmViewMode = -1;
        JSONObject root = JsonUtil.parseObject(json);

        JSONObject dvr = root.optJSONObject("dvr");
        if (dvr != null) {
            stats.dvrState = JsonUtil.optInt(dvr, "state", 0);
            stats.segments = JsonUtil.optInt(dvr, "segments", 0);
            stats.urgentSegments = JsonUtil.optInt(dvr, "urgentSegments", 0);
            stats.frames = JsonUtil.optLong(dvr, "frames", 0);
            stats.bytes = JsonUtil.optLong(dvr, "bytes", 0);
            stats.snapshots = JsonUtil.optInt(dvr, "snapshots", 0);
            stats.deleted = JsonUtil.optInt(dvr, "deleted", 0);
            stats.active = JsonUtil.optBoolean(dvr, "active", false);
        }

        JSONObject push = root.optJSONObject("push");
        if (push != null) {
            stats.pushState = JsonUtil.optString(push, "state", "");
            stats.pushFramesSent = JsonUtil.optLong(push, "framesSent", 0);
            stats.pushTotalSent = JsonUtil.optLong(push, "totalSent", 0);
            stats.pushDropped = JsonUtil.optLong(push, "dropped", 0);
            stats.pushReconnects = JsonUtil.optLong(push, "reconnects", 0);
            stats.pushActive = JsonUtil.optBoolean(push, "active", false);
        }

        JSONObject preview = root.optJSONObject("preview");
        if (preview != null) {
            stats.previewActive = JsonUtil.optBoolean(preview, "active", false);
            stats.previewWidth = JsonUtil.optInt(preview, "width", 0);
            stats.previewHeight = JsonUtil.optInt(preview, "height", 0);
            stats.previewFps = JsonUtil.optInt(preview, "fps", 0);
            stats.previewFramesProduced = JsonUtil.optLong(preview, "framesProduced", 0);
            stats.previewFramesRendered = JsonUtil.optLong(preview, "framesRendered", 0);
            stats.previewDropped = JsonUtil.optLong(preview, "dropped", 0);
            stats.previewErrors = JsonUtil.optLong(preview, "errors", 0);
        }

        stats.dmsState = JsonUtil.optInt(root, "dmsState", 0);
        stats.avmViewMode = JsonUtil.optInt(root, "avmViewMode", -1);
        return stats;
    }

    /**
     * 用推流过程 stats 事件更新推流相关字段。
     * 事件示例：{"state":"STREAMING","connected":true,"frames_sent":25,"total_sent":25,"dropped":0,"reconnects":0}
     */
    public void updateFromPushEvent(String json) {
        JSONObject obj = JsonUtil.parseObject(json);
        String state = JsonUtil.optString(obj, "state", "");
        if (!state.isEmpty()) {
            pushState = state;
        }
        if (obj.has("frames_sent")) {
            pushFramesSent = JsonUtil.optLong(obj, "frames_sent", pushFramesSent);
        }
        if (obj.has("total_sent")) {
            pushTotalSent = JsonUtil.optLong(obj, "total_sent", pushTotalSent);
        }
        if (obj.has("dropped")) {
            pushDropped = JsonUtil.optLong(obj, "dropped", pushDropped);
        }
        if (obj.has("reconnects")) {
            pushReconnects = JsonUtil.optLong(obj, "reconnects", pushReconnects);
        }
        if (obj.has("connected")) {
            pushActive = JsonUtil.optBoolean(obj, "connected", pushActive);
        }
    }
}
