package org.locationbridge.source;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.PathShape;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;
import java.util.Locale;

/** Everyday controls. Only the current published phone fix belongs on this page. */
final class NormalPanel extends DashboardPanel {
    static final int BODY = 0xfff4f8f9;
    private static final int INK = 0xff142f40, MUTED = 0xff506976, LINE = 0xffd4e2e5;
    private static final int TEAL = 0xff006e64, MINT = 0xffdaf1ec, WHITE = 0xffffffff;
    private static final int WARN = 0xff915000, RED = 0xffa33429;

    private final TextView eyebrow, status, note, fingerprint, bridgeHeading, bridgeDetails;
    private final TextView source, accuracyLabel, accuracy, latitude, longitude;
    private final LinearLayout readings, connection;
    private final Button primary, log;
    private final Switch inertial;
    private final Locator locator;
    private boolean paired, inertialEnabled;
    private String operation;

    NormalPanel(Context context, Actions actions, boolean paired) {
        super(context, actions);
        this.paired = paired;
        setBackgroundColor(BODY);
        setPadding(dp(20), dp(14), dp(20), dp(24));

        TextView name = text(Language.tr("定位助手"), 22, INK, true);
        name.setAccessibilityHeading(true);
        Button mode = button(DashboardText.get("专业模式"), "MODE", MINT, TEAL);
        addView(new Pair(name, mode, true));

        locator = new Locator(context);
        addView(locator, new LayoutParams(-1, dp(paired ? 120 : 164)));
        eyebrow = centered("", 15, MUTED, false);
        status = centered("", 28, INK, true);
        status.setAccessibilityHeading(true);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        note = centered("", 16, MUTED, false);
        fingerprint = centered("", 14, MUTED, false);
        append(this, eyebrow, 0);
        append(this, status, 3);
        append(this, note, 8);
        append(this, fingerprint, 6);

        primary = button("", null, TEAL, WHITE);
        primary.setTextSize(18);
        primary.setMinHeight(dp(56));
        primary.setOnClickListener(v -> actions.run(operation));
        append(this, primary, 20);
        log = button("●  " + DashboardText.get("正在记录"), "LOG", 0xffffece8, RED);
        log.setVisibility(GONE);
        append(this, log, 8);

        // A fix arriving or expiring should never move the start/stop button under a tap.
        readings = column();
        source = value();
        accuracyLabel = caption("");
        accuracy = value();
        latitude = value();
        longitude = value();
        readings.addView(new Pair(field(caption("定位来源"), source), field(accuracyLabel, accuracy), false));
        append(readings, new Pair(field(caption("纬度"), latitude), field(caption("经度"), longitude), false), 12);
        append(this, readings, 18);

        connection = column();
        connection.setBackground(shape(WHITE, 18, LINE));
        connection.setPadding(dp(16), dp(16), dp(16), dp(16));
        bridgeHeading = text("", 18, INK, true);
        bridgeHeading.setAccessibilityHeading(true);
        bridgeDetails = text("", 15, MUTED, false);
        connection.addView(bridgeHeading);
        append(connection, bridgeDetails, 6);
        // A missing report cannot prove there is no active session to disconnect.
        Button connect = button(DashboardText.get("连接设备"), "CONNECT", MINT, TEAL);
        Button disconnect = button(DashboardText.get("断开连接"), "DISCONNECT", WHITE, INK);
        append(connection, new Pair(connect, disconnect, false), 14);
        append(this, connection, 18);

        Button settings = menuItem("设置", "SETTINGS");
        append(this, settings, 16);
        divider();
        addView(menuItem("蓝牙接收器", "BLE"));
        divider();
        inertial = new Switch(context);
        inertial.setText(DashboardText.get("惯性推算"));
        inertial.setTextSize(17);
        inertial.setTextColor(INK);
        inertial.setShowText(false);
        inertial.setPadding(dp(8), dp(10), dp(8), dp(10));
        inertial.setSwitchPadding(dp(14));
        inertial.setMinHeight(dp(58));
        inertial.setThumbTintList(switchColors(TEAL, MUTED));
        inertial.setTrackTintList(switchColors(0xff9bdbcf, LINE));
        inertial.setOnCheckedChangeListener((button, checked) -> {
            if (checked != inertialEnabled) actions.run("DR");
        });
        addView(inertial, new LayoutParams(-1, -2));
    }

    @Override void render(JSONObject snapshot, boolean permission, boolean enabled, JSONObject report,String failure) {
        inertialEnabled = enabled;
        inertial.setChecked(enabled);
        boolean running = snapshot != null && snapshot.optBoolean("running");
        JSONObject sample = running && permission ? snapshot.optJSONObject("sample") : null;
        boolean estimated = sample != null && "inertial".equals(sample.optString("source"));
        boolean setup = !paired && !running;
        eyebrow.setText(DashboardText.get(setup ? "设备连接" : "手机定位"));
        String state = !permission ? "需要位置权限" : !running ? "定位已停止"
                : sample == null ? "等待定位" : estimated ? "正在惯性推算" : "定位可用";
        String heading = DashboardText.get(setup ? "尚未配对" : state);
        if (!heading.contentEquals(status.getText())) status.setText(heading);
        locator.tint(setup ? TEAL : estimated || !permission ? WARN : sample != null ? TEAL : MUTED);
        boolean reference=estimated && "reference".equals(sample.optString("anchor_source"));
        note.setVisibility(setup || reference ? VISIBLE : GONE);
        note.setTextColor(reference?WARN:MUTED);
        if (setup) note.setText(DashboardText.get("先完成配对，才能连接设备。"));
        else if (reference) note.setText(referenceNote(sample));
        if (running) setOperation("STOP", "停止定位");
        else if (setup) setOperation("SETUP_WIZARD", "开始配置");
        else if (!permission) setOperation("AUTH", "授予位置权限");
        else setOperation("RUN", "启动定位");

        readings.setVisibility(sample == null ? GONE : VISIBLE);
        if (sample != null) {
            source.setText(sourceName(sample.optString("source")));
            accuracyLabel.setText(DashboardText.get(estimated ? "惯导位置不确定度"
                    : sample.optString("position_filter", "").isEmpty() ? "水平精度" : "原始水平精度"));
            double meters = sample.optDouble("accuracy_m");
            accuracy.setText(Double.isFinite(meters) && meters >= 0 ? DisplayUnits.distance(meters, false) : "—");
            latitude.setText(coordinate(sample.optDouble("latitude")));
            longitude.setText(coordinate(sample.optDouble("longitude")));
        }
        renderBridge(report, bridgeHeading, bridgeDetails, TEAL, WARN);
        connection.setVisibility(paired || (report != null && (report.optBoolean("fresh")
                || report.optBoolean("clear_pending") || !report.isNull("report_age_ms"))) ? VISIBLE : GONE);
        if (failure!=null) fault(failure);
    }

    @Override void pairing(String message) {
        paired = message.isEmpty();
        fingerprint.setVisibility(paired || message.equals(Language.tr("尚未配对")) ? GONE : VISIBLE);
        fingerprint.setText(message);
    }

    @Override void recording(boolean active) { log.setVisibility(active ? VISIBLE : GONE); }

    private void fault(String message) {
        readings.setVisibility(GONE);
        locator.tint(WARN);
        status.setText(DashboardText.get("状态读取失败"));
        note.setText(message);
        note.setVisibility(VISIBLE);
        setOperation("STOP", "停止定位");
    }

    private void setOperation(String action, String label) {
        if (action.equals(operation)) return;
        operation = action;
        primary.setText(DashboardText.get(label));
    }

    private static String coordinate(double degrees) {
        return Double.isFinite(degrees) ? String.format(Locale.ROOT, "%.5f°", degrees) : "—";
    }

    private static String sourceName(String source) {
        switch (source) {
            case "gps": return DashboardText.get("卫星定位");
            case "fused": return DashboardText.get("系统融合");
            case "network": return DashboardText.get("网络定位");
            case "inertial": return DashboardText.get("惯性推算");
            case "ble_lns": return DashboardText.get("蓝牙定位");
            case "test": return DashboardText.get("测试轨迹");
            default: return DashboardText.get("未知来源");
        }
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(VERTICAL);
        return layout;
    }

    private void append(LinearLayout parent, View child, int top) {
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        parent.addView(child, lp);
    }

    private void divider() {
        View line = new View(getContext());
        line.setBackgroundColor(LINE);
        addView(line, new LayoutParams(-1, dp(1)));
    }

    private TextView text(String label, int size, int color, boolean bold) {
        TextView view = new TextView(getContext());
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        view.setIncludeFontPadding(false);
        return view;
    }

    private TextView centered(String label, int size, int color, boolean bold) {
        TextView view = text(label, size, color, bold);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private TextView caption(String key) {
        return centered(key.isEmpty() ? "" : DashboardText.get(key), 14, MUTED, false);
    }

    private TextView value() {
        TextView view = centered("", 18, INK, true);
        view.setFontFeatureSettings("tnum");
        view.setTextDirection(TEXT_DIRECTION_LTR);
        return view;
    }

    private LinearLayout field(TextView label, TextView value) {
        LinearLayout group = column();
        group.setScreenReaderFocusable(true);
        group.addView(label);
        append(group, value, 3);
        return group;
    }

    private static ColorStateList switchColors(int active, int inactive) {
        return new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{active, inactive});
    }

    private GradientDrawable shape(int fill, int radius, int line) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (line != 0) shape.setStroke(dp(1), line);
        return shape;
    }

    private Button button(String label, String action, int fill, int color) {
        Button b = new Button(getContext());
        b.setAllCaps(false);
        b.setSingleLine(false);
        b.setText(label);
        b.setTextColor(color);
        b.setTextSize(16);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setLetterSpacing(0);
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(48));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(fill == TEAL ? 0x38ffffff : 0x1e006e64),
                shape(fill, 14, fill == WHITE ? LINE : 0), null));
        if (action != null) b.setOnClickListener(v -> actions.run(action));
        return b;
    }

    private Button menuItem(String label, String action) {
        Button row = button(DashboardText.get(label), action, BODY, INK);
        row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        row.setMinHeight(dp(58));
        row.setTextSize(17);
        row.setPadding(dp(8), dp(10), dp(8), dp(10));
        row.setCompoundDrawablePadding(dp(12));
        Path arrow = new Path();
        arrow.moveTo(6, 4); arrow.lineTo(12, 10); arrow.lineTo(6, 16);
        ShapeDrawable chevron = new ShapeDrawable(new PathShape(arrow, 20, 20));
        Paint paint = chevron.getPaint();
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(MUTED);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(2);
        chevron.setBounds(0, 0, dp(20), dp(20));
        row.setCompoundDrawablesRelative(null, null, chevron, null);
        return row;
    }

    /** Stack only when the translated labels or the user's text size need the space. */
    private final class Pair extends LinearLayout {
        private final boolean header;
        Pair(View first, View second, boolean header) {
            super(NormalPanel.this.getContext());
            this.header = header;
            setGravity(Gravity.CENTER_VERTICAL);
            setBaselineAligned(false);
            addView(first);
            addView(second);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int free = MeasureSpec.getSize(widthSpec);
            int natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            View left = getChildAt(0), right = getChildAt(1);
            left.measure(natural, natural);
            right.measure(natural, natural);
            int a = left.getMeasuredWidth(), b = right.getMeasuredWidth();
            int gap = dp(10);
            boolean stack = (header ? a + b : Math.max(a, b) * 2) + gap > free;
            setOrientation(stack ? VERTICAL : HORIZONTAL);
            LayoutParams first = (LayoutParams) left.getLayoutParams();
            LayoutParams last = (LayoutParams) right.getLayoutParams();
            first.height = last.height = LayoutParams.WRAP_CONTENT;
            first.width = stack ? -1 : 0;
            first.weight = stack ? 0 : 1;
            last.width = stack ? -1 : header ? -2 : 0;
            last.weight = stack || header ? 0 : 1;
            last.setMargins(stack ? 0 : gap, stack ? gap : 0, 0, 0);
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    /** Pin and survey rings are an illustration, independent of bearing or accuracy. */
    private static final class Locator extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path pin = new Path();
        private int color = TEAL;

        Locator(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            pin.moveTo(0, 20);
            pin.cubicTo(-6, 14, -22, -2, -22, -15);
            pin.cubicTo(-22, -44, 22, -44, 22, -15);
            pin.cubicTo(22, -2, 6, 14, 0, 20);
            pin.close();
        }

        void tint(int value) {
            if (color != value) { color = value; invalidate(); }
        }

        @Override protected void onDraw(Canvas canvas) {
            float scale = Math.min(getWidth() / 208f, getHeight() / 120f);
            canvas.translate(getWidth() / 2f, getHeight() / 2f + 4 * scale);
            canvas.scale(scale, scale);
            paint.setColor(color);
            paint.setAlpha(14);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(0, 0, 45, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f);
            paint.setAlpha(50);
            canvas.drawCircle(0, 0, 45, paint);
            canvas.drawOval(-34, 16, 34, 33, paint);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setAlpha(94);
            for (int i = 0; i < 4; i++) {
                canvas.drawLine(41, 0, 50, 0, paint);
                canvas.rotate(90);
            }
            paint.setStyle(Paint.Style.FILL);
            canvas.drawOval(-12, 21, 12, 27, paint);
            paint.setAlpha(255);
            canvas.drawPath(pin, paint);
            paint.setColor(WHITE);
            canvas.drawCircle(0, -15, 8, paint);
        }
    }
}
