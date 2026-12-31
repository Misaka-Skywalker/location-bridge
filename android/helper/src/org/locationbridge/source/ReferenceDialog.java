package org.locationbridge.source;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.SystemClock;
import android.text.InputType;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Locale;

/** A position suggestion is never an instruction to align. Only the positive button changes INS. */
final class ReferenceDialog {
    private static String tr(String key) { return DashboardText.get(key); }

    private static EditText coordinate(LinearLayout body,String key,String value) {
        Context context=body.getContext();
        TextView label=new TextView(context);
        label.setText(tr(key)+"  ·  WGS84 °");
        body.addView(label);
        EditText field=new EditText(context);
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setSingleLine(true);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        field.setText(value);
        field.setSelectAllOnFocus(true);
        body.addView(field);
        return field;
    }

    static void show(Activity activity,Runnable refresh) {
        LocationService service=LocationService.instance;
        if (service==null || !service.canAlign()) {
            Toast.makeText(activity,tr("请先启动定位并启用惯性推算"),Toast.LENGTH_LONG).show();
            return;
        }
        Context themed=new ContextThemeWrapper(activity,android.R.style.Theme_Material_Dialog_Alert);
        int pad=Math.round(20*activity.getResources().getDisplayMetrics().density);
        LinearLayout body=new LinearLayout(themed);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(pad,0,pad,pad/2);
        TextView help=new TextView(themed);
        help.setText(tr(AlignmentInput.INSTRUCTIONS));
        body.addView(help);
        Selector.Fix fix=service.referenceCandidate();
        TextView source=new TextView(themed);
        source.setPadding(0,pad/2,0,pad/2);
        String name=fix==null?tr("手动输入"):"gps".equals(fix.source)?"GNSS":fix.source.toUpperCase(Locale.ROOT);
        source.setText(tr("参考位置")+" · "+name+(fix==null?"":" · "
                +DisplayUnits.duration((SystemClock.elapsedRealtimeNanos()-fix.elapsed)/1e9)
                +" · "+DisplayUnits.distance(fix.accuracy,false)));
        body.addView(source);
        String lat=fix==null?"":String.format(Locale.ROOT,"%.7f",fix.latitude);
        String lon=fix==null?"":String.format(Locale.ROOT,"%.7f",fix.longitude);
        EditText latitude=coordinate(body,"纬度",lat),longitude=coordinate(body,"经度",lon);
        ScrollView scroll=new ScrollView(themed);
        scroll.addView(body);
        AlertDialog dialog=new AlertDialog.Builder(themed).setTitle("ALIGN ON REF").setView(scroll)
                .setPositiveButton("ALIGN ON REF",null).setNegativeButton(tr("取消"),null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String a=latitude.getText().toString(),b=longitude.getText().toString();
            double[] point=AlignmentInput.parse(a,b);
            Selector.Fix suggested=lat.equals(a) && lon.equals(b)?fix:null;
            if (point==null || service!=LocationService.instance
                    || !service.alignOnReference(point[0],point[1],suggested)) {
                Toast.makeText(activity,tr("请检查坐标和传感器状态"),Toast.LENGTH_LONG).show();
                return;
            }
            dialog.dismiss();
            Toast.makeText(activity,tr("参考对准 · 初速假定为零"),Toast.LENGTH_SHORT).show();
            refresh.run();
        }));
        dialog.show();
    }
}
