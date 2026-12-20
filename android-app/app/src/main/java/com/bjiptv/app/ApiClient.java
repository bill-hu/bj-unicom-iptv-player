package com.bjiptv.app;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 请求服务器 /api/channels，解析频道列表 */
public class ApiClient {
    public interface Callback {
        void onSuccess(List<Channel> channels);
        void onError(String msg);
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    public void fetchChannels(String baseUrl, Callback cb) {
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String urlStr = baseUrl.replaceAll("/+$", "") + "/api/channels";
                URL url = new URL(urlStr);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(15000);
                conn.setRequestMethod("GET");
                int code = conn.getResponseCode();
                if (code != 200) {
                    main.post(() -> cb.onError("服务器返回 HTTP " + code));
                    return;
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                }
                List<Channel> list = parse(sb.toString());
                if (list.isEmpty()) {
                    main.post(() -> cb.onError("频道列表为空"));
                } else {
                    main.post(() -> cb.onSuccess(list));
                }
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                main.post(() -> cb.onError(msg));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private List<Channel> parse(String json) throws Exception {
        JSONArray arr = new JSONArray(json);
        List<Channel> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            Channel c = new Channel();
            c.number = o.optInt("number", 0);
            c.name = o.optString("name", "");
            c.group = o.optString("group", "");
            c.logo = o.optString("logo", "");
            c.id = o.optString("id", "");
            c.cnt = o.optInt("cnt", 1);
            c.addr = o.optString("addr", "");
            c.url = o.optString("url", "");
            list.add(c);
        }
        return list;
    }
}
