package com.example.photoviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Study controls and server-calculated interval summaries. */
public class FocusActivity extends Activity {
    private static final int CANVAS = 0xfff5f6fa;
    private static final int PAPER = 0xffffffff;
    private static final int INK = 0xff202334;
    private static final int MUTED = 0xff606579;
    private static final int ACCENT = 0xff5043bf;
    private static final int LAVENDER = 0xffeeecfb;
    private static final int LINE = 0xffe1e4ee;
    private static final int TIMER_PANEL = 0xff24223d;
    private static final int TIMER_MUTED = 0xffd4cfec;
    private static final int WARNING = 0xff91472c;
    private static final int AWAY_PANEL = 0xff6a2939;
    private static final int DISTRACTION_PANEL = 0xff613c24;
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
    private TextView connectionStatus;
    private TextView absenceValue;
    private TextView applicationValue;
    private TextView pauseValue;
    private List<Object> renderedScreen;
    private ScrollView scroll;
    private boolean recordsVisible;
    private long sessionReceivedAt;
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
        if (state != null) {
            selectedId = state.getString("selected", "");
            recordsVisible = state.getBoolean("records");
        }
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
        state.putBoolean("records", recordsVisible);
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
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private GradientDrawable surface(int fill, int radius, int border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(1), border);
        return shape;
    }

    private Button button(String title, Runnable action) {
        return actionButton(title, ACCENT, LAVENDER, action);
    }

    private Button actionButton(String title, int foreground, int background, Runnable action) {
        Button view = new Button(this);
        view.setText(title);
        view.setAllCaps(false);
        view.setTextSize(14);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextColor(new ColorStateList(new int[][] {
                new int[] {-android.R.attr.state_enabled}, new int[] {}
        }, new int[] {background == ACCENT ? TIMER_MUTED : MUTED, foreground}));
        view.setMinHeight(dp(48));
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setPadding(dp(13), dp(7), dp(13), dp(7));
        view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x244a40a0),
                surface(background, 13, 0), null));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private LinearLayout column() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        return panel;
    }

    private void stack(LinearLayout panel, android.view.View row, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        panel.addView(row, params);
    }

    private void split(LinearLayout panel, android.view.View element, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginStart(dp(gap));
        panel.addView(element, params);
    }

    private void render() {
        String pending = preferences.getString("command|" + base, "");
        List<Object> screen = screenState(!pending.isEmpty());
        if (screen.equals(renderedScreen)) {
            updateLiveViews();
            return;
        }
        renderedScreen = screen;
        int scrollPosition = scroll == null ? 0 : scroll.getScrollY();
        timer = null;
        connectionStatus = null;
        absenceValue = null;
        applicationValue = null;
        pauseValue = null;
        LinearLayout outer = column();
        outer.setBackgroundColor(CANVAS);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            outer.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }

        LinearLayout heading = column();
        heading.setPadding(dp(20), dp(10), dp(20), dp(4));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text("FocusTracker", 25, true), new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(actionButton("설정", INK, PAPER, this::settings));
        heading.addView(header);
        outer.addView(heading);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        content = column();
        content.setPadding(dp(20), dp(12), dp(20), dp(24));
        scroll.addView(content);
        outer.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (!token.isEmpty()) {
            LinearLayout navigation = new LinearLayout(this);
            navigation.setPadding(dp(20), dp(6), dp(20), dp(8));
            split(navigation, tab("공부", false), 0);
            split(navigation, tab("기록", true), 8);
            outer.addView(navigation);
        }
        setContentView(outer);
        if (scrollPosition > 0) {
            ScrollView currentScroll = scroll;
            currentScroll.post(() -> currentScroll.scrollTo(0, scrollPosition));
        }

        if (!errorMessage.isEmpty()) {
            TextView warning = text(errorMessage, 14, false);
            warning.setTextColor(WARNING);
            warning.setPadding(dp(14), dp(11), dp(14), dp(11));
            warning.setBackground(surface(0xffffefe7, 12, 0));
            stack(content, warning, 0);
        }
        if (token.isEmpty()) {
            stack(content, text("공부 세션", 24, true), 12);
            stack(content, text("서버에 로그인하면 기록을 불러올 수 있어요.", 15, false), 8);
            stack(content, actionButton("서버 설정 및 로그인", PAPER, ACCENT, this::settings), 18);
            return;
        }

        if (!pending.isEmpty()) {
            stack(content, text("서버에서 이전 요청의 결과를 확인해야 해요.", 14, true), 8);
            Button retry = button("이전 요청 확인", this::retryCommand);
            retry.setEnabled(!busy);
            stack(content, retry, 6);
        }
        if (recordsVisible) {
            renderHistory();
        } else {
            renderSession(pending.isEmpty());
        }
    }

    private List<Object> screenState(boolean hasPendingCommand) {
        List<Object> state = new ArrayList<>(Arrays.asList(
                base, token.isEmpty(), selectedId, recordsVisible, errorMessage, hasPendingCommand, busy));
        if (recordsVisible) {
            for (int i = 0; i < history.length(); i++) {
                JSONObject item = history.optJSONObject(i);
                if (item == null) continue;
                state.add(Arrays.asList(item.optString("id"), item.optString("title"),
                        item.optString("state"), item.optString("started_at")));
            }
        } else if (session != null) {
            JSONArray events = session.optJSONArray("events");
            state.addAll(Arrays.asList(session.optString("id"), session.optString("title"),
                    session.optString("state"), session.optString("ended_at"),
                    session.optJSONObject("summary") != null, focusStatus(),
                    events == null ? "" : events.toString()));
        }
        return state;
    }

    private void updateLiveViews() {
        updateTimer();
        setTextIfChanged(connectionStatus, connectionLabel());
        JSONObject totals = session == null ? null : session.optJSONObject("summary");
        if (totals == null || pauseValue == null) return;
        setTextIfChanged(absenceValue, metricValue(totals.optJSONObject("absence")));
        setTextIfChanged(applicationValue, metricValue(totals.optJSONObject("application")));
        setTextIfChanged(pauseValue, duration(totals.optDouble("pause_seconds")));
    }

    private void setTextIfChanged(TextView view, String value) {
        if (view != null && !value.contentEquals(view.getText())) view.setText(value);
    }

    private Button tab(String label, boolean showRecords) {
        boolean selected = recordsVisible == showRecords;
        Button button = actionButton(label, selected ? ACCENT : MUTED, selected ? LAVENDER : CANVAS, () -> {
            if (recordsVisible == showRecords) return;
            recordsVisible = showRecords;
            if (!showRecords) selectedId = "";
            scroll.scrollTo(0, 0);
            render();
            refresh(true);
        });
        button.setSelected(selected);
        return button;
    }

    private void renderSession(boolean commandsAllowed) {
        boolean reviewing = !selectedId.isEmpty();
        if (reviewing) {
            stack(content, actionButton("진행 중 세션 보기", ACCENT, PAPER, () -> {
                selectedId = "";
                session = null;
                scroll.scrollTo(0, 0);
                render();
                refresh(true);
            }), 0);
        }

        String state = session == null ? "" : session.optString("state");
        boolean paused = "paused".equals(state);
        boolean ended = "ended".equals(state);
        String focus = focusStatus();
        boolean away = "absence".equals(focus);
        boolean distracted = "application".equals(focus);
        LinearLayout card = column();
        card.setPadding(dp(20), dp(20), dp(20), dp(20));
        card.setBackground(surface(away ? AWAY_PANEL : distracted ? DISTRACTION_PANEL : TIMER_PANEL, 22, 0));
        String heading = session == null ? "오늘의 공부"
                : session.optString("title", "공부 세션");
        TextView title = text(heading, 20, true);
        title.setTextColor(PAPER);
        stack(card, title, 0);

        TextView status = text(session == null
                ? new SimpleDateFormat("M월 d일 EEEE", Locale.KOREAN).format(new Date())
                : ended ? "공부 완료" : paused ? "휴식 중" : away ? "자리 비움 감지"
                : distracted ? "지정 앱 사용 중" : "공부 중", 14, away || distracted);
        status.setTextColor(TIMER_MUTED);
        stack(card, status, 5);
        if (away || distracted) {
            String app = session.optJSONObject("summary").optString("focus_app");
            String message = away ? "자리로 돌아오면 타이머가 다시 시작돼요."
                    : (app.isEmpty() ? "지정 앱" : app) + "에서 나오면 타이머가 다시 시작돼요.";
            TextView notice = text(message, 14, false);
            notice.setTextColor(PAPER);
            notice.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
            stack(card, notice, 6);
        }

        timer = text("00:00:00", 48, false);
        timer.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        timer.setFontFeatureSettings("tnum");
        timer.setTextColor(PAPER);
        timer.setGravity(Gravity.CENTER);
        stack(card, timer, 18);
        TextView caption = text(away || distracted ? "공부 시간 집계 중지" : "공부 시간", 13, false);
        caption.setTextColor(TIMER_MUTED);
        caption.setGravity(Gravity.CENTER);
        stack(card, caption, 0);
        updateTimer();

        if (session == null && !reviewing) {
            Button start = actionButton("공부 시작", PAPER, ACCENT, () -> sendCommand("start"));
            start.setEnabled(commandsAllowed && !busy);
            stack(card, start, 22);
        } else if (session != null && !ended) {
            LinearLayout actions = new LinearLayout(this);
            Button pause = actionButton(paused ? "계속하기" : "휴식", PAPER, ACCENT,
                    () -> sendCommand(paused ? "resume" : "pause"));
            Button stop = actionButton("종료", PAPER, 0xff3a3754, () -> new AlertDialog.Builder(this)
                    .setTitle("세션을 종료할까요?")
                    .setPositiveButton("종료", (d, w) -> sendCommand("stop"))
                    .setNegativeButton("취소", null).show());
            pause.setEnabled(commandsAllowed && !busy);
            stop.setEnabled(commandsAllowed && !busy);
            split(actions, pause, 0);
            split(actions, stop, 9);
            stack(card, actions, 22);
        }
        stack(content, card, 12);

        if (session != null) {
            renderSummary(session.optJSONObject("summary"));
            renderTimeline(ended);
        }
        connectionStatus = text(connectionLabel(), 13, false);
        connectionStatus.setTextColor(MUTED);
        stack(content, connectionStatus, 20);
        TextView server = text(base, 12, false);
        server.setTextColor(MUTED);
        stack(content, server, 4);
        stack(content, actionButton("새로고침", ACCENT, PAPER, () -> refresh(true)), 10);
    }

    private String connectionLabel() {
        if (!device.optBoolean("online")) return "PC 연결 대기";
        String camera = device.optString("camera_state");
        String status;
        switch (camera) {
            case "present": status = "자리 감지됨"; break;
            case "absent": status = "빈자리 감지됨"; break;
            case "error": status = "웹캠 연결 확인"; break;
            default: status = "웹캠 대기 중";
        }
        int queued = device.optInt("queue_pending");
        return "PC 연결됨   /   " + status + (queued > 0 ? "   /   전송 대기 " + queued + "건" : "");
    }

    private void renderSummary(JSONObject totals) {
        if (totals == null) return;
        stack(content, text("세션 요약", 18, true), 23);
        LinearLayout metrics = column();
        metrics.setPadding(dp(13), dp(3), dp(13), dp(3));
        metrics.setBackground(surface(PAPER, 16, LINE));
        absenceValue = metric(metrics, "자리 비움", metricValue(totals.optJSONObject("absence")));
        applicationValue = metric(metrics, "지정 앱", metricValue(totals.optJSONObject("application")));
        pauseValue = metric(metrics, "휴식 시간", duration(totals.optDouble("pause_seconds")));
        stack(content, metrics, 8);
    }

    private String metricValue(JSONObject metric) {
        return metric == null ? "—" : metric.optInt("count") + "회  /  " + duration(metric.optDouble("seconds"));
    }

    private TextView metric(LinearLayout panel, String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(9), 0, dp(9));
        TextView name = text(label, 14, false);
        name.setTextColor(MUTED);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        TextView amount = text(value, 15, true);
        row.addView(amount);
        panel.addView(row);
        return amount;
    }

    private void renderTimeline(boolean ended) {
        stack(content, text("타임라인", 18, true), 22);
        JSONArray events = session.optJSONArray("events");
        if (events == null || events.length() == 0) {
            TextView empty = text("아직 기록된 구간이 없어요.", 14, false);
            empty.setTextColor(MUTED);
            stack(content, empty, 8);
            return;
        }
        for (int i = events.length() - 1; i >= 0; i--) {
            JSONObject item = events.optJSONObject(i);
            if (item == null) continue;
            String kind = "absence".equals(item.optString("kind")) ? "자리 비움" : item.optString("app_name");
            String reference = item.optString("reference");
            String end = item.isNull("ended_at")
                    ? (ended ? clock(session.optString("ended_at")) : "기록 중") : clock(item.optString("ended_at"));
            String label = kind + (reference.isEmpty() ? "" : "  " + reference)
                    + "\n" + clock(item.optString("started_at")) + " ~ " + end;
            stack(content, recordButton(label, () -> eventDetails(item)), 8);
        }
    }

    private Button recordButton(String label, Runnable action) {
        Button row = actionButton(label, INK, PAPER, action);
        row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        row.setMinHeight(dp(55));
        return row;
    }

    private void renderHistory() {
        stack(content, text("지난 세션", 23, true), 2);
        LinearLayout links = new LinearLayout(this);
        split(links, button("자리 비움 사진", () -> photoGallery(1)), 0);
        split(links, button("게시판 사진", () -> blogPhotos(1)), 8);
        stack(content, links, 13);
        if (history.length() == 0) {
            TextView empty = text("저장된 세션이 없어요.", 15, false);
            empty.setTextColor(MUTED);
            stack(content, empty, 20);
        }
        for (int i = 0; i < history.length(); i++) {
            JSONObject past = history.optJSONObject(i);
            if (past == null) continue;
            String id = past.optString("id");
            String state = past.optString("state");
            String label = past.optString("title", "공부 세션") + "  /  "
                    + ("ended".equals(state) ? "완료" : "진행 중") + "\n" + date(past.optString("started_at"));
            stack(content, recordButton(label, () -> {
                selectedId = id;
                session = null;
                recordsVisible = false;
                scroll.scrollTo(0, 0);
                render();
                refresh(false);
            }), i == 0 ? 16 : 8);
        }
        stack(content, actionButton("새로고침", ACCENT, PAPER, () -> refresh(true)), 13);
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

    private String focusStatus() {
        JSONObject totals = session == null ? null : session.optJSONObject("summary");
        return totals == null ? "" : totals.optString("focus_status");
    }

    private void updateTimer() {
        if (timer == null || session == null) return;
        JSONObject totals = session.optJSONObject("summary");
        if (totals == null) return;
        double seconds = totals.optDouble("focus_seconds",
                totals.optDouble("elapsed_seconds", 0) - totals.optDouble("pause_seconds", 0));
        String focus = totals.optString("focus_status");
        if ("running".equals(session.optString("state"))
                && !"absence".equals(focus) && !"application".equals(focus)) {
            seconds += Math.max(0, SystemClock.elapsedRealtime() - sessionReceivedAt) / 1000.0;
        }
        setTextIfChanged(timer, duration(seconds));
    }

    private void updateSession(JSONObject next) {
        session = next;
        sessionReceivedAt = SystemClock.elapsedRealtime();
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
                    device = nextDevice;
                    history = rows;
                    errorMessage = "";
                    if (!selected.equals(selectedId)) {
                        refresh(false);
                        return;
                    }
                    updateSession(next);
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
                    busy = false; updateSession(next); errorMessage = "";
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
            if (error instanceof ApiClient.ApiException) {
                int status = ((ApiClient.ApiException) error).status;
                if (status == 401 || status == 403) errorMessage = "설정에서 다시 로그인해 주세요.";
                else if (status == 404) errorMessage = "설정에서 FocusTracker 서버 주소를 확인해 주세요.";
                else if (status == 409) errorMessage = "세션 상태가 바뀌었어요. 새로고침한 뒤 다시 시도해 주세요.";
                else errorMessage = "서버 응답을 확인해 주세요. (HTTP " + status + ")";
            } else {
                errorMessage = "서버에 연결할 수 없어요. 주소와 연결 상태를 확인해 주세요.";
            }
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
                    generation++; busy = false; vault.clear(); token = ""; session = null; selectedId = ""; recordsVisible = false; history = new JSONArray(); render();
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
                                session = null; selectedId = ""; recordsVisible = false; history = new JSONArray(); busy = false;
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

    private void blogPhotos(int page) {
        LinearLayout panel = column();
        panel.setPadding(dp(18), dp(10), dp(18), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        TextView status = text("사진 목록을 불러오는 중이에요.", 14, false);
        stack(panel, status, 0);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("게시판 사진")
                .setView(scroll).setPositiveButton("닫기", null).create();
        dialog.show();
        ApiClient api = new ApiClient(base, token);
        network.execute(() -> {
            try {
                PostPage posts = api.page("", "newest", page);
                main.post(() -> {
                    if (!dialog.isShowing()) return;
                    status.setText(posts.items.isEmpty() ? "게시판에 사진이 없어요." : "전체 " + posts.total + "건");
                    for (Post post : posts.items) {
                        String label = post.title + (post.date.isEmpty() ? "" : "\n" + post.date);
                        stack(panel, recordButton(label,
                                () -> showPhoto(post.title, post.text, post.image)), 8);
                    }
                    if (page > 1) stack(panel, button("이전 페이지", () -> {
                        dialog.dismiss();
                        blogPhotos(page - 1);
                    }), 8);
                    if (posts.hasNext) stack(panel, button("다음 페이지", () -> {
                        dialog.dismiss();
                        blogPhotos(page + 1);
                    }), 8);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (dialog.isShowing()) status.setText("게시판 사진을 불러올 수 없어요. 연결 상태를 확인해 주세요.");
                });
            }
        });
    }

    private void eventDetails(JSONObject item) {
        String title = "absence".equals(item.optString("kind")) ? "자리 비움 기록" : item.optString("app_name");
        String details = item.optString("reference") + "\n시작 " + clock(item.optString("started_at"))
                + "\n종료 " + (item.isNull("ended_at") ? "기록 중" : clock(item.optString("ended_at")));
        showPhoto(title, details, item.optString("image"));
    }

    private void showPhoto(String title, String details, String image) {
        LinearLayout panel = column();
        panel.setPadding(dp(18), dp(10), dp(18), dp(12));
        if (!details.isEmpty()) stack(panel, text(details, 15, false), 0);
        ImageView photo = new ImageView(this);
        photo.setAdjustViewBounds(true);
        stack(panel, photo, 10);
        TextView info = text("", 13, false);
        stack(panel, info, 4);
        stack(panel, text(base, 12, false), 12);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title)
                .setView(scroll).setPositiveButton("닫기", null).create();
        dialog.show();
        if (image.isEmpty() || "null".equals(image)) { info.setText("사진이 없는 기록입니다."); return; }
        ApiClient api = new ApiClient(base, token);
        network.execute(() -> {
            try {
                Bitmap bitmap = api.image(image);
                main.post(() -> { if (dialog.isShowing()) photo.setImageBitmap(bitmap); });
            } catch (Exception error) {
                main.post(() -> {
                    if (dialog.isShowing()) info.setText("사진을 불러오지 못했습니다.");
                });
            }
        });
    }
}
