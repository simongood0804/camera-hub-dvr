package com.camerahub;

oneway interface ICameraHubCallback {
    void onEvent(String name, String json);
}
