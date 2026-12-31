package org.locationbridge.source;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

/** Persistent local source policy and its transactional editor. */
final class SourceSettings {
    private static final String PREFS="source_preferences";
    private static final String[] NAMES={"GNSS","INS","FUSED","NETWORK"};
    private static final String[] OPTIONS={"自动","优先","拒选"};

    static String title() { return DashboardText.get("定位来源"); }

    static SourcePreferences load(Context context) {
        SharedPreferences p=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        return SourcePreferences.parse(p.getString("preferred",""),p.getInt("rejected",0));
    }

    static boolean fixedMount(Context context) {
        return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getBoolean("fixed_mount",true);
    }
    private static void save(Context context,SourcePreferences value,boolean fixed) {
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
                .putString("preferred",value.preferred).putInt("rejected",value.rejectionMask())
                .putBoolean("fixed_mount",fixed).apply();
        LocationService service=LocationService.instance;
        if (service!=null) service.setSourcePreferences(value);
    }

    private static final class Choices extends RadioGroup {
        private final int rowWidth;

        Choices(Context context,String source) {
            super(context);
            int width=0;
            for (String key:OPTIONS) {
                RadioButton button=new RadioButton(context);
                button.setId(View.generateViewId());
                button.setText(DashboardText.get(key));
                button.setContentDescription(source+" "+button.getText());
                button.measure(0,0);
                width+=button.getMeasuredWidth();
                addView(button,new RadioGroup.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT));
            }
            rowWidth=width;
        }

        @Override protected void onMeasure(int width,int height) {
            setOrientation(MeasureSpec.getSize(width)>=rowWidth ? HORIZONTAL : VERTICAL);
            super.onMeasure(width,height);
        }
    }

    static void show(Context context,Runnable refresh) {
        Context themed=new ContextThemeWrapper(context,android.R.style.Theme_Material_Dialog_Alert);
        LinearLayout layout=new LinearLayout(themed);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.round(16*context.getResources().getDisplayMetrics().density);
        layout.setPadding(pad,0,pad,pad);
        TextView help=new TextView(themed);
        help.setText(DashboardText.get("可优先使用一个来源，失效时自动切换。拒选 GNSS 后将停止卫星校准。使用 INS 需开启惯性推算，拒选 INS 仅停止输出。"));
        layout.addView(help);

        SourcePreferences[] draft={load(context)};
        Choices[] groups=new Choices[NAMES.length];
        boolean[] updating={false};
        Runnable update=()->{
            updating[0]=true;
            for (int i=0;i<groups.length;i++) {
                String source=SourcePreferences.sourceAt(i);
                int option=draft[0].rejected(source)?2:draft[0].prefers(source)?1:0;
                groups[i].check(groups[i].getChildAt(option).getId());
            }
            updating[0]=false;
        };
        for (int i=0;i<groups.length;i++) {
            String source=SourcePreferences.sourceAt(i);
            TextView label=new TextView(themed);
            label.setText(NAMES[i]);
            label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            label.setPadding(0,pad,0,0);
            layout.addView(label);
            Choices group=groups[i]=new Choices(themed,NAMES[i]);
            group.setOnCheckedChangeListener((g,id)->{
                if (updating[0] || id==View.NO_ID) return;
                int option=g.indexOfChild(g.findViewById(id));
                try {
                    if (option==1) draft[0]=draft[0].withPreferred(source);
                    else if (option==2) draft[0]=draft[0].withRejected(source,true);
                    else if (draft[0].prefers(source)) draft[0]=draft[0].withPreferred("");
                    else draft[0]=draft[0].withRejected(source,false);
                } catch (IllegalArgumentException e) {
                    Toast.makeText(context,DashboardText.get("至少保留一个来源"),Toast.LENGTH_SHORT).show();
                }
                update.run();
            });
            layout.addView(group,LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
        }
        update.run();
        android.widget.Switch mount=new android.widget.Switch(themed);
        mount.setText(DashboardText.get("固定安装增强"));
        mount.setChecked(fixedMount(context));
        mount.setPadding(0,pad,0,pad/2);
        layout.addView(mount,LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
        TextView explanation=new TextView(themed);
        explanation.setText(DashboardText.get("固定手机时增强加减速与转弯响应。手持时请关闭，以免把手机转动当成转弯。"));
        layout.addView(explanation);
        android.widget.ScrollView scroll=new android.widget.ScrollView(themed);
        scroll.addView(layout);
        AlertDialog dialog=new AlertDialog.Builder(themed).setTitle(title()).setView(scroll)
                .setPositiveButton(DashboardText.get("确定"),(d,w)->{
                    save(context,draft[0],mount.isChecked());
                    refresh.run();
                })
                .setNegativeButton(DashboardText.get("取消"),null)
                .setNeutralButton(DashboardText.get("恢复自动"),null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            draft[0]=SourcePreferences.AUTO;
            update.run();
        }));
        dialog.show();
    }
}
