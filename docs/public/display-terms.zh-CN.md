# 界面术语

[English](display-terms.md) · [首页](../../README.zh-CN.md)

## 普通模式和 Pro 模式

默认打开**普通模式**。点右上角的 **Pro 模式**进入仪表。按 **STD** 回到普通模式，也可以在**设置 → 界面模式**中切换。系统会保存选择。两种模式共用定位、惯导、日志与连接状态。桌面图标分别为定位图钉和 1.0 的导航显示图标。

Pro 的 **POS** 看当前位置，**GNSS** 看高度和速度，**INS** 看推算与校正，**SYS** 看定位服务和传感器，**RX** 看卫星观测，**LINK** 看桥接报告，**DATA** 看原始测量。**MCDU MENU** 打开目录。**RETURN** 返回上次查看的页面，没有历史记录时回到 **POS**。左右箭头按固定页序翻页，上下箭头选行。点读数或对应的横线键可查看详情，带尖括号的提示会直接执行所标操作。长按侧键可查看本地化说明。

暂记栏最多容纳 24 个字符。用键盘输入，或点读数后选择 **↓ SCRATCHPAD**。Pro 暂记栏出现琥珀色提示或白色 **LINK** 信息时，按 **CLR** 收起提示，原有输入会重新显示。编辑文字时短按删除末尾字符，长按清空。 同一提示在刷新或翻页时保持隐藏，状态恢复后再次发生会重新提示。连接详情和指示灯仍显示当前状态。**BRT / DIM** 调整仪表亮度。

## 读数

| 标签 | 本应用中的含义 |
| --- | --- |
| POS / LAT / LONG | 位置／纬度／经度。 |
| GS | 对地速度。Pro 以节为主，点开可同时查看 km/h 和 kts。 |
| TRK TRUE / TRK MAG | 相对真北／磁北的运动方向，不是飞机或手机的机头朝向。 |
| MAG VAR (EST) | 内置 WMM2025 估计的磁差，必要时回退到 Android 模型。真航迹转磁航迹的计算以东偏为正。 |
| WGS84 ELLIP ALT | 相对 WGS84 椭球面的高度，同时显示米和英尺。 |
| H ACC / V ACC / GS ACC | 来源报告的水平、垂直和地速精度，不改称为保护级。 |
| INS | 通过 GNSS 或用户确认的参考位置初始化的水平惯性推算。 |
| FILT GS / FILT TRK | 推出或慢速滑行时，POS 页显示经平滑的地速和真航迹角。GNSS 页可查看接收机原始读数。 |
| INS EPU | Estimated Position Uncertainty，当前惯导位置的不确定度估计。结合初始位置、速度、运动和传感器质量计算。 |
| LAST POS Δ | 上次校准前，惯导位置减去同一时刻 GNSS 位置的差；其中也包含 GNSS 本身的不确定性。 |
| ΔE (+E) / ΔN (+N) | 该位置差的东西／南北分量，正值分别表示偏东／偏北。 |
| ALIGN ON REF | 确认参考位置，将初始地速设为零。静止时使用。 |
| GNSS AGE / REF AGE | 距 GNSS 校准或手动参考对准的时间。点 LAST POS Δ 可查看偏差记录龄期。 |
| ALIGN WAIT / ALIGNED / IN USE | 等待 GNSS 或手动对准／已初始化推算／惯导已被选作输出。ALIGNED 不表示当前一定使用惯导输出。 |
| ON / OFF | 功能已启用／停用，不表示硬件适航或完好性。 |
| UNKNOWN / UNAVAIL / NO DATA | 状态未知／资源不可用／缺少测量。读数暂缺时，在字段原位显示 `---`。 |
| ATT / ACCEL | 姿态／加速度，ACCEL 与表示精度的 ACC 分开。 |
| SV USED / SV VISIBLE | 参与 GNSS 解算／已观测卫星数，跨信号去重。 |
| FULL TRK REQ / HW CONFIRMED | GNSS 连续跟踪请求／硬件是否报告实际连续跟踪；请求被接受不等于实际运行已确认。 |
| RX / TX | 接收／发送；LAST TX 指桥接进程报告的上次已应用来源，不只是手机当前选源。 |
| BLE / RSSI / MTU | 低功耗蓝牙／接收信号强度指示／最大传输单元，保留协议原意。 |
| DESELECT / RESELECT | 拒选／恢复蓝牙定位的使用资格，同时保持蓝牙连接。 |
| REPORT AGE / FIX AGE | 报告生成至今的时长／上次已发送测点自采样至今的时长。报告过期后仅保留报告龄期。 |
| LSK | 行选键，即操作文字旁的侧键。 |

**POS START / POS STOP** 启动或停止安卓本机定位。**INS ON / INS OFF** 开启或关闭惯导。**CONNECT / DISCONNECT** 连接或断开 iPad 或 iPhone，可在状态栏确认是否已连通。**SET** 打开设置，**SETUP** 打开配置向导。

GS、TRK、GNSS、INS 等用词参考 [FAA 航空缩写](https://www.faa.gov/air_traffic/publications/atpubs/cnt_html/chap2_section_2.html)，EPE／EPU／ANP 的术语参考 [FAA 导航资料](https://www.faa.gov/air_traffic/publications/atpubs/AIM/aim0102.html)。来源报告的位置、高度、速度与精度遵循 [Android Location](https://developer.android.com/reference/android/location/Location) 定义。改名不会改变计算方法或置信水平。
