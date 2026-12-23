package io.github.sol01st.dailycheckin;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 令牌存取与静默续期。
 *
 * 这些站点是同一套 sub2api 后端，登录后会同时给两样东西：
 *  - auth_token：访问令牌，有效期 24 小时
 *  - refresh_token：刷新令牌，长期有效，每次刷新会轮转成新的
 *
 * 前端 JS 本来就会用 refresh_token 换 auth_token，我们直接调同一个接口
 * POST /api/v1/auth/refresh {refresh_token}，比藏一个 WebView 等 JS 跑完可靠得多。
 *
 * 存三样：token_<host> / refresh_<host> / token_exp_<host>（毫秒时间戳）
 */
public final class TokenStore {
    private static final String TAG = "TokenStore";
    private static final String PREFS = "signin";

    /** 剩余寿命低于这个值就去续期（令牌 24 小时，提前 6 小时比较稳）。 */
    public static final long REFRESH_MARGIN_MS = 6L * 60 * 60 * 1000;

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private TokenStore() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String token(Context c, String host) {
        String t = prefs(c).getString("token_" + host, "");
        return (t == null || t.isEmpty() || "null".equals(t)) ? "" : t;
    }

    public static String refreshToken(Context c, String host) {
        String t = prefs(c).getString("refresh_" + host, "");
        return (t == null || t.isEmpty() || "null".equals(t)) ? "" : t;
    }

    public static long expiresAt(Context c, String host) {
        return prefs(c).getLong("token_exp_" + host, 0L);
    }

    public static boolean hasRefresh(Context c, String host) {
        return !refreshToken(c, host).isEmpty();
    }

    /** 剩余寿命不足 margin 就返回 true；不知道过期时间时也返回 true（值得试一次续期）。 */
    public static boolean needsRefresh(Context c, String host) {
        long exp = expiresAt(c, host);
        if (exp <= 0) return true;
        return exp - System.currentTimeMillis() < REFRESH_MARGIN_MS;
    }

    /** 剩余寿命是否还有至少 hours 小时（用于判断"刚续过，不用再续"）。 */
    public static boolean freshFor(Context c, String host, int hours) {
        long exp = expiresAt(c, host);
        if (exp <= 0) return false;
        return exp - System.currentTimeMillis() >= hours * 3600_000L;
    }

    public static void saveToken(Context c, String host, String token) {
        prefs(c).edit().putString("token_" + host, token).apply();
    }

    /** 保存登录/续期拿到的全套凭据。expiresInSec <= 0 表示未知，不写过期时间。 */
    public static void saveSession(Context c, String host, String access, String refresh, long expiresInSec) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (access != null && !access.isEmpty()) e.putString("token_" + host, access);
        if (refresh != null && !refresh.isEmpty()) e.putString("refresh_" + host, refresh);
        if (expiresInSec > 0) {
            e.putLong("token_exp_" + host, System.currentTimeMillis() + expiresInSec * 1000L);
        }
        // 用 commit 而非 apply：refresh_token 是轮转的，连续两次续期时
        // 第二次必须读到第一次写回的新值，否则会拿已作废的旧令牌去换。
        e.commit();
    }

    /** 清掉某个站点的全部凭据（重新登录时用）。 */
    public static void clear(Context c, String host) {
        prefs(c).edit()
                .remove("token_" + host)
                .remove("refresh_" + host)
                .remove("token_exp_" + host)
                .commit();
    }

    /**
     * 用 refresh_token 换新的 auth_token。
     *
     * @return true 表示换到了新令牌并已落盘
     */
    public static boolean refresh(Context c, String host) {
        String rt = refreshToken(c, host);
        if (rt.isEmpty()) {
            Log.i(TAG, host + " no refresh token stored");
            return false;
        }
        String body;
        try {
            body = "{\"refresh_token\":" + JSONObject.quote(rt) + "}";
        } catch (Throwable e) {
            return false;
        }
        String resp = null;
        for (String base : new String[]{"/api/v1", "/api"}) {
            resp = post("https://" + host + base + "/auth/refresh", body);
            if (resp != null && resp.contains("access_token")) break;
            resp = null;
        }
        if (resp == null) {
            Log.w(TAG, host + " refresh request failed");
            return false;
        }
        try {
            JSONObject o = new JSONObject(resp);
            JSONObject data = o.optJSONObject("data");
            if (data == null) data = o;
            String access = data.optString("access_token", "");
            if (access.isEmpty()) {
                Log.w(TAG, host + " refresh returned no access_token");
                return false;
            }
            String newRt = data.optString("refresh_token", "");
            long expiresIn = data.optLong("expires_in", 0);
            saveSession(c, host, access, newRt.isEmpty() ? rt : newRt, expiresIn);
            Log.i(TAG, host + " token refreshed, expires_in=" + expiresIn);
            return true;
        } catch (Throwable e) {
            Log.w(TAG, host + " refresh parse failed: " + e);
            return false;
        }
    }

    /**
     * 确保手上有一个能用的令牌：快过期就先续期，续不到再返回现有的。
     * 任何情况下都返回「当前最好的令牌」，调用方拿去请求即可。
     */
    public static String ensureFresh(Context c, String host) {
        String existing = token(c, host);
        if (existing.isEmpty()) {
            return "";
        }
        if (!needsRefresh(c, host)) {
            return existing;
        }
        refresh(c, host);
        return token(c, host);
    }

    /** 服务端返回 401 时的应急续期：refresh_token 还在就换，换到了返回 true。 */
    public static boolean repair(Context c, String host) {
        if (!hasRefresh(c, host)) return false;
        return refresh(c, host);
    }

    /** 登录时把 localStorage 里的整套凭据抓下来。 */
    public static void adoptFromStorage(Context c, String host, String access, String refresh, long expiresInSec) {
        if (access == null || access.isEmpty()) return;
        saveSession(c, host, access, refresh, expiresInSec);
        Log.i(TAG, host + " session captured, refresh=" + (refresh != null && !refresh.isEmpty()));
    }

    private static String post(String endpoint, String body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(endpoint).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            c.setDoOutput(true);
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
            if (is == null) return null;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            is.close();
            return bos.toString("UTF-8");
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}