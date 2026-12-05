package org.locationbridge.source;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

/** Runs the exact Termux wrapper with a local fixture and isolated home directory. */
public final class SetupReceiptTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static int launch(Path temp, String archive, String action, int exit, String nonce) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("bash", "-c", SetupCommand.EXTRACT, "setup-test",
                archive, action, Integer.toString(exit), nonce);
        builder.environment().put("HOME", temp.toString());
        return builder.start().waitFor();
    }
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pair-receipt-test-");
        try {
            Files.writeString(temp.resolve("setup-environment.sh"), "exit \"$2\"\n");
            Process tar = new ProcessBuilder("tar", "-czf", "archive.tgz", "setup-environment.sh")
                    .directory(temp.toFile()).start();
            check(tar.waitFor() == 0, "create fixture");
            String archive = Base64.getEncoder().encodeToString(Files.readAllBytes(temp.resolve("archive.tgz")));
            Path receipts = temp.resolve("location-bridge/service/pair-results");
            for (String action : new String[]{"wifi_pair", "wifi_repair"}) {
                for (int exit : new int[]{27, 0, 20, 30}) {
                    String nonce = UUID.randomUUID().toString();
                    check(launch(temp, archive, action, exit, nonce) == exit, "original exit code");
                    check(SetupCommand.pairReceiptExitCode(Files.readString(receipts.resolve(nonce))) == exit,
                            action + " exit receipt survives cleanup");
                }
            }
            String install = UUID.randomUUID().toString();
            check(launch(temp, archive, "install", 0, install) == 0 && !Files.exists(receipts.resolve(install)),
                    "install uses original callback");
            check(launch(temp, archive, "usb_pair", 0, "../outside") == 26, "reject malformed request ID");
            for (String invalid : new String[]{null, "", "-1", "256", "0\n27", "ok", "0 anything"})
                check(SetupCommand.pairReceiptExitCode(invalid) < 0, "ignore invalid receipt");
        } finally {
            try (Stream<Path> paths = Files.walk(temp)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(p);
            }
        }
        System.out.println("Pairing exit receipt tests passed");
    }
}
