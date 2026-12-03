package org.locationbridge.source;

/** Result of the last completed synthetic track, as reported by the bridge. */
final class LinkTestText {
    private static final String[][] LABELS = {
        {"链路测试通过", "部分设备通过链路测试", "链路测试失败", "链路测试已取消"},
        {"Link test passed", "Link test partially passed", "Link test failed", "Link test cancelled"},
        {"リンクテスト成功", "一部端末でテスト成功", "リンクテスト失敗", "リンクテスト中止"},
        {"링크 테스트 통과", "일부 기기 테스트 통과", "링크 테스트 실패", "링크 테스트 취소됨"},
        {"Проверка связи пройдена", "Проверка пройдена частично", "Проверка связи не пройдена", "Проверка связи отменена"},
        {"Prueba de enlace superada", "Prueba superada en parte", "Prueba de enlace fallida", "Prueba de enlace cancelada"}
    };
    static String result(String language, String state, int confirmed, int total) {
        int col;
        switch (state) {
            case "passed": col=0; break;
            case "partial": col=1; break;
            case "failed": col=2; break;
            case "cancelled": col=3; break;
            default: return "";
        }
        int row=java.util.Arrays.asList("zh","en","ja","ko","ru","es").indexOf(language);
        return LABELS[row<0?1:row][col]+" · "+confirmed+"/"+total;
    }
}
