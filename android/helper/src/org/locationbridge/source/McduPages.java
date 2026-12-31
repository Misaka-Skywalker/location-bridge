package org.locationbridge.source;

import org.json.JSONObject;
import java.util.Locale;
import org.locationbridge.source.McduNavigation.Page;

import static org.locationbridge.source.DashboardPanel.obj;
import static org.locationbridge.source.DashboardPanel.str;
import static org.locationbridge.source.McduFormat.NONE;

/** The fixed legends are instrument mnemonics. Tap either a field or its line key for local text. */
final class McduPages {
    private final McduPanel panel;
    private JSONObject snapshot, sample, height, motion, inertial, estimate, correction, sensors;
    private boolean running, enabled, permission, predicted, disputed, paired;
    private long now;
    McduPages(McduPanel panel){this.panel=panel;}

    String bind(Page page,JSONObject snapshot,boolean permission,boolean enabled,boolean paired,JSONObject bridge) {
        this.permission=permission;
        this.enabled=enabled;
        this.paired=paired;
        running=snapshot!=null && snapshot.optBoolean("running");
        this.snapshot=running && permission?snapshot:null;
        now=this.snapshot==null?0:this.snapshot.optLong("elapsed_realtime_nanos");
        sample=obj(this.snapshot,"sample");
        predicted="inertial".equals(str(sample,"source",""));
        height=obj(this.snapshot,"altitude");
        motion=obj(this.snapshot,"gnss_motion");
        inertial=obj(this.snapshot,"inertial");
        estimate=enabled?obj(inertial,"position"):null;
        correction=enabled?obj(inertial,"last_correction"):null;
        sensors=obj(inertial,"sensors");
        String check=str(estimate,"speed_check",str(predicted?sample:null,"speed_check",""));
        disputed="disagree".equals(check);
        String alert=disputed?"惯导地速不可信":"check".equals(check)?"请核对惯导地速":"";
        String note="";
        switch(page){
            case POS: position();break;
            case GNSS:
                velocity();
                if(running && height==null && motion==null && !predicted) note=Language.tr("等待高度或速度数据");
                break;
            case INS: note=ins();break;
            case SYS: system();break;
            case RX: note=receiver();break;
            case DATA: raw();break;
            case LINK: link(bridge);break;
            case MENU: menu(); break;
        }
        if(!paired) return Language.tr("尚未配对");
        if(!permission) return DashboardText.get("需要位置权限");
        if(!alert.isEmpty() && (predicted || page==Page.INS)) return Language.tr(alert);
        if(!note.isEmpty()) return note;
        if(!running) return DashboardText.get("定位已停止");
        if(predicted && "reference".equals(sample.optString("anchor_source")))
            return DashboardPanel.referenceNote(sample);
        if(predicted) return Language.tr("● 惯性推算中");
        if(sample==null) return DashboardText.get("等待定位");
        switch(str(sample,"position_filter","")) {
            case "stationary":return Language.tr("● 静止滤波中");
            case "cross_track":return Language.tr("● 横向滤波中");
            case "slow_roll":
            case "ins_recovery":
            case "velocity_track":return Language.tr("● 航迹平滑中");
            default:return Language.tr("● 手机定位正常");
        }
    }
    private void field(int slot,String label,String key,String reading) {
        field(slot,label,key,reading,reading);
    }
    private void field(int slot,String label,String key,String reading,String detail) {
        panel.field(slot,label,DashboardText.get(key),reading,detail);
    }
    private void action(int slot,String legend,String key,String action) {
        panel.action(slot,legend,key,action);
    }
    private void coords(JSONObject data) {
        field(0,"LAT","纬度",McduFormat.coordinate(value(data,"latitude"),true),number(data,"latitude","%+.7f°"));
        field(1,"LONG","经度",McduFormat.coordinate(value(data,"longitude"),false),number(data,"longitude","%+.7f°"));
    }
    private void position() {
        coords(sample);
        field(2,"SOURCE","定位来源",source(sample));
        field(3,"UPDATE AGE","距上次更新",age(sample));
        altitude(4);
        boolean rolling="slow_roll".equals(str(sample,"position_filter",""));
        if(rolling) {
            double v=value(sample,"speed_m_s");
            field(5,"FILT GS","平滑地速",McduFormat.speed(v),DisplayUnits.speed(v));
        } else speed(5,predicted?sample:motion,predicted);
        boolean filtered=!str(sample,"position_filter","").isEmpty();
        field(6,predicted?"INS EPU":filtered?"RAW H ACC":"H ACC",predicted?"惯导位置不确定度":filtered?"原始水平精度":"水平精度",distance(sample));
        if(rolling) field(7,"FILT TRK","平滑真航迹角",number(sample,"bearing_deg","%05.1f°"));
        else if("stationary".equals(str(sample,"position_filter",""))) field(7,"TRK TRUE","真航迹角",NONE);
        else track(7);
        if(running) action(8,"POS STOP","停止定位","STOP");
        else if(!paired) action(8,"SETUP","开始配置","SETUP_WIZARD");
        else if(!permission) action(8,"AUTH","授予位置权限","AUTH");
        else action(8,"POS START","启动定位","RUN");
        toggleINS(9);
        connections();
    }
    private void track(int slot) {
        JSONObject data=predicted?sample:motion;
        boolean unreliable=predicted && !McduFormat.trackAvailable(value(sample,"speed_m_s"),disputed);
        field(slot,predicted?"INS TRK":"TRK TRUE","真航迹角",unreliable?NONE:number(data,"bearing_deg","%05.1f°"));
    }
    private void toggleINS(int slot) {
        action(slot,enabled?"INS OFF":"INS ON",enabled?"停用惯性推算":"启用惯性推算","DR");
    }
    private void connections() {
        if(paired) {
            action(10,"CONNECT","连接设备","CONNECT");
            action(11,"DISCONNECT","断开连接","DISCONNECT");
        } else {
            action(10,"MENU","定位与连接","@MENU");
            action(11,"SETTINGS","设置","SETTINGS");
        }
    }
    private void altitude(int slot) {
        double m=value(height,"altitude_m");
        field(slot,"ALT WGS84","WGS84 椭球高",Double.isFinite(m)?String.format(Locale.ROOT,"%.0fFT",m/0.3048):NONE,DisplayUnits.altitude(m));
    }
    private void speed(int slot,JSONObject data,boolean ins) {
        double mps=ins && disputed?Double.NaN:value(data,"speed_m_s");
        field(slot,ins?"INS GS":"GNSS GS",ins?"惯导地速":"GNSS 地速",McduFormat.speed(mps),DisplayUnits.speed(mps));
    }
    private void velocity(){
        altitude(0);
        field(1,"ALT SOURCE","高度来源",source(height));
        field(2,"V ACC","垂直精度",number(height,"vertical_accuracy_m","%.1f m"));
        field(3,"ALT AGE","距上次更新",age(height));
        speed(4,predicted?sample:motion,predicted);
        double accuracy=predicted?Double.NaN:value(motion,"speed_accuracy_m_s");
        field(5,"GS ACC","地速精度",McduFormat.speed(accuracy),DisplayUnits.speed(accuracy));
        track(6);
        JSONObject magnetic=predicted || motion==null?sensors:motion;
        Double course=predicted && McduFormat.trackAvailable(value(sample,"speed_m_s"),disputed)
                ? MagneticCourse.fromTrue(value(sample,"bearing_deg"),value(magnetic,"magnetic_declination_deg")) : null;
        field(7,"TRK MAG","磁航迹角",course!=null?String.format(Locale.ROOT,"%05.1f°",course)
                :number(predicted?null:motion,"magnetic_bearing_deg","%05.1f°"));
        field(8,"MAG VAR","磁差（估算）",declination(magnetic));
        field(9,"TRK ACC","真航迹角精度",number(predicted?null:motion,"bearing_accuracy_deg","%.1f°"));
        field(10,"ALT METRIC","WGS84 椭球高",number(height,"altitude_m","%.1f m"));
        double mps=value(predicted?sample:motion,"speed_m_s");
        field(11,predicted?"INS GS":"GNSS GS",predicted?"惯导地速":"GNSS 地速",
                Double.isFinite(mps) && mps>=0 && !(predicted && disputed)?String.format(Locale.ROOT,"%.1f km/h",mps*3.6):NONE);
    }
    private String ins(){
        coords(estimate);
        field(2,"INS EPU","惯导位置不确定度",distance(estimate));
        speed(3,estimate,true);
        delta(4,"LAST POS Δ","上次校准位置差","distance_m",false);
        boolean manual="align_on_ref".equals(str(inertial,"last_anchor_kind",""));
        field(5,manual?"REF AGE":"GNSS AGE",manual?"距参考对准":"距上次 GNSS 校准",age(inertial,"last_anchor_elapsed_realtime_nanos"));
        delta(6,"ΔE (+E)","东西差（+东）","east_m",true);
        delta(7,"ΔN (+N)","南北差（+北）","north_m",true);
        String aid=age(estimate,"position_aid_elapsed_ns");
        String provider=source(str(estimate,"position_aid_source",""));
        boolean validAid=!"---".equals(aid) && ("FUSED".equals(provider)||"NETWORK".equals(provider));
        field(8,"POS AID","位置辅助来源",validAid?provider:NONE);
        field(9,"AID AGE","距上次位置辅助",validAid?aid:NONE);
        action(10,"ALIGN ON REF","参考位置对准","ALIGN_REF");
        toggleINS(11);
        if(!running || !enabled) return Language.tr(running?"已停用":"未运行");
        String reason=inertialReason(str(inertial,"reason","waiting_anchor"));
        if(!reason.isEmpty()) return reason;
        if(estimate==null) return Language.tr("等待校准");
        if(estimate.optBoolean("phone_motion_filtered")) return DashboardText.get("已隔离手机移动");
        if(estimate.optBoolean("acceleration_coasting")) return Language.tr("按原速度推算");
        if(manual) return DashboardPanel.referenceNote(estimate);
        long nmea=estimate.optLong("nmea_velocity_update_ns",0);
        if(nmea>0 && now>=nmea && now-nmea<1_500_000_000L) return DashboardText.get("NMEA 速度辅助");
        return Language.tr(predicted?"接替中":"已校准");
    }
    private void delta(int slot,String label,String key,String field,boolean signed) {
        double meters=value(correction,field);
        String detail=DisplayUnits.correctionDistance(meters,signed);
        if (!signed && correction!=null) detail+="\n"+DashboardText.get("偏差记录龄期")+" · "+age(correction);
        field(slot,label,key,DisplayUnits.distance(meters,signed),detail);
    }
    private void system(){
        JSONObject providers=obj(snapshot,"providers"),selection=obj(snapshot,"selection");
        field(0,"GPS","卫星定位",provider(providers,"gps"));
        field(1,"FUSED","系统融合",provider(providers,"fused"));
        field(2,"NETWORK","网络定位",provider(providers,"network"));
        field(3,"PERMISSION","位置权限",Language.tr(permission?"精确位置":"需要授权"));
        field(4,"REJECTED","丢弃定位次数",integer(selection,"rejected_count"));
        field(5,"SWITCHES","切换来源次数",integer(selection,"switch_count"));
        boolean show=enabled && sensors!=null;
        String backend=str(sensors,"selected_backend","");
        field(6,"ATT","姿态路径",!show?NONE:!sensors.optBoolean("rotation_registered")?Language.tr("不可用"):backend.startsWith("geomagnetic")?"MAG":"ROT VEC");
        field(7,"ACCEL","加速度路径",!show?NONE:!sensors.optBoolean("acceleration_registered")?Language.tr("不可用"):backend.endsWith("gravity_subtraction")?"ACC-G":"LINEAR");
        field(8,"PRESSURE","环境气压",number(sensors,"pressure_hpa","%.1f hPa"));
        field(9,"INTERVAL","定位请求间隔",number(obj(snapshot,"adaptive"),"requested_interval_ms","%.0f ms"));
        action(10,"AUTH","定位和通知权限","AUTH");
        action(11,"SETTINGS","设置","SETTINGS");
    }
    private String receiver(){
        JSONObject rx=obj(snapshot,"gnss_diagnostics"),status=obj(rx,"status"),raw=obj(rx,"measurements");
        field(0,"SV USED","参与解算卫星",integer(status,"satellites_used"));
        field(1,"SV VISIBLE","可见卫星",integer(status,"satellites_visible"));
        field(2,"CONSTEL","已观测星座",countedKeys(obj(status,"constellations")));
        field(3,"BANDS","已观测信号类型",countedKeys(obj(status,"bands")));
        field(4,"C/N0 AVG","平均载噪比",number(status,"cn0_mean_dbhz","%.1f dB-Hz"));
        field(5,"RAW OBS","原始观测条数",integer(raw,"count"));
        field(6,"FULL TRK","连续跟踪请求",rx==null?NONE:rx.optBoolean("full_tracking_requested")?capability(rx,"full_tracking_request_accepted"):Language.tr("已关闭"));
        field(7,"HW CONFIRM","硬件确认",raw==null?NONE:capability(raw,"full_tracking_reported"));
        field(8,"STATUS AGE","距上次更新",age(rx,"status_elapsed_realtime_nanos"));
        field(9,"OBS AGE","距上次更新",age(rx,"measurement_elapsed_realtime_nanos"));
        action(10,"FULL TRK","GNSS 连续跟踪","TRACK");
        action(11,"BLE","蓝牙接收器","BLE");
        return running && raw==null && status==null?receiverNote(str(rx,"state","waiting")):"";
    }
    private void raw(){
        JSONObject raw=obj(snapshot,"native_sample");
        coords(raw);
        field(2,"RAW SOURCE","定位来源",source(raw));
        field(3,"RAW H ACC","原始水平精度",distance(raw));
        field(4,"RAW AGE","距上次更新",age(raw));
        field(5,"POS AGE","距上次更新",age(sample));
        field(6,"INS TIME","推算时长",DisplayUnits.duration(value(estimate,"prediction_age_ms")/1000));
        field(7,"GNSS AGE","距上次 GNSS 校准",age(inertial,"last_anchor_elapsed_realtime_nanos"));
        field(8,"POS AID","位置辅助来源",source(str(estimate,"position_aid_source","")));
        field(9,"GS AGE","距上次更新",age(predicted?sample:motion));
        action(10,"POS","返回总览","@POS");
        action(11,"INS","惯性","@INS");
    }
    private void link(JSONObject report){
        JSONObject current=report!=null && report.optBoolean("fresh")?report:null;
        String via=str(current,"transport","none");
        String count=NONE;
        if(current!=null && !current.isNull("target_count"))
            count=integer(current,"connected_count")+"/"+integer(current,"target_count");
        else if(current!=null && !current.isNull("connected")) count=current.optBoolean("connected")?"1":"0";
        field(0,"TRANSPORT","连接方式","usb".equals(via)?"USB":"wifi".equals(via)?"Wi-Fi":NONE);
        field(1,"ONLINE","已连接设备",count);
        field(2,"LAST TX","最近发送来源",source(current));
        boolean model="model_estimate".equals(str(current,"accuracy_kind",""));
        field(3,model?"INS EPU":"TX ACC",model?"惯导位置不确定度":"水平精度",distance(current));
        field(4,"REPORT AGE","报告龄期",DisplayUnits.duration(value(report,"report_age_ms")/1000));
        field(5,"FIX AGE","测点龄期",DisplayUnits.duration((value(current,"fix_age_ms")+value(current,"report_age_ms"))/1000));
        field(6,"TX SEQ","最近发送序号",integer(current,"last_sequence"));
        field(7,"LINK","桥接状态",str(current,"phase",NONE).toUpperCase(Locale.ROOT));
        action(8,"USB","通过 USB 连接","TERM");
        action(9,"WIFI","通过 Wi-Fi 连接","CONNECT_WIFI");
        connections();
    }
    private void menu(){
        action(0,"POS","位置","@POS"); action(1,"LINK","桥接状态","@LINK");
        action(2,"GNSS","高度速度","@GNSS"); action(3,"INS","惯性","@INS");
        action(4,"SYS","系统","@SYS"); action(5,"RX","接收机","@RX");
        action(6,"RAW DATA","数据详情","@DATA"); action(7,"BLE","蓝牙接收器","BLE");
        action(8,"LOG","测试日志","LOG"); action(9,"SETTINGS","设置","SETTINGS");
        action(10,"SETUP","开始配置","SETUP_WIZARD"); action(11,"STANDARD","普通模式","MODE");
    }
    private static String integer(JSONObject data,String key){
        return data==null || data.isNull(key)?NONE:String.valueOf(data.optLong(key));
    }
    private static double value(JSONObject data,String key) {
        return data==null || data.isNull(key)?Double.NaN:data.optDouble(key);
    }
    private static String number(JSONObject data,String key,String format){
        double n=value(data,key);
        return Double.isFinite(n)?String.format(Locale.ROOT,format,n):NONE;
    }
    private static String distance(JSONObject data){return DisplayUnits.distance(value(data,"accuracy_m"),false);}
    private String age(JSONObject o){return age(o,"elapsed_realtime_nanos");}
    private String age(JSONObject o,String key){return McduFormat.age(now,o==null?0:o.optLong(key));}
    private static String source(JSONObject data){return source(str(data,"source",""));}
    private static String source(String id) {
        switch(id) {
            case "gps":return "GNSS";
            case "fused":return "FUSED";
            case "network":return "NETWORK";
            case "inertial":return "INS";
            case "ble_lns":return "BLE";
            case "test":return "TEST";
            default:return NONE;
        }
    }
    private static String declination(JSONObject motion){
        double value=motion==null?Double.NaN:motion.optDouble("magnetic_declination_deg");
        if(!Double.isFinite(value)) return "---";
        if(Math.abs(value)<0.05) return "0.0°";
        return String.format(Locale.ROOT,"%s %.1f°",value>0?Language.tr("东偏"):Language.tr("西偏"),Math.abs(value));
    }
    private static String capability(JSONObject value,String key){
        if(value==null || value.isNull(key) || !value.has(key)) return Language.tr("未知");
        return value.optBoolean(key)?Language.tr("是"):Language.tr("否");
    }
    private static String countedKeys(JSONObject value){
        if(value==null) return "---";
        java.util.TreeSet<String> keys=new java.util.TreeSet<>();
        java.util.Iterator<String> it=value.keys();
        while(it.hasNext()){String key=it.next();if(value.optInt(key)>0 && !key.equals("unknown") && !key.equals("other")) keys.add(key);}
        return String.valueOf(keys.size());
    }
    private static String provider(JSONObject providers, String key) {
        JSONObject p = obj(providers, key);
        if (p == null) return "---";
        if ("manual_rejection".equals(p.optString("sample_state"))) return DashboardText.get("已拒选");
        if ("track_conflict".equals(p.optString("sample_state"))) return DashboardText.get("航迹冲突");
        if (!p.optBoolean("available")) return Language.tr("不可用");
        if (!p.optBoolean("enabled")) return Language.tr("已关闭");
        return p.optBoolean("registered") ? Language.tr("已订阅定位") : Language.tr("尚未启动");
    }
    private static String receiverNote(String state){
        switch(state){
            case "permission_required":return Language.tr("需要精确位置权限才能读取卫星观测");
            case "disabled":return Language.tr("系统卫星定位已关闭");
            case "unsupported":case "error":return Language.tr("无法读取卫星观测");
            default:return Language.tr("等待卫星观测");
        }
    }
    private static String inertialReason(String reason){
        switch(reason){
            case "eligible":case "gnss_fresh":case "disabled":return "";
            case "gnss_velocity_unavailable":return Language.tr("等待可靠的 GNSS 地速和航迹角");
            case "waiting_anchor":case "waiting_gnss":case "reference_expired":
                return DashboardText.get("等待 GNSS 或参考对准");
            case "sensor_stale":case "sensor_timing":return Language.tr("运动数据中断，等待重新校准");
            case "sensor_accuracy_low":case "invalid_sensor_sample":case "heading_accuracy_low":return Language.tr("传感器质量不足，暂停推算");
            case "speed_limit":return Language.tr("推算速度超出范围，等待 GNSS 校准");
            case "latitude_limit":return Language.tr("超出惯导支持的纬度范围");
            case "magnetic_unavailable":return Language.tr("等待有效地磁数据");
            case "invalid_acceleration":return Language.tr("加速度数据异常，等待 GNSS 校准");
            case "direction_unavailable":return Language.tr("等待可靠的姿态数据");
            case "sensor_unavailable":case "registration_failed":return Language.tr("运动传感器不可用");
            default:return Language.tr("推算已暂停，等待重新校准");
        }
    }
}
