package com.skyworth.car.camerahubdvr.util;

import org.json.JSONObject;

/**
 * JSON 安全解析辅助，解析失败时回退为空对象/默认值，避免上层频繁判空。
 */
public final class JsonUtil {

    private JsonUtil() {
    }

    public static JSONObject parseObject(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new JSONObject();
        }
        try {
            return new JSONObject(json);
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    public static String optString(JSONObject obj, String key, String defValue) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) {
            return defValue;
        }
        Object value = obj.opt(key);
        return value == null ? defValue : String.valueOf(value);
    }

    public static int optInt(JSONObject obj, String key, int defValue) {
        if (obj == null) {
            return defValue;
        }
        return obj.optInt(key, defValue);
    }

    public static long optLong(JSONObject obj, String key, long defValue) {
        if (obj == null) {
            return defValue;
        }
        return obj.optLong(key, defValue);
    }

    public static boolean optBoolean(JSONObject obj, String key, boolean defValue) {
        if (obj == null) {
            return defValue;
        }
        return obj.optBoolean(key, defValue);
    }
}
