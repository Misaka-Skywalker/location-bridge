import asyncio
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "android/repo"))
import bridge_service as service
import bridge_external


class ControlRevocationTests(unittest.IsolatedAsyncioTestCase):
    async def collect(self, frames):
        writes = []

        class Client:
            count = 0

            def request_snapshot(self, key):
                i = min(self.count, len(frames) - 1)
                self.count += 1
                return dict(
                    frames[i],
                    session_id="fixture",
                    running=True,
                    providers={},
                    elapsed_realtime_nanos=10000,
                )

            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                sample = raw.get("sample")
                if not sample:
                    return None, None
                return (
                    dict(
                        run_id=run_id,
                        sequence=sequence,
                        source=sample["source"],
                        latitude=0,
                        longitude=0,
                        accuracy_m=1,
                        received_monotonic=now,
                        age_at_receive_ms=0,
                    ),
                    ("fixture", sample["n"]),
                )

        client = Client()

        class Ticks:
            def is_set(self):
                return client.count >= len(frames)

            async def wait(self):
                raise asyncio.TimeoutError

        def write(path, value):
            if path.name == "fix.json":
                writes.append(dict(value))

        def external(raw, run_id, sequence, **kwargs):
            if not raw["selection"]["eligible"]:
                return None, None
            return (
                dict(
                    run_id=run_id,
                    sequence=sequence,
                    source="ble_lns",
                    elapsed_realtime_nanos=raw["sample"]["n"] * 100,
                    latitude=0,
                    longitude=0,
                    accuracy_m=None,
                    received_monotonic=service.elapsed_time(),
                    age_at_receive_ms=0,
                ),
                ("ble", raw["sample"]["n"]),
            )

        with (
            patch.object(service, "atomic_json", write),
            patch.object(bridge_external, "parse_external_bridge_fix", external),
        ):
            await service.collect_fusion(
                Path("/fixture"), "run", Ticks(), "unused", client
            )
        return writes

    @staticmethod
    def frame(source, n, rejected=None, align=None):
        result = {
            "sample": {"source": source, "n": n, "elapsed_realtime_nanos": n * 100}
        }
        if rejected is not None:
            result["source_preferences"] = {"rejected": {rejected: True}}
        if align is not None:
            result["inertial"] = {
                "last_reference_alignment_elapsed_realtime_nanos": align,
                "last_anchor_kind": "standard",
                "reference_aligned": False,
            }
        return result

    async def test_rejection_with_immediate_replacement(self):
        writes = await self.collect(
            [self.frame("gps", 1), self.frame("network", 2, "gps")]
        )
        self.assertTrue(any(x.get("unavailable") for x in writes))
        self.assertEqual(
            (
                writes[-1]["source"],
                writes[-1]["sequence"],
                writes[-1].get("revoked_through"),
            ),
            ("network", 2, 1),
        )

    async def test_rejection_and_reselection_between_polls(self):
        second = self.frame("gps", 2)
        second["source_preferences"] = {
            "rejected": {"gps": False},
            "last_rejected_elapsed_realtime_nanos": {"gps": 150},
        }
        writes = await self.collect([self.frame("gps", 1), second])
        self.assertTrue(any(x.get("unavailable") for x in writes))
        self.assertEqual(
            (writes[-1]["sequence"], writes[-1].get("revoked_through")), (2, 1)
        )

    async def test_worker_still_sending_older_source(self):
        writes = await self.collect(
            [
                self.frame("gps", 1),
                self.frame("network", 2),
                self.frame("inertial", 3, "gps"),
            ]
        )
        current = [x for x in writes if x.get("sequence") == 2]
        self.assertEqual(len(current), 2)
        self.assertEqual(current[1]["revoked_through"], 1)
        self.assertEqual(
            current[0]["received_monotonic"], current[1]["received_monotonic"]
        )
        self.assertEqual(writes[-1].get("revoked_through"), 1)
        self.assertFalse(any(x.get("unavailable") for x in writes))

    async def test_realignment_marker_survives_immediate_gps_recovery(self):
        writes = await self.collect(
            [
                self.frame("gps", 1),
                self.frame("gps", 2, align=250),
                self.frame("gps", 3, align=250),
            ]
        )
        self.assertEqual(sum(x.get("unavailable") is True for x in writes), 1)
        self.assertEqual(
            [
                (x["sequence"], x.get("revoked_through"))
                for x in writes
                if "sequence" in x
            ],
            [(1, None), (2, 1), (3, 1)],
        )

    async def test_normal_switch_and_gps_recalibration_do_not_revoke(self):
        writes = await self.collect(
            [self.frame("gps", 1), self.frame("inertial", 2), self.frame("gps", 3)]
        )
        self.assertEqual([x["sequence"] for x in writes], [1, 2, 3])
        self.assertTrue(all("revoked_through" not in x for x in writes))

    async def test_ble_exclusion_with_phone_replacement(self):
        external = {
            "selection": {"eligible": True, "manual_excluded": False},
            "sample": {"n": 1},
        }
        excluded = {
            "selection": {"eligible": False, "manual_excluded": True},
            "sample": {"n": 1},
        }
        writes = await self.collect(
            [
                {"sample": None, "external": external},
                dict(self.frame("gps", 2), external=excluded),
            ]
        )
        self.assertEqual(
            (writes[-1]["source"], writes[-1].get("revoked_through")), ("gps", 1)
        )

    async def test_ble_exclusion_and_reselection_between_polls(self):
        external = {
            "selection": {"eligible": True, "manual_excluded": False},
            "sample": {"n": 1},
        }
        restored = {
            "selection": {
                "eligible": True,
                "manual_excluded": False,
                "last_manual_exclusion_elapsed_nanos": 150,
            },
            "sample": {"n": 2},
        }
        writes = await self.collect(
            [
                {"sample": None, "external": external},
                dict(self.frame("gps", 2), external=restored),
            ]
        )
        self.assertEqual(
            (writes[-1]["source"], writes[-1].get("revoked_through")), ("gps", 1)
        )


if __name__ == "__main__":
    unittest.main()
