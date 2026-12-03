package com.healthlog.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 앱 안에 들어 있는 화면(assets/index.html)을 띄우는 껍데기.
 * 인터넷 권한이 없고, 앱에 포함된 화면 외의 주소로는 이동하지 않는다.
 */
public class MainActivity extends Activity {

    private static final String START_URL = "file:///android_asset/index.html";
    private static final String DATA_FILE = "health-data.json";

    private final Object fileLock = new Object();
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        setContentView(web);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportZoom(false);

        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // 앱에 포함된 화면이 아니면 열지 않는다.
                return !START_URL.equals(request.getUrl().toString());
            }
        });
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl(START_URL);
    }

    @Override
    protected void onPause() {
        // 화면을 떠나기 전에 아직 저장되지 않은 변경을 바로 기록한다.
        web.evaluateJavascript("try{flush()}catch(e){}", null);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript(
                "(function(){try{return window.appBack&&window.appBack()===true}catch(e){return false}})()",
                value -> {
                    if (!"true".equals(value)) {
                        finish();
                    }
                });
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private static String readAll(File file) throws Exception {
        try (InputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** 화면(JavaScript)에서 부르는 기능. */
    private class Bridge {

        /** 저장된 기록을 읽는다. 본 파일을 못 읽으면 직전 저장본(.bak)을 읽는다. */
        @JavascriptInterface
        public String loadData() {
            synchronized (fileLock) {
                String[] names = {DATA_FILE, DATA_FILE + ".bak"};
                for (String name : names) {
                    File file = new File(getFilesDir(), name);
                    if (file.exists() && file.length() > 0) {
                        try {
                            String text = readAll(file);
                            if (text.trim().startsWith("{")) {
                                return text;
                            }
                        } catch (Exception ignored) {
                            // 다음 후보를 시도한다.
                        }
                    }
                }
                return "";
            }
        }

        /** 기록 전체를 앱 전용 저장 공간에 쓴다. 임시 파일에 쓴 뒤 바꿔치기해서 중간에 꺼져도 깨지지 않게 한다. */
        @JavascriptInterface
        public void saveData(String json) throws Exception {
            synchronized (fileLock) {
                File dir = getFilesDir();
                File tmp = new File(dir, DATA_FILE + ".tmp");
                File main = new File(dir, DATA_FILE);
                File bak = new File(dir, DATA_FILE + ".bak");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                    out.getFD().sync();
                }
                if (main.exists()) {
                    bak.delete();
                    main.renameTo(bak);
                }
                if (!tmp.renameTo(main)) {
                    throw new Exception("rename failed");
                }
            }
        }

        /** 내보내기 파일을 다운로드 폴더에 저장하고, share가 true면 공유 창도 연다. */
        @JavascriptInterface
        public String saveFile(String name, String base64, boolean share) {
            try {
                byte[] bytes = Base64.decode(base64, Base64.DEFAULT);

                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                values.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);

                final Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    return "fail";
                }
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) {
                        return "fail";
                    }
                    out.write(bytes);
                }

                if (share) {
                    final Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("application/zip");
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    runOnUiThread(() -> startActivity(Intent.createChooser(send, "내보내기")));
                }
                return "ok";
            } catch (Exception e) {
                return "fail";
            }
        }
    }
}
