package org.locationbridge.source;

import android.content.Context;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;

/** One view is attached at a time. The Activity owns the service and refresh loop. */
abstract class DashboardPanel extends LinearLayout {
    interface Actions { void run(String name); }
    final Actions actions;
    private JSONObject commandStatus;
    private boolean showingCommand;

    DashboardPanel(Context context,Actions actions) {
        super(context);
        this.actions=actions;
        setOrientation(VERTICAL);
    }
    abstract void render(JSONObject snapshot,boolean permission,boolean enabled,JSONObject report,String failure);
    abstract void pairing(String message);
    abstract void recording(boolean active);
    final void commandStatus(JSONObject status){ commandStatus=status; }
    static String referenceNote(JSONObject position) {
        return DashboardText.get("initial_rest_assumed".equals(str(position,"initial_rest_state",""))
                ? "参考对准 · 暂按静止" : "参考对准 · 初速假定为零");
    }
    final int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}

    final boolean showingCommand(){return showingCommand;}
    final long commandTime(){return commandStatus==null?0:commandStatus.optLong("issued_elapsed_ms");}
    private static void showMessage(TextView view,String message){
        view.setText(message);
        view.setVisibility(message.isEmpty()?GONE:VISIBLE);
    }
    // Keep session, stale-report and cleanup warnings identical across both dashboards.
    final void renderBridge(JSONObject report,TextView bridgeHeading,TextView bridgeDetails,int goodColor,int warningColor){
        String phase=str(report,"phase","unknown"),transport=str(report,"transport","none");
        String via=transport.equals("usb")?" · USB":transport.equals("wifi")?" · Wi-Fi":"";
        boolean fresh=report!=null&&report.optBoolean("fresh");
        bridgeHeading.setTextColor(warningColor);
        String commandState=str(commandStatus,"state","none");
        String commandError=str(commandStatus,"error","");
        TargetPickerText.Key stopError=TermuxLaunchSlots.stopErrorText(commandError);
        long issued=commandTime();
        boolean history = report != null && !report.isNull("report_age_ms");
        long reportSent = history ? report.optLong("sent_elapsed_ms") : 0;
        showingCommand=!commandState.equals("none") && TermuxLaunchState.showCommand(issued,reportSent,
                android.os.SystemClock.elapsedRealtime(),stopError==TargetPickerText.Key.UPDATE);
        if(showingCommand) {
            if (stopError!=null) {
                bridgeHeading.setText(Language.tr("设备连接：命令执行失败"));
                showMessage(bridgeDetails,TargetPickerText.get(Language.code(),stopError));
                return;
            }
            boolean stopping="stop".equals(str(commandStatus,"operation","")) && commandState.equals("pending");
            bridgeHeading.setText(Language.tr(commandState.equals("failed")?"设备连接：命令执行失败":stopping?"设备连接：已发送断开请求":"设备连接：等待连接报告"));
            showMessage(bridgeDetails,Language.tr("terminal_open_failed".equals(commandError)?"请点击 Termux 通知打开终端，使命令继续执行":commandState.equals("failed")?"请检查 Termux 的外部应用调用设置和桥接脚本":commandState.equals("unconfirmed")?"尚未收到状态，请在 Termux 中检查启动结果":commandState.equals("completed")?"命令已结束，连接状态尚未确认":"正在调用 Termux，请处理可能出现的授权提示"));
            return;
        }
        JSONObject test=report==null?null:report.optJSONObject("link_test");
        if(test!=null) {
            bridgeHeading.setText(LinkTestText.result(Language.code(),test.optString("result"),test.optInt("confirmed"),test.optInt("total"))+via);
            if(fresh && "passed".equals(test.optString("result")) && !cleanupWarning(report)) bridgeHeading.setTextColor(goodColor);
            showMessage(bridgeDetails,cleanupWarning(report) ? Language.tr("请在 Termux 核对模拟位置清除结果")
                    : fresh && "passed".equals(test.optString("result")) ? TargetPickerText.get(Language.code(),TargetPickerText.Key.CHECK_LOCATION) : "");
            return;
        }
        if(!fresh){
            bridgeHeading.setText(history?(phase.equals("stopped")?Language.tr("设备连接：上次连接已结束"):Language.tr("设备连接：连接状态未知"))+via:Language.tr("设备连接：尚未收到状态"));
            if (cleanupWarning(report))
                showMessage(bridgeDetails,Language.tr("请在 Termux 核对模拟位置清除结果"));
            else if (history && !phase.equals("stopped"))
                showMessage(bridgeDetails,Language.tr("连接状态未更新，请在 Termux 中查看"));
            else showMessage(bridgeDetails,"");
            return;
        }
        int total=report.optInt("target_count",0), online=report.optInt("connected_count",0);
        boolean partial = phase.equals("connected") && total > 1 && online > 0 && online < total;
        String state;
        switch(phase){
            case "not_started":state=Language.tr("尚未启动连接");break;
            case "connecting":state=Language.tr("连接中");break;
            case "connected":state=Language.tr(partial?"部分已连接":"已连接");break;
            case "reconnecting":state=Language.tr("正在重连");break;
            case "stopping":state=Language.tr("正在停止");break;
            case "stopped":state=Language.tr("已结束");break;
            case "error":state=Language.tr("连接异常");break;
            default:state=Language.tr("状态未知");
        }
        String count=total>1 ? " · "+online+"/"+total : "";
        String heading="test".equals(str(report,"mode","none"))
                ? TargetPickerText.get(Language.code(),TargetPickerText.Key.LINK_TEST)+" · " : Language.tr("设备连接：");
        bridgeHeading.setText(heading+state+count+via);
        if(phase.equals("connected") && (total==0 || online==total) && "none".equals(str(report,"issue","none")) && !cleanupWarning(report)) bridgeHeading.setTextColor(goodColor);
        String issue=str(report,"issue","none"),worker=str(report,"worker_state","unknown");
        String detail;
        if(cleanupWarning(report)) detail=Language.tr("请在 Termux 核对模拟位置清除结果");
        else if(issue.equals("waiting_usb")) detail=Language.tr("请在手机弹窗中允许访问 USB 设备");
        else if(issue.equals("usb_missing")) detail=Language.tr("请检查数据线，并在手机上启用 OTG");
        else if(issue.equals("usb_role")) detail=Language.tr("正在检查并纠正 USB 主机角色");
        else if(issue.equals("usb_permission")) detail=Language.tr("USB 自动纠正需要一次性电脑授权");
        else if(issue.equals("usb_role_failed")) detail=Language.tr("请在 USB 设置中将控制权切换到本机");
        else if(issue.equals("usb_busy")) detail=Language.tr("请关闭 USB 文件或照片传输后重试");
        else if(issue.equals("waiting_helper")) detail=Language.tr("正在启动定位助手");
        else if(issue.equals("source_unavailable")) detail=Language.tr("暂无可用位置，请检查手机定位");
        else if(issue.equals("worker_error")) detail=Language.tr("位置发送失败，请在 Termux 中查看详情");
        else if(issue.equals("bridge_error")) detail=Language.tr("连接失败，请在 Termux 中查看详情");
        else if(issue.equals("worker_stale")) detail=Language.tr("Termux 暂无响应，连接状态待确认");
        else if(phase.equals("connected")){
            if(!worker.equals("running") || report.isNull("last_sequence") || "unknown".equals(str(report,"source","unknown")))
                detail=Language.tr("已连接，等待定位数据");
            else {
                String src=str(report,"source","unknown");
                String label=src.equals("gps")?DashboardText.get("卫星定位"):src.equals("fused")?DashboardText.get("系统融合"):src.equals("network")?DashboardText.get("网络定位"):src.equals("inertial")?DashboardText.get("惯性推算"):src.equals("ble_lns")?DashboardText.get("蓝牙定位"):src.equals("test")?DashboardText.get("测试轨迹"):DashboardText.get("未知来源");
                detail=Language.tr("最近发送 · ")+label;
                if(!report.isNull("accuracy_m")) detail+=" · "+(src.equals("inertial")?Language.tr("不确定度 "):Language.tr("精度 "))+DisplayUnits.distance(report.optDouble("accuracy_m"),false);
            }
        }else if(phase.equals("error")) detail=Language.tr("连接失败，请在 Termux 中查看详情");
        else if(phase.equals("stopped")||phase.equals("not_started")) detail="";
        else if(phase.equals("stopping")) detail=Language.tr("正在断开连接并清除模拟位置");
        else detail=Language.tr("正在等待 Termux 更新连接状态");
        showMessage(bridgeDetails,detail);
    }
    // The worker also sets clear_pending during *normal* active delivery.
    // It only means an unconfirmed cleanup once stopped, stopping, stale, or in error.
    static boolean cleanupWarning(JSONObject report) {
        if(report==null) return false;
        if("clear_unconfirmed".equals(report.optString("issue"))) return true;
        String phase=report.optString("phase");
        return report.optBoolean("clear_pending") && (!report.optBoolean("fresh")
                || "stopping".equals(phase) || "stopped".equals(phase) || "error".equals(phase));
    }
    static JSONObject obj(JSONObject o,String key){return o==null?null:o.optJSONObject(key);}
    static String str(JSONObject o,String key,String fallback){return o==null?fallback:o.optString(key,fallback);}
}
