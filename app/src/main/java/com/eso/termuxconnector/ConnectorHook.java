package com.eso.termuxconnector;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

import io.github.libxposed.api.XposedModule;

public class ConnectorHook extends XposedModule {

    private static final String TAG = "TermuxConnector";
    private static final String TERMUX_PKG = "com.termux";
    private static final String GBOARD_PKG = "com.google.android.inputmethod.latin";
    private static final String GBOARD_IME = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME";

    public ConnectorHook() {}

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage()) {
            return;
        }
        String pkg = param.getPackageName();
        if (pkg == null || isExcludedPackage(pkg)) {
            return;
        }
        String procName = getCurrentProcessName(pkg);
        boolean isMainProcess = pkg.equals(procName);
        ClassLoader cl = param.getClassLoader();
        Log.i(TAG, "Attaching TermuxConnector to " + pkg + " (proc=" + procName + ")");

        hookActivityLifecycle(pkg, isMainProcess);
        hookAntiObscured();
        hookAntiFlagSecure();
        hookGboardSpoof();
        hookNetworkSniffer(cl);
    }

    private static String getCurrentProcessName(String fallback) {
        try {
            return android.app.Application.getProcessName();
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static boolean isExcludedPackage(String pkg) {
        return "android".equals(pkg)
                || TERMUX_PKG.equals(pkg)
                || pkg.startsWith("com.eso.")
                || pkg.startsWith("com.android.systemui")
                || pkg.startsWith("com.transsion.")
                || "com.google.android.permissioncontroller".equals(pkg)
                || "com.android.permissioncontroller".equals(pkg);
    }

    private void hookActivityLifecycle(String pkg, boolean isMainProcess) {
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            hook(onResume).intercept(chain -> {
                Object res = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof Activity) {
                        SocketBridgeServer.setTopActivity((Activity) self);
                        if (isMainProcess) {
                            SocketBridgeServer.ensureStarted(pkg);
                        }
                    }
                } catch (Throwable ignored) {}
                return res;
            });

            Method onDestroy = Activity.class.getDeclaredMethod("onDestroy");
            hook(onDestroy).intercept(chain -> {
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof Activity) {
                        SocketBridgeServer.clearTopActivity((Activity) self);
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "Activity lifecycle hook failed for " + pkg, t);
        }
    }

    private void hookAntiObscured() {
        try {
            Method getFlags = MotionEvent.class.getDeclaredMethod("getFlags");
            hook(getFlags).intercept(chain -> {
                Object res = chain.proceed();
                try {
                    if (res instanceof Integer
                            && ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_ANTI_OBSCURED, true)) {
                        int flags = (Integer) res;
                        return flags & ~0x3;
                    }
                } catch (Throwable ignored) {}
                return res;
            });

            Method filterTouch = View.class.getDeclaredMethod(
                    "onFilterTouchEventForSecurity", MotionEvent.class);
            hook(filterTouch).intercept(chain -> {
                try {
                    if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_ANTI_OBSCURED, true)) {
                        return Boolean.TRUE;
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "Anti-Obscured hook failed", t);
        }
    }

    private void hookAntiFlagSecure() {
        try {
            Method setFlags = Window.class.getDeclaredMethod("setFlags", int.class, int.class);
            hook(setFlags).intercept(chain -> {
                try {
                    List<Object> args = chain.getArgs();
                    if (args != null && args.size() >= 2
                            && ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NO_SECURE, true)) {
                        int flags = (Integer) args.get(0);
                        int mask = (Integer) args.get(1);
                        if ((flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                            args.set(0, flags & ~WindowManager.LayoutParams.FLAG_SECURE);
                        }
                        if ((mask & WindowManager.LayoutParams.FLAG_SECURE) != 0
                                && (flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                            // Clear FLAG_SECURE bit from flags while keeping mask
                            args.set(0, flags & ~WindowManager.LayoutParams.FLAG_SECURE);
                        }
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });

            Method setSecure = SurfaceView.class.getDeclaredMethod("setSecure", boolean.class);
            hook(setSecure).intercept(chain -> {
                try {
                    List<Object> args = chain.getArgs();
                    if (args != null && !args.isEmpty()
                            && Boolean.TRUE.equals(args.get(0))
                            && ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NO_SECURE, true)) {
                        args.set(0, Boolean.FALSE);
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "Anti-FLAG_SECURE hook failed", t);
        }
    }

    private void hookGboardSpoof() {
        try {
            Method getString = Settings.Secure.class.getDeclaredMethod(
                    "getString", ContentResolver.class, String.class);
            hook(getString).intercept(chain -> {
                try {
                    List<Object> args = chain.getArgs();
                    if (args != null && args.size() > 1
                            && "default_input_method".equals(args.get(1))
                            && ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_GBOARD_SPOOF, true)) {
                        return GBOARD_IME;
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });

            Method getEnabledImes = InputMethodManager.class.getDeclaredMethod("getEnabledInputMethodList");
            hook(getEnabledImes).intercept(chain -> {
                Object res = chain.proceed();
                try {
                    if (res instanceof List<?>
                            && ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_GBOARD_SPOOF, true)) {
                        for (Object item : (List<?>) res) {
                            if (item instanceof InputMethodInfo) {
                                InputMethodInfo imi = (InputMethodInfo) item;
                                if (TERMUX_PKG.equals(imi.getPackageName())) {
                                    patchImeAsGboard(imi);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                return res;
            });
        } catch (Throwable t) {
            Log.w(TAG, "Gboard spoof hook failed", t);
        }
    }

    private static void patchImeAsGboard(InputMethodInfo imi) {
        try {
            ServiceInfo si = imi.getServiceInfo();
            if (si != null) {
                si.packageName = GBOARD_PKG;
                if (si.applicationInfo != null) {
                    si.applicationInfo.packageName = GBOARD_PKG;
                    si.applicationInfo.flags |= ApplicationInfo.FLAG_SYSTEM;
                }
            }
            Field fId = InputMethodInfo.class.getDeclaredField("mId");
            fId.setAccessible(true);
            fId.set(imi, GBOARD_IME);
        } catch (Throwable ignored) {}
    }

    private void hookNetworkSniffer(ClassLoader cl) {
        try {
            Method getIn = HttpURLConnection.class.getMethod("getInputStream");
            hook(getIn).intercept(chain -> {
                try {
                    if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NET_SNIFF, false)) {
                        Object self = chain.getThisObject();
                        if (self instanceof HttpURLConnection) {
                            HttpURLConnection conn = (HttpURLConnection) self;
                            URL u = conn.getURL();
                            SocketBridgeServer.addNetLog(conn.getRequestMethod(),
                                    u != null ? u.toString() : "", null, "HttpURLConnection");
                        }
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        try {
            Class<?> realCallCls = Class.forName("okhttp3.internal.connection.RealCall", false, cl);
            Method reqMethod = realCallCls.getDeclaredMethod("request");
            reqMethod.setAccessible(true);
            Method execMethod = realCallCls.getDeclaredMethod("execute");
            hook(execMethod).intercept(chain -> {
                Object resp = chain.proceed();
                int code = -1;
                if (resp != null) {
                    try {
                        code = (Integer) resp.getClass().getMethod("code").invoke(resp);
                    } catch (Throwable ignored) {}
                }
                logOkHttpCall(chain.getThisObject(), reqMethod, "execute:" + code);
                return resp;
            });
            for (Method m : realCallCls.getDeclaredMethods()) {
                if ("enqueue".equals(m.getName()) && m.getParameterCount() == 1) {
                    hook(m).intercept(chain -> {
                        logOkHttpCall(chain.getThisObject(), reqMethod, "enqueue");
                        return chain.proceed();
                    });
                    break;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void logOkHttpCall(Object call, Method reqMethod, String mode) {
        try {
            if (call == null || !ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NET_SNIFF, false)) {
                return;
            }
            Object req = reqMethod.invoke(call);
            if (req != null) {
                Method mUrl = req.getClass().getMethod("url");
                Method mMethod = req.getClass().getMethod("method");
                Object urlObj = mUrl.invoke(req);
                Object methodObj = mMethod.invoke(req);
                JSONObject hdrMap = new JSONObject();
                try {
                    Method mHeaders = req.getClass().getMethod("headers");
                    Object hdrs = mHeaders.invoke(req);
                    if (hdrs != null) {
                        int sz = (Integer) hdrs.getClass().getMethod("size").invoke(hdrs);
                        Method mName = hdrs.getClass().getMethod("name", int.class);
                        Method mVal = hdrs.getClass().getMethod("value", int.class);
                        for (int i = 0; i < sz; i++) {
                            hdrMap.put(String.valueOf(mName.invoke(hdrs, i)),
                                    String.valueOf(mVal.invoke(hdrs, i)));
                        }
                    }
                } catch (Throwable ignored) {}
                SocketBridgeServer.addNetLog(
                        String.valueOf(methodObj),
                        String.valueOf(urlObj),
                        hdrMap,
                        "OkHttp:" + mode);
            }
        } catch (Throwable ignored) {}
    }
}
