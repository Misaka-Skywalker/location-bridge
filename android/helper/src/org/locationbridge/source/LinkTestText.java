package org.locationbridge.source;

/** Labels for the link test and its reported outcome. */
final class LinkTestText {
    private static final String[][] LABELS = {
        {"链路测试通过", "部分设备通过链路测试", "链路测试失败", "链路测试已取消"},
        {"Link test passed", "Link test partially passed", "Link test failed", "Link test cancelled"},
        {"リンクテスト成功", "一部端末でテスト成功", "リンクテスト失敗", "リンクテスト中止"},
        {"링크 테스트 통과", "일부 기기 테스트 통과", "링크 테스트 실패", "링크 테스트 취소됨"},
        {"Проверка связи пройдена", "Проверка пройдена частично", "Проверка связи не пройдена", "Проверка связи отменена"},
        {"Prueba de enlace superada", "Prueba superada en parte", "Prueba de enlace fallida", "Prueba de enlace cancelada"}
    };
    private static final String[][] PROMPTS = {
        {"选择接收测试轨迹的设备。多选时使用 Wi-Fi。", "Select the receivers for this test. Multiple receivers use Wi-Fi.", "テスト航跡を受信する端末を選択してください。複数選択時は Wi-Fi を使用します。", "테스트 경로를 받을 기기를 선택하세요. 여러 기기는 Wi-Fi로 연결됩니다.", "Выберите устройства для проверки. Для нескольких устройств используется Wi-Fi.", "Selecciona los receptores de la prueba. Para varios se usa Wi-Fi."},
        {"开始测试会先断开当前所有桥接连接。测试结束后，可在首页重新连接。", "Starting the test disconnects all current bridge connections. Reconnect from the home screen after the test.", "テスト開始時に現在の接続をすべて解除します。終了後、ホーム画面から再接続できます。", "테스트를 시작하면 현재 브리지 연결이 모두 해제됩니다. 종료 후 홈 화면에서 다시 연결하세요.", "Перед проверкой все текущие подключения будут отключены. После неё можно подключиться с главного экрана.", "Al iniciar la prueba se cerrarán todas las conexiones actuales. Después puedes volver a conectar desde el inicio."},
        {"断开并测试", "Disconnect and test", "切断してテスト", "연결 해제 후 테스트", "Отключить и проверить", "Desconectar y probar"},
        {"当前连接使用的桥接组件无法直接切换到测试。请先断开连接，再打开链路测试。", "These bridge components cannot switch an active connection to a test. Disconnect, then open Link test again.", "現在の接続をテストに切り替えられません。切断してからリンクテストを開いてください。", "현재 연결을 테스트로 전환할 수 없습니다. 연결을 해제한 뒤 링크 테스트를 다시 여세요.", "Текущие компоненты не поддерживают переключение. Отключите мост и снова откройте проверку связи.", "Estos componentes no pueden pasar de una conexión activa a una prueba. Desconecta y vuelve a abrir la prueba."},
        {"链路测试未启动。请重新查看设备连接与清除状态，再试一次。", "Link test did not start. Check the current connections and cleanup status, then retry.", "リンクテストを開始できませんでした。接続と解除処理の状態を確認し、再試行してください。", "링크 테스트가 시작되지 않았습니다. 연결과 위치 해제 상태를 확인하고 다시 시도하세요.", "Проверка связи не запущена. Проверьте подключения и статус сброса позиции, затем повторите.", "La prueba no se inició. Comprueba las conexiones y el estado del borrado y vuelve a intentarlo."}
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
