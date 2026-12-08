package com.eso.termuxconnector;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SocketBridgeServer {

    private static final String TAG = "TermuxConnector";
    private static final int MAX_NET_LOGS = 120;
    private static final int MAX_BODY_CHARS = 16384;
    private static final int MAX_TOAST_LOGS = 30;
    private static final List<JSONObject> NET_RING =
            Collections.synchronizedList(new LinkedList<>());
    private static final List<JSONObject> TOAST_RING =
            Collections.synchronizedList(new LinkedList<>());
    private static volatile String sLastToast = "";
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static volatile WeakReference<Activity> sTopActivity = new WeakReference<>(null);
    private static volatile String sPkgName = "";

    private SocketBridgeServer() {}

    public static void setTopActivity(Activity act) {
        if (act != null) {
            sTopActivity = new WeakReference<>(act);
        }
    }

    public static void clearTopActivity(Activity act) {
        Activity cur = sTopActivity.get();
        if (cur == act) {
            sTopActivity = new WeakReference<>(null);
        }
    }

    public static void addNetLog(String method, String url, JSONObject headers,
                                 String reqBody, String respBody, String note) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("ts", System.currentTimeMillis());
            obj.put("method", method);
            obj.put("url", url);
            if (headers != null && headers.length() > 0) {
                obj.put("headers", headers);
            }
            if (reqBody != null && !reqBody.isEmpty()) {
                obj.put("req_body", reqBody.length() > MAX_BODY_CHARS ? reqBody.substring(0, MAX_BODY_CHARS) : reqBody);
            }
            if (respBody != null && !respBody.isEmpty()) {
                obj.put("resp_body", respBody.length() > MAX_BODY_CHARS ? respBody.substring(0, MAX_BODY_CHARS) : respBody);
            }
            if (note != null && !note.isEmpty()) {
                obj.put("note", note);
            }
            synchronized (NET_RING) {
                NET_RING.add(obj);
                while (NET_RING.size() > MAX_NET_LOGS) {
                    NET_RING.remove(0);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void addToastLog(String text, int duration) {
        if (text == null) {
            return;
        }
        String clean = text.trim();
        if (clean.isEmpty()) {
            return;
        }
        try {
            sLastToast = clean;
            JSONObject obj = new JSONObject();
            obj.put("ts", System.currentTimeMillis());
            obj.put("text", clean);
            obj.put("duration", duration);
            synchronized (TOAST_RING) {
                TOAST_RING.add(obj);
                while (TOAST_RING.size() > MAX_TOAST_LOGS) {
                    TOAST_RING.remove(0);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void ensureStarted(String pkgName) {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        sPkgName = pkgName;
        String socketName = "eso_conn_" + pkgName;
        Thread t = new Thread(() -> runLoop(socketName), "EsoConnSocket");
        t.setDaemon(true);
        t.start();
        Log.i(TAG, "Started socket bridge: \\0" + socketName);
    }

    private static void runLoop(String socketName) {
        try (LocalServerSocket server = new LocalServerSocket(socketName)) {
            while (true) {
                LocalSocket client = server.accept();
                Thread worker = new Thread(() -> handleClient(client, socketName), "EsoConnClient");
                worker.setDaemon(true);
                worker.start();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Socket server failed: " + socketName, t);
        }
    }

    private static void handleClient(LocalSocket client, String socketName) {
        try (LocalSocket c = client;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(
                     new OutputStreamWriter(c.getOutputStream(), StandardCharsets.UTF_8), true)) {
            String line;
            while ((line = in.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                out.println(handleCommand(trimmed));
                out.flush();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Client error on " + socketName, t);
        }
    }

    private static String handleCommand(String raw) {
        try {
            if (!ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_ENABLED, true)) {
                return err("connector_disabled");
            }
            int sp = raw.indexOf(' ');
            String cmd = (sp > 0) ? raw.substring(0, sp).toUpperCase() : raw.toUpperCase();
            final String cmdArg = (sp > 0) ? raw.substring(sp + 1).trim() : "";

            switch (cmd) {
                case "PING": {
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("pkg", sPkgName);
                    Activity top = sTopActivity.get();
                    res.put("activity", top != null ? top.getClass().getName() : "");
                    return res.toString();
                }
                case "TOP_ACTIVITY": {
                    Activity top = sTopActivity.get();
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("activity", top != null ? top.getClass().getName() : "");
                    res.put("has_focus", top != null && top.hasWindowFocus());
                    return res.toString();
                }
                case "GET_INTENT":
                    return runOnMain(SocketBridgeServer::dumpTopIntent);
                case "FORCE_FOCUS":
                    return runOnMain(() -> focusView(cmdArg));
                case "VIEW_DUMP":
                    return runOnMain(() -> dumpViews(false));
                case "VIEW_INTERACTIVE":
                case "VIEW_TEXTS":
                    return runOnMain(() -> dumpViews(true));
                case "VIEW_SCREENSHOT":
                    return runOnMain(SocketBridgeServer::captureViewScreenshot);
                case "VIEW_CLICK":
                    return runOnMain(() -> clickView(cmdArg, false));
                case "VIEW_LONG_CLICK":
                    return runOnMain(() -> clickView(cmdArg, true));
                case "VIEW_SET_TEXT":
                    return runOnMain(() -> setViewText(cmdArg));
                case "VIEW_SCROLL":
                    return runOnMain(() -> scrollView(cmdArg));
                case "VIEW_WAIT":
                    return waitView(cmdArg);
                case "VIEW_WAIT_GONE":
                    return waitViewGone(cmdArg);
                case "CLICK_WAIT":
                    return clickAndWait(cmdArg);
                case "BATCH":
                    return runBatch(cmdArg);
                case "BACK":
                    return runOnMain(() -> {
                        Activity top = sTopActivity.get();
                        if (top == null) return err("no_top_activity");
                        top.onBackPressed();
                        return "{\"status\":\"ok\"}";
                    });
                case "WEBVIEW_INFO":
                    return runOnMain(SocketBridgeServer::getWebViewInfo);
                case "WEBVIEW_EVAL":
                    return evalWebView(cmdArg);
                case "WEBVIEW_LOAD":
                    return runOnMain(() -> loadWebViewUrl(cmdArg));
                case "WEBVIEW_COOKIES":
                    return runOnMain(() -> getWebViewCookies(cmdArg));
                case "START_ACTIVITY":
                    return startInternalActivity(cmdArg);
                case "OPEN_URI":
                    return openUri(cmdArg);
                case "TOUCH":
                    return runOnMain(() -> dispatchTap(cmdArg));
                case "SWIPE":
                    return dispatchSwipe(cmdArg);
                case "INPUT_TEXT":
                    return runOnMain(() -> inputTextFocused(cmdArg));
                case "PASTE":
                    return runOnMain(() -> pasteTextFocused(cmdArg));
                case "KEY_EVENT":
                    return runOnMain(() -> sendKeyEvent(cmdArg));
                case "PREFS_GET":
                    return readPrefs(cmdArg);
                case "PREFS_SET":
                    return writePrefs(cmdArg);
                case "PREFS_LIST":
                case "PREFS_ALL":
                    return listAllPrefs();
                case "CLIP_GET":
                    return runOnMain(SocketBridgeServer::getClipboardText);
                case "CLIP_SET":
                    return runOnMain(() -> setClipboardText(cmdArg));
                case "NET_LOGS": {
                    String filter = cmdArg.trim().toLowerCase();
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    JSONArray arr = new JSONArray();
                    synchronized (NET_RING) {
                        for (JSONObject item : NET_RING) {
                            if (filter.isEmpty()
                                    || item.optString("url", "").toLowerCase().contains(filter)
                                    || item.optString("method", "").toLowerCase().contains(filter)
                                    || item.optString("note", "").toLowerCase().contains(filter)) {
                                arr.put(item);
                            }
                        }
                    }
                    res.put("logs", arr);
                    return res.toString();
                }
                case "NET_CLEAR":
                    NET_RING.clear();
                    return "{\"status\":\"ok\"}";
                case "BIO_BYPASS": {
                    String arg = cmdArg.trim().toLowerCase();
                    if ("on".equals(arg) || "1".equals(arg) || "true".equals(arg)) {
                        ConnectorHook.setBioBypassOverride(Boolean.TRUE);
                    } else if ("off".equals(arg) || "0".equals(arg) || "false".equals(arg)) {
                        ConnectorHook.setBioBypassOverride(Boolean.FALSE);
                    } else if ("reset".equals(arg) || "auto".equals(arg)) {
                        ConnectorHook.setBioBypassOverride(null);
                    } else if (!arg.isEmpty()) {
                        return err("usage: BIO_BYPASS [on|off|reset]");
                    }
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("enabled", ConnectorHook.isBioBypassEnabled());
                    Boolean ov = ConnectorHook.getBioBypassOverride();
                    res.put("override", ov != null ? ov : JSONObject.NULL);
                    return res.toString();
                }
                case "TOAST_LOGS": {
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("last_toast", sLastToast);
                    JSONArray arr = new JSONArray();
                    synchronized (TOAST_RING) {
                        for (JSONObject item : TOAST_RING) {
                            arr.put(item);
                        }
                    }
                    res.put("logs", arr);
                    return res.toString();
                }
                case "TOAST_CLEAR":
                    TOAST_RING.clear();
                    sLastToast = "";
                    return "{\"status\":\"ok\"}";
                case "FOCUS_SPOOF": {
                    String arg = cmdArg.trim().toLowerCase();
                    if ("on".equals(arg) || "1".equals(arg) || "true".equals(arg)) {
                        ConnectorHook.setFocusSpoofOverride(Boolean.TRUE);
                    } else if ("off".equals(arg) || "0".equals(arg) || "false".equals(arg)) {
                        ConnectorHook.setFocusSpoofOverride(Boolean.FALSE);
                    } else if ("reset".equals(arg) || "auto".equals(arg)) {
                        ConnectorHook.setFocusSpoofOverride(null);
                    } else if (!arg.isEmpty()) {
                        return err("usage: FOCUS_SPOOF [on|off|reset]");
                    }
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("enabled", ConnectorHook.isFocusSpoofEnabled());
                    Boolean ov = ConnectorHook.getFocusSpoofOverride();
                    res.put("override", ov != null ? ov : JSONObject.NULL);
                    return res.toString();
                }
                case "STEALTH_ENV": {
                    String arg = cmdArg.trim().toLowerCase();
                    if ("on".equals(arg) || "1".equals(arg) || "true".equals(arg)) {
                        ConnectorHook.setStealthEnvOverride(Boolean.TRUE);
                    } else if ("off".equals(arg) || "0".equals(arg) || "false".equals(arg)) {
                        ConnectorHook.setStealthEnvOverride(Boolean.FALSE);
                    } else if ("reset".equals(arg) || "auto".equals(arg)) {
                        ConnectorHook.setStealthEnvOverride(null);
                    } else if (!arg.isEmpty()) {
                        return err("usage: STEALTH_ENV [on|off|reset]");
                    }
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("enabled", ConnectorHook.isStealthEnvEnabled());
                    Boolean ov = ConnectorHook.getStealthEnvOverride();
                    res.put("override", ov != null ? ov : JSONObject.NULL);
                    return res.toString();
                }
                case "NO_ANIM": {
                    String arg = cmdArg.trim().toLowerCase();
                    if ("on".equals(arg) || "1".equals(arg) || "true".equals(arg)) {
                        ConnectorHook.setNoAnimOverride(Boolean.TRUE);
                    } else if ("off".equals(arg) || "0".equals(arg) || "false".equals(arg)) {
                        ConnectorHook.setNoAnimOverride(Boolean.FALSE);
                    } else if ("reset".equals(arg) || "auto".equals(arg)) {
                        ConnectorHook.setNoAnimOverride(null);
                    } else if (!arg.isEmpty()) {
                        return err("usage: NO_ANIM [on|off|reset]");
                    }
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("enabled", ConnectorHook.isNoAnimEnabled());
                    Boolean ov = ConnectorHook.getNoAnimOverride();
                    res.put("override", ov != null ? ov : JSONObject.NULL);
                    return res.toString();
                }
                case "SSL_UNPIN": {
                    String arg = cmdArg.trim().toLowerCase();
                    if ("on".equals(arg) || "1".equals(arg) || "true".equals(arg)) {
                        ConnectorHook.setSslUnpinOverride(Boolean.TRUE);
                    } else if ("off".equals(arg) || "0".equals(arg) || "false".equals(arg)) {
                        ConnectorHook.setSslUnpinOverride(Boolean.FALSE);
                    } else if ("reset".equals(arg) || "auto".equals(arg)) {
                        ConnectorHook.setSslUnpinOverride(null);
                    } else if (!arg.isEmpty()) {
                        return err("usage: SSL_UNPIN [on|off|reset]");
                    }
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("enabled", ConnectorHook.isSslUnpinEnabled());
                    Boolean ov = ConnectorHook.getSslUnpinOverride();
                    res.put("override", ov != null ? ov : JSONObject.NULL);
                    return res.toString();
                }
                case "CANVAS_SNIFF": {
                    String arg = cmdArg.trim().toLowerCase();
                    if ("on".equals(arg) || "1".equals(arg) || "true".equals(arg)) {
                        ConnectorHook.setCanvasSniffEnabled(true);
                    } else if ("off".equals(arg) || "0".equals(arg) || "false".equals(arg)) {
                        ConnectorHook.setCanvasSniffEnabled(false);
                    } else if ("clear".equals(arg)) {
                        ConnectorHook.clearCanvasLogs();
                    } else if (!arg.isEmpty()) {
                        return err("usage: CANVAS_SNIFF [on|off|clear]");
                    }
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("enabled", ConnectorHook.isCanvasSniffEnabled());
                    return res.toString();
                }
                case "CANVAS_TEXTS": {
                    String arg = cmdArg.trim().toLowerCase();
                    if ("clear".equals(arg)) {
                        ConnectorHook.clearCanvasLogs();
                    }
                    JSONObject res = new JSONObject();
                    res.put("status", "ok");
                    res.put("enabled", ConnectorHook.isCanvasSniffEnabled());
                    res.put("texts", ConnectorHook.dumpCanvasLogs());
                    return res.toString();
                }
                case "DEVICE_FAKE": {
                    String trimmed = cmdArg.trim();
                    String lower = trimmed.toLowerCase();
                    DeviceFaker.Profile p;
                    if (trimmed.isEmpty() || "status".equals(lower)) {
                        p = DeviceFaker.getActiveProfile(packageName);
                    } else if ("random".equals(lower) || "on".equals(lower) || "1".equals(lower)) {
                        p = DeviceFaker.randomize();
                        ConnectorHook.applySpoofedBuildFields(p);
                    } else if ("off".equals(lower) || "0".equals(lower)) {
                        DeviceFaker.setOverride(Boolean.FALSE);
                        p = DeviceFaker.getActiveProfile(packageName);
                    } else if ("reset".equals(lower) || "auto".equals(lower)) {
                        DeviceFaker.setOverride(null);
                        p = DeviceFaker.getActiveProfile(packageName);
                    } else if (lower.startsWith("seed ")) {
                        String seedVal = trimmed.substring(5).trim();
                        p = DeviceFaker.applySeed(seedVal);
                        ConnectorHook.applySpoofedBuildFields(p);
                    } else if (lower.startsWith("set ")) {
                        String jsonStr = trimmed.substring(4).trim();
                        p = DeviceFaker.customize(new JSONObject(jsonStr), packageName);
                        ConnectorHook.applySpoofedBuildFields(p);
                    } else if (trimmed.startsWith("{")) {
                        p = DeviceFaker.customize(new JSONObject(trimmed), packageName);
                        ConnectorHook.applySpoofedBuildFields(p);
                    } else {
                        return err("usage: DEVICE_FAKE [random|seed <name>|set <json>|on|off|reset|status]");
                    }
                    JSONObject res = p.toJson(DeviceFaker.isEnabled(), DeviceFaker.getOverride());
                    res.put("status", "ok");
                    return res.toString();
                }
                default:
                    return err("unknown_cmd: " + cmd);
            }
        } catch (Throwable t) {
            return err(t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private interface MainTask {
        String run() throws Exception;
    }

    private static String runOnMain(MainTask task) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return task.run();
        }
        final String[] out = new String[1];
        final Exception[] err = new Exception[1];
        CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                out[0] = task.run();
            } catch (Exception e) {
                err[0] = e;
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(4000, TimeUnit.MILLISECONDS)) {
            return err("main_thread_timeout");
        }
        if (err[0] != null) {
            throw err[0];
        }
        return out[0];
    }

    private static View getTopRootView() {
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgCls.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field fViews = wmgCls.getDeclaredField("mViews");
            fViews.setAccessible(true);
            Object viewsObj = fViews.get(wmg);
            if (viewsObj instanceof List<?>) {
                List<?> roots = (List<?>) viewsObj;
                for (int i = roots.size() - 1; i >= 0; i--) {
                    Object root = roots.get(i);
                    if (root instanceof View && ((View) root).getVisibility() == View.VISIBLE
                            && ((View) root).getWidth() > 0 && ((View) root).getHeight() > 0) {
                        return (View) root;
                    }
                }
            }
        } catch (Throwable ignored) {}
        Activity top = sTopActivity.get();
        return (top != null && top.getWindow() != null) ? top.getWindow().getDecorView() : null;
    }

    private static View findFocusedViewInRoots() {
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgCls.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field fViews = wmgCls.getDeclaredField("mViews");
            fViews.setAccessible(true);
            Object viewsObj = fViews.get(wmg);
            if (viewsObj instanceof List<?>) {
                List<?> roots = (List<?>) viewsObj;
                for (int i = roots.size() - 1; i >= 0; i--) {
                    Object root = roots.get(i);
                    if (root instanceof View && ((View) root).getVisibility() == View.VISIBLE) {
                        View f = ((View) root).findFocus();
                        if (f != null) {
                            return f;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        Activity top = sTopActivity.get();
        return top != null ? top.getCurrentFocus() : null;
    }

    private static List<View> collectViews() {
        List<View> list = new ArrayList<>();
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgCls.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field fViews = wmgCls.getDeclaredField("mViews");
            fViews.setAccessible(true);
            Object viewsObj = fViews.get(wmg);
            if (viewsObj instanceof List<?>) {
                List<?> roots = (List<?>) viewsObj;
                for (int i = roots.size() - 1; i >= 0; i--) {
                    Object root = roots.get(i);
                    if (root instanceof View) {
                        traverse((View) root, list);
                    }
                }
                if (!list.isEmpty()) {
                    return list;
                }
            }
        } catch (Throwable ignored) {}
        Activity top = sTopActivity.get();
        if (top == null || top.getWindow() == null) {
            return Collections.emptyList();
        }
        traverse(top.getWindow().getDecorView(), list);
        return list;
    }

    private static void traverse(View v, List<View> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) {
            return;
        }
        out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                traverse(vg.getChildAt(i), out);
            }
        }
    }

    private static String resolveIdName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) {
            return "";
        }
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return String.valueOf(id);
        }
    }

    private static String dumpViews(boolean interactiveOnly) throws Exception {
        List<View> views = collectViews();
        JSONArray arr = new JSONArray();
        int[] loc = new int[2];
        for (int i = 0; i < views.size(); i++) {
            View v = views.get(i);
            String idName = resolveIdName(v);
            String text = (v instanceof TextView) ? String.valueOf(((TextView) v).getText()) : "";
            CharSequence hintCs = (v instanceof TextView) ? ((TextView) v).getHint() : null;
            String hint = hintCs != null ? hintCs.toString() : "";
            CharSequence descCs = v.getContentDescription();
            String desc = descCs != null ? descCs.toString() : "";
            boolean clickable = v.isClickable();
            boolean editable = v instanceof EditText;
            boolean isWeb = v instanceof WebView;
            boolean scrollable = v.canScrollVertically(1) || v.canScrollVertically(-1);
            if (interactiveOnly) {
                if (text.isEmpty() && hint.isEmpty() && desc.isEmpty()
                        && !clickable && !editable && !isWeb && !scrollable) {
                    continue;
                }
            } else {
                if (text.isEmpty() && desc.isEmpty() && idName.isEmpty()
                        && !clickable && !editable && !isWeb && !scrollable) {
                    continue;
                }
            }
            v.getLocationOnScreen(loc);
            JSONObject item = new JSONObject();
            item.put("idx", i);
            item.put("cls", v.getClass().getSimpleName());
            if (!idName.isEmpty()) item.put("id", idName);
            if (!text.isEmpty()) item.put("text", text);
            if (!hint.isEmpty()) item.put("hint", hint);
            if (!desc.isEmpty()) item.put("desc", desc);
            item.put("clickable", clickable);
            if (editable) item.put("editable", true);
            if (scrollable) item.put("scrollable", true);
            if (isWeb) item.put("webview", true);
            JSONArray bounds = new JSONArray();
            bounds.put(loc[0]);
            bounds.put(loc[1]);
            bounds.put(loc[0] + v.getWidth());
            bounds.put(loc[1] + v.getHeight());
            item.put("bounds", bounds);
            arr.put(item);
        }
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("views", arr);
        return res.toString();
    }

    private static View findTargetView(List<View> views, String query) {
        if (query == null || query.isEmpty()) {
            return null;
        }
        try {
            int idx = Integer.parseInt(query);
            if (idx >= 0 && idx < views.size()) {
                return views.get(idx);
            }
        } catch (NumberFormatException ignored) {}
        for (View v : views) {
            if (query.equals(resolveIdName(v))) {
                return v;
            }
        }
        for (View v : views) {
            if (v instanceof TextView) {
                CharSequence cs = ((TextView) v).getText();
                String t = cs != null ? cs.toString() : "";
                if (t.equals(query)) return v;
                CharSequence hcs = ((TextView) v).getHint();
                if (hcs != null && hcs.toString().equals(query)) return v;
            }
            CharSequence d = v.getContentDescription();
            if (d != null && d.toString().equals(query)) return v;
        }
        for (View v : views) {
            if (v instanceof TextView) {
                CharSequence cs = ((TextView) v).getText();
                String t = cs != null ? cs.toString() : "";
                if (t.contains(query)) return v;
                CharSequence hcs = ((TextView) v).getHint();
                if (hcs != null && hcs.toString().contains(query)) return v;
            }
            CharSequence d = v.getContentDescription();
            if (d != null && d.toString().contains(query)) return v;
        }
        return null;
    }

    private static String clickView(String query, boolean longClick) throws Exception {
        List<View> views = collectViews();
        View target = findTargetView(views, query);
        if (target == null) {
            return err("view_not_found: " + query);
        }
        View cur = target;
        while (cur != null && !(longClick ? cur.isLongClickable() : cur.isClickable())) {
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        View clickableView = cur != null ? cur : target;
        boolean ok = longClick ? clickableView.performLongClick() : clickableView.performClick();
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("clicked", ok);
        res.put("cls", clickableView.getClass().getSimpleName());
        return res.toString();
    }

    private static String setViewText(String arg) throws Exception {
        int sep = arg.indexOf('|');
        if (sep <= 0) {
            return err("usage: VIEW_SET_TEXT <idx|id>|<text>");
        }
        String query = arg.substring(0, sep).trim();
        String text = arg.substring(sep + 1);
        List<View> views = collectViews();
        View target = findTargetView(views, query);
        if (!(target instanceof TextView)) {
            return err("textview_not_found: " + query);
        }
        ((TextView) target).setText(text);
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("cls", target.getClass().getSimpleName());
        return res.toString();
    }

    private static String scrollView(String arg) throws Exception {
        String[] parts = arg.split("\\s+");
        String query = parts.length > 0 ? parts[0].trim() : "";
        String dir = parts.length > 1 ? parts[1].trim().toLowerCase() : "down";
        List<View> views = collectViews();
        View target = null;
        if ("down".equalsIgnoreCase(query) || "up".equalsIgnoreCase(query)) {
            dir = query.toLowerCase();
            for (View v : views) {
                if (v.canScrollVertically(1) || v.canScrollVertically(-1)) {
                    target = v;
                    break;
                }
            }
        } else {
            target = findTargetView(views, query);
        }
        if (target == null) {
            return err("scrollable_view_not_found");
        }
        int dy = "up".equals(dir) ? -600 : 600;
        target.scrollBy(0, dy);
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("cls", target.getClass().getSimpleName());
        res.put("dy", dy);
        return res.toString();
    }

    private static String waitView(String arg) throws Exception {
        int sep = arg.lastIndexOf('|');
        String query = arg;
        long timeoutMs = 5000;
        if (sep > 0) {
            query = arg.substring(0, sep).trim();
            try {
                timeoutMs = Math.min(30000, Math.max(200, Long.parseLong(arg.substring(sep + 1).trim())));
            } catch (NumberFormatException ignored) {}
        }
        final String targetQuery = query;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String found = runOnMain(() -> {
                View v = findTargetView(collectViews(), targetQuery);
                if (v == null) return null;
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("found", true);
                res.put("cls", v.getClass().getSimpleName());
                return res.toString();
            });
            if (found != null) {
                return found;
            }
            Thread.sleep(30);
        }
        return err("wait_timeout: " + targetQuery);
    }

    private static String waitViewGone(String arg) throws Exception {
        int sep = arg.lastIndexOf('|');
        String query = arg;
        long timeoutMs = 5000;
        if (sep > 0) {
            query = arg.substring(0, sep).trim();
            try {
                timeoutMs = Math.min(30000, Math.max(200, Long.parseLong(arg.substring(sep + 1).trim())));
            } catch (NumberFormatException ignored) {}
        }
        final String targetQuery = query;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            boolean gone = "1".equals(runOnMain(() ->
                    findTargetView(collectViews(), targetQuery) == null ? "1" : "0"));
            if (gone) {
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("gone", true);
                return res.toString();
            }
            Thread.sleep(30);
        }
        return err("wait_gone_timeout: " + targetQuery);
    }

    private static String clickAndWait(String arg) throws Exception {
        String[] parts = arg.split("\\|", 3);
        if (parts.length < 2 || parts[0].trim().isEmpty() || parts[1].trim().isEmpty()) {
            return err("usage: CLICK_WAIT <clickQuery>|<waitQuery>|[timeoutMs]");
        }
        String clickQuery = parts[0].trim();
        String waitQuery = parts[1].trim();
        long timeoutMs = 5000;
        if (parts.length == 3) {
            try {
                timeoutMs = Math.min(30000, Math.max(200, Long.parseLong(parts[2].trim())));
            } catch (NumberFormatException ignored) {}
        }
        String clickRes = runOnMain(() -> clickView(clickQuery, false));
        JSONObject clickJson = new JSONObject(clickRes);
        if (!"ok".equals(clickJson.optString("status"))) {
            return clickRes;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String found = runOnMain(() -> {
                View v = findTargetView(collectViews(), waitQuery);
                if (v == null) return null;
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("clicked", true);
                res.put("found", true);
                res.put("cls", v.getClass().getSimpleName());
                return res.toString();
            });
            if (found != null) {
                return found;
            }
            Thread.sleep(30);
        }
        return err("click_wait_timeout: " + waitQuery);
    }

    private static String runBatch(String jsonArr) throws Exception {
        JSONArray cmds = new JSONArray(jsonArr);
        JSONArray results = new JSONArray();
        for (int i = 0; i < cmds.length(); i++) {
            String cmdLine = cmds.optString(i, "").trim();
            if (cmdLine.isEmpty()) continue;
            if (cmdLine.toUpperCase().startsWith("BATCH")) {
                results.put(new JSONObject(err("nested_batch_forbidden")));
                continue;
            }
            results.put(new JSONObject(handleCommand(cmdLine)));
        }
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("results", results);
        return res.toString();
    }

    private static WebView findFirstWebView() {
        WebView best = null;
        int bestArea = -1;
        for (View v : collectViews()) {
            if (v instanceof WebView) {
                int area = v.getWidth() * v.getHeight();
                if (area > bestArea) {
                    bestArea = area;
                    best = (WebView) v;
                }
            }
        }
        return best;
    }

    private static String getWebViewInfo() throws Exception {
        JSONArray arr = new JSONArray();
        int idx = 0;
        for (View v : collectViews()) {
            if (v instanceof WebView) {
                WebView wv = (WebView) v;
                JSONObject item = new JSONObject();
                item.put("idx", idx++);
                item.put("w", wv.getWidth());
                item.put("h", wv.getHeight());
                item.put("url", wv.getUrl() != null ? wv.getUrl() : "");
                item.put("title", wv.getTitle() != null ? wv.getTitle() : "");
                item.put("can_go_back", wv.canGoBack());
                arr.put(item);
            }
        }
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("webviews", arr);
        return res.toString();
    }

    private static String loadWebViewUrl(String url) throws Exception {
        if (url == null || url.isEmpty()) {
            return err("url_required");
        }
        WebView wv = findFirstWebView();
        if (wv == null) {
            return err("no_visible_webview");
        }
        wv.loadUrl(url);
        return "{\"status\":\"ok\"}";
    }

    private static String getWebViewCookies(String urlArg) throws Exception {
        String url = urlArg;
        if (url == null || url.isEmpty()) {
            WebView wv = findFirstWebView();
            url = (wv != null && wv.getUrl() != null) ? wv.getUrl() : "";
        }
        if (url.isEmpty()) {
            return err("url_required_or_no_webview");
        }
        String cookie = CookieManager.getInstance().getCookie(url);
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("url", url);
        res.put("cookie", cookie != null ? cookie : "");
        return res.toString();
    }

    private static String evalWebView(String js) throws Exception {
        if (js == null || js.isEmpty()) {
            return err("js_empty");
        }
        final String[] jsOut = new String[1];
        CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                WebView target = findFirstWebView();
                if (target == null) {
                    jsOut[0] = err("no_visible_webview");
                    latch.countDown();
                    return;
                }
                target.evaluateJavascript(js, val -> {
                    try {
                        JSONObject res = new JSONObject();
                        res.put("status", "ok");
                        res.put("result", val);
                        jsOut[0] = res.toString();
                    } catch (Throwable t) {
                        jsOut[0] = err(t.getMessage());
                    } finally {
                        latch.countDown();
                    }
                });
            } catch (Throwable t) {
                jsOut[0] = err(t.getMessage());
                latch.countDown();
            }
        });
        if (!latch.await(4500, TimeUnit.MILLISECONDS)) {
            return err("webview_eval_timeout");
        }
        return jsOut[0];
    }

    private static String startInternalActivity(String clsName) throws Exception {
        if (clsName == null || clsName.isEmpty()) {
            return err("activity_class_required");
        }
        Context ctx = sTopActivity.get();
        if (ctx == null) {
            ctx = ConnectorPrefs.resolveAppContext();
        }
        if (ctx == null) {
            return err("no_context");
        }
        String fqcn = clsName.startsWith(".") ? (sPkgName + clsName) : clsName;
        Intent intent = new Intent();
        intent.setClassName(sPkgName, fqcn);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(intent);
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("started", fqcn);
        return res.toString();
    }

    private static String openUri(String uriStr) throws Exception {
        if (uriStr == null || uriStr.isEmpty()) {
            return err("uri_required");
        }
        Context ctx = sTopActivity.get();
        if (ctx == null) {
            ctx = ConnectorPrefs.resolveAppContext();
        }
        if (ctx == null) {
            return err("no_context");
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(uriStr));
        intent.setPackage(sPkgName);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(intent);
        return "{\"status\":\"ok\"}";
    }

    private static String dispatchTap(String arg) throws Exception {
        String[] p = arg.trim().split("\\s+");
        if (p.length < 2) {
            return err("usage: TOUCH <x> <y>");
        }
        View decor = getTopRootView();
        if (decor == null) {
            return err("no_top_window");
        }
        int[] loc = new int[2];
        decor.getLocationOnScreen(loc);
        float x = Float.parseFloat(p[0]) - loc[0];
        float y = Float.parseFloat(p[1]) - loc[1];
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime + 25, MotionEvent.ACTION_UP, x, y, 0);
        decor.dispatchTouchEvent(down);
        decor.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
        return "{\"status\":\"ok\"}";
    }

    private static String dispatchSwipe(String arg) throws Exception {
        String[] p = arg.trim().split("\\s+");
        if (p.length < 4) {
            return err("usage: SWIPE <x1> <y1> <x2> <y2> [ms]");
        }
        float x1 = Float.parseFloat(p[0]);
        float y1 = Float.parseFloat(p[1]);
        float x2 = Float.parseFloat(p[2]);
        float y2 = Float.parseFloat(p[3]);
        long dur = p.length >= 5 ? Math.min(2000, Math.max(50, Long.parseLong(p[4]))) : 220L;
        int steps = Math.max(4, (int) (dur / 16));
        long downTime = SystemClock.uptimeMillis();
        runOnMain(() -> {
            View decor = getTopRootView();
            if (decor == null) return err("no_top_window");
            int[] loc = new int[2];
            decor.getLocationOnScreen(loc);
            MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x1 - loc[0], y1 - loc[1], 0);
            decor.dispatchTouchEvent(down);
            down.recycle();
            return "{\"status\":\"ok\"}";
        });
        for (int i = 1; i <= steps; i++) {
            float frac = (float) i / steps;
            float cx = x1 + (x2 - x1) * frac;
            float cy = y1 + (y2 - y1) * frac;
            long evTime = downTime + (dur * i) / steps;
            runOnMain(() -> {
                View decor = getTopRootView();
                if (decor != null) {
                    int[] loc = new int[2];
                    decor.getLocationOnScreen(loc);
                    MotionEvent mv = MotionEvent.obtain(downTime, evTime, MotionEvent.ACTION_MOVE, cx - loc[0], cy - loc[1], 0);
                    decor.dispatchTouchEvent(mv);
                    mv.recycle();
                }
                return "{\"status\":\"ok\"}";
            });
            Thread.sleep(Math.max(8, dur / steps));
        }
        runOnMain(() -> {
            View decor = getTopRootView();
            if (decor != null) {
                int[] loc = new int[2];
                decor.getLocationOnScreen(loc);
                MotionEvent up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2 - loc[0], y2 - loc[1], 0);
                decor.dispatchTouchEvent(up);
                up.recycle();
            }
            return "{\"status\":\"ok\"}";
        });
        return "{\"status\":\"ok\"}";
    }

    private static String inputTextFocused(String text) throws Exception {
        if (text == null || text.isEmpty()) {
            return err("text_required");
        }
        View focus = findFocusedViewInRoots();
        if (focus instanceof TextView) {
            ((TextView) focus).append(text);
            return "{\"status\":\"ok\",\"mode\":\"append\"}";
        }
        if (focus != null) {
            InputConnection ic = focus.onCreateInputConnection(new EditorInfo());
            if (ic != null && ic.commitText(text, 1)) {
                return "{\"status\":\"ok\",\"mode\":\"input_connection\"}";
            }
        }
        View root = getTopRootView();
        Activity top = sTopActivity.get();
        if (root == null && top == null) {
            return err("no_top_window");
        }
        KeyCharacterMap kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        KeyEvent[] events = kcm.getEvents(text.toCharArray());
        if (events != null) {
            for (KeyEvent ev : events) {
                if (root != null) {
                    root.dispatchKeyEvent(ev);
                } else {
                    top.dispatchKeyEvent(ev);
                }
            }
            return "{\"status\":\"ok\",\"mode\":\"key_events\"}";
        }
        return err("cannot_dispatch_text");
    }

    private static String pasteTextFocused(String text) throws Exception {
        if (text == null) {
            return err("text_required");
        }
        View root = getTopRootView();
        Activity top = sTopActivity.get();
        Context ctx = top != null ? top : ConnectorPrefs.resolveAppContext();
        if (ctx != null) {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("eso", text));
            }
        }
        long now = SystemClock.uptimeMillis();
        KeyEvent kd = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE, 0);
        KeyEvent ku = new KeyEvent(now, now + 15, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PASTE, 0);
        if (root != null) {
            root.dispatchKeyEvent(kd);
            root.dispatchKeyEvent(ku);
        } else if (top != null) {
            top.dispatchKeyEvent(kd);
            top.dispatchKeyEvent(ku);
        } else {
            return err("no_top_window");
        }
        return "{\"status\":\"ok\"}";
    }

    private static String sendKeyEvent(String arg) throws Exception {
        View root = getTopRootView();
        Activity top = sTopActivity.get();
        if (root == null && top == null) {
            return err("no_top_window");
        }
        int code = Integer.parseInt(arg.trim());
        long now = SystemClock.uptimeMillis();
        KeyEvent kd = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0);
        KeyEvent ku = new KeyEvent(now, now + 15, KeyEvent.ACTION_UP, code, 0);
        if (root != null) {
            root.dispatchKeyEvent(kd);
            root.dispatchKeyEvent(ku);
        } else {
            top.dispatchKeyEvent(kd);
            top.dispatchKeyEvent(ku);
        }
        return "{\"status\":\"ok\",\"key\":" + code + "}";
    }

    private static String dumpTopIntent() throws Exception {
        Activity top = sTopActivity.get();
        if (top == null) {
            return err("no_top_activity");
        }
        Intent in = top.getIntent();
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("activity", top.getClass().getName());
        if (in != null) {
            res.put("action", in.getAction() != null ? in.getAction() : "");
            res.put("data", in.getDataString() != null ? in.getDataString() : "");
            JSONObject extras = new JSONObject();
            android.os.Bundle b = in.getExtras();
            if (b != null) {
                for (String k : b.keySet()) {
                    extras.put(k, String.valueOf(b.get(k)));
                }
            }
            res.put("extras", extras);
        }
        return res.toString();
    }

    private static String focusView(String query) throws Exception {
        View target = findTargetView(collectViews(), query);
        if (target == null) {
            return err("view_not_found: " + query);
        }
        target.setFocusableInTouchMode(true);
        boolean ok = target.requestFocus();
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("focused", ok);
        res.put("cls", target.getClass().getSimpleName());
        return res.toString();
    }

    private static String captureViewScreenshot() throws Exception {
        Activity top = sTopActivity.get();
        if (top == null || top.getWindow() == null) {
            return err("no_top_activity");
        }
        View decor = top.getWindow().getDecorView();
        int w = decor.getWidth();
        int h = decor.getHeight();
        if (w <= 0 || h <= 0) {
            return err("zero_bounds");
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        decor.draw(canvas);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 90, baos);
        bmp.recycle();
        String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("w", w);
        res.put("h", h);
        res.put("b64", b64);
        return res.toString();
    }

    private static String readPrefs(String prefName) throws Exception {
        Context ctx = ConnectorPrefs.resolveAppContext();
        if (ctx == null) {
            return err("no_context");
        }
        String name = (prefName == null || prefName.isEmpty()) ? (sPkgName + "_preferences") : prefName;
        SharedPreferences sp = ctx.getSharedPreferences(name, Context.MODE_PRIVATE);
        JSONObject data = new JSONObject();
        for (Map.Entry<String, ?> entry : sp.getAll().entrySet()) {
            data.put(entry.getKey(), String.valueOf(entry.getValue()));
        }
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("name", name);
        res.put("entries", data);
        return res.toString();
    }

    private static String writePrefs(String arg) throws Exception {
        String[] parts = arg.split("\\|", 4);
        if (parts.length < 4) {
            return err("usage: PREFS_SET <prefName>|<key>|<str|int|bool>|<val>");
        }
        Context ctx = ConnectorPrefs.resolveAppContext();
        if (ctx == null) {
            return err("no_context");
        }
        String name = parts[0].trim().isEmpty() ? (sPkgName + "_preferences") : parts[0].trim();
        String key = parts[1].trim();
        String type = parts[2].trim().toLowerCase();
        String val = parts[3];
        SharedPreferences.Editor ed = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit();
        switch (type) {
            case "int":
                ed.putInt(key, Integer.parseInt(val.trim()));
                break;
            case "bool":
                ed.putBoolean(key, Boolean.parseBoolean(val.trim()));
                break;
            default:
                ed.putString(key, val);
                break;
        }
        ed.apply();
        return "{\"status\":\"ok\"}";
    }

    private static String listAllPrefs() throws Exception {
        Context ctx = ConnectorPrefs.resolveAppContext();
        if (ctx == null) {
            return err("no_context");
        }
        File prefsDir = new File(ctx.getApplicationInfo().dataDir, "shared_prefs");
        JSONObject filesObj = new JSONObject();
        File[] files = prefsDir.listFiles();
        if (files != null) {
            for (File f : files) {
                String fname = f.getName();
                if (!fname.endsWith(".xml")) {
                    continue;
                }
                String prefName = fname.substring(0, fname.length() - 4);
                SharedPreferences sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                JSONObject data = new JSONObject();
                for (Map.Entry<String, ?> entry : sp.getAll().entrySet()) {
                    data.put(entry.getKey(), String.valueOf(entry.getValue()));
                }
                filesObj.put(prefName, data);
            }
        }
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("files", filesObj);
        return res.toString();
    }

    private static String getClipboardText() throws Exception {
        Activity top = sTopActivity.get();
        Context ctx = top != null ? top : ConnectorPrefs.resolveAppContext();
        if (ctx == null) {
            return err("no_context");
        }
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return err("no_clipboard_service");
        }
        String text = "";
        ClipData clip = cm.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0) {
            CharSequence cs = clip.getItemAt(0).coerceToText(ctx);
            if (cs != null) {
                text = cs.toString();
            }
        }
        JSONObject res = new JSONObject();
        res.put("status", "ok");
        res.put("text", text);
        return res.toString();
    }

    private static String setClipboardText(String text) throws Exception {
        Activity top = sTopActivity.get();
        Context ctx = top != null ? top : ConnectorPrefs.resolveAppContext();
        if (ctx == null) {
            return err("no_context");
        }
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return err("no_clipboard_service");
        }
        cm.setPrimaryClip(ClipData.newPlainText("eso", text != null ? text : ""));
        return "{\"status\":\"ok\"}";
    }

    private static String err(String msg) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("status", "error");
            obj.put("message", msg);
            return obj.toString();
        } catch (Throwable ignored) {
            return "{\"status\":\"error\"}";
        }
    }
}
