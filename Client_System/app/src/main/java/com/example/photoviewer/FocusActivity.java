package com.example.photoviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Study controls and server-calculated interval summaries. */
public class FocusActivity extends Activity {
    private static final int INK = 0xff183b38;
    private static final int GREEN = 0xff245f51;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private SharedPreferences preferences;
    private TokenVault vault;
    private String base;
    private String token;
    private String selectedId = "";
    private String errorMessage = "";
    private boolean busy;
    private boolean visible;
    private int generation;
    private JSONObject session;
    private JSONObject device = new JSONObject();
    private JSONArray history = new JSONArray();
    private TextView timer;
    private LinearLayout content;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            if (!busy && !token.isEmpty()) refresh(false);
            main.postDelayed(this, 3000);
        }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            updateTimer();
            main.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("focus", MODE_PRIVATE);
        base = preferences.getString("server", ServerAddress.DEFAULT);
        vault = new TokenVault(preferences);
        token = vault.load(base);
        if (state != null) selectedId = state.getString("selected", "");
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        main.post(poll);
        main.post(tick);
        if (!token.isEmpty()) refresh(true);
    }

    @Override protected void onPause() {
        visible = false;
        main.removeCallbacks(poll);
        main.removeCallbacks(tick);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("selected", selectedId);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        network.shutdown();
        super.onDestroy();
    }

    private int dp(int value) { return (int) (getResources().getDisplayMetrics().density * value); }

    private TextView text(String value, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(INK);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        view.setPadding(0, dp(7), 0, dp(7));
        return view;
    }

    private Button button(String title, Runnable action) {
        Button view = new Button(this);
        view.setText(title);
        view.setAllCaps(false);
        view.setTextColor(GREEN);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private void render() {
        int scrollPosition = 0;
        if (content != null && content.getParent() instanceof ScrollView)
            scrollPosition = ((ScrollView) content.getParent()).getScrollY();
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(0xfff6f8f4);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            outer.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(22), dp(14), dp(22), dp(24));
        scroll.addView(content);
        final int restorePosition = scrollPosition;
        scroll.post(() -> scroll.scrollTo(0, restorePosition));
        outer.addView(scroll);
        setContentView(outer);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text("FocusTracker", 25, true), new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(button("설정", this::settings));
        content.addView(header);
        content.addView(text(base, 11, false));
        if (!errorMessage.isEmpty()) {
            TextView warning = text(errorMessage, 13, false);
            warning.setTextColor(0xff9a3f22);
            content.addView(warning);
        }
        if (token.isEmpty()) {
            content.addView(text("로그인하고 공부 세션을 시작하세요.", 18, true));
            content.addView(button("서버 설정 및 로그인", this::settings));
            return;
        }
        boolean online = device.optBoolean("online");
        String camera = device.optString("camera_state");
        String cameraLabel = "present".equals(camera) ? "자리 감지됨" :
                "absent".equals(camera) ? "빈자리 감지됨" : "error".equals(camera) ? "카메라 오류" : "카메라 확인 중";
        content.addView(text(online ? "PC 연결됨 / " + cameraLabel : "PC 연결 대기", 13, false));
        if (device.optInt("queue_pending") > 0) content.addView(text("PC 전송 대기 " + device.optInt("queue_pending") + "건", 13, false));
        String pending = preferences.getString("command|" + base, "");
        if (!pending.isEmpty()) {
            content.addView(text("처리 결과를 확인 중인 명령이 있습니다.", 14, true));
            content.addView(button("같은 명령 다시 확인", this::retryCommand));
        }
        if (!selectedId.isEmpty()) {
            content.addView(button("진행 중 세션으로", () -> { selectedId = ""; refresh(true); }));
        }
        if (session == null) {
            content.addView(text("오늘의 공부를 시작해 보세요.", 20, true));
            Button start = button("공부 시작", () -> sendCommand("start"));
            start.setEnabled(!busy && pending.isEmpty());
            content.addView(start);
            timer = null;
        } else {
            String state = session.optString("state");
            content.addView(text(session.optString("title", "공부 세션"), 21, true));
            content.addView(text("running".equals(state) ? "공부 중" : "paused".equals(state) ? "휴식 중" : "종료된 세션", 16, true));
            timer = text("", 36, true);
            content.addView(timer);
            updateTimer();
            if (!"ended".equals(state)) {
                LinearLayout actions = new LinearLayout(this);
                Button pause = button("paused".equals(state) ? "계속하기" : "휴식", () -> sendCommand("paused".equals(state) ? "resume" : "pause"));
                Button stop = button("종료", () -> new AlertDialog.Builder(this).setTitle("세션을 종료할까요?")
                        .setPositiveButton("종료", (d, w) -> sendCommand("stop")).setNegativeButton("계속 공부", null).show());
                pause.setEnabled(!busy && pending.isEmpty());
                stop.setEnabled(!busy && pending.isEmpty());
                actions.addView(pause, new LinearLayout.LayoutParams(0, -2, 1));
                actions.addView(stop, new LinearLayout.LayoutParams(0, -2, 1));
                content.addView(actions);
            }
            JSONObject totals = session.optJSONObject("summary");
            if (totals != null) {
                content.addView(text("세션 기록", 18, true));
                metric("자리 비움", totals.optJSONObject("absence"));
                metric("지정 앱", totals.optJSONObject("application"));
                content.addView(text("휴식  " + duration(totals.optDouble("pause_seconds")), 16, false));
            }
            content.addView(text("타임라인", 18, true));
            JSONArray events = session.optJSONArray("events");
            if (events == null || events.length() == 0) content.addView(text("아직 기록된 구간이 없습니다.", 14, false));
            if (events != null) for (int i = events.length() - 1; i >= 0; i--) {
                JSONObject item = events.optJSONObject(i);
                if (item == null) continue;
                String kind = "absence".equals(item.optString("kind")) ? "자리 비움" : item.optString("app_name");
                String end = item.isNull("ended_at") ? ("ended".equals(state) ? clock(session.optString("ended_at")) : "기록 중") : clock(item.optString("ended_at"));
                String reference = item.optString("reference");
                String label = kind + (reference.isEmpty() ? "" : "  " + reference)
                        + "\n" + clock(item.optString("started_at")) + " ~ " + end;
                content.addView(button(label, () -> eventDetails(item)));
            }
        }
        content.addView(button(busy ? "불러오는 중" : "새로고침", () -> refresh(true)));
        content.addView(button("자리 비움 사진", () -> photoGallery(1)));
        content.addView(text("지난 세션", 18, true));
        for (int i = 0; i < history.length(); i++) {
            JSONObject past = history.optJSONObject(i);
            if (past == null) continue;
            String id = past.optString("id");
            String label = date(past.optString("started_at")) + "  " + ("ended".equals(past.optString("state")) ? "완료" : "진행 중");
            content.addView(button(label, () -> { selectedId = id; refresh(false); }));
        }
        content.addView(button("사진 게시판", () -> startActivity(new Intent(this, MainActivity.class))));
    }

    private void metric(String label, JSONObject item) {
        if (item != null) content.addView(text(label + "  " + item.optInt("count") + "회  " + duration(item.optDouble("seconds")), 16, false));
    }

    private static long timestamp(String value) {
        try { return java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli(); }
        catch (Exception error) { return 0; }
    }

    private String clock(String value) {
        long millis = timestamp(value);
        return millis == 0 ? "" : new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date(millis));
    }

    private String date(String value) {
        return new SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(new Date(timestamp(value)));
    }

    private static String duration(double seconds) {
        long total = Math.max(0, (long) seconds);
        return String.format(Locale.KOREA, "%02d:%02d:%02d", total / 3600, total / 60 % 60, total % 60);
    }

    private void updateTimer() {
        if (timer == null || session == null) return;
        long end = session.isNull("ended_at") ? System.currentTimeMillis() : timestamp(session.optString("ended_at"));
        timer.setText(duration((end - timestamp(session.optString("started_at"))) / 1000.0));
    }

    private void refresh(boolean includeHistory) {
        if (busy || token.isEmpty()) return;
        busy = true;
        int current = generation;
        ApiClient api = new ApiClient(base, token);
        String selected = selectedId;
        network.execute(() -> {
            try {
                String path = selected.isEmpty() ? "/api/focus/active/" : "/api/focus/sessions/" + selected + "/";
                String raw = api.request("GET", path, null, null);
                JSONObject next = "null".equals(raw.trim()) ? null : new JSONObject(raw);
                JSONObject nextDevice = new JSONObject(api.request("GET", "/api/focus/device/", null, null));
                JSONArray rows = includeHistory ? new JSONArray(api.request("GET", "/api/focus/sessions/", null, null)) : history;
                main.post(() -> {
                    if (current != generation || isFinishing()) return;
                    busy = false;
                    session = next; device = nextDevice; history = rows; errorMessage = "";
                    render();
                });
            } catch (Exception error) { failed(current, error); }
        });
    }

    private void sendCommand(String action) {
        if (busy) return;
        try {
            JSONObject body = new JSONObject().put("command_id", UUID.randomUUID().toString());
            String path = "/api/focus/sessions/";
            if (!"start".equals(action)) {
                if (session == null) return;
                body.put("action", action).put("expected_revision", session.optInt("revision"));
                path += session.getString("id") + "/transition/";
            }
            JSONObject command = new JSONObject().put("path", path).put("body", body);
            preferences.edit().putString("command|" + base, command.toString()).commit();
            retryCommand();
        } catch (Exception error) { errorMessage = error.getMessage(); render(); }
    }

    private void retryCommand() {
        if (busy) return;
        String saved = preferences.getString("command|" + base, "");
        if (saved.isEmpty()) return;
        busy = true;
        int current = generation;
        String origin = base;
        ApiClient api = new ApiClient(base, token);
        render();
        network.execute(() -> {
            try {
                JSONObject savedCommand = new JSONObject(saved);
                String raw = api.request("POST", savedCommand.getString("path"),
                        savedCommand.getJSONObject("body").toString().getBytes(StandardCharsets.UTF_8), "application/json");
                JSONObject next = new JSONObject(raw);
                preferences.edit().remove("command|" + origin).commit();
                main.post(() -> {
                    if (current != generation || isFinishing()) return;
                    busy = false; session = next; errorMessage = "";
                    selectedId = "ended".equals(next.optString("state")) ? next.optString("id") : "";
                    render(); refresh(true);
                });
            } catch (Exception error) {
                if (error instanceof ApiClient.ApiException) {
                    int status = ((ApiClient.ApiException) error).status;
                    if (status >= 400 && status < 500 && status != 408 && status != 429)
                        preferences.edit().remove("command|" + origin).commit();
                }
                failed(current, error);
            }
        });
    }

    private void failed(int current, Exception error) {
        main.post(() -> {
            if (current != generation || isFinishing()) return;
            busy = false;
            errorMessage = error instanceof ApiClient.ApiException && ((ApiClient.ApiException) error).status == 404
                    ? "집중 트래커 서버 주소인지 확인하세요."
                    : "연결을 확인하고 다시 시도하세요. " + error.getMessage();
            render();
        });
    }

    private void settings() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), dp(12));
        EditText address = new EditText(this); address.setText(base); address.setSingleLine(); address.setHint("서버 주소");
        EditText username = new EditText(this); username.setHint("사용자 이름"); username.setSingleLine();
        username.setText(preferences.getString("focus_username", "student"));
        EditText password = new EditText(this); password.setHint("비밀번호"); password.setSingleLine();
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(address); form.addView(username); form.addView(password);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("서버 및 계정").setView(form)
                .setPositiveButton("로그인", null).setNegativeButton("닫기", null)
                .setNeutralButton("로그아웃", (d, w) -> {
                    generation++; busy = false; vault.clear(); token = ""; session = null; history = new JSONArray(); render();
                }).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (busy) return;
            try {
                String origin = ServerAddress.normalize(address.getText().toString());
                String user = username.getText().toString().trim();
                String pass = password.getText().toString();
                if (user.isEmpty() || pass.isEmpty()) { password.setError("사용자 이름과 비밀번호를 입력하세요."); return; }
                busy = true; int current = ++generation;
                dialog.dismiss();
                network.execute(() -> {
                    try {
                        String auth = new ApiClient(origin, "").login(user, pass);
                        main.post(() -> {
                            if (current != generation || isFinishing()) return;
                            try {
                                vault.save(origin, auth); base = origin; token = auth;
                                preferences.edit().putString("server", origin).putString("focus_username", user).apply();
                                session = null; selectedId = ""; history = new JSONArray(); busy = false;
                                errorMessage = ""; render(); refresh(true);
                            } catch (Exception error) { failed(current, error); }
                        });
                    } catch (Exception error) { failed(current, error); }
                });
            } catch (Exception error) { address.setError(error.getMessage()); }
        }));
        dialog.show();
    }

    private void photoGallery(int page) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(10), dp(18), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        TextView status = text("사진 목록을 불러오는 중입니다.", 14, false);
        panel.addView(status);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("자리 비움 사진")
                .setView(scroll).setPositiveButton("닫기", null).create();
        dialog.show();
        ApiClient api = new ApiClient(base, token);
        network.execute(() -> {
            try {
                JSONObject result = new JSONObject(api.request("GET", "/api/focus/event-images/?page=" + page, null, null));
                JSONArray photos = result.getJSONArray("results");
                boolean hasNext = !result.isNull("next");
                main.post(() -> {
                    if (!dialog.isShowing()) return;
                    status.setText(photos.length() == 0 ? "저장된 사진이 없습니다." : "전체 " + result.optInt("count") + "장");
                    for (int i = 0; i < photos.length(); i++) {
                        JSONObject item = photos.optJSONObject(i);
                        if (item != null) panel.addView(button(item.optString("reference") + "\n"
                                + date(item.optString("started_at")), () -> eventDetails(item)));
                    }
                    if (page > 1) panel.addView(button("이전 사진", () -> { dialog.dismiss(); photoGallery(page - 1); }));
                    if (hasNext) panel.addView(button("다음 사진", () -> { dialog.dismiss(); photoGallery(page + 1); }));
                });
            } catch (Exception error) {
                main.post(() -> { if (dialog.isShowing()) status.setText("사진 목록을 불러오지 못했습니다. 연결을 확인하세요."); });
            }
        });
    }

    private void eventDetails(JSONObject item) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(10), dp(18), dp(12));
        panel.addView(text(item.optString("reference"), 16, true));
        panel.addView(text("시작 " + clock(item.optString("started_at")) + "\n종료 " +
                (item.isNull("ended_at") ? "기록 중" : clock(item.optString("ended_at"))), 15, false));
        ImageView photo = new ImageView(this);
        photo.setAdjustViewBounds(true);
        panel.addView(photo, new LinearLayout.LayoutParams(-1, -2));
        TextView info = text("", 13, false);
        panel.addView(info);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("absence".equals(item.optString("kind")) ? "자리 비움 기록" : item.optString("app_name"))
                .setView(panel).setPositiveButton("닫기", null).create();
        dialog.show();
        String image = item.optString("image");
        if (image.isEmpty() || "null".equals(image)) { info.setText("사진이 없는 기록입니다."); return; }
        ApiClient api = new ApiClient(base, token);
        network.execute(() -> {
            try {
                Bitmap bitmap = api.image(image);
                main.post(() -> { if (dialog.isShowing()) photo.setImageBitmap(bitmap); });
            } catch (Exception error) { main.post(() -> info.setText("사진을 불러오지 못했습니다.")); }
        });
    }
}
