package com.skyworth.car.camerahubdvr.model;

/**
 * DVR 录制状态机（与 ICameraHubService.getDvrState() 状态码及 dvr.state 事件一致）。
 */
public enum DvrState {
    IDLE(0, "IDLE"),
    PREPARING(1, "PREPARING"),
    RECORDING(2, "RECORDING"),
    STOPPING(3, "STOPPING"),
    ERROR(4, "ERROR");

    public final int code;
    public final String label;

    DvrState(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static DvrState fromCode(int code) {
        for (DvrState state : values()) {
            if (state.code == code) {
                return state;
            }
        }
        return ERROR;
    }

    /**
     * @return 无法识别的名称返回 null
     */
    public static DvrState fromName(String name) {
        if (name == null) {
            return null;
        }
        for (DvrState state : values()) {
            if (state.label.equalsIgnoreCase(name.trim())) {
                return state;
            }
        }
        return null;
    }
}
