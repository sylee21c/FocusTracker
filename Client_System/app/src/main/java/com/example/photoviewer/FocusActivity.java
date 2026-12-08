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
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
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
    private static final ZoneId STUDY_ZONE = ZoneId.of("Asia/Seoul");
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
    private JSONArray week = new JSONArray();
    private String selectedDay = "";
    private int goalMinutes;
    private boolean historyRequested;
    private TextView timer;
    private TextView timerCaption;
    private TextView connectionStatus;
    private TextView connectionTip;
    private TextView goalCaption;
    private ProgressBar goalProgress;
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
        goalMinutes = preferences.getInt("goal_minutes|" + base, 25);
        if (state != null) {
            selectedId = state.getString("selected", "");
            recordsVisible = state.getBoolean("records");
            selectedDay = state.getString("selectedDay", "");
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
        state.putString("selectedDay", selectedDay);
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
        timerCaption = null;
        connectionStatus = null;
        connectionTip = null;
        goalProgress = null;
        goalCaption = null;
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
            state.add(week.toString());
            state.add(selectedDay);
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
        } else {
            state.add(goalMinutes);
            state.add(LocalDate.now(STUDY_ZONE));
        }
        return state;
    }

    private void updateLiveViews() {
        updateTimer();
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
                ? formatTime("M월 d일 EEEE", System.currentTimeMillis())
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
        timerCaption = text("공부 시간", 13, false);
        timerCaption.setTextColor(TIMER_MUTED);
        timerCaption.setGravity(Gravity.CENTER);
        timerCaption.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stack(card, timerCaption, 0);
        if (session != null && session.optInt("goal_minutes") > 0) {
            renderGoalProgress(card, session.optInt("goal_minutes"));
        }
        updateTimer();

        if (session == null && !reviewing) {
            renderGoalChoice(card);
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

        if (!ended) renderConnection();
        if (session != null) {
            JSONObject totals = session.optJSONObject("summary");
            if (ended && totals != null) renderSessionTrack(totals.optJSONArray("timeline"));
            renderSummary(totals);
            renderTimeline(ended);
        }
        TextView server = text(base, 12, false);
        server.setTextColor(MUTED);
        stack(content, server, 15);
        stack(content, actionButton("새로고침", ACCENT, PAPER, () -> refresh(true)), 10);
    }

    private void renderGoalChoice(LinearLayout card) {
        TextView label = text("목표 " + goalMinutes + "분", 13, true);
        label.setTextColor(TIMER_MUTED);
        stack(card, label, 16);
        LinearLayout options = new LinearLayout(this);
        split(options, goalChoice("25분", 25, () -> chooseGoal(25)), 0);
        split(options, goalChoice("50분", 50, () -> chooseGoal(50)), 6);
        split(options, goalChoice("직접 입력", goalMinutes == 25 || goalMinutes == 50 ? -1 : goalMinutes,
                this::customGoal), 6);
        stack(card, options, 5);
    }

    private Button goalChoice(String label, int value, Runnable action) {
        Button choice = actionButton(label, PAPER, goalMinutes == value ? ACCENT : 0xff3a3754, action);
        choice.setPadding(dp(4), dp(6), dp(4), dp(6));
        choice.setSelected(goalMinutes == value);
        return choice;
    }

    private void chooseGoal(int minutes) {
        goalMinutes = minutes;
        preferences.edit().putInt("goal_minutes|" + base, minutes).apply();
        render();
    }

    private void customGoal() {
        EditText minutes = new EditText(this);
        minutes.setInputType(InputType.TYPE_CLASS_NUMBER);
        minutes.setSingleLine();
        minutes.setText(Integer.toString(goalMinutes));
        minutes.selectAll();
        LinearLayout form = column();
        form.setPadding(dp(22), dp(12), dp(22), 0);
        stack(form, text("공부 목표를 1~480분으로 정해 주세요.", 14, false), 0);
        stack(form, minutes, 7);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("목표 시간")
                .setView(form).setNegativeButton("취소", null).setPositiveButton("저장", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                int target = Integer.parseInt(minutes.getText().toString());
                if (target < 1 || target > 480) throw new NumberFormatException();
                chooseGoal(target);
                dialog.dismiss();
            } catch (NumberFormatException error) {
                minutes.setError("1~480 사이의 분을 입력해 주세요.");
            }
        }));
        dialog.show();
    }

    private void renderGoalProgress(LinearLayout card, int goal) {
        goalCaption = text("", 13, true);
        goalCaption.setTextColor(TIMER_MUTED);
        stack(card, goalCaption, 16);
        goalProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        goalProgress.setMax(goal * 60);
        goalProgress.setProgressTintList(ColorStateList.valueOf(0xffb5a9ff));
        goalProgress.setProgressBackgroundTintList(ColorStateList.valueOf(0xff52486c));
        goalProgress.setContentDescription("목표 시간 진행률");
        stack(card, goalProgress, 3);
    }

    private void renderConnection() {
        LinearLayout readiness = column();
        readiness.setPadding(dp(14), dp(11), dp(14), dp(11));
        readiness.setBackground(surface(PAPER, 14, LINE));
        connectionStatus = text("", 13, true);
        stack(readiness, connectionStatus, 0);
        connectionTip = text("", 13, false);
        connectionTip.setTextColor(MUTED);
        stack(readiness, connectionTip, 4);
        updateTimer();
        stack(content, readiness, 13);
    }

    private void updateConnectionTip(boolean syncDelayed) {
        if (connectionTip == null) return;
        String hint = "";
        if (syncDelayed) hint = "서버 응답을 받으면 공부 시간을 다시 표시해요.";
        else if (!device.optBoolean("online")) hint = "PC에서 FocusTracker 기록기를 켜 주세요.";
        else if ("absent".equals(device.optString("camera_state"))) hint = "앉은 자세에서 상체가 웹캠에 보이도록 맞춰 주세요.";
        else if ("error".equals(device.optString("camera_state"))) hint = "USB 웹캠을 연결한 뒤 PC 기록기를 다시 켜 주세요.";
        else if (!"present".equals(device.optString("camera_state"))) hint = "PC 기록기의 카메라가 준비되면 자리 감지가 시작돼요.";
        connectionTip.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
        setTextIfChanged(connectionTip, hint);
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

    private void renderSessionTrack(JSONArray segments) {
        if (segments == null || segments.length() == 0) return;
        stack(content, text("세션 타임라인", 18, true), 20);
        LinearLayout chart = column();
        chart.setPadding(dp(12), dp(12), dp(12), dp(12));
        chart.setBackground(surface(PAPER, 14, LINE));
        LinearLayout track = new LinearLayout(this);
        stack(chart, track, 0);
        for (int i = 0; i < segments.length(); i++) {
            JSONObject item = segments.optJSONObject(i);
            if (item == null) continue;
            long start = timestamp(item.optString("start"));
            long end = timestamp(item.optString("end"));
            if (end <= start) continue;
            String kind = item.optString("kind");
            View strip = new View(this);
            strip.setBackgroundColor(segmentColor(kind));
            strip.setContentDescription(segmentLabel(kind) + " " + clock(item.optString("start")) + " ~ " + clock(item.optString("end")));
            strip.setOnClickListener(v -> showSegment(item));
            track.addView(strip, new LinearLayout.LayoutParams(0, dp(22), (end - start) / 1000f));
        }
        LinearLayout legend = new LinearLayout(this);
        for (String kind : new String[]{"focus", "pause", "absence", "application"}) {
            TextView key = text(segmentLabel(kind), 12, true);
            key.setGravity(Gravity.CENTER);
            key.setTextColor(segmentColor(kind));
            split(legend, key, 0);
        }
        stack(chart, legend, 9);
        stack(content, chart, 8);
    }

    private int segmentColor(String kind) {
        switch (kind) {
            case "pause": return 0xff62748a;
            case "absence": return 0xffa73850;
            case "application": return 0xff9b5b19;
            default: return ACCENT;
        }
    }

    private String segmentLabel(String kind) {
        switch (kind) {
            case "pause": return "휴식";
            case "absence": return "자리 비움";
            case "application": return "지정 앱";
            default: return "공부";
        }
    }

    private void showSegment(JSONObject segment) {
        String id = segment.optString("event_id");
        JSONArray events = session == null ? null : session.optJSONArray("events");
        if (!id.isEmpty() && events != null) {
            for (int i = 0; i < events.length(); i++) {
                JSONObject event = events.optJSONObject(i);
                if (event != null && id.equals(event.optString("id"))) {
                    eventDetails(event);
                    return;
                }
            }
        }
        long total = timestamp(segment.optString("end")) - timestamp(segment.optString("start"));
        new AlertDialog.Builder(this).setTitle(segmentLabel(segment.optString("kind")))
                .setMessage(clock(segment.optString("start")) + " ~ " + clock(segment.optString("end"))
                        + "\n" + duration(total / 1000.0))
                .setPositiveButton("닫기", null).show();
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
        if ("ended".equals(session.optString("state"))) {
            metric(metrics, "전체 세션 시간", duration(totals.optDouble("elapsed_seconds")));
        }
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
        if (week.length() > 0) renderWeek();
        stack(content, text(selectedDay.isEmpty() ? "지난 세션" : selectedDay.substring(5).replace('-', '/') + " 세션",
                20, true), week.length() > 0 ? 20 : 2);
        LinearLayout links = new LinearLayout(this);
        split(links, button("자리 비움 사진", () -> photoGallery(1)), 0);
        split(links, button("게시판 사진", () -> blogPhotos(1)), 8);
        stack(content, links, 11);
        JSONArray displayed = history;
        if (!selectedDay.isEmpty()) {
            JSONObject day = weekDay(selectedDay);
            displayed = day == null ? new JSONArray() : day.optJSONArray("sessions");
            stack(content, actionButton("전체 기록 보기", ACCENT, PAPER, () -> selectDay("")), 8);
        }
        if (displayed == null || displayed.length() == 0) {
            TextView empty = text("저장된 세션이 없어요.", 15, false);
            empty.setTextColor(MUTED);
            stack(content, empty, 16);
        }
        if (displayed != null) for (int i = 0; i < displayed.length(); i++) {
            JSONObject past = displayed.optJSONObject(i);
            if (past == null) continue;
            String id = past.optString("id");
            String state = past.optString("state");
            JSONObject totals = past.optJSONObject("summary");
            double seconds = past.optDouble("focus_seconds", totals == null ? -1 : totals.optDouble("focus_seconds", -1));
            String label = past.optString("title", "공부 세션") + "  /  "
                    + ("ended".equals(state) ? "완료" : "진행 중") + "\n" + date(past.optString("started_at"))
                    + (seconds < 0 ? "" : "  /  " + studyLength(seconds));
            stack(content, recordButton(label, () -> {
                selectedId = id;
                session = null;
                recordsVisible = false;
                scroll.scrollTo(0, 0);
                render();
                refresh(false);
            }), i == 0 ? 14 : 8);
        }
        stack(content, actionButton("새로고침", ACCENT, PAPER, () -> refresh(true)), 13);
    }

    private void renderWeek() {
        JSONObject today = week.optJSONObject(week.length() - 1);
        if (today == null) return;
        LinearLayout panel = column();
        panel.setPadding(dp(13), dp(13), dp(13), dp(13));
        panel.setBackground(surface(PAPER, 16, LINE));
        TextView heading = text("오늘 공부", 14, false);
        heading.setTextColor(MUTED);
        stack(panel, heading, 0);
        stack(panel, text(studyLength(today.optDouble("focus_seconds")), 29, true), 2);
        stack(panel, text("최근 7일", 14, true), 13);
        double peak = 1;
        for (int i = 0; i < week.length(); i++) {
            JSONObject day = week.optJSONObject(i);
            if (day != null) peak = Math.max(peak, day.optDouble("focus_seconds", 0));
        }
        LinearLayout bars = new LinearLayout(this);
        for (int i = 0; i < week.length(); i++) {
            JSONObject day = week.optJSONObject(i);
            if (day == null) continue;
            String value = day.optString("date");
            if (value.length() != 10) continue;
            double seconds = day.optDouble("focus_seconds", 0);
            LinearLayout bar = column();
            bar.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            bar.setPadding(dp(2), dp(5), dp(2), dp(4));
            boolean selected = value.equals(selectedDay);
            bar.setBackground(surface(selected ? LAVENDER : PAPER, 8, 0));
            bar.setContentDescription(value + " 공부 " + studyLength(seconds));
            bar.setSelected(selected);
            bar.setOnClickListener(w -> selectDay(value));
            View fill = new View(this);
            fill.setBackground(surface(seconds == 0 ? LINE : ACCENT, 4, 0));
            bar.addView(fill, new LinearLayout.LayoutParams(dp(14),
                    dp(seconds == 0 ? 3 : Math.max(5, (int)(seconds / peak * 46)))));
            TextView label = text(value.substring(5).replace('-', '/'), 10, selected);
            label.setGravity(Gravity.CENTER);
            stack(bar, label, 5);
            bars.addView(bar, new LinearLayout.LayoutParams(0, dp(78), 1));
        }
        stack(panel, bars, 4);
        JSONObject selected = weekDay(selectedDay);
        if (selected != null) {
            TextView total = text(selectedDay.substring(5).replace('-', '/') + " 공부 "
                    + studyLength(selected.optDouble("focus_seconds")), 13, true);
            total.setTextColor(ACCENT);
            stack(panel, total, 6);
        }
        stack(content, panel, 0);
    }

    private JSONObject weekDay(String day) {
        for (int i = 0; i < week.length(); i++) {
            JSONObject item = week.optJSONObject(i);
            if (item != null && day.equals(item.optString("date"))) return item;
        }
        return null;
    }

    private void selectDay(String day) {
        selectedDay = day;
        render();
    }

    private static String studyLength(double seconds) {
        long total = (long)Math.max(0, seconds);
        if (total < 60) return total + "초";
        long minutes = total / 60;
        return minutes < 60 ? minutes + "분" : minutes / 60 + "시간 " + minutes % 60 + "분";
    }

    private static long timestamp(String value) {
        try { return java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli(); }
        catch (Exception error) { return 0; }
    }

    private String clock(String value) {
        long millis = timestamp(value);
        return millis == 0 ? "" : formatTime("HH:mm:ss", millis);
    }

    private String date(String value) {
        long millis = timestamp(value);
        return millis == 0 ? "" : formatTime("MM/dd HH:mm", millis);
    }

    private static String formatTime(String pattern, long millis) {
        SimpleDateFormat formatter = new SimpleDateFormat(pattern, Locale.KOREA);
        formatter.setTimeZone(TimeZone.getTimeZone(STUDY_ZONE));
        return formatter.format(new Date(millis));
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
        long elapsedSinceSync = SystemClock.elapsedRealtime() - sessionReceivedAt;
        String state = session == null ? "" : session.optString("state");
        boolean syncDelayed = "running".equals(state) && FocusTimer.isStale(elapsedSinceSync);
        setTextIfChanged(connectionStatus, syncDelayed ? "서버 응답 대기" : connectionLabel());
        updateConnectionTip(syncDelayed);
        if (timer == null || session == null) return;
        JSONObject totals = session.optJSONObject("summary");
        if (totals == null) return;
        double confirmed = totals.optDouble("focus_seconds",
                totals.optDouble("elapsed_seconds", 0) - totals.optDouble("pause_seconds", 0));
        String focus = totals.optString("focus_status");
        double seconds = FocusTimer.displaySeconds(confirmed, state, focus, elapsedSinceSync);
        setTextIfChanged(timer, duration(seconds));
        setTextIfChanged(timerCaption, syncDelayed ? "마지막으로 확인한 공부 시간"
                : "ended".equals(state) ? "실제 공부 시간"
                : "absence".equals(focus) || "application".equals(focus) ? "공부 시간 집계 중지" : "공부 시간");
        if (goalProgress != null) {
            int goal = goalProgress.getMax();
            int completed = (int)Math.max(0, Math.min(goal, seconds));
            if (goalProgress.getProgress() != completed) goalProgress.setProgress(completed);
            boolean achieved = totals.optDouble("focus_seconds") >= goal;
            setTextIfChanged(goalCaption, achieved ? "목표 달성  /  " + goal / 60 + "분"
                    : "목표 " + goal / 60 + "분  /  " + completed * 100 / goal + "%");
        }
    }

    private void updateSession(JSONObject next, long receivedAt) {
        session = next;
        sessionReceivedAt = receivedAt;
        if (session == null || !"focused".equals(focusStatus()) || !visible) return;
        int goal = session.optInt("goal_minutes");
        if (goal <= 0 || "absent".equals(device.optString("camera_state"))) return;
        JSONObject totals = session.optJSONObject("summary");
        String key = "goal_reached|" + session.optString("id");
        if (totals.optDouble("focus_seconds") >= goal * 60 && !preferences.getBoolean(key, false)) {
            preferences.edit().putBoolean(key, true).apply();
            getWindow().getDecorView().performHapticFeedback(android.os.Build.VERSION.SDK_INT >= 30
                    ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.LONG_PRESS);
        }
    }

    private void refresh(boolean includeHistory) {
        historyRequested |= includeHistory;
        if (busy || token.isEmpty()) return;
        boolean loadHistory = historyRequested;
        historyRequested = false;
        busy = true;
        int current = generation;
        ApiClient api = new ApiClient(base, token);
        String selected = selectedId;
        network.execute(() -> {
            try {
                String path = selected.isEmpty() ? "/api/focus/active/" : "/api/focus/sessions/" + selected + "/";
                String raw = api.request("GET", path, null, null);
                long receivedAt = SystemClock.elapsedRealtime();
                JSONObject next = "null".equals(raw.trim()) ? null : new JSONObject(raw);
                JSONObject nextDevice = new JSONObject(api.request("GET", "/api/focus/device/", null, null));
                JSONArray rows = loadHistory ? new JSONArray(api.request("GET", "/api/focus/sessions/", null, null)) : history;
                JSONArray days = loadHistory ? fetchWeek(api) : week;
                main.post(() -> {
                    if (current != generation || isFinishing()) return;
                    busy = false;
                    device = nextDevice;
                    history = rows;
                    week = days;
                    if (weekDay(selectedDay) == null) selectedDay = "";
                    errorMessage = "";
                    if (!selected.equals(selectedId)) {
                        refresh(false);
                        return;
                    }
                    updateSession(next, receivedAt);
                    render();
                    if (historyRequested) refresh(false);
                });
            } catch (Exception error) { failed(current, error); }
        });
    }

    private JSONArray fetchWeek(ApiClient api) throws Exception {
        try {
            return new JSONObject(api.request("GET", "/api/focus/week/", null, null)).getJSONArray("days");
        } catch (ApiClient.ApiException error) {
            if (error.status == 404) return new JSONArray();
            throw error;
        }
    }

    private void sendCommand(String action) {
        if (busy) return;
        try {
            JSONObject body = new JSONObject().put("command_id", UUID.randomUUID().toString());
            String path = "/api/focus/sessions/";
            if ("start".equals(action)) {
                body.put("goal_minutes", goalMinutes);
            } else {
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
                long receivedAt = SystemClock.elapsedRealtime();
                JSONObject next = new JSONObject(raw);
                preferences.edit().remove("command|" + origin).commit();
                main.post(() -> {
                    if (current != generation || isFinishing()) return;
                    busy = false; updateSession(next, receivedAt); errorMessage = "";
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
                    generation++; busy = false; vault.clear(); token = ""; session = null; selectedId = "";
                    recordsVisible = false; history = new JSONArray(); week = new JSONArray(); selectedDay = ""; render();
                }).create();
        if (!token.isEmpty()) {
            stack(form, button("집중 방해 앱", () -> {
                dialog.dismiss();
                editDistractionApps();
            }), 12);
        }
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
                                goalMinutes = preferences.getInt("goal_minutes|" + base, 25);
                                preferences.edit().putString("server", origin).putString("focus_username", user).apply();
                                session = null; selectedId = ""; recordsVisible = false; history = new JSONArray();
                                week = new JSONArray(); selectedDay = ""; busy = false;
                                errorMessage = ""; render(); refresh(true);
                            } catch (Exception error) { failed(current, error); }
                        });
                    } catch (Exception error) { failed(current, error); }
                });
            } catch (Exception error) { address.setError(error.getMessage()); }
        }));
        dialog.show();
    }

    private void editDistractionApps() {
        LinearLayout panel = column();
        panel.setPadding(dp(20), dp(12), dp(20), dp(8));
        stack(panel, text("실행 파일 이름을 한 줄에 하나씩 입력하세요. 다음 공부 세션부터 적용됩니다.", 14, false), 0);
        EditText names = new EditText(this);
        names.setHint("예: notepad.exe");
        names.setGravity(Gravity.TOP | Gravity.START);
        names.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        names.setMinLines(3);
        names.setMaxLines(5);
        names.setEnabled(false);
        stack(panel, names, 8);
        TextView status = text("설정을 불러오는 중…", 13, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stack(panel, status, 8);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("집중 방해 앱").setView(panel)
                .setNegativeButton("닫기", null).setPositiveButton("저장", null)
                .setNeutralButton("PC 설정 사용", null).create();
        dialog.show();
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button reset = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        save.setEnabled(false);
        reset.setEnabled(false);
        int current = generation;
        ApiClient api = new ApiClient(base, token);
        save.setOnClickListener(view -> {
            JSONArray apps = new JSONArray();
            for (String name : names.getText().toString().split("[,\\r\\n]+")) {
                if (!name.trim().isEmpty()) apps.put(name.trim());
            }
            if (apps.length() > 20) {
                status.setText("최대 20개까지 저장할 수 있어요.");
                return;
            }
            if (apps.length() == 0) {
                new AlertDialog.Builder(this).setMessage("다음 세션부터 지정 앱을 감지하지 않을까요?")
                        .setNegativeButton("취소", null)
                        .setPositiveButton("저장", (d, w) ->
                                saveDistractionApps(dialog, status, api, current, apps)).show();
                return;
            }
            saveDistractionApps(dialog, status, api, current, apps);
        });
        reset.setOnClickListener(view -> saveDistractionApps(dialog, status, api, current, JSONObject.NULL));
        network.execute(() -> {
            try {
                JSONObject result = new JSONObject(api.request("GET", "/api/focus/distraction-apps/", null, null));
                JSONArray apps = result.optJSONArray("apps");
                List<String> lines = new ArrayList<>();
                if (apps != null) {
                    for (int i = 0; i < apps.length(); i++) lines.add(apps.getString(i));
                }
                main.post(() -> {
                    if (!dialog.isShowing() || current != generation || isFinishing()) return;
                    names.setText(String.join("\n", lines));
                    names.setEnabled(true);
                    save.setEnabled(true);
                    reset.setEnabled(apps != null);
                    status.setText(apps == null ? "현재 PC 설정을 사용 중이에요."
                            : apps.length() == 0 ? "현재 방해 앱 감지가 꺼져 있어요." : "");
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (!dialog.isShowing() || current != generation || isFinishing()) return;
                    status.setText(error instanceof ApiClient.ApiException && ((ApiClient.ApiException) error).status == 404
                            ? "서버를 최신 버전으로 업데이트해 주세요." : "설정을 불러오지 못했어요. 서버 연결을 확인해 주세요.");
                });
            }
        });
    }

    private void saveDistractionApps(AlertDialog dialog, TextView status, ApiClient api, int current, Object apps) {
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button reset = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        boolean canReset = reset.isEnabled();
        save.setEnabled(false);
        reset.setEnabled(false);
        status.setText("저장 중…");
        network.execute(() -> {
            try {
                byte[] body = new JSONObject().put("apps", apps).toString().getBytes(StandardCharsets.UTF_8);
                api.request("PUT", "/api/focus/distraction-apps/", body, "application/json");
                main.post(() -> {
                    if (current != generation || isFinishing()) return;
                    dialog.dismiss();
                    Toast.makeText(this, "저장했어요. 다음 공부 세션부터 적용돼요.", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (!dialog.isShowing() || current != generation || isFinishing()) return;
                    save.setEnabled(true);
                    reset.setEnabled(canReset);
                    status.setText(error instanceof ApiClient.ApiException && ((ApiClient.ApiException) error).status == 400
                            ? "경로를 빼고 notepad.exe처럼 실행 파일 이름만 입력해 주세요."
                            : "저장하지 못했어요. 서버 연결을 확인한 뒤 다시 저장해 주세요.");
                });
            }
        });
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
