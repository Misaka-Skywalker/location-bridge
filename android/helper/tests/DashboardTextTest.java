package org.locationbridge.source;

/** Validate the dashboard catalog without loading Android's language preferences. */
public final class DashboardTextTest {
    private static final String[] KEYS = {
        "平滑地速", "平滑真航迹角", "已隔离手机移动", "NMEA 速度辅助",
        "专业模式", "普通模式", "界面模式", "手机定位", "定位已停止", "等待定位", "定位可用", "正在惯性推算",
        "需要位置权限", "授予位置权限", "尚未配对", "状态读取失败", "开始配置", "先完成配对，才能连接设备。", "定位来源", "水平精度", "纬度",
        "经度", "惯导位置不确定度", "原始水平精度", "卫星定位", "系统融合", "网络定位", "惯性推算", "蓝牙定位",
        "测试轨迹", "未知来源", "设备连接", "连接设备", "断开连接", "启动定位", "停止定位", "蓝牙接收器",
        "启用惯性推算", "停用惯性推算", "正在记录", "设置", "上一页", "下一页", "上一行", "下一行", "调亮屏幕", "调暗屏幕",
        "返回上次查看的页面", "参考位置对准", "等待 GNSS 或参考对准", "参考对准 · 初速假定为零", "参考对准 · 暂按静止", "距参考对准", "参考位置",
        "固定安装增强", "固定手机时增强加减速与转弯响应。手持时请关闭，以免把手机转动当成转弯。",
        "请先启动定位并启用惯性推算", "请检查坐标和传感器状态", AlignmentInput.INSTRUCTIONS, "手动输入",
        "数据详情", "返回总览", "桥接状态", "连接方式", "已连接设备", "报告龄期", "最近发送序号", "当前页面",
        "已暂停", "定位与连接", "查看详情", "无可用数据",
        "位置", "高度速度", "惯性", "系统", "接收机", "距上次更新", "WGS84 椭球高", "GNSS 地速", "惯导地速",
        "真航迹角", "高度来源", "垂直精度", "地速精度", "磁航迹角", "磁差（估算）", "真航迹角精度", "上次校准位置差",
        "距上次 GNSS 校准", "东西差（+东）", "南北差（+北）", "位置辅助来源", "距上次位置辅助", "偏差记录龄期", "位置权限",
        "丢弃定位次数", "切换来源次数", "姿态路径", "加速度路径", "环境气压", "定位请求间隔", "参与解算卫星", "可见卫星",
        "已观测星座", "已观测信号类型", "平均载噪比", "原始观测条数", "连续跟踪请求", "硬件确认", "推算时长", "最近发送来源",
        "测点龄期", "已拒选", "航迹冲突", "恢复自动", "至少保留一个来源", "优先", "拒选"
    };

    public static void main(String[] args) {
        String[] languages = {"zh", "en", "ja", "ko", "ru", "es"};
        String[] standard = {"普通模式", "Standard", "標準", "일반", "Обычный", "Estándar"};
        for (int i = 0; i < languages.length; i++) {
            String code = languages[i];
            expect("普通模式", code, standard[i]);
            expect("专业模式", code, i == 0 ? "Pro 模式" : "Pro");
            expect("授予位置权限", code, SetupText.get(code, SetupText.Key.ALLOW_LOCATION));
            expect("语言", code, LanguageCatalog.translate("语言", code));
            expect("unmapped", code, "unmapped");
            for (String key : KEYS) {
                String value = DashboardCatalog.translate(key, code);
                if (value == null || value.trim().isEmpty()) throw new AssertionError(code + " missing " + key);
                if (i == 0 && !key.equals("专业模式")) expect(key, code, key);
                // Japanese and Chinese share exact characters for a few technical terms.
                boolean sharedJa = code.equals("ja") && (key.equals("水平精度") || key.equals("垂直精度") || key.equals("位置") || key.equals("南北差（+北）"));
                if (i != 0 && value.equals(key) && !sharedJa) {
                    throw new AssertionError(code + " untranslated " + key);
                }
            }
        }
        expect("纬度", "en", "Latitude");
        expect("经度", "en", "Longitude");
        expect("水平精度", "en", "Horizontal accuracy");
        expect("真航迹角", "en", "True ground track");
        expect("设置", "en", "Settings");
        expect("普通模式", "it", "Standard");
        expect("授予位置权限", "it", "Allow location");
        if (!"LAT".equals(LanguageCatalog.translate("纬度", "en"))) throw new AssertionError("Pro label changed");
        System.out.println("DashboardTextTest passed");
    }

    private static void expect(String key, String code, String expected) {
        String actual = DashboardCatalog.translate(key, code);
        if (!expected.equals(actual)) throw new AssertionError(code + " " + key + " -> " + actual);
    }
}
