package com.eso.termuxconnector;

import android.content.Context;
import android.provider.Settings;

import java.lang.reflect.Method;

public final class ConnectorPrefs {

    public static final String KEY_ENABLED = "eso_conn_enabled";
    public static final String KEY_ANTI_OBSCURED = "eso_conn_anti_obscured";
    public static final String KEY_GBOARD_SPOOF = "eso_conn_gboard_spoof";
    public static final String KEY_NET_SNIFF = "eso_conn_net_sniff";
    public static final String KEY_NO_SECURE = "eso_conn_no_secure";
    public static final String KEY_BIO_BYPASS = "eso_conn_bio_bypass";
    public static final String KEY_FORCE_FOCUS = "eso_conn_force_focus";
    public static final String KEY_TOAST_CAPTURE = "eso_conn_toast_capture";
    public static final String KEY_STEALTH_ENV = "eso_conn_stealth_env";
    public static final String KEY_WEBVIEW_DEBUG = "eso_conn_webview_debug";

    private ConnectorPrefs() {}

    public static Context resolveAppContext() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method currentApp = atCls.getDeclaredMethod("currentApplication");
            Object app = currentApp.invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean isEnabled(Context ctx, String key, boolean defaultValue) {
        Context target = ctx != null ? ctx : resolveAppContext();
        if (target == null) {
            return defaultValue;
        }
        try {
            int def = defaultValue ? 1 : 0;
            return Settings.Global.getInt(target.getContentResolver(), key, def) == 1;
        } catch (Throwable ignored) {
            return defaultValue;
        }
    }

    public static boolean setEnabled(Context ctx, String key, boolean enabled) {
        int val = enabled ? 1 : 0;
        if (ctx != null) {
            try {
                if (Settings.Global.putInt(ctx.getContentResolver(), key, val)) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        try {
            Process p = Runtime.getRuntime().exec(
                    new String[]{"su", "-c", "settings put global " + key + " " + val});
            return p.waitFor() == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
