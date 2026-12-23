package io.github.sol01st.dailycheckin;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 内置浏览器：在 App 内打开签到网站，登录/签到都在这里完成，不跳出外部浏览器。
 * 通过 intent extra "url" 传入目标地址。
 */
public class WebActivity extends Activity {
    private static final int INK = Color.rgb(25, 45, 38);
    private static final int GREEN = Color.rgb(20, 107, 85);
    private static final int BG = Color.rgb(246, 248, 247);

    private WebView web;
    private ProgressBar progress;
    private TextView titleView;
    private String mode = "";
    private boolean signinDone = false;
    private int tokenPoll = 0;
    private boolean tokenWatching = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        String url = getIntent().getStringExtra("url");
        mode = getIntent().getStringExtra("mode");
        if (mode == null) mode = "";
        if (url == null || url.isEmpty()) {
            Toast.makeText(this, "链接为空", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        // 重新登录：清掉该站点的登录态（只清本站，不影响另一个站点）
        if ("relogin".equals(mode)) {
            try {
                CookieManager cm = CookieManager.getInstance();
                String h = Uri.parse(url).getHost();
                if (h != null) {
                    // 逐条删除该 host 的 cookie
                    String cookies = cm.getCookie("https://" + h);
                    if (cookies != null) {
                        for (String kv : cookies.split(";")) {
                            String name = kv.split("=")[0].trim();
                            if (!name.isEmpty()) {
                                cm.setCookie("https://" + h, name + "=; Max-Age=0; Path=/");
                            }
                        }
                    }
                }
                cm.flush();
                // 同时清掉本地保存的整套凭据（token + refresh_token + 过期时间）
                TokenStore.clear(this, h);
                Toast.makeText(this, "已清除本站登录状态，请重新登录", Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {}
        }

        int statusBar = statusBarHeight();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(0, statusBar, 0, 0);

        // 顶部栏：返回 + 标题 + 刷新
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.WHITE);
        bar.setPadding(dp(8), dp(10), dp(8), dp(10));
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(30);
        back.setTextColor(GREEN);
        back.setPadding(dp(10), 0, dp(10), 0);
        back.setOnClickListener(v -> {
            if (web != null && web.canGoBack()) web.goBack();
            else finish();
        });
        bar.addView(back, new LinearLayout.LayoutParams(-2, -2));

        titleView = new TextView(this);
        titleView.setText("加载中…");
        titleView.setTextSize(16);
        titleView.setTextColor(INK);
        titleView.setSingleLine(true);
        titleView.setTypeface(Typeface.create("sans-serif-medium", 0));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
        tp.setMargins(dp(6), 0, dp(6), 0);
        bar.addView(titleView, tp);

        TextView refresh = new TextView(this);
        refresh.setText("↻");
        refresh.setTextSize(22);
        refresh.setTextColor(GREEN);
        refresh.setPadding(dp(10), 0, dp(10), 0);
        refresh.setOnClickListener(v -> { if (web != null) web.reload(); });
        bar.addView(refresh, new LinearLayout.LayoutParams(-2, -2));

        // 顶部细进度条
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressDrawable(new GradientDrawable());
        progress.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(3)));
        root.addView(progress);

        // WebView
        web = new WebView(this);
        configureWeb(web);
        FrameLayout fp = new FrameLayout(this);
        fp.addView(web, new FrameLayout.LayoutParams(-1, -1));
        root.addView(fp, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        web.loadUrl(url);
    }

    private void configureWeb(WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // 用桌面 UA，部分站点对 WebView UA 有降级
        s.setUserAgentString("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        try { s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW); } catch (Throwable ignored) {}

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        try { cm.setAcceptThirdPartyCookies(w, true); } catch (Throwable ignored) {}

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (u == null) return true;
                String scheme = u.getScheme();
                String host = u.getHost();
                // http/https 全部留在 WebView 内（登录、签到跳转都在这）
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    return false;
                }
                // 其它 scheme（支付宝/微信/pay 等）交给系统
                try {
                    android.content.Intent i = new android.content.Intent(
                            android.content.Intent.ACTION_VIEW, u);
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception ignored) {}
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                String t = view.getTitle();
                titleView.setText(t != null && !t.isEmpty() ? t : hostOf(url));
                // 登录后把 localStorage 的 auth_token 存进 prefs，供后台签到 Service 直调接口。
                // 用持续轮询：登录成功后 SPA 是前端路由跳转，不会再触发 onPageFinished。
                tokenPoll = 0;
                if (!tokenWatching) {
                    tokenWatching = true;
                    watchToken(view);
                }
                if ("signin".equals(mode) && !signinDone) {
                    // 页面加载完再稍等，确保前端 JS 已绑定按钮事件
                    view.postDelayed(() -> tryAutoSignin(view), 1200);
                }
            }

            @Override
            public void onReceivedError(WebView view, int code, String desc, String failingUrl) {
                if (failingUrl != null && failingUrl.equals(view.getUrl())) {
                    Toast.makeText(WebActivity.this, "加载失败：" + desc, Toast.LENGTH_LONG).show();
                }
            }
        });

        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setProgress(newProgress);
                progress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public void onReceivedTitle(WebView view, String t) {
                if (t != null && !t.isEmpty()) titleView.setText(t);
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    /**
     * 持续监听 localStorage 的 auth_token。
     * 登录成功后前端是路由跳转，不会触发 onPageFinished，所以必须长轮询。
     * 一旦取到有效令牌就存 prefs 并停止监听。
     */
    private void watchToken(WebView view) {
        if (view == null || isFinishing()) return;
        final String host = hostOf(view.getUrl());
        if (host == null || host.isEmpty()) {
            tokenWatching = false;
            return;
        }
        // 一次读全三样：auth_token / refresh_token / token_expires_at（前端把它们存在 localStorage）
        view.evaluateJavascript(
                "(function(){"
                        + "var g=function(k){var v=localStorage.getItem(k);"
                        + "return (v&&v!=='null')?v:'';};"
                        + "return JSON.stringify({a:g('auth_token'),"
                        + "r:g('refresh_token'),e:g('token_expires_at')});})()",
                raw -> {
            String token = "";
            String refresh = "";
            long expiresInSec = 0;
            try {
                String json = raw == null ? "" : raw.trim();
                if (json.startsWith("\"") && json.endsWith("\"")) {
                    // evaluateJavascript 返回的是「字符串套 JSON」，先解一层
                    json = json.substring(1, json.length() - 1)
                            .replace("\\\"", "\"").replace("\\\\", "\\");
                }
                org.json.JSONObject o = new org.json.JSONObject(json);
                token = o.optString("a", "").trim();
                refresh = o.optString("r", "").trim();
                String expStr = o.optString("e", "").trim();
                if (!expStr.isEmpty()) {
                    long exp = Long.parseLong(expStr);
                    expiresInSec = Math.max(0, (exp - System.currentTimeMillis()) / 1000);
                }
            } catch (Throwable ignored) {}
            if (!token.isEmpty() && token.length() > 40) {
                TokenStore.adoptFromStorage(this, host, token, refresh, expiresInSec);
                tokenWatching = false;
                return;
            }
            // 最多监听 5 分钟，足够用户完成登录
            if (++tokenPoll < 100) {
                view.postDelayed(() -> watchToken(view), 3000);
            } else {
                tokenWatching = false;
            }
        });
    }

    /** 注入 JS：检测登录态 → 找到签到按钮 → 点击 → 回传结果。 */
    private void tryAutoSignin(WebView view) {
        // 分两步：先探测页面状态（是否登录页 / 是否已有签到按钮）
        final String probe =
                "(function(){"
              + "var pwd=document.querySelector('input[type=password]');"
              + "var title=(document.title||'');"
              + "if(pwd || title.indexOf('登录')>=0) return 'LOGIN';"
              + "var cands=[];"
              + "var all=document.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit]');"
              + "for(var i=0;i<all.length;i++){var e=all[i];"
              + "var txt=(e.innerText||e.textContent||e.value||'').trim();"
              + "if(txt.indexOf('签到')>=0 && txt.length<=12) cands.push(txt);}"
              + "return cands.length? ('BTNS:'+cands.join('|')) : 'NOBTN';"
              + "})()";
        view.evaluateJavascript(probe, state -> {
            String s = state == null ? "" : state.replace("\"", "");
            if (s.startsWith("LOGIN")) {
                Toast.makeText(this, "账号可能已失效，请点「重新登录」", Toast.LENGTH_LONG).show();
                signinDone = true;
                return;
            }
            if (s.startsWith("NOBTN")) {
                Toast.makeText(this, "未找到签到按钮，可能今日已签", Toast.LENGTH_LONG).show();
                signinDone = true;
                return;
            }
            // 找到候选按钮，执行点击
            final String clickJs =
                    "(function(){"
                  + "var all=document.querySelectorAll('button,a,[role=button],input[type=button],input[type=submit]');"
                  + "for(var i=0;i<all.length;i++){var e=all[i];"
                  + "var txt=(e.innerText||e.textContent||e.value||'').trim();"
                  + "if((txt.indexOf('立即签到')>=0||txt.indexOf('签到领')>=0||txt==='签到')"
                  + "   && !e.disabled){e.click(); return 'CLICKED:'+txt;}}"
                  + "for(var i=0;i<all.length;i++){var e=all[i];"
                  + "var txt=(e.innerText||e.textContent||e.value||'').trim();"
                  + "if(txt.indexOf('签到')>=0 && !e.disabled){e.click(); return 'CLICKED:'+txt;}}"
                  + "return 'FAIL';})()";
            view.evaluateJavascript(clickJs, result -> {
                signinDone = true;
                String r = result == null ? "" : result.replace("\"", "");
                if (r.startsWith("CLICKED")) {
                    Toast.makeText(this, "已自动点击：" + r.substring(7), Toast.LENGTH_LONG).show();
                    // 点击后再刷新页面状态，让用户看到签到结果（可能弹窗或变"已签到"）
                    view.postDelayed(() -> {
                        final String after =
                                "(function(){var b=[];var all=document.querySelectorAll('button,a,[role=button]');"
                              + "for(var i=0;i<all.length;i++){var t=(all[i].innerText||all[i].textContent||'').trim();"
                              + "if(t.indexOf('签到')>=0&&t.length<=14)b.push(t);}return b.join('|');})()";
                        view.evaluateJavascript(after, v -> {
                            String msg = v == null ? "" : v.replace("\"", "");
                            if (msg.contains("已签") || msg.contains("明日") || msg.contains("明天")) {
                                Toast.makeText(this, "签到成功 ✓", Toast.LENGTH_LONG).show();
                            }
                        });
                    }, 1500);
                } else {
                    Toast.makeText(this, "签到按钮点击失败，请手动点一下", Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private String hostOf(String url) {
        try { return Uri.parse(url).getHost(); } catch (Exception e) { return "网页"; }
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) {
            try { return getResources().getDimensionPixelSize(id); } catch (Exception ignored) {}
        }
        return dp(28);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
