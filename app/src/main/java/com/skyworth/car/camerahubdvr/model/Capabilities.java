package com.skyworth.car.camerahubdvr.model;

import com.skyworth.car.camerahubdvr.util.JsonUtil;

import org.json.JSONObject;

/**
 * getCapabilities() 返回的能力模型。
 */
public class Capabilities {

    public String productId = "unknown";
    public boolean dvrPreview;
    public boolean dvrRecord;
    public boolean dvrPush;
    public boolean dvrAudio;
    public boolean dmsDetect;
    public String protocolVersion = "";

    public static Capabilities parse(String json) {
        Capabilities caps = new Capabilities();
        JSONObject obj = JsonUtil.parseObject(json);
        caps.productId = JsonUtil.optString(obj, "productId", "unknown");
        caps.dvrPreview = JsonUtil.optBoolean(obj, "dvrPreview", false);
        caps.dvrRecord = JsonUtil.optBoolean(obj, "dvrRecord", false);
        caps.dvrPush = JsonUtil.optBoolean(obj, "dvrPush", false);
        caps.dvrAudio = JsonUtil.optBoolean(obj, "dvrAudio", false);
        caps.dmsDetect = JsonUtil.optBoolean(obj, "dmsDetect", false);
        caps.protocolVersion = JsonUtil.optString(obj, "protocolVersion", "");
        return caps;
    }
}
