package com.eso.termuxconnector;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;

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
    private static volatile Boolean bioBypassOverride = null;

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
        return ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_BIO_BYPASS, false);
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
}
