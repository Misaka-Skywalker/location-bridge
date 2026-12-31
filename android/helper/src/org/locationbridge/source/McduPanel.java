package org.locationbridge.source;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import java.util.EnumMap;
import java.util.function.Consumer;
import org.locationbridge.source.McduNavigation.Page;

/** Six pairs of line keys around one continuous display. Only explicit prompts run commands. */
final class McduPanel extends DashboardPanel {
    static final int BODY=0xff171c21, WHITE=0xffeff4ed, CYAN=0xff62e9ff, AMBER=0xffffbc50, MUTED=0xffa9b7c2;
    private static final int GREEN=0xff75f98a;
    private final McduPages pages=new McduPages(this);
    private final Cell[] cells=new Cell[12];
    private final EnumMap<Page,Button> shortcuts=new EnumMap<>(Page.class);
    private final Consumer<String> pageChanged;
    private final TextView title, counter, message, scratch, heading, detail, pairNote;
    private final TextView posLight, insLight, linkLight, logLight, fixLight;
    private final LinearLayout display;
    private int selectedRow=-1;
    private String linkStatus="",failure;
    private final boolean paired;
    // Retained only by the live activity, never written into preferences, logs or saved state.
    static final class Memory {
        final McduNavigation navigation=new McduNavigation();
        final McduScratchpad pad=new McduScratchpad();
        int brightness=4;
    }
    private Memory memory=new Memory();
    void attachMemory(Memory value){
        memory=value;
        illuminate(0);
    }
    private Page page;
    private JSONObject snapshot, report;
    private boolean permission, enabled;

    McduPanel(Context context,Actions actions,boolean paired,String initialPage,Consumer<String> pageChanged) {
        super(context,actions);
        this.paired=paired;
        this.pageChanged=pageChanged;
        page=Page.from(initialPage);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setBackgroundColor(BODY);
        LinearLayout unit=new LinearLayout(context);
        unit.setOrientation(VERTICAL);
        unit.setBackground(McduHardware.chassis());
        unit.setPadding(dp(2),dp(2),dp(2),dp(16));
        addView(unit,new LayoutParams(-1,-2));
        int width=getResources().getConfiguration().screenWidthDp;
        int lineHeight=Math.max(34,Math.min(44,Math.round(width*.092f)));

        LinearLayout lamps=strip();
        lamps.setPadding(dp(63),0,dp(63),0);
        posLight=lamp(lamps,"POS");
        insLight=lamp(lamps,"INS");
        fixLight=lamp(lamps,"GNSS");
        linkLight=lamp(lamps,"LINK");
        logLight=lamp(lamps,"REC");
        unit.addView(lamps,new LayoutParams(-1,dp(31)));

        // A single row owns both the two hit targets and their labels, so they can't drift apart.
        display=new LinearLayout(context);
        display.setOrientation(VERTICAL);
        display.setBackground(new android.graphics.drawable.InsetDrawable(McduHardware.bezel(),dp(43),0,dp(43),0));
        display.setPadding(0,dp(6),0,dp(5));
        FrameLayout top=new FrameLayout(context);
        title=text(17,WHITE,false);
        title.setGravity(Gravity.CENTER);
        title.setAccessibilityHeading(true);
        top.addView(title,new FrameLayout.LayoutParams(-1,-1));
        counter=text(12,WHITE,false);
        counter.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        top.addView(counter,new FrameLayout.LayoutParams(-1,-1));
        title.setPadding(dp(32),0,dp(32),0);
        display.addView(top,inset(21));
        for(int row=0;row<6;row++) {
            LinearLayout line=strip();
            for(int col=0;col<2;col++) {
                int slot=row*2+col;
                Cell cell=cells[slot]=new Cell(col==1);
                LayoutParams keyParams=new LayoutParams(dp(48),-1);
                LayoutParams body=new LayoutParams(0,-1,1);
                if(col==0) line.addView(cell.key,keyParams);
                line.addView(cell.box,body);
                if(col==1) line.addView(cell.key,keyParams);
            }
            display.addView(line,new LayoutParams(-1,dp(lineHeight)));
        }
        scratch=text(16,WHITE,false);
        scratch.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        display.addView(scratch,inset(23));
        unit.addView(display,new LayoutParams(-1,-2));

        LinearLayout first=strip(),second=strip();
        shortcut(first,"POS",Page.POS);
        shortcut(first,"GNSS",Page.GNSS);
        shortcut(first,"INS",Page.INS);
        shortcut(first,"SYS",Page.SYS);
        shortcut(first,"DATA",Page.DATA);
        function(first,"BLE","蓝牙接收器",()->actions.run("BLE"));
        function(first,"BRT","调亮屏幕",()->illuminate(1));
        shortcut(second,"RX",Page.RX);
        shortcut(second,"LINK",Page.LINK);
        function(second,"LOG","测试日志",()->actions.run("LOG"));
        function(second,"SETUP","开始配置",()->actions.run("SETUP_WIZARD"));
        function(second,"SET","设置",()->actions.run("SETTINGS"));
        shortcut(second,"MCDU\nMENU",Page.MENU);
        function(second,"DIM","调暗屏幕",()->illuminate(-1));
        for(LinearLayout strip:new LinearLayout[]{first,second}) {
            LayoutParams r=new LayoutParams(-1,dp(42));
            r.leftMargin=r.rightMargin=dp(16);
            if(strip==first) r.topMargin=dp(12);
            unit.addView(strip,r);
        }
        McduKeyboard keyboard=new McduKeyboard(context,this::input);
        LayoutParams keys=new LayoutParams(-1,-2);
        keys.leftMargin=keys.rightMargin=dp(16);
        keys.topMargin=dp(7);
        unit.addView(keyboard,keys);

        // Let the full localized text wrap without moving any physical key on refresh.
        message=notice(15,WHITE);
        message.setPadding(0,dp(12),0,dp(2));
        heading=notice(15,WHITE);
        detail=notice(14,MUTED);
        pairNote=notice(14,AMBER);
        pairNote.setVisibility(GONE);
        setPadding(0,0,0,dp(12));
    }

    private LayoutParams inset(int height) {
        LayoutParams p=new LayoutParams(-1,height<0?height:dp(height));
        p.leftMargin=p.rightMargin=dp(55);
        return p;
    }
    private LinearLayout strip(){
        LinearLayout row=new LinearLayout(getContext());
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }
    private TextView text(int size,int color,boolean bold) {
        TextView t=new TextView(getContext());
        t.setIncludeFontPadding(false);
        t.setTextColor(color);
        t.setTypeface(Typeface.MONOSPACE,bold?Typeface.BOLD:Typeface.NORMAL);
        t.setMaxLines(1);
        int maximum=Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,size,getResources().getDisplayMetrics()));
        t.setAutoSizeTextTypeUniformWithConfiguration(dp(9),Math.max(dp(10),maximum),1,TypedValue.COMPLEX_UNIT_PX);
        return t;
    }
    private TextView notice(int size,int color) {
        TextView t=new TextView(getContext());
        t.setTypeface(Typeface.MONOSPACE);
        t.setIncludeFontPadding(false);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0,dp(2),0,dp(2));
        LayoutParams params=new LayoutParams(-1,-2);
        params.leftMargin=params.rightMargin=dp(16);
        addView(t,params);
        return t;
    }
    private TextView lamp(LinearLayout strip,String label) {
        TextView t=text(11,WHITE,false);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setLetterSpacing(.09f);
        LayoutParams p=new LayoutParams(0,dp(17),1);
        p.leftMargin=p.rightMargin=dp(4);
        strip.addView(t,p);
        android.graphics.drawable.GradientDrawable lens=new android.graphics.drawable.GradientDrawable();
        lens.setColor(0xff14191e);
        lens.setCornerRadius(dp(8));
        t.setBackground(lens);
        light(t,false,WHITE);
        return t;
    }
    private void light(TextView t,boolean on,int color) {
        t.setTextColor(on?color:0xff9dabb4);
        t.setSelected(on);
    }
    private Button function(LinearLayout strip,String label,String key,Runnable run) {
        Button b=McduHardware.key(getContext(),label);
        b.setContentDescription(DashboardText.get(key));
        b.setOnClickListener(v->run.run());
        b.setTooltipText(b.getContentDescription());
        boolean rocker="BRT".equals(label) || "DIM".equals(label);
        if(rocker) b.setPadding(dp(3),dp(4),dp(3),dp(4));
        strip.addView(b,new LayoutParams(0,-1,rocker ? .74f : 1f));
        return b;
    }
    private void shortcut(LinearLayout strip,String label,Page destination) {
        shortcuts.put(destination,function(strip,label,destination.description,()->go(destination)));
    }
    private void illuminate(int change) {
        memory.brightness=Math.max(0,Math.min(4,memory.brightness+change));
        // Keep the physical keys and safety messages legible at the lowest setting.
        float alpha=.56f+.11f*memory.brightness;
        for(Cell cell:cells) cell.box.setAlpha(alpha);
        title.setAlpha(alpha);
        counter.setAlpha(alpha);
        scratch.setAlpha(alpha);
    }
    private void go(Page destination) {
        memory.navigation.remember(page,destination);
        showPage(destination);
    }
    private void showPage(Page destination) {
        selectedRow=-1;
        page=destination;
        drawPage();
        pageChanged.accept(page.name());
    }
    private void input(String key) {
        switch(key) {
            case "←":go(page.step(-1));return;
            case "→":go(page.step(1));return;
            case "↑":case "↓":
                int increment=key.equals("↑")?-1:1;
                selectedRow=selectedRow<0?(increment<0?5:0):Math.floorMod(selectedRow+increment,6);
                refreshScratch();
                return;
            case "RETURN":showPage(memory.navigation.back());return;
            case "STD":actions.run("MODE");return;
            default:
                if(!memory.pad.input(key,selectedRow>=0)) selectedRow=-1;
                refreshScratch();
        }
    }
    private void write(String value) {
        memory.pad.write(value);
        selectedRow=-1;
        refreshScratch();
    }
    @Override void recording(boolean active){light(logLight,active,AMBER);}
    @Override void pairing(String status){
        pairNote.setText(status);
        pairNote.setVisibility(status.isEmpty() || status.equals(Language.tr("尚未配对"))?GONE:VISIBLE);
    }
    @Override void render(JSONObject snapshot,boolean permission,boolean enabled,JSONObject report,String failure) {
        this.failure=failure;
        this.snapshot=snapshot;
        this.permission=permission;
        this.enabled=enabled;
        renderBridge(report,heading,detail,GREEN,AMBER);
        // A newer Termux command supersedes the previous connection report.
        this.report=showingCommand()?null:report;
        drawPage();
        boolean connected=this.report!=null && this.report.optBoolean("fresh") && this.report.optBoolean("connected");
        light(linkLight,connected,heading.getCurrentTextColor());
    }
    private void drawPage() {
        title.setText(page.title);
        counter.setText(page==Page.MENU?"":(page.ordinal()+1)+"/"+Page.MENU.ordinal());
        for(Page candidate:shortcuts.keySet()) shortcuts.get(candidate).setSelected(candidate==page);
        String note=pages.bind(page,snapshot,permission,enabled,paired,report);
        boolean running=snapshot!=null && snapshot.optBoolean("running") && permission;
        boolean fix=running && obj(snapshot,"sample")!=null;
        boolean prediction=fix && "inertial".equals(str(obj(snapshot,"sample"),"source",""));
        light(posLight,running && failure==null,fix&&!prediction?GREEN:AMBER);
        light(insLight,enabled,prediction?AMBER:CYAN);
        light(fixLight,fix && "gps".equals(str(obj(snapshot,"sample"),"source","")),GREEN);
        message.setText(failure==null?note:failure);
        message.setTextColor(failure==null && fix&&!prediction && page!=Page.INS && page!=Page.RX?WHITE:AMBER);
        boolean cleanup=cleanupWarning(report);
        boolean fresh=report!=null && report.optBoolean("fresh");
        String standby=cleanup?"CHECK TERMUX":!paired?"SETUP REQUIRED":!permission?"POSITION AUTH REQUIRED"
                :!running?"POS NOT RUNNING":!fix?"WAITING FOR POSITION":prediction?"INS IN USE":"";
        boolean linkError=fresh && "error".equals(str(report,"phase",""));
        if(!cleanup && linkError) standby="CHECK LINK";
        if(showingCommand()) standby="CHECK LINK STATUS";
        if(failure!=null) standby="CHECK STATUS";
        String event=showingCommand()?Long.toString(commandTime()):cleanup||linkError
                ?str(report,"run_id","")+"/"+str(report,"issue",""):"";
        memory.pad.update(standby,failure!=null?"":event,cleanup || failure!=null);
        linkStatus="";
        if(standby.isEmpty() && fresh && report.optBoolean("connected")){
            int total=report.optInt("target_count",1);
            linkStatus="LINK "+report.optInt("connected_count",1)+"/"+total+"   "+str(report,"transport","").toUpperCase(java.util.Locale.ROOT);
        }
        refreshScratch();
    }
    private void refreshScratch(){
        for(int i=0;i<cells.length;i++){
            boolean focus=i/2==selectedRow;
            if(focus!=cells[i].box.isSelected()){
                cells[i].box.setSelected(focus);
                cells[i].box.setForeground(focus?new android.graphics.drawable.ColorDrawable(0x3362e9ff):null);
            }
        }
        String line=memory.pad.alert(selectedRow>=0);
        int color=AMBER;
        if(line.isEmpty() && selectedRow>=0){
            Cell l=cells[selectedRow*2],r=cells[selectedRow*2+1];
            line=l.name+"   "+r.name;
            int columns=0;
            for(int i=0;i<line.length();i++) columns+=line.charAt(i)>=0x2e80?2:1;
            if(columns>McduFormat.WIDTH) line=l.legend()+"  "+r.legend();
            color=CYAN;
        }else if(line.isEmpty()){
            line=memory.pad.entry().isEmpty()?linkStatus:memory.pad.entry();
            color=WHITE;
        }
        scratch.setTextColor(color);
        scratch.setText(line);
    }
    void field(int slot,String legend,String name,String value,String full) {
        cells[slot].bind(legend,name,value,full,null);
    }
    void action(int slot,String legend,String key,String command) {
        String name=DashboardText.get(key);
        cells[slot].bind("",name,slot%2==0?"<"+legend:legend+">","",command);
    }

    private final class Cell {
        final LinearLayout box=new LinearLayout(getContext());
        final Button key;
        final TextView label=text(12,WHITE,false), value=text(18,GREEN,true);
        String action,name,full;

        Cell(boolean right) {
            key=McduHardware.lineKey(getContext(),right);
            int gravity=(right?Gravity.RIGHT:Gravity.LEFT)|Gravity.CENTER_VERTICAL;
            box.setOrientation(VERTICAL);
            box.setPadding(right?dp(4):dp(5),0,right?dp(5):dp(4),0);
            label.setPadding(right?0:dp(8),0,right?dp(8):0,0);
            label.setLetterSpacing(.035f);
            box.setBackground(new RippleDrawable(ColorStateList.valueOf(0xff436373),null,null));
            label.setGravity(gravity);
            value.setGravity(gravity);
            box.addView(label,new LayoutParams(-1,0,0.41f));
            box.addView(value,new LayoutParams(-1,0,0.59f));
            key.setOnClickListener(v->select());
            // One accessible target per reading. Sighted users may also tap the glass.
            key.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            key.setFocusable(false);
            box.setFocusable(true);
            box.setOnClickListener(v->select());
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            value.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void bind(String legend,String name,String reading,String full,String command) {
            this.action=command;
            this.name=name;
            this.full=full;
            label.setText(legend);
            value.setText(reading);
            value.setTextColor(command!=null?CYAN:McduFormat.NONE.equals(reading)?WHITE:GREEN);
            String description=command==null?name+"  "+full:name;
            if(!name.equals(key.getTooltipText())) {
                key.setTooltipText(name);
                box.setTooltipText(name);
            }
            key.setContentDescription(description);
            box.setContentDescription(description);
        }
        CharSequence legend(){return action==null?label.getText():value.getText();}
        void select() {
            if(action!=null) {
                if(action.startsWith("@")) go(Page.from(action.substring(1)));
                else actions.run(action);
                return;
            }
            String selected=value.getText().toString();
            boolean missing=McduFormat.NONE.equals(selected);
            AlertDialog.Builder info=new AlertDialog.Builder(new ContextThemeWrapper(getContext(),
                    android.R.style.Theme_Material_Dialog_Alert))
                    .setTitle(name+"  ·  "+label.getText())
                    .setMessage(missing?DashboardText.get("无可用数据"):full)
                    .setNegativeButton(Language.tr("返回"),null);
            if(!missing && selected.length()<=McduFormat.WIDTH)
                info.setPositiveButton("↓ SCRATCHPAD",(d,w)->write(selected));
            info.show();
        }
    }
}
