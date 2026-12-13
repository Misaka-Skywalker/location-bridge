package org.locationbridge.source;

public final class BridgeServiceLeaseTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        BridgeServiceLease lease = new BridgeServiceLease();
        lease.start(9_000);
        check(lease.poll(8_900), "startup must answer the readiness probe");
        check(lease.expired(9_000), "readiness probe must not extend an unactivated launch");
        check(!lease.activate(9_000), "late activation must not revive an expired launch");

        lease.clear();
        lease.start(18_000);
        lease.start(19_000);
        check(!lease.expired(18_000), "older startup timer must not stop the replacement launch");
        check(lease.activate(18_500), "replacement launch must activate");
        check(lease.poll(33_000), "valid poll before expiry must renew");
        check(!lease.expired(33_500), "earlier lease timer must honor renewal");
        check(lease.activate(47_999), "repeated activation can still report readiness");
        check(lease.expired(48_000), "activation is not a heartbeat");
        check(!lease.poll(48_000), "late poll must not resurrect a forgotten supervisor");

        lease.clear();
        lease.start(57_000);
        check(lease.activate(56_000), "fresh launch must work after expiry");
        lease.start(0);
        lease.start(65_000);
        check(!lease.expired(100_000), "manual ownership must survive a bridge launch and silence");
        check(lease.poll(100_000), "manual ownership keeps the socket available");
        lease.clear();
        check(!lease.poll(100_001), "detached endpoint must reject polls");
        System.out.println("Bridge service lease tests passed");
    }
}
