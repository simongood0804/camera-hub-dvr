package com.skyworth.car.camerahubdvr.util;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 轻量本地配置：记住上次推流 URL / 参数等，便于下次打开直接使用。
 */
public class Prefs {

    private static final String NAME = "camerahub_dvr";
    private static final String KEY_PUSH_URL = "push_url";
    private static final String KEY_PUSH_PARAMS = "push_params";
    private static final String KEY_CONFIG_JSON = "config_json";

    public static final String DEFAULT_PUSH_PARAMS =
            "{\"width\":1280,\"height\":720,\"fps\":25}";

    private final SharedPreferences sp;

    public Prefs(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public String getPushUrl() {
        return sp.getString(KEY_PUSH_URL, "");
    }

    public void setPushUrl(String url) {
        sp.edit().putString(KEY_PUSH_URL, url == null ? "" : url).apply();
    }

    public String getPushParams() {
        return sp.getString(KEY_PUSH_PARAMS, DEFAULT_PUSH_PARAMS);
    }

    public void setPushParams(String params) {
        sp.edit().putString(KEY_PUSH_PARAMS, params == null ? "" : params).apply();
    }

    public String getConfigJson() {
        return sp.getString(KEY_CONFIG_JSON, "{}");
    }

    public void setConfigJson(String configJson) {
        sp.edit().putString(KEY_CONFIG_JSON, configJson == null ? "{}" : configJson).apply();
    }
}
