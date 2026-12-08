package com.eso.termuxconnector;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.MediaDrm;
import android.net.Uri;
import android.net.http.SslError;
import android.net.wifi.WifiInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;

public class ConnectorHook extends XposedModule {

    private static final String TAG = "TermuxConnector";
    private static final String TERMUX_PKG = "com.termux";
    private static final String GBOARD_PKG = "com.google.android.inputmethod.latin";
    private static final String GBOARD_IME = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME";
    private static final Map<HttpURLConnection, JSONObject> URL_CONN_HEADERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, BiometricState> BIO_STATES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Toast, String> TOAST_TEXTS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final AtomicBoolean WEBVIEW_DEBUG_SET = new AtomicBoolean(false);
    private static volatile Boolean bioBypassOverride = null;
    private static volatile Boolean focusSpoofOverride = null;
    private static volatile Boolean stealthEnvOverride = null;
    private static volatile Boolean noAnimOverride = null;
    private static volatile Boolean sslUnpinOverride = null;
    private static volatile boolean canvasSniffEnabled = false;
    private static final int MAX_CANVAS_LOGS = 150;
    private static final Deque<JSONObject> CANVAS_LOGS = new ArrayDeque<>();

    private static final class BiometricState {
        final Executor executor;
        final Object callback;

        BiometricState(Executor executor, Object callback) {
            this.executor = executor;
            this.callback = callback;
        }
    }

    public static void setBioBypassOverride(Boolean enabled) {
        bioBypassOverride = enabled;
    }

    public static Boolean getBioBypassOverride() {
        return bioBypassOverride;
    }

    public static boolean isBioBypassEnabled() {
        Boolean ov = bioBypassOverride;
        if (ov != null) {
            return ov;
        }
        return ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_BIO_BYPASS, true);
    }

    public static void setFocusSpoofOverride(Boolean enabled) {
        focusSpoofOverride = enabled;
    }

    public static Boolean getFocusSpoofOverride() {
        return focusSpoofOverride;
    }

    public static boolean isFocusSpoofEnabled() {
        Boolean ov = focusSpoofOverride;
        if (ov != null) {
            return ov;
        }
        return ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_FORCE_FOCUS, true);
    }

    public static void setStealthEnvOverride(Boolean enabled) {
        stealthEnvOverride = enabled;
    }

    public static Boolean getStealthEnvOverride() {
        return stealthEnvOverride;
    }

    public static boolean isStealthEnvEnabled() {
        Boolean ov = stealthEnvOverride;
        if (ov != null) {
            return ov;
        }
        return ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_STEALTH_ENV, true);
    }

    public static void setNoAnimOverride(Boolean enabled) {
        noAnimOverride = enabled;
    }

    public static Boolean getNoAnimOverride() {
        return noAnimOverride;
    }

    public static boolean isNoAnimEnabled() {
        Boolean ov = noAnimOverride;
        if (ov != null) {
            return ov;
        }
        return ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NO_ANIM, true);
    }

    public static void setSslUnpinOverride(Boolean enabled) {
        sslUnpinOverride = enabled;
    }

    public static Boolean getSslUnpinOverride() {
        return sslUnpinOverride;
    }

    public static boolean isSslUnpinEnabled() {
        Boolean ov = sslUnpinOverride;
        if (ov != null) {
            return ov;
        }
        return ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_SSL_UNPIN, false);
    }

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
        hookBiometricBypass(cl);
        hookFocusAndInteractiveSpoof();
        hookToastCapture();
        hookStealthEnv();
        hookWebViewDebug();
        hookNoAnim();
        hookInstallerSpoof(pkg);
        hookSslUnpinning(cl);
        hookCanvasTextSniffer();
        hookDeviceFaker(cl, pkg);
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
            Method setProp = HttpURLConnection.class.getMethod("setRequestProperty", String.class, String.class);
            hook(setProp).intercept(chain -> {
                try {
                    if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NET_SNIFF, false)) {
                        Object self = chain.getThisObject();
                        List<Object> args = chain.getArgs();
                        if (self instanceof HttpURLConnection && args != null && args.size() >= 2) {
                            HttpURLConnection conn = (HttpURLConnection) self;
                            JSONObject hdrs = URL_CONN_HEADERS.computeIfAbsent(conn, k -> new JSONObject());
                            hdrs.put(String.valueOf(args.get(0)), String.valueOf(args.get(1)));
                        }
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });

            Method getIn = HttpURLConnection.class.getMethod("getInputStream");
            hook(getIn).intercept(chain -> {
                try {
                    if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NET_SNIFF, false)) {
                        Object self = chain.getThisObject();
                        if (self instanceof HttpURLConnection) {
                            HttpURLConnection conn = (HttpURLConnection) self;
                            URL u = conn.getURL();
                            int code = -1;
                            try { code = conn.getResponseCode(); } catch (Throwable ignored) {}
                            JSONObject hdrs = URL_CONN_HEADERS.remove(conn);
                            SocketBridgeServer.addNetLog(conn.getRequestMethod(),
                                    u != null ? u.toString() : "", hdrs, null, null,
                                    code >= 0 ? ("HttpURLConnection:" + code) : "HttpURLConnection");
                        }
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        try {
            Method shouldIntercept = WebViewClient.class.getDeclaredMethod(
                    "shouldInterceptRequest", WebView.class, WebResourceRequest.class);
            hook(shouldIntercept).intercept(chain -> {
                try {
                    if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NET_SNIFF, false)) {
                        List<Object> args = chain.getArgs();
                        if (args != null && args.size() >= 2 && args.get(1) instanceof WebResourceRequest) {
                            WebResourceRequest req = (WebResourceRequest) args.get(1);
                            JSONObject hdrs = new JSONObject();
                            Map<String, String> rHeaders = req.getRequestHeaders();
                            if (rHeaders != null) {
                                for (Map.Entry<String, String> e : rHeaders.entrySet()) {
                                    hdrs.put(e.getKey(), e.getValue());
                                }
                            }
                            SocketBridgeServer.addNetLog(
                                    req.getMethod(),
                                    req.getUrl() != null ? req.getUrl().toString() : "",
                                    hdrs, null, null, "WebView");
                        }
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        boolean hookedCallServer = false;
        try {
            Class<?> callServerCls = Class.forName("okhttp3.internal.http.CallServerInterceptor", false, cl);
            Class<?> chainCls = Class.forName("okhttp3.Interceptor$Chain", false, cl);
            Method intercept = callServerCls.getDeclaredMethod("intercept", chainCls);
            Method chainReq = chainCls.getMethod("request");
            hook(intercept).intercept(chain -> {
                Object resp = chain.proceed();
                try {
                    if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NET_SNIFF, false)) {
                        List<Object> args = chain.getArgs();
                        Object req = (args != null && !args.isEmpty()) ? chainReq.invoke(args.get(0)) : null;
                        logOkHttpReqResp(req, resp, cl, "OkHttp");
                    }
                } catch (Throwable ignored) {}
                return resp;
            });
            hookedCallServer = true;
        } catch (Throwable ignored) {}

        if (!hookedCallServer) {
            try {
                Class<?> realCallCls = Class.forName("okhttp3.internal.connection.RealCall", false, cl);
                Method reqMethod = realCallCls.getDeclaredMethod("request");
                reqMethod.setAccessible(true);
                Method execMethod = realCallCls.getDeclaredMethod("execute");
                hook(execMethod).intercept(chain -> {
                    Object resp = chain.proceed();
                    try {
                        if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NET_SNIFF, false)) {
                            Object req = reqMethod.invoke(chain.getThisObject());
                            logOkHttpReqResp(req, resp, cl, "OkHttp:execute");
                        }
                    } catch (Throwable ignored) {}
                    return resp;
                });
                for (Method m : realCallCls.getDeclaredMethods()) {
                    if ("enqueue".equals(m.getName()) && m.getParameterCount() == 1) {
                        hook(m).intercept(chain -> {
                            try {
                                if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_NET_SNIFF, false)) {
                                    Object req = reqMethod.invoke(chain.getThisObject());
                                    logOkHttpReqResp(req, null, cl, "OkHttp:enqueue");
                                }
                            } catch (Throwable ignored) {}
                            return chain.proceed();
                        });
                        break;
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void logOkHttpReqResp(Object req, Object resp, ClassLoader cl, String prefix) {
        try {
            if (req == null) {
                return;
            }
            Object urlObj = req.getClass().getMethod("url").invoke(req);
            Object methodObj = req.getClass().getMethod("method").invoke(req);
            JSONObject hdrMap = new JSONObject();
            try {
                Object hdrs = req.getClass().getMethod("headers").invoke(req);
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

            String reqBodyStr = null;
            try {
                Object body = req.getClass().getMethod("body").invoke(req);
                if (body != null) {
                    long len = (Long) body.getClass().getMethod("contentLength").invoke(body);
                    if (len >= 0 && len <= 65536) {
                        Class<?> bufCls = Class.forName("okio.Buffer", false, cl);
                        Object buf = bufCls.getDeclaredConstructor().newInstance();
                        Class<?> sinkCls = Class.forName("okio.BufferedSink", false, cl);
                        body.getClass().getMethod("writeTo", sinkCls).invoke(body, buf);
                        reqBodyStr = String.valueOf(bufCls.getMethod("readUtf8").invoke(buf));
                    }
                }
            } catch (Throwable ignored) {}

            int code = -1;
            String respBodyStr = null;
            if (resp != null) {
                try {
                    code = (Integer) resp.getClass().getMethod("code").invoke(resp);
                    Object peeked = resp.getClass().getMethod("peekBody", long.class).invoke(resp, 4096L);
                    if (peeked != null) {
                        respBodyStr = String.valueOf(peeked.getClass().getMethod("string").invoke(peeked));
                    }
                } catch (Throwable ignored) {}
            }

            String note = code >= 0 ? (prefix + ":" + code) : prefix;
            SocketBridgeServer.addNetLog(
                    String.valueOf(methodObj),
                    String.valueOf(urlObj),
                    hdrMap,
                    reqBodyStr,
                    respBodyStr,
                    note);
        } catch (Throwable ignored) {}
    }

    /**
     * Hooks non-crypto BiometricPrompt.authenticate(...) overloads so automation can
     * bypass app-level biometric gates (e.g. expo-local-authentication) when enabled,
     * while leaving CryptoObject/TEE-bound calls untouched.
     */
    private void hookBiometricBypass(ClassLoader cl) {
        hookAndroidXBiometricPrompt(cl);
        hookFrameworkBiometricPrompt();
    }

    private void hookAndroidXBiometricPrompt(ClassLoader cl) {
        try {
            Class<?> promptCls = Class.forName("androidx.biometric.BiometricPrompt", false, cl);
            Class<?> callbackCls = Class.forName("androidx.biometric.BiometricPrompt$AuthenticationCallback", false, cl);
            Class<?> promptInfoCls = Class.forName("androidx.biometric.BiometricPrompt$PromptInfo", false, cl);
            Class<?> resultCls = Class.forName("androidx.biometric.BiometricPrompt$AuthenticationResult", false, cl);

            for (Constructor<?> ctor : promptCls.getDeclaredConstructors()) {
                hook(ctor).intercept(chain -> {
                    Object res = chain.proceed();
                    try {
                        Object instance = chain.getThisObject();
                        List<Object> args = chain.getArgs();
                        if (instance != null && args != null) {
                            Executor exec = null;
                            Object cb = null;
                            for (Object arg : args) {
                                if (arg instanceof Executor) {
                                    exec = (Executor) arg;
                                } else if (arg != null && callbackCls.isInstance(arg)) {
                                    cb = arg;
                                }
                            }
                            if (cb != null) {
                                BIO_STATES.put(instance, new BiometricState(exec, cb));
                            }
                        }
                    } catch (Throwable ignored) {}
                    return res;
                });
            }

            Method authMethod = promptCls.getDeclaredMethod("authenticate", promptInfoCls);
            hook(authMethod).intercept(chain -> {
                if (!isBioBypassEnabled()) {
                    return chain.proceed();
                }
                BiometricState state = BIO_STATES.get(chain.getThisObject());
                if (state == null || state.callback == null) {
                    return chain.proceed();
                }
                if (dispatchBiometricSuccess(state.executor, state.callback, resultCls)) {
                    Log.i(TAG, "Bypassed non-crypto androidx BiometricPrompt.authenticate");
                    return null;
                }
                return chain.proceed();
            });
        } catch (ClassNotFoundException ignored) {
            // App does not bundle androidx.biometric
        } catch (Throwable t) {
            Log.w(TAG, "androidx BiometricPrompt hook failed", t);
        }
    }

    private void hookFrameworkBiometricPrompt() {
        try {
            Class<?> promptCls = Class.forName("android.hardware.biometrics.BiometricPrompt");
            Class<?> callbackCls = Class.forName("android.hardware.biometrics.BiometricPrompt$AuthenticationCallback");
            Class<?> resultCls = Class.forName("android.hardware.biometrics.BiometricPrompt$AuthenticationResult");

            Method authMethod = promptCls.getDeclaredMethod(
                    "authenticate",
                    CancellationSignal.class,
                    Executor.class,
                    callbackCls);
            hook(authMethod).intercept(chain -> {
                if (!isBioBypassEnabled()) {
                    return chain.proceed();
                }
                List<Object> args = chain.getArgs();
                if (args == null || args.size() < 3) {
                    return chain.proceed();
                }
                Executor exec = args.get(1) instanceof Executor ? (Executor) args.get(1) : null;
                Object cb = args.get(2);
                if (cb != null && dispatchBiometricSuccess(exec, cb, resultCls)) {
                    Log.i(TAG, "Bypassed non-crypto framework BiometricPrompt.authenticate");
                    return null;
                }
                return chain.proceed();
            });
        } catch (ClassNotFoundException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "framework BiometricPrompt hook failed", t);
        }
    }

    private static boolean dispatchBiometricSuccess(Executor executor, Object callback, Class<?> resultCls) {
        try {
            Object authResult = buildDummyAuthResult(resultCls);
            if (authResult == null) {
                return false;
            }
            Method onSucceeded = findMethodRecursive(
                    callback.getClass(), "onAuthenticationSucceeded", resultCls);
            if (onSucceeded == null) {
                return false;
            }
            onSucceeded.setAccessible(true);
            Runnable task = () -> {
                try {
                    onSucceeded.invoke(callback, authResult);
                } catch (Throwable t) {
                    Log.w(TAG, "onAuthenticationSucceeded invoke failed", t);
                }
            };
            if (executor != null) {
                executor.execute(task);
            } else {
                new Handler(Looper.getMainLooper()).post(task);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "dispatchBiometricSuccess failed", t);
            return false;
        }
    }

    private static Object buildDummyAuthResult(Class<?> resultCls) {
        for (Constructor<?> c : resultCls.getDeclaredConstructors()) {
            try {
                c.setAccessible(true);
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 0) {
                    return c.newInstance();
                } else if (p.length == 1 && !p[0].isPrimitive()) {
                    return c.newInstance(new Object[]{null});
                } else if (p.length == 2 && !p[0].isPrimitive() && p[1] == int.class) {
                    return c.newInstance(null, 2);
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static Method findMethodRecursive(Class<?> cls, String name, Class<?>... paramTypes) {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                return cur.getDeclaredMethod(name, paramTypes);
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    /**
     * Keeps headless Virtual Display & SCREEN_STEALTH apps active by spoofing
     * window focus and PowerManager interactive/screen-on state.
     */
    private void hookFocusAndInteractiveSpoof() {
        try {
            Method viewFocus = View.class.getDeclaredMethod("hasWindowFocus");
            hook(viewFocus).intercept(chain -> {
                if (isFocusSpoofEnabled()) {
                    Object self = chain.getThisObject();
                    if (self instanceof View && ((View) self).isAttachedToWindow()) {
                        return Boolean.TRUE;
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "View.hasWindowFocus hook failed", t);
        }

        try {
            Method actFocus = Activity.class.getDeclaredMethod("hasWindowFocus");
            hook(actFocus).intercept(chain -> {
                if (isFocusSpoofEnabled()) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "Activity.hasWindowFocus hook failed", t);
        }

        try {
            Method onFocusChanged = Activity.class.getDeclaredMethod("onWindowFocusChanged", boolean.class);
            hook(onFocusChanged).intercept(chain -> {
                try {
                    List<Object> args = chain.getArgs();
                    if (isFocusSpoofEnabled() && args != null && !args.isEmpty()
                            && Boolean.FALSE.equals(args.get(0))) {
                        args.set(0, Boolean.TRUE);
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "Activity.onWindowFocusChanged hook failed", t);
        }

        try {
            Method isInteractive = PowerManager.class.getDeclaredMethod("isInteractive");
            hook(isInteractive).intercept(chain -> {
                if (isFocusSpoofEnabled()) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "PowerManager.isInteractive hook failed", t);
        }

        try {
            Method isScreenOn = PowerManager.class.getDeclaredMethod("isScreenOn");
            hook(isScreenOn).intercept(chain -> {
                if (isFocusSpoofEnabled()) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}
    }

    /**
     * Captures in-app Toast messages directly into SocketBridgeServer (TOAST_LOGS)
     * so headless recordings and assertions do not rely on screenshots.
     */
    private void hookToastCapture() {
        try {
            Method makeTextCs = Toast.class.getDeclaredMethod(
                    "makeText", Context.class, CharSequence.class, int.class);
            hook(makeTextCs).intercept(chain -> {
                Object res = chain.proceed();
                try {
                    if (res instanceof Toast) {
                        List<Object> args = chain.getArgs();
                        if (args != null && args.size() >= 2 && args.get(1) != null) {
                            TOAST_TEXTS.put((Toast) res, String.valueOf(args.get(1)));
                        }
                    }
                } catch (Throwable ignored) {}
                return res;
            });
        } catch (Throwable t) {
            Log.w(TAG, "Toast.makeText(CharSequence) hook failed", t);
        }

        try {
            Method makeTextRes = Toast.class.getDeclaredMethod(
                    "makeText", Context.class, int.class, int.class);
            hook(makeTextRes).intercept(chain -> {
                Object res = chain.proceed();
                try {
                    if (res instanceof Toast) {
                        List<Object> args = chain.getArgs();
                        if (args != null && args.size() >= 2
                                && args.get(0) instanceof Context
                                && args.get(1) instanceof Integer) {
                            String txt = ((Context) args.get(0)).getString((Integer) args.get(1));
                            TOAST_TEXTS.put((Toast) res, txt);
                        }
                    }
                } catch (Throwable ignored) {}
                return res;
            });
        } catch (Throwable ignored) {}

        try {
            Method setTextCs = Toast.class.getDeclaredMethod("setText", CharSequence.class);
            hook(setTextCs).intercept(chain -> {
                try {
                    Object self = chain.getThisObject();
                    List<Object> args = chain.getArgs();
                    if (self instanceof Toast && args != null && !args.isEmpty() && args.get(0) != null) {
                        TOAST_TEXTS.put((Toast) self, String.valueOf(args.get(0)));
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        try {
            Method show = Toast.class.getDeclaredMethod("show");
            hook(show).intercept(chain -> {
                try {
                    if (ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_TOAST_CAPTURE, true)) {
                        Object self = chain.getThisObject();
                        if (self instanceof Toast) {
                            Toast toast = (Toast) self;
                            String txt = TOAST_TEXTS.get(toast);
                            if (txt == null || txt.isEmpty()) {
                                txt = extractTextFromView(toast.getView());
                            }
                            if (txt != null && !txt.isEmpty()) {
                                SocketBridgeServer.addToastLog(txt, toast.getDuration());
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "Toast.show hook failed", t);
        }
    }

    private static String extractTextFromView(View v) {
        if (v == null) {
            return null;
        }
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            return cs != null ? cs.toString() : null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < vg.getChildCount(); i++) {
                String child = extractTextFromView(vg.getChildAt(i));
                if (child != null && !child.isEmpty()) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(child);
                }
            }
            return sb.length() > 0 ? sb.toString() : null;
        }
        return null;
    }

    /**
     * Hides Accessibility services and ADB/Developer Options flags from target apps
     * that refuse to run when automation/debugging is enabled.
     */
    private void hookStealthEnv() {
        try {
            Method isEnabled = AccessibilityManager.class.getDeclaredMethod("isEnabled");
            hook(isEnabled).intercept(chain -> {
                if (isStealthEnvEnabled()) {
                    return Boolean.FALSE;
                }
                return chain.proceed();
            });

            Method isTouchExpl = AccessibilityManager.class.getDeclaredMethod("isTouchExplorationEnabled");
            hook(isTouchExpl).intercept(chain -> {
                if (isStealthEnvEnabled()) {
                    return Boolean.FALSE;
                }
                return chain.proceed();
            });

            Method getEnabledList = AccessibilityManager.class.getDeclaredMethod(
                    "getEnabledAccessibilityServiceList", int.class);
            hook(getEnabledList).intercept(chain -> {
                if (isStealthEnvEnabled()) {
                    return Collections.emptyList();
                }
                return chain.proceed();
            });

            Method getInstalledList = AccessibilityManager.class.getDeclaredMethod(
                    "getInstalledAccessibilityServiceList");
            hook(getInstalledList).intercept(chain -> {
                if (isStealthEnvEnabled()) {
                    return Collections.emptyList();
                }
                return chain.proceed();
            });

            Method sendEvent = AccessibilityManager.class.getDeclaredMethod(
                    "sendAccessibilityEvent", AccessibilityEvent.class);
            hook(sendEvent).intercept(chain -> {
                if (isStealthEnvEnabled()) {
                    return null;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "AccessibilityManager stealth hook failed", t);
        }

        hookHiddenSettingsClass(Settings.Global.class);
        hookHiddenSettingsClass(Settings.Secure.class);
        hookAntiRootChecks();
    }

    private void hookAntiRootChecks() {
        try {
            if (isStealthEnvEnabled() && "test-keys".equals(Build.TAGS)) {
                Field tagsField = Build.class.getDeclaredField("TAGS");
                tagsField.setAccessible(true);
                tagsField.set(null, "release-keys");
            }
        } catch (Throwable ignored) {}

        try {
            Method fileExists = File.class.getDeclaredMethod("exists");
            hook(fileExists).intercept(chain -> {
                Object self = chain.getThisObject();
                if (self instanceof File && isRootIndicatorPath(((File) self).getPath())
                        && isStealthEnvEnabled()) {
                    return Boolean.FALSE;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "File.exists anti-root hook failed", t);
        }
    }

    private static boolean isRootIndicatorPath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        if (path.endsWith("/su") || "/su".equals(path) || path.endsWith("/busybox")) {
            return true;
        }
        return path.contains("/data/adb/")
                || path.contains("Superuser.apk")
                || path.contains("magisk")
                || path.contains("kernelsu")
                || path.contains("apatch")
                || path.contains("/sbin/.magisk");
    }

    private void hookHiddenSettingsClass(Class<?> settingsCls) {
        try {
            Method getInt2 = settingsCls.getDeclaredMethod("getInt", ContentResolver.class, String.class);
            hook(getInt2).intercept(chain -> {
                if (isHiddenDevSettingKey(chain.getArgs()) && isStealthEnvEnabled()) {
                    return 0;
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        try {
            Method getInt3 = settingsCls.getDeclaredMethod("getInt", ContentResolver.class, String.class, int.class);
            hook(getInt3).intercept(chain -> {
                if (isHiddenDevSettingKey(chain.getArgs()) && isStealthEnvEnabled()) {
                    return 0;
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        try {
            Method getStr = settingsCls.getDeclaredMethod("getString", ContentResolver.class, String.class);
            hook(getStr).intercept(chain -> {
                List<Object> args = chain.getArgs();
                if (isHiddenDevSettingKey(args) && isStealthEnvEnabled()) {
                    return "0";
                }
                if (settingsCls == Settings.Secure.class && args != null && args.size() >= 2
                        && Settings.Secure.ANDROID_ID.equals(args.get(1))
                        && DeviceFaker.isEnabled()) {
                    return DeviceFaker.getActiveProfile(null).androidId;
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}
    }

    private static boolean isHiddenDevSettingKey(List<Object> args) {
        if (args == null || args.size() < 2 || !(args.get(1) instanceof String)) {
            return false;
        }
        String key = (String) args.get(1);
        return "adb_enabled".equals(key)
                || "development_settings_enabled".equals(key)
                || "adb_wifi_enabled".equals(key);
    }

    /**
     * Forces WebView.setWebContentsDebuggingEnabled(true) inside target apps so
     * hybrid/WebView screens can be inspected accurately via CDP or WEBVIEW_EVAL.
     */
    private void hookWebViewDebug() {
        try {
            Method setDebug = WebView.class.getDeclaredMethod("setWebContentsDebuggingEnabled", boolean.class);
            hook(setDebug).intercept(chain -> {
                try {
                    List<Object> args = chain.getArgs();
                    if (args != null && !args.isEmpty()
                            && Boolean.FALSE.equals(args.get(0))
                            && ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_WEBVIEW_DEBUG, true)) {
                        args.set(0, Boolean.TRUE);
                    }
                } catch (Throwable ignored) {}
                return chain.proceed();
            });

            for (Constructor<?> ctor : WebView.class.getDeclaredConstructors()) {
                hook(ctor).intercept(chain -> {
                    Object res = chain.proceed();
                    try {
                        if (WEBVIEW_DEBUG_SET.compareAndSet(false, true)
                                && ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_WEBVIEW_DEBUG, true)) {
                            WebView.setWebContentsDebuggingEnabled(true);
                        }
                    } catch (Throwable ignored) {}
                    return res;
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "WebView debug hook failed", t);
        }
    }

    /**
     * Forces ValueAnimator duration scale to 0f inside target app only so page
     * transitions, dialogs, and fades complete instantaneously during automation.
     */
    private void hookNoAnim() {
        try {
            Method getScale = ValueAnimator.class.getDeclaredMethod("getDurationScale");
            hook(getScale).intercept(chain -> {
                if (isNoAnimEnabled()) {
                    return 0.0f;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "ValueAnimator.getDurationScale hook failed", t);
        }
    }

    /**
     * Spoofs Play Store installer package name for sideloaded/cloned target apps.
     */
    private void hookInstallerSpoof(String selfPkg) {
        try {
            Class<?> apmCls = Class.forName("android.app.ApplicationPackageManager", false, getClass().getClassLoader());
            Method getInst = apmCls.getDeclaredMethod("getInstallerPackageName", String.class);
            hook(getInst).intercept(chain -> {
                List<Object> args = chain.getArgs();
                if (args != null && !args.isEmpty() && selfPkg.equals(args.get(0))
                        && ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_INSTALLER_SPOOF, true)) {
                    return "com.android.vending";
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "Installer spoof hook failed", t);
        }
    }

    /**
     * Optional per-app SSL unpinning (OkHttp CertificatePinner, Conscrypt TrustManagerImpl,
     * and WebView onReceivedSslError) for MITM / UID_PROXY inspection.
     */
    private void hookSslUnpinning(ClassLoader cl) {
        try {
            Class<?> pinnerCls = Class.forName("okhttp3.CertificatePinner", false, cl);
            for (Method m : pinnerCls.getDeclaredMethods()) {
                if ("check".equals(m.getName()) || "check$okhttp".equals(m.getName())) {
                    hook(m).intercept(chain -> {
                        if (isSslUnpinEnabled()) {
                            return null;
                        }
                        return chain.proceed();
                    });
                }
            }
        } catch (ClassNotFoundException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "OkHttp CertificatePinner unpin hook failed", t);
        }

        try {
            Class<?> tmCls = Class.forName("com.android.org.conscrypt.TrustManagerImpl", false, cl);
            for (Method m : tmCls.getDeclaredMethods()) {
                if ("verifyChain".equals(m.getName()) && m.getReturnType() == List.class) {
                    hook(m).intercept(chain -> {
                        if (isSslUnpinEnabled()) {
                            List<Object> args = chain.getArgs();
                            if (args != null && !args.isEmpty() && args.get(0) instanceof List) {
                                return args.get(0);
                            }
                        }
                        return chain.proceed();
                    });
                } else if ("checkTrustedRecursive".equals(m.getName()) && m.getReturnType() == List.class) {
                    hook(m).intercept(chain -> {
                        if (isSslUnpinEnabled()) {
                            return Collections.emptyList();
                        }
                        return chain.proceed();
                    });
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Conscrypt TrustManagerImpl unpin hook failed", t);
        }

        try {
            Method onSslErr = WebViewClient.class.getDeclaredMethod(
                    "onReceivedSslError", WebView.class, SslErrorHandler.class, SslError.class);
            hook(onSslErr).intercept(chain -> {
                if (isSslUnpinEnabled()) {
                    List<Object> args = chain.getArgs();
                    if (args != null && args.size() >= 2 && args.get(1) instanceof SslErrorHandler) {
                        ((SslErrorHandler) args.get(1)).proceed();
                        return null;
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "WebViewClient.onReceivedSslError hook failed", t);
        }
    }

    public static void setCanvasSniffEnabled(boolean enabled) {
        canvasSniffEnabled = enabled;
    }

    public static boolean isCanvasSniffEnabled() {
        return canvasSniffEnabled;
    }

    public static void clearCanvasLogs() {
        synchronized (CANVAS_LOGS) {
            CANVAS_LOGS.clear();
        }
    }

    public static JSONArray dumpCanvasLogs() {
        JSONArray arr = new JSONArray();
        synchronized (CANVAS_LOGS) {
            for (JSONObject obj : CANVAS_LOGS) {
                arr.put(obj);
            }
        }
        return arr;
    }

    private static void recordCanvasText(Canvas canvas, String text, float x, float y) {
        if (!canvasSniffEnabled || text == null) {
            return;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        float absX = x;
        float absY = y;
        try {
            if (canvas != null) {
                Matrix m = canvas.getMatrix();
                float[] pts = new float[]{x, y};
                m.mapPoints(pts);
                absX = pts[0];
                absY = pts[1];
            }
        } catch (Throwable ignored) {}

        long now = System.currentTimeMillis();
        int rx = Math.round(absX);
        int ry = Math.round(absY);
        synchronized (CANVAS_LOGS) {
            JSONObject last = CANVAS_LOGS.peekLast();
            if (last != null
                    && trimmed.equals(last.optString("text"))
                    && Math.abs(last.optInt("x") - rx) <= 4
                    && Math.abs(last.optInt("y") - ry) <= 4
                    && (now - last.optLong("ts")) < 350) {
                return;
            }
            try {
                JSONObject item = new JSONObject();
                item.put("text", trimmed);
                item.put("x", rx);
                item.put("y", ry);
                item.put("ts", now);
                if (CANVAS_LOGS.size() >= MAX_CANVAS_LOGS) {
                    CANVAS_LOGS.removeFirst();
                }
                CANVAS_LOGS.addLast(item);
            } catch (Throwable ignored) {}
        }
    }

    /**
     * On-demand Canvas / Custom-View text & coordinate sniffer (zero overhead when disabled).
     */
    private void hookCanvasTextSniffer() {
        Class<?>[] targetClasses;
        try {
            Class<?> baseRec = Class.forName("android.graphics.BaseRecordingCanvas");
            targetClasses = new Class<?>[]{Canvas.class, baseRec};
        } catch (Throwable ignored) {
            targetClasses = new Class<?>[]{Canvas.class};
        }

        for (Class<?> cls : targetClasses) {
            try {
                Method mStr = cls.getDeclaredMethod(
                        "drawText", String.class, float.class, float.class, Paint.class);
                hook(mStr).intercept(chain -> {
                    if (canvasSniffEnabled) {
                        try {
                            List<Object> args = chain.getArgs();
                            Object self = chain.getThisObject();
                            Canvas c = self instanceof Canvas ? (Canvas) self : null;
                            recordCanvasText(c, (String) args.get(0),
                                    (Float) args.get(1), (Float) args.get(2));
                        } catch (Throwable ignored) {}
                    }
                    return chain.proceed();
                });
            } catch (Throwable ignored) {}

            try {
                Method mCs = cls.getDeclaredMethod(
                        "drawText", CharSequence.class, int.class, int.class,
                        float.class, float.class, Paint.class);
                hook(mCs).intercept(chain -> {
                    if (canvasSniffEnabled) {
                        try {
                            List<Object> args = chain.getArgs();
                            CharSequence cs = (CharSequence) args.get(0);
                            int start = (Integer) args.get(1);
                            int end = (Integer) args.get(2);
                            if (cs != null && start >= 0 && end <= cs.length() && start < end) {
                                Object self = chain.getThisObject();
                                Canvas c = self instanceof Canvas ? (Canvas) self : null;
                                recordCanvasText(c, cs.subSequence(start, end).toString(),
                                        (Float) args.get(3), (Float) args.get(4));
                            }
                        } catch (Throwable ignored) {}
                    }
                    return chain.proceed();
                });
            } catch (Throwable ignored) {}
        }
    }

    public static void applySpoofedBuildFields(DeviceFaker.Profile p) {
        if (p == null) {
            return;
        }
        setStaticBuildField("BRAND", p.brand);
        setStaticBuildField("MANUFACTURER", p.manufacturer);
        setStaticBuildField("MODEL", p.model);
        setStaticBuildField("DEVICE", p.device);
        setStaticBuildField("PRODUCT", p.product);
        setStaticBuildField("HARDWARE", p.hardware);
        setStaticBuildField("ID", p.buildId);
        setStaticBuildField("FINGERPRINT", p.fingerprint);
    }

    private static void setStaticBuildField(String name, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        try {
            Field f = Build.class.getDeclaredField(name);
            f.setAccessible(true);
            f.set(null, value);
        } catch (Throwable ignored) {}
    }

    private void hookDeviceFaker(ClassLoader cl, String pkg) {
        if (DeviceFaker.isEnabled()) {
            applySpoofedBuildFields(DeviceFaker.getActiveProfile(pkg));
        }

        // 1. Settings.Secure.getStringForUser (ANDROID_ID)
        try {
            Method m = Settings.Secure.class.getDeclaredMethod(
                    "getStringForUser", ContentResolver.class, String.class, int.class);
            hook(m).intercept(chain -> {
                List<Object> args = chain.getArgs();
                if (args != null && args.size() >= 2
                        && Settings.Secure.ANDROID_ID.equals(args.get(1))
                        && DeviceFaker.isEnabled()) {
                    return DeviceFaker.getActiveProfile(pkg).androidId;
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        // 2. MediaDrm Device Unique ID
        try {
            Method getPropBytes = MediaDrm.class.getDeclaredMethod("getPropertyByteArray", String.class);
            hook(getPropBytes).intercept(chain -> {
                List<Object> args = chain.getArgs();
                if (args != null && !args.isEmpty()
                        && MediaDrm.PROPERTY_DEVICE_UNIQUE_ID.equals(args.get(0))
                        && DeviceFaker.isEnabled()) {
                    return DeviceFaker.getActiveProfile(pkg).drmId;
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        // 3. SystemProperties.get
        try {
            Class<?> spCls = Class.forName("android.os.SystemProperties");
            for (Method m : spCls.getDeclaredMethods()) {
                if ("get".equals(m.getName()) && m.getReturnType() == String.class
                        && m.getParameterCount() >= 1
                        && String.class.equals(m.getParameterTypes()[0])) {
                    hook(m).intercept(chain -> {
                        if (DeviceFaker.isEnabled()) {
                            List<Object> args = chain.getArgs();
                            String key = args != null && !args.isEmpty() && args.get(0) instanceof String
                                    ? (String) args.get(0) : "";
                            DeviceFaker.Profile p = DeviceFaker.getActiveProfile(pkg);
                            switch (key) {
                                case "ro.product.model":
                                case "ro.product.vendor.model":
                                case "ro.product.odm.model":
                                    return p.model;
                                case "ro.product.brand":
                                case "ro.product.vendor.brand":
                                    return p.brand;
                                case "ro.product.manufacturer":
                                case "ro.product.vendor.manufacturer":
                                    return p.manufacturer;
                                case "ro.product.device":
                                case "ro.product.vendor.device":
                                    return p.device;
                                case "ro.product.name":
                                case "ro.product.vendor.name":
                                    return p.product;
                                case "ro.build.fingerprint":
                                case "ro.vendor.build.fingerprint":
                                    return p.fingerprint;
                                case "ro.build.id":
                                    return p.buildId;
                                case "ro.hardware":
                                    return p.hardware;
                                default:
                                    break;
                            }
                        }
                        return chain.proceed();
                    });
                }
            }
        } catch (Throwable ignored) {}

        // 4. Google Advertising ID (GAID)
        try {
            Class<?> adInfoCls = Class.forName(
                    "com.google.android.gms.ads.identifier.AdvertisingIdClient$Info", false, cl);
            Method getId = adInfoCls.getDeclaredMethod("getId");
            hook(getId).intercept(chain -> {
                if (DeviceFaker.isEnabled()) {
                    return DeviceFaker.getActiveProfile(pkg).gaid;
                }
                return chain.proceed();
            });
        } catch (ClassNotFoundException ignored) {
        } catch (Throwable ignored) {}

        // 5. WifiInfo & NetworkInterface MAC
        try {
            for (String mName : new String[]{"getMacAddress", "getSSID", "getBSSID"}) {
                try {
                    Method m = WifiInfo.class.getDeclaredMethod(mName);
                    hook(m).intercept(chain -> {
                        if (DeviceFaker.isEnabled()) {
                            DeviceFaker.Profile p = DeviceFaker.getActiveProfile(pkg);
                            if ("getMacAddress".equals(mName)) {
                                return p.mac;
                            }
                            if ("getSSID".equals(mName)) {
                                return "\"" + p.ssid + "\"";
                            }
                            return p.bssid;
                        }
                        return chain.proceed();
                    });
                } catch (Throwable ignored) {}
            }

            Method getHw = NetworkInterface.class.getDeclaredMethod("getHardwareAddress");
            hook(getHw).intercept(chain -> {
                if (DeviceFaker.isEnabled()) {
                    Object self = chain.getThisObject();
                    if (self instanceof NetworkInterface) {
                        String ifName = ((NetworkInterface) self).getName();
                        if (ifName != null && (ifName.startsWith("wlan") || ifName.startsWith("eth"))) {
                            String[] parts = DeviceFaker.getActiveProfile(pkg).mac.split(":");
                            if (parts.length == 6) {
                                byte[] macBytes = new byte[6];
                                for (int i = 0; i < 6; i++) {
                                    macBytes[i] = (byte) Integer.parseInt(parts[i], 16);
                                }
                                return macBytes;
                            }
                        }
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        // 6. TelephonyManager (IMEI / Operator)
        try {
            for (Method m : TelephonyManager.class.getDeclaredMethods()) {
                String n = m.getName();
                if (("getImei".equals(n) || "getDeviceId".equals(n)
                        || "getSimOperatorName".equals(n) || "getNetworkOperatorName".equals(n)
                        || "getSimOperator".equals(n) || "getNetworkOperator".equals(n))
                        && m.getReturnType() == String.class) {
                    hook(m).intercept(chain -> {
                        if (DeviceFaker.isEnabled()) {
                            DeviceFaker.Profile p = DeviceFaker.getActiveProfile(pkg);
                            if ("getImei".equals(n) || "getDeviceId".equals(n)) {
                                return p.imei;
                            }
                            if ("getSimOperatorName".equals(n) || "getNetworkOperatorName".equals(n)) {
                                return p.operatorName;
                            }
                            return p.operatorCode;
                        }
                        return chain.proceed();
                    });
                }
            }
        } catch (Throwable ignored) {}

        // 7. GSF ID (content://com.google.android.gsf.gservices)
        try {
            Method query = ContentResolver.class.getDeclaredMethod(
                    "query", Uri.class, String[].class, String.class, String[].class, String.class);
            hook(query).intercept(chain -> {
                if (DeviceFaker.isEnabled()) {
                    List<Object> args = chain.getArgs();
                    if (args != null && args.size() >= 4 && args.get(0) instanceof Uri) {
                        Uri uri = (Uri) args.get(0);
                        if ("com.google.android.gsf.gservices".equals(uri.getAuthority())
                                && args.get(3) instanceof String[]) {
                            String[] selArgs = (String[]) args.get(3);
                            for (String sa : selArgs) {
                                if ("android_id".equals(sa)) {
                                    MatrixCursor mc = new MatrixCursor(new String[]{"key", "value"});
                                    mc.addRow(new Object[]{"android_id", DeviceFaker.getActiveProfile(pkg).gsfId});
                                    return mc;
                                }
                            }
                        }
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}

        // 8. WebSettings User-Agent
        try {
            Method getDefUa = WebSettings.class.getDeclaredMethod("getDefaultUserAgent", Context.class);
            hook(getDefUa).intercept(chain -> {
                if (DeviceFaker.isEnabled()) {
                    return DeviceFaker.getActiveProfile(pkg).userAgent;
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {}
    }
}
