package org.locationbridge.source;

/** Labels for the link test and its reported outcome. */
final class LinkTestText {
    private static final String[][] LABELS = {
        {"链路测试通过", "部分设备通过链路测试", "链路测试失败", "链路测试已取消"},
        {"Link test passed", "Link test partially passed", "Link test failed", "Link test cancelled"},
        {"リンクテスト成功", "一部デバイスでリンクテスト成功", "リンクテスト失敗", "リンクテスト中止"},
        {"링크 테스트 통과", "일부 기기 링크 테스트 통과", "링크 테스트 실패", "링크 테스트 취소됨"},
        {"Проверка связи пройдена", "Проверка связи пройдена частично", "Проверка связи не пройдена", "Проверка связи отменена"},
        {"Prueba de enlace superada", "Prueba de enlace superada parcialmente", "Prueba de enlace fallida", "Prueba de enlace cancelada"}
    };
    private static final String[][] PROMPTS = {
        {"请选择接收测试轨迹的设备（多选时将使用 Wi-Fi）。", "Select the receivers for this test. Multiple receivers use Wi-Fi.", "テスト航跡を受信するデバイスを選択してください。複数選択時は Wi-Fi を使用します。", "테스트 경로를 받을 기기를 선택하세요. 여러 기기는 Wi-Fi로 연결됩니다.", "Выберите устройства для проверки. Для нескольких устройств используется Wi-Fi.", "Selecciona los receptores de la prueba. Para varios se usa Wi-Fi."},
        {"开始测试前会断开当前所有桥接连接。测试结束后，可在首页重新连接。", "Starting the test disconnects all current bridge connections. Reconnect from the home screen after the test.", "テスト開始時に現在の接続をすべて解除します。終了後、ホーム画面から再接続できます。", "테스트를 시작하면 현재 브리지 연결이 모두 해제됩니다. 종료 후 홈 화면에서 다시 연결하세요.", "Перед проверкой все текущие подключения будут отключены. После неё можно подключиться с главного экрана.", "Al iniciar la prueba se cerrarán todas las conexiones actuales. Después puedes volver a conectar desde el inicio."},
        {"断开并测试", "Disconnect and test", "切断してテスト", "연결 해제 후 테스트", "Отключить и проверить", "Desconectar y probar"},
        {"当前连接使用的桥接组件不支持直接切换为测试。请先断开连接，再重新打开链路测试。", "The current bridge components cannot switch an active connection directly to a test. Disconnect first, then open Link test again.", "現在の接続ではテストへ直接切り替えられません。一度切断してから、再度リンクテストを開いてください。", "현재 연결에서는 테스트로 바로 전환할 수 없습니다. 연결을 해제한 뒤 링크 테스트를 다시 여세요.", "Текущие компоненты моста не поддерживают прямое переключение на проверку. Сначала отключите мост, затем снова откройте проверку связи.", "Los componentes actuales del puente no pueden pasar de una conexión activa a una prueba. Desconecta primero y vuelve a abrir Prueba de enlace."},
        {"链路测试未能启动。请检查当前连接与位置清除状态后重试。", "Link test did not start. Check the current connections and cleanup status, then retry.", "リンクテストを開始できませんでした。接続と消去状態を確認し、再試行してください。", "링크 테스트가 시작되지 않았습니다. 연결과 위치 해제 상태를 확인하고 다시 시도하세요.", "Проверка связи не запущена. Проверьте подключения и статус сброса позиции, затем повторите.", "La prueba no se inició. Comprueba las conexiones y el estado del borrado y vuelve a intentarlo."}
    };
    private static int row(String language) {
        int i=java.util.Arrays.asList("zh","en","ja","ko","ru","es").indexOf(language);
        return i<0 ? 1 : i;
    }
    static String select(String lang) { return PROMPTS[0][row(lang)]; }
    static String switchHint(String lang) { return PROMPTS[1][row(lang)]; }
    static String switchButton(String lang) { return PROMPTS[2][row(lang)]; }
    static String legacy(String lang) { return PROMPTS[3][row(lang)]; }
    static String notSwitched(String lang) { return PROMPTS[4][row(lang)]; }
    static String result(String language, String state, int confirmed, int total) {
        int col;
        switch (state) {
            case "passed": col=0; break;
            case "partial": col=1; break;
            case "failed": col=2; break;
            case "cancelled": col=3; break;
            default: return "";
        }
        return LABELS[row(language)][col]+" · "+confirmed+"/"+total;
    }
}
