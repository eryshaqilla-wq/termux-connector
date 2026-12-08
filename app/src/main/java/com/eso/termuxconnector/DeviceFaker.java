package com.eso.termuxconnector;

import android.os.Build;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Random;

/**
 * Deterministic & customizable per-app device identity generator (Android Faker lite).
 * Supports full randomization, deterministic seed, and per-field JSON customization.
 */
public final class DeviceFaker {

    public static final class DevicePreset {
        final String brand;
        final String manufacturer;
        final String model;
        final String device;
        final String product;
        final String hardware;
        final String buildId;
        final String fingerprint;
        final String tac;

        DevicePreset(String brand, String manufacturer, String model, String device,
                     String product, String hardware, String buildId, String fingerprint, String tac) {
            this.brand = brand;
            this.manufacturer = manufacturer;
            this.model = model;
            this.device = device;
            this.product = product;
            this.hardware = hardware;
            this.buildId = buildId;
            this.fingerprint = fingerprint;
            this.tac = tac;
        }
    }

    private static final DevicePreset[] PRESETS = new DevicePreset[]{
            new DevicePreset("samsung", "samsung", "SM-S928B", "e3q", "e3qxeea", "qcom",
                    "UP1A.231005.007",
                    "samsung/e3qxeea/e3q:14/UP1A.231005.007/S928BXXU1AWM9:user/release-keys",
                    "35489211"),
            new DevicePreset("Xiaomi", "Xiaomi", "23127PN0CG", "houji", "houji_global", "qcom",
                    "UKQ1.230804.001",
                    "Xiaomi/houji_global/houji:14/UKQ1.230804.001/V816.0.5.0.UNCMIXM:user/release-keys",
                    "86421906"),
            new DevicePreset("google", "Google", "Pixel 8 Pro", "husky", "husky", "husky",
                    "AP1A.240405.002",
                    "google/husky/husky:14/AP1A.240405.002/11480754:user/release-keys",
                    "35678912"),
            new DevicePreset("OnePlus", "OnePlus", "CPH2581", "OP594DL1", "CPH2581EEA", "qcom",
                    "UKQ1.230924.001",
                    "OnePlus/CPH2581EEA/OP594DL1:14/UKQ1.230924.001/U.16a2d3a_1-2:user/release-keys",
                    "86914505"),
            new DevicePreset("OPPO", "OPPO", "CPH2573", "OP5929L1", "CPH2573", "mt6989",
                    "UP1A.231005.007",
                    "OPPO/CPH2573/OP5929L1:14/UP1A.231005.007/U.15e4b2a_1:user/release-keys",
                    "86331806"),
            new DevicePreset("vivo", "vivo", "V2309A", "PD2309", "PD2309", "mt6989",
                    "UP1A.231005.007",
                    "vivo/PD2309/PD2309:14/UP1A.231005.007/compiler12041521:user/release-keys",
                    "86712006"),
            new DevicePreset("realme", "realme", "RMX3800", "RE58C2L1", "RMX3800", "qcom",
                    "UKQ1.230924.001",
                    "realme/RMX3800/RE58C2L1:14/UKQ1.230924.001/S.14f2d80_1:user/release-keys",
                    "86552306"),
            new DevicePreset("POCO", "Xiaomi", "24069PC21G", "peridot", "peridot_global", "qcom",
                    "UKQ1.240116.001",
                    "POCO/peridot_global/peridot:14/UKQ1.240116.001/V816.0.4.0.UNPMIXM:user/release-keys",
                    "86841207")
    };

    private static final String[][] CARRIERS = new String[][]{
            {"Telkomsel", "51010"},
            {"XL", "51011"},
            {"INDOSAT", "51001"},
            {"3", "51089"}
    };

    public static final class Profile {
        public String seed;
        public String brand;
        public String manufacturer;
        public String model;
        public String device;
        public String product;
        public String hardware;
        public String buildId;
        public String fingerprint;
        public String androidId;
        public String gaid;
        public String gsfId;
        public String imei;
        public String mac;
        public String ssid;
        public String bssid;
        public String operatorName;
        public String operatorCode;
        public byte[] drmId;
        public String userAgent;

        public JSONObject toJson(boolean enabled, Boolean overrideState) {
            JSONObject obj = new JSONObject();
            try {
                obj.put("enabled", enabled);
                obj.put("override", overrideState != null ? overrideState : JSONObject.NULL);
                obj.put("seed", seed != null ? seed : "");
                obj.put("brand", brand);
                obj.put("manufacturer", manufacturer);
                obj.put("model", model);
                obj.put("device", device);
                obj.put("product", product);
                obj.put("hardware", hardware);
                obj.put("build_id", buildId);
                obj.put("fingerprint", fingerprint);
                obj.put("android_id", androidId);
                obj.put("gaid", gaid);
                obj.put("gsf_id", gsfId);
                obj.put("imei", imei);
                obj.put("mac", mac);
                obj.put("ssid", ssid);
                obj.put("bssid", bssid);
                obj.put("operator", operatorName);
                obj.put("operator_code", operatorCode);
                obj.put("drm_id", bytesToHex(drmId));
                obj.put("user_agent", userAgent);
            } catch (Throwable ignored) {}
            return obj;
        }
    }

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static volatile Boolean sOverride = null;
    private static volatile Profile sActiveProfile = null;

    private DeviceFaker() {}

    public static void setOverride(Boolean enabled) {
        sOverride = enabled;
    }

    public static Boolean getOverride() {
        return sOverride;
    }

    public static boolean isEnabled() {
        Boolean ov = sOverride;
        if (ov != null) {
            return ov;
        }
        return ConnectorPrefs.isEnabled(null, ConnectorPrefs.KEY_DEVICE_FAKE, false);
    }

    public static synchronized Profile getActiveProfile(String fallbackPkg) {
        if (sActiveProfile == null) {
            String seed = (fallbackPkg != null && !fallbackPkg.isEmpty())
                    ? fallbackPkg
                    : "default";
            sActiveProfile = generateFromSeed(seed);
        }
        return sActiveProfile;
    }

    public static synchronized Profile randomize() {
        byte[] b = new byte[12];
        SECURE_RANDOM.nextBytes(b);
        String seed = "rand-" + bytesToHex(b);
        sActiveProfile = generateFromSeed(seed);
        sOverride = Boolean.TRUE;
        return sActiveProfile;
    }

    public static synchronized Profile applySeed(String seed) {
        sActiveProfile = generateFromSeed(seed != null && !seed.isEmpty() ? seed : "eso");
        sOverride = Boolean.TRUE;
        return sActiveProfile;
    }

    public static synchronized Profile customize(JSONObject json, String fallbackPkg) {
        Profile base = sActiveProfile != null
                ? copyProfile(sActiveProfile)
                : generateFromSeed(fallbackPkg != null ? fallbackPkg : "custom");
        if (json != null) {
            String seed = json.optString("seed", "");
            if (!seed.isEmpty()) {
                base = generateFromSeed(seed);
            }
            base.brand = pick(json, "brand", base.brand);
            base.manufacturer = pick(json, "manufacturer", base.manufacturer);
            base.model = pick(json, "model", base.model);
            base.device = pick(json, "device", base.device);
            base.product = pick(json, "product", base.product);
            base.hardware = pick(json, "hardware", base.hardware);
            base.buildId = pick(json, "build_id", base.buildId);
            base.fingerprint = pick(json, "fingerprint", base.fingerprint);
            base.androidId = pick(json, "android_id", base.androidId);
            base.gaid = pick(json, "gaid", base.gaid);
            base.gsfId = pick(json, "gsf_id", base.gsfId);
            base.imei = pick(json, "imei", base.imei);
            base.mac = pick(json, "mac", base.mac);
            base.ssid = pick(json, "ssid", base.ssid);
            base.bssid = pick(json, "bssid", base.bssid);
            base.operatorName = pick(json, "operator", base.operatorName);
            base.operatorCode = pick(json, "operator_code", base.operatorCode);
            String drmHex = json.optString("drm_id", "");
            if (drmHex.length() >= 16) {
                base.drmId = hexToBytes(drmHex);
            }
            if (json.has("user_agent") && !json.optString("user_agent", "").isEmpty()) {
                base.userAgent = json.optString("user_agent");
            } else {
                base.userAgent = buildUserAgent(base.model, base.buildId);
            }
        }
        sActiveProfile = base;
        sOverride = Boolean.TRUE;
        return sActiveProfile;
    }

    private static String pick(JSONObject json, String key, String fallback) {
        if (json.has(key)) {
            String v = json.optString(key, "").trim();
            if (!v.isEmpty()) {
                return v;
            }
        }
        return fallback;
    }

    public static Profile generateFromSeed(String seed) {
        byte[] digest = sha256(seed);
        long seedLong = 0L;
        for (int i = 0; i < 8; i++) {
            seedLong = (seedLong << 8) | (digest[i] & 0xFFL);
        }
        Random rng = new Random(seedLong);

        DevicePreset preset = PRESETS[Math.abs(rng.nextInt()) % PRESETS.length];
        String[] carrier = CARRIERS[Math.abs(rng.nextInt()) % CARRIERS.length];

        Profile p = new Profile();
        p.seed = seed;
        p.brand = preset.brand;
        p.manufacturer = preset.manufacturer;
        p.model = preset.model;
        p.device = preset.device;
        p.product = preset.product;
        p.hardware = preset.hardware;
        p.buildId = preset.buildId;
        p.fingerprint = preset.fingerprint;

        p.androidId = randomHex(rng, 16);
        p.gaid = String.format(Locale.US, "%s-%s-4%s-%x%s-%s",
                randomHex(rng, 8),
                randomHex(rng, 4),
                randomHex(rng, 3),
                8 + rng.nextInt(4),
                randomHex(rng, 3),
                randomHex(rng, 12));
        StringBuilder gsf = new StringBuilder("3");
        for (int i = 0; i < 18; i++) {
            gsf.append(rng.nextInt(10));
        }
        p.gsfId = gsf.toString();
        p.imei = generateValidImei(preset.tac, rng);
        p.mac = generateMac(rng);
        p.bssid = generateMac(rng);
        p.ssid = "WiFi-" + randomHex(rng, 4).toUpperCase(Locale.US);
        p.operatorName = carrier[0];
        p.operatorCode = carrier[1];
        p.drmId = new byte[32];
        rng.nextBytes(p.drmId);
        p.userAgent = buildUserAgent(p.model, p.buildId);
        return p;
    }

    private static Profile copyProfile(Profile src) {
        Profile p = new Profile();
        p.seed = src.seed;
        p.brand = src.brand;
        p.manufacturer = src.manufacturer;
        p.model = src.model;
        p.device = src.device;
        p.product = src.product;
        p.hardware = src.hardware;
        p.buildId = src.buildId;
        p.fingerprint = src.fingerprint;
        p.androidId = src.androidId;
        p.gaid = src.gaid;
        p.gsfId = src.gsfId;
        p.imei = src.imei;
        p.mac = src.mac;
        p.ssid = src.ssid;
        p.bssid = src.bssid;
        p.operatorName = src.operatorName;
        p.operatorCode = src.operatorCode;
        p.drmId = src.drmId != null ? src.drmId.clone() : new byte[32];
        p.userAgent = src.userAgent;
        return p;
    }

    private static String buildUserAgent(String model, String buildId) {
        String ver = Build.VERSION.RELEASE != null ? Build.VERSION.RELEASE : "14";
        return String.format(Locale.US,
                "Mozilla/5.0 (Linux; Android %s; %s Build/%s; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.135 Mobile Safari/537.36",
                ver, model, buildId);
    }

    private static String generateValidImei(String tac, Random rng) {
        StringBuilder sb = new StringBuilder(tac);
        while (sb.length() < 14) {
            sb.append(rng.nextInt(10));
        }
        int sum = 0;
        for (int i = 0; i < 14; i++) {
            int d = sb.charAt(i) - '0';
            if (i % 2 == 1) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
        }
        int check = (10 - (sum % 10)) % 10;
        sb.append(check);
        return sb.toString();
    }

    private static String generateMac(Random rng) {
        byte[] m = new byte[6];
        rng.nextBytes(m);
        m[0] = (byte) ((m[0] & 0xFC) | 0x02); // locally administered unicast
        return String.format(Locale.US, "%02x:%02x:%02x:%02x:%02x:%02x",
                m[0], m[1], m[2], m[3], m[4], m[5]);
    }

    private static String randomHex(Random rng, int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(Integer.toHexString(rng.nextInt(16)));
        }
        return sb.toString();
    }

    private static byte[] sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return s.getBytes(StandardCharsets.UTF_8);
        }
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b));
        }
        return sb.toString();
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length() & ~1;
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            out[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return out;
    }
}
