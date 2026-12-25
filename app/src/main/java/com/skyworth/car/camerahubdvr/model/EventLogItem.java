package com.skyworth.car.camerahubdvr.model;

/**
 * 事件日志条目。
 */
public class EventLogItem {

    public final long timeMs;
    public final String name;
    public final String json;

    public EventLogItem(long timeMs, String name, String json) {
        this.timeMs = timeMs;
        this.name = name == null ? "" : name;
        this.json = json == null ? "" : json;
    }
}
