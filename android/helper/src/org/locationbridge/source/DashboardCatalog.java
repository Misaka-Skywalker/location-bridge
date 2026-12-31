package org.locationbridge.source;

import java.util.HashMap;
import java.util.Map;

/** Plain-language dashboard labels. Columns follow LanguageCatalog.codeAt(). */
final class DashboardCatalog {
    private static final Map<String, String[]> TEXT = new HashMap<>();

    static {
        add("平滑地速","Filtered ground speed","平滑化対地速度","평활 대지속도","Сглаженная путевая скорость","Velocidad sobre el suelo filtrada");
        add("平滑真航迹角","Filtered true track","平滑化真航跡角","평활 진항적각","Сглаженный истинный путевой угол","Derrota verdadera filtrada");
        add("已隔离手机移动","Phone motion filtered","端末の動きを除外中","휴대폰 움직임 필터링 중","Движение телефона отфильтровано","Movimiento del teléfono filtrado");
        add("NMEA 速度辅助","NMEA velocity aid","NMEA 速度補正","NMEA 속도 보정","Скорость по NMEA","Velocidad asistida por NMEA");
        add("固定安装增强","Fixed-mount assistance","固定時の補正強化","고정 장착 보조","Усиление при фиксации","Asistencia con soporte fijo");
        add("固定手机时增强加减速与转弯响应。手持时请关闭，以免把手机转动当成转弯。",
                "Improves response to acceleration, braking and turns when mounted. Turn off for handheld use. Phone rotation may be mistaken for a turn.",
                "固定時に加減速と旋回への応答を強めます。端末の回転を旋回と誤認しないよう、手持ちではオフにしてください。",
                "고정 시 가감속과 회전에 더 빠르게 반응합니다. 휴대폰 회전을 이동 방향 변화로 오인할 수 있어 손에 들 때는 꺼 주세요.",
                "Улучшает реакцию на разгон, торможение и повороты. Отключите, если держите телефон в руке: его вращение может быть принято за поворот.",
                "Mejora la respuesta a aceleraciones, frenadas y giros. Desactiva esta opción si llevas el teléfono en la mano para no confundir su rotación con un giro.");
        TEXT.put("专业模式", new String[]{"Pro 模式", "Pro", "Pro", "Pro", "Pro", "Pro"});
        add("等待 GNSS 或参考对准", "Waiting for GNSS or ALIGN ON REF", "GNSS または基準位置での整列待ち", "GNSS 또는 기준 정렬 대기", "Ожидание GNSS или выставки REF", "Esperando GNSS o alineación REF");
        add("参考位置对准", "Align on reference", "基準位置で整列", "기준 위치 정렬", "Выставка по точке", "Alinear con referencia");
        add("参考对准 · 暂按静止", "REF · assuming rest", "REF · 静止と仮定", "REF · 정지 가정", "REF · допущение покоя", "REF · reposo supuesto");
        add("参考对准 · 初速假定为零", "REF · initial speed assumed zero", "REF · 初速ゼロと仮定", "REF · 초기 속도 0 가정", "REF · начальная скорость принята за ноль", "REF · velocidad inicial supuesta cero");
        add("距参考对准", "Time since REF alignment", "REF 整列からの時間", "REF 정렬 후 경과 시간", "Время с выставки REF", "Tiempo desde la alineación REF");
        add("参考位置", "Reference position", "基準位置", "기준 위치", "Опорная позиция", "Posición de referencia");
        add("请先启动定位并启用惯性推算", "Start location tracking and enable INS. Allow INS in Location source.", "測位と INS を開始し、測位元で INS を許可してください。", "위치와 INS를 켜고 위치 소스에서 INS를 허용하세요.", "Включите геолокацию и ИНС. Разрешите ИНС в источниках.", "Activa la ubicación y la INS. Permite INS entre las fuentes.");
        add("请检查坐标和传感器状态", "Check coordinates, reference age and sensor status.", "座標と基準時刻、センサーを確認してください。", "좌표, 기준 시간 및 센서 상태를 확인하세요.", "Проверьте координаты, давность точки и датчики.", "Comprueba las coordenadas, la antigüedad de la referencia y los sensores.");
        add("手动输入", "Manual entry", "手動入力", "직접 입력", "Ввод вручную", "Entrada manual");
        add(AlignmentInput.INSTRUCTIONS, "Keep still for 3 seconds. Confirm or enter signed decimal degrees. ALIGN sets initial ground speed to zero and replaces the current INS estimate. Drift can grow quickly.",
                "3 秒間静止し、十進法の座標を確認または入力します。対地速度ゼロで現在の INS を再設定します。誤差が急増する場合があります。",
                "3초간 정지한 뒤 십진수 좌표를 확인하거나 입력하세요. 초기 지상 속도를 0으로 가정해 INS를 재설정합니다. 오차가 빠르게 커질 수 있습니다.",
                "Не двигайтесь 3 с. Проверьте или введите координаты в десятичных градусах. ИНС начнёт заново с нулевой путевой скоростью. Ошибка может быстро расти.",
                "No te muevas durante 3 s. Confirma o introduce grados decimales con signo. La INS se reinicia con velocidad inicial cero. La deriva puede crecer rápidamente.");
        add("普通模式", "Standard", "標準", "일반", "Обычный", "Estándar");
        add("界面模式", "Display mode", "表示モード", "화면 모드", "Режим экрана", "Modo de pantalla");
        add("手机定位", "Phone location", "この端末の位置", "휴대전화 위치", "Геолокация телефона", "Ubicación del teléfono");
        add("定位已停止", "Location stopped", "測位停止中", "위치 측정 중지됨", "Геолокация остановлена", "Ubicación detenida");
        add("等待定位", "Finding location", "測位中", "위치 확인 중", "Определение положения", "Buscando ubicación");
        add("定位可用", "Location available", "位置情報を取得済み", "위치 확인됨", "Местоположение определено", "Ubicación disponible");
        add("正在惯性推算", "Estimating from motion", "動きから推定中", "움직임으로 추정 중", "Оценка по движению", "Estimando por movimiento");
        add("需要位置权限", "Location access needed", "位置権限が必要です", "위치 권한 필요", "Нужен доступ к геолокации", "Se necesita permiso de ubicación");
        reuseJaKo("尚未配对", "Not paired yet", "Нет сопряжения", "Sin vincular");
        add("状态读取失败", "Couldn’t read status", "状態を取得できません", "상태를 읽을 수 없음", "Не удалось получить статус", "No se pudo leer el estado");
        add("开始配置", "Start setup", "セットアップを開始", "설정 시작", "Начать настройку", "Iniciar configuración");
        add("先完成配对，才能连接设备。", "Complete pairing before connecting devices.", "デバイスに接続する前にペアリングを完了してください。", "기기를 연결하려면 먼저 페어링을 완료하세요.", "Завершите сопряжение перед подключением устройств.", "Completa la vinculación antes de conectar dispositivos.");

        add("定位来源", "Location source", "測位方法", "위치 출처", "Источник координат", "Origen de la ubicación");
        add("自动", "Auto", "自動", "자동", "Авто", "Auto");
        add("优先", "Prefer", "優先", "우선", "Предпочитать", "Preferir");
        add("拒选", "Reject", "拒否", "거부", "Отклонить", "Rechazar");
        add("恢复自动", "Reset to auto", "自動に戻す", "자동으로 복원", "Сбросить", "Restablecer");
        add("确定", "OK", "OK", "확인", "ОК", "Aceptar");
        add("取消", "Cancel", "キャンセル", "취소", "Отмена", "Cancelar");
        add("至少保留一个来源", "Keep at least one source available", "少なくとも一つの提供元を残してください", "소스를 하나 이상 유지하세요", "Оставьте хотя бы один источник", "Mantén al menos una fuente disponible");
        add("可优先使用一个来源，失效时自动切换。拒选 GNSS 后将停止卫星校准。使用 INS 需开启惯性推算，拒选 INS 仅停止输出。", "Preference applies only when the source is available. Rejecting GNSS stops GPS alignment. INS also requires its main switch to be on. Rejecting INS only prevents its publication.", "優先は提供元が利用可能な場合のみ適用されます。GNSS を拒否すると GNSS による校正は停止します。INS のメインスイッチもオンにする必要があります。INS の拒否は配信のみを停止します。", "우선 설정은 소스를 사용할 수 있을 때만 적용됩니다. GNSS를 거부하면 GNSS 보정이 중지됩니다. INS의 주 스위치도 켜야 합니다. INS 거부는 출력만 중지합니다.", "Приоритет действует только для доступного источника. При отключении GNSS прекращаются коррекции по GNSS. Основной переключатель INS должен быть включён. Отклонение INS запрещает только выдачу данных.", "La preferencia solo se aplica si la fuente está disponible. Rechazar GNSS desactiva la alineación por GNSS. El interruptor principal de INS también debe estar activado. Rechazar INS solo impide publicar su salida.");
        add("已拒选", "EXCLUDED", "除外済み", "제외됨", "ИСКЛЮЧЁН", "EXCLUIDA");
        add("航迹冲突", "CONFLICT", "航跡不一致", "항적 불일치", "РАСХОЖД.", "CONFLICTO");
        reuseJaKo("水平精度", "Horizontal accuracy", "Точность по горизонтали", "Precisión horizontal");
        reuseJaKo("纬度", "Latitude", "Широта", "Latitud");
        reuseJaKo("经度", "Longitude", "Долгота", "Longitud");
        add("惯导位置不确定度", "Estimated position uncertainty", "推定位置の不確かさ", "추정 위치 불확도", "Неопределённость расчётной позиции", "Incertidumbre de la posición estimada");
        add("原始水平精度", "Raw horizontal accuracy", "補正前の水平精度", "보정 전 수평 정확도", "Исходная точность по горизонтали", "Precisión horizontal original");
        add("卫星定位", "Satellites", "衛星測位", "위성 측위", "Спутники", "Satélites");
        add("系统融合", "Combined sources", "複数測位の併用", "여러 신호 조합", "Несколько источников", "Fuentes combinadas");
        reuseJaKo("网络定位", "Network", "Сеть", "Red");
        add("惯性推算", "Motion estimate", "動きによる推定", "움직임 추정", "Оценка по движению", "Estimación por movimiento");
        add("蓝牙定位", "Bluetooth", "Bluetooth", "블루투스", "Bluetooth", "Bluetooth");
        reuseJaKo("测试轨迹", "Test route", "Тестовый маршрут", "Ruta de prueba");
        add("未知来源", "Unknown source", "不明なソース", "출처 알 수 없음", "Неизвестный источник", "Origen desconocido");

        add("设备连接", "Device connection", "デバイス接続", "기기 연결", "Подключение устройств", "Conexión de dispositivos");
        reuseJaKo("连接设备", "Connect device", "Подключить", "Conectar dispositivo");
        reuseJaKo("断开连接", "Disconnect", "Отключить", "Desconectar");
        add("启动定位", "Start location", "測位を開始", "위치 측정 시작", "Запустить геолокацию", "Iniciar ubicación");
        add("停止定位", "Stop location", "測位を停止", "위치 측정 중지", "Остановить геолокацию", "Detener ubicación");
        add("蓝牙接收器", "Bluetooth receiver", "Bluetooth 受信機", "블루투스 수신기", "Bluetooth-приёмник", "Receptor Bluetooth");
        add("启用惯性推算", "Enable motion estimate", "動きによる推定をオン", "움직임 추정 켜기", "Включить оценку по движению", "Activar estimación por movimiento");
        add("停用惯性推算", "Disable motion estimate", "動きによる推定をオフ", "움직임 추정 끄기", "Отключить оценку по движению", "Desactivar estimación por movimiento");
        add("正在记录", "Recording", "記録中", "기록 중", "Идёт запись", "Grabando");
        reuseJaKo("设置", "Settings", "Настройки", "Ajustes");
        add("上一行", "Previous row", "前の行", "이전 행", "Предыдущая строка", "Fila anterior");
        add("下一行", "Next row", "次の行", "다음 행", "Следующая строка", "Fila siguiente");
        add("上一页", "Previous page", "前のページ", "이전 페이지", "Предыдущая страница", "Página anterior");
        add("返回上次查看的页面", "Return to the last page viewed", "直前に見たページに戻る", "직전에 본 페이지로 돌아가기", "Вернуться к последней просмотренной странице", "Volver a la última página visitada");
        add("下一页", "Next page", "次のページ", "다음 페이지", "Следующая страница", "Página siguiente");
        add("调亮屏幕", "Increase brightness", "画面を明るくする", "화면 밝게", "Увеличить яркость", "Subir brillo");
        add("调暗屏幕", "Decrease brightness", "画面を暗くする", "화면 어둡게", "Уменьшить яркость", "Bajar brillo");

        add("数据详情", "Details", "データの詳細", "세부 정보", "Подробные данные", "Detalles");
        add("返回总览", "Back to overview", "概要に戻る", "개요로 돌아가기", "К обзору", "Volver al resumen");
        add("桥接状态", "Bridge status", "ブリッジの状態", "브리지 상태", "Состояние моста", "Estado del puente");
        add("连接方式", "Connection type", "接続方法", "연결 방식", "Тип подключения", "Tipo de conexión");
        add("已连接设备", "Connected devices", "接続中のデバイス", "연결된 기기", "Подключённые устройства", "Dispositivos conectados");
        add("报告龄期", "Time since last report", "報告からの経過時間", "마지막 보고 경과 시간", "С последнего отчёта", "Tiempo desde el último informe");
        add("最近发送序号", "Last sequence number sent", "最後に送信した連番", "마지막 전송 번호", "Номер последней отправки", "Último número de secuencia enviado");
        add("当前页面", "Current page", "現在のページ", "현재 페이지", "Текущая страница", "Página actual");
        add("已暂停", "Paused", "一時停止中", "일시중지됨", "Приостановлено", "En pausa");
        add("定位与连接", "Location and connections", "位置情報と接続", "위치 및 연결", "Геолокация и подключения", "Ubicación y conexiones");
        add("查看详情", "View details", "詳細を見る", "자세히 보기", "Подробнее", "Ver detalles");
        add("无可用数据", "No data available", "データがありません", "데이터 없음", "Нет данных", "Sin datos");

        add("位置", "Position", "位置", "위치", "Позиция", "Posición");
        add("高度速度", "Altitude and speed", "高度と速度", "고도 및 속도", "Высота и скорость", "Altitud y velocidad");
        add("惯性", "Inertial estimate", "慣性推算", "관성 추정", "Инерциальная оценка", "Estimación inercial");
        add("系统", "System status", "システム状態", "시스템 상태", "Состояние системы", "Estado del sistema");
        add("接收机", "GNSS receiver", "GNSS 受信機", "GNSS 수신기", "Приёмник GNSS", "Receptor GNSS");
        add("距上次更新", "Time since last update", "最終更新からの経過時間", "마지막 업데이트 경과 시간", "С последнего обновления", "Tiempo desde la última actualización");
        add("WGS84 椭球高", "WGS84 ellipsoid altitude", "WGS84 楕円体高", "WGS84 타원체 고도", "Высота над эллипсоидом WGS84", "Altitud elipsoidal WGS84");
        add("GNSS 地速", "GNSS ground speed", "GNSS 対地速度", "GNSS 대지 속도", "Путевая скорость GNSS", "Velocidad respecto al suelo GNSS");
        add("惯导地速", "Estimated ground speed", "慣性推算の対地速度", "추정 대지 속도", "Расчётная путевая скорость", "Velocidad respecto al suelo estimada");
        add("真航迹角", "True ground track", "真対地針路角", "진대지 항적각", "Истинный путевой угол", "Derrota verdadera");
        add("高度来源", "Altitude source", "高度ソース", "고도 출처", "Источник высоты", "Origen de la altitud");
        add("垂直精度", "Vertical accuracy", "垂直精度", "수직 정확도", "Точность по вертикали", "Precisión vertical");
        add("地速精度", "Ground speed accuracy", "対地速度精度", "대지 속도 정확도", "Точность путевой скорости", "Precisión de velocidad respecto al suelo");
        add("磁航迹角", "Magnetic ground track", "磁対地針路角", "자대지 항적각", "Магнитный путевой угол", "Derrota magnética");
        add("磁差（估算）", "Estimated magnetic variation", "磁気偏差（推定）", "자기 편차 (추정)", "Магнитное склонение (оценка)", "Declinación magnética (estimada)");
        add("真航迹角精度", "True track accuracy", "真対地針路角精度", "진대지 항적각 정확도", "Точность истинного путевого угла", "Precisión de la derrota verdadera");
        add("上次校准位置差", "Position difference at last alignment", "前回校正時の位置差", "마지막 보정 시 위치 차이", "Расхождение при последней коррекции", "Diferencia de posición en la última calibración");
        add("距上次 GNSS 校准", "Time since last GNSS alignment", "前回 GNSS 校正からの経過時間", "마지막 GNSS 보정 경과 시간", "С последней коррекции GNSS", "Tiempo desde la última calibración GNSS");
        add("东西差（+东）", "East-west difference (+E)", "東西差（+東）", "동서 차이 (+동)", "Разница восток-запад (+В)", "Diferencia este-oeste (+E)");
        add("南北差（+北）", "North-south difference (+N)", "南北差（+北）", "남북 차이 (+북)", "Разница север-юг (+С)", "Diferencia norte-sur (+N)");
        add("位置辅助来源", "Position aid source", "位置補助ソース", "위치 보조 출처", "Источник помощи по позиции", "Origen de ayuda de posición");
        add("距上次位置辅助", "Time since last position aid", "前回位置補助からの経過時間", "마지막 위치 보조 경과 시간", "С последней помощи по позиции", "Tiempo desde la última ayuda de posición");
        add("偏差记录龄期", "Age of recorded difference", "位置差記録からの経過時間", "위치 차이 기록 경과 시간", "Возраст записи расхождения", "Antigüedad de la diferencia registrada");
        add("位置权限", "Location permission", "位置情報の権限", "위치 권한", "Доступ к геолокации", "Permiso de ubicación");
        add("丢弃定位次数", "Rejected position samples", "破棄した位置の数", "폐기한 위치 수", "Отброшенные координаты", "Posiciones descartadas");
        add("切换来源次数", "Location source changes", "測位ソースの切替回数", "위치 출처 전환 횟수", "Смены источника координат", "Cambios de origen de ubicación");
        add("姿态路径", "Attitude sensor path", "姿勢データ経路", "자세 데이터 경로", "Источник ориентации", "Origen de actitud");
        add("加速度路径", "Acceleration sensor path", "加速度データ経路", "가속도 데이터 경로", "Источник ускорения", "Origen de aceleración");
        add("环境气压", "Ambient pressure", "周囲気圧", "주변 기압", "Атмосферное давление", "Presión ambiental");
        add("定位请求间隔", "Location request interval", "位置要求間隔", "위치 요청 간격", "Интервал запросов геолокации", "Intervalo de solicitud de ubicación");
        add("参与解算卫星", "Satellites used in fix", "測位に使用した衛星", "측위 사용 위성", "Спутники в решении", "Satélites usados en la posición");
        add("可见卫星", "Visible satellites", "可視衛星", "가시 위성", "Видимые спутники", "Satélites visibles");
        add("已观测星座", "Observed constellations", "観測した衛星システム", "관측된 위성군", "Наблюдаемые созвездия", "Constelaciones observadas");
        add("已观测信号类型", "Observed signal types", "観測した信号の種類", "관측된 신호 종류", "Наблюдаемые типы сигналов", "Tipos de señal observados");
        add("平均载噪比", "Average C/N0", "平均 C/N0", "평균 C/N0", "Среднее C/N0", "C/N0 medio");
        add("原始观测条数", "Raw GNSS observations", "生観測数", "원시 관측 수", "Сырые измерения GNSS", "Observaciones GNSS brutas");
        add("连续跟踪请求", "Full tracking request", "連続追跡要求", "연속 추적 요청", "Запрос непрерывного слежения", "Solicitud de seguimiento continuo");
        add("硬件确认", "Hardware confirmed", "ハードウェア確認", "하드웨어 확인", "Подтверждено оборудованием", "Confirmado por hardware");
        add("推算时长", "Motion estimate duration", "推算経過時間", "추정 경과 시간", "Длительность оценки", "Duración de la estimación");
        add("最近发送来源", "Last sent source", "最後に送信した測位方法", "마지막 전송 위치 출처", "Последний отправленный источник", "Último origen enviado");
        add("测点龄期", "Age of sent fix", "送信測点の経過時間", "전송된 위치 경과 시간", "Возраст отправленной позиции", "Antigüedad de la posición enviada");
    }

    private static void add(String zh, String en, String ja, String ko, String ru, String es) {
        TEXT.put(zh, new String[]{zh, en, ja, ko, ru, es});
    }

    private static void reuseJaKo(String zh, String en, String ru, String es) {
        add(zh, en, LanguageCatalog.translate(zh, "ja"), LanguageCatalog.translate(zh, "ko"), ru, es);
    }

    static String translate(String chinese, String code) {
        int index = LanguageCatalog.index(code);
        if ("授予位置权限".equals(chinese)) {
            return SetupText.get(LanguageCatalog.codeAt(index), SetupText.Key.ALLOW_LOCATION);
        }
        String[] values = TEXT.get(chinese);
        return values == null ? LanguageCatalog.translate(chinese, LanguageCatalog.codeAt(index)) : values[index];
    }
}
