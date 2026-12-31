import importlib.util
import math
import json
import sys
import tempfile
from types import SimpleNamespace
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'android/repo'))

spec = importlib.util.spec_from_file_location('bridge_worker', Path(__file__).resolve().parents[1] / 'android/repo/bridge_worker.py')
worker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(worker)


class FixValidationTests(unittest.TestCase):
    def test_sample_expiry_diagnostics_are_aggregated_and_coordinate_free(self):
        from unittest.mock import patch
        with patch.object(worker.logging, 'info') as log:
            reporter = worker.DeliveryExpiryLog()
            for now in (0, 1, 29, 30): reporter.record(now)
            self.assertEqual(log.call_count, 2)
            self.assertEqual(log.call_args_list[0].args,
                             ('location_delivery_expired count=%d', 1))
            self.assertEqual(log.call_args_list[1].args,
                             ('location_delivery_expired count=%d', 3))
            reporter.record(31)
            reporter.flush()
            self.assertEqual(log.call_args_list[-1].args,
                             ('location_delivery_expired count=%d', 1))

    def test_worker_lease_ends_with_its_supervisor(self):
        import fcntl
        with tempfile.TemporaryDirectory() as directory:
            lease = Path(directory) / 'supervisor.lock'
            self.assertFalse(worker.supervisor_active(lease))
            with lease.open('w') as handle:
                fcntl.flock(handle, fcntl.LOCK_EX)
                self.assertTrue(worker.supervisor_active(lease))
            self.assertFalse(worker.supervisor_active(lease))

    def test_fusion_mode_accepts_fused_but_old_modes_do_not(self):
        data = {'run_id':'r','sequence':1,'source':'fused','latitude':30.,'longitude':104.,
                'accuracy_m':3.,'received_monotonic':100.,'age_at_receive_ms':0.}
        self.assertEqual(worker.validate_fix(data,'r','fusion',101.),(1,30.,104.))
        self.assertIsNone(worker.validate_fix(data,'r','hybrid',101.))
        self.assertIsNone(worker.validate_fix(data,'r','gps',101.))

    def setUp(self):
        self.fix = dict(run_id='run', sequence=4, source='gps', latitude=31.2, longitude=121.4, accuracy_m=5.0, received_monotonic=100.0, age_at_receive_ms=500.0)

    def check(self, value=None, now=105):
        return worker.validate_fix(self.fix if value is None else value, 'run', 'gps', now)

    def test_withdrawn_sequence_and_invalid_boundaries_are_not_sendable(self):
        self.assertIsNotNone(self.check(dict(self.fix, revoked_through=3)))
        for boundary in (4, 5, -1, False, 2.5, None):
            with self.subTest(boundary=boundary):
                self.assertIsNone(self.check(dict(self.fix, revoked_through=boundary)))
        self.assertIsNone(self.check(dict(self.fix, unavailable=True)))

    def test_inertial_independent_deadlines_and_metadata(self):
        fix=dict(self.fix,source='inertial',accuracy_m=20,accuracy_kind='model_estimate',
                 anchor_source='gps',anchor_elapsed_realtime_nanos=98_000_000_000,
                 elapsed_realtime_nanos=100_000_000_000,prediction_age_ms=2000,
                 received_monotonic=100.1,age_at_receive_ms=100)
        self.assertIsNotNone(worker.validate_fix(fix,'run','fusion',100.5))
        self.assertIsNone(worker.validate_fix(fix,'run','fusion',100.501))
        self.assertIsNone(worker.validate_fix(fix,'run','gps',100.2))
        for change in ({'anchor_source':'fused'},{'accuracy_kind':'measured'},{'accuracy_m':float('inf')},
                       {'prediction_age_ms':1999},{'elapsed_realtime_nanos':101_000_000_000}):
            with self.subTest(change=change):
                self.assertIsNone(worker.validate_fix(dict(fix,**change),'run','fusion',100.2))
        late=dict(fix,anchor_elapsed_realtime_nanos=92_000_000_000,prediction_age_ms=8000)
        self.assertIsNotNone(worker.validate_fix(late,'run','fusion',100.1))
        continuous=dict(fix,anchor_elapsed_realtime_nanos=1_000_000_000,
            elapsed_realtime_nanos=3601_000_000_000,prediction_age_ms=3600_000,
            accuracy_m=1e12,received_monotonic=3601.1)
        self.assertIsNotNone(worker.validate_fix(continuous,'run','fusion',3601.2))
        self.assertIsNone(worker.validate_fix(continuous,'run','fusion',3601.6))

    def test_manual_ins_priority_keeps_metadata_and_age_checks(self):
        fix = dict(self.fix, source='inertial', accuracy_kind='model_estimate', anchor_source='gps',
                   elapsed_realtime_nanos=100_000_000_000, received_monotonic=100.1,
                   age_at_receive_ms=100, manual_ins_priority=True)
        for age in (1, 1500):
            fix.update(anchor_elapsed_realtime_nanos=100_000_000_000-age*1_000_000, prediction_age_ms=age)
            self.assertIsNotNone(worker.validate_fix(fix, 'run', 'fusion', 100.2))
            for flag in (False, 1, 'true', None):
                self.assertIsNone(worker.validate_fix(dict(fix, manual_ins_priority=flag), 'run', 'fusion', 100.2))
        for change in ({'prediction_age_ms': 0, 'anchor_elapsed_realtime_nanos': 100_000_000_000},
                       {'prediction_age_ms': 1e-7, 'anchor_elapsed_realtime_nanos': 100_000_000_000},
                       {'prediction_age_ms': float('nan')}, {'anchor_source': 'fused'},
                       {'prediction_age_ms': 1000}):
            self.assertIsNone(worker.validate_fix(dict(fix, **change), 'run', 'fusion', 100.2))
        self.assertIsNone(worker.validate_fix(fix, 'run', 'fusion', 100.6))

    def test_reference_anchor_and_gps_metadata_are_distinct(self):
        fix = dict(self.fix, source='inertial', accuracy_kind='model_estimate',
                   anchor_source='reference', anchor_kind='align_on_ref', zero_speed_assumed=True,
                   elapsed_realtime_nanos=100_000_000_000, anchor_elapsed_realtime_nanos=99_999_000_000,
                   prediction_age_ms=1, manual_ins_priority=True,
                   received_monotonic=100.1, age_at_receive_ms=100)
        self.assertIsNotNone(worker.validate_fix(fix, 'run', 'fusion', 100.2))
        automatic = fix.copy()
        del automatic['manual_ins_priority']
        self.assertIsNotNone(worker.validate_fix(automatic, 'run', 'fusion', 100.2))
        for change in ({'prediction_age_ms': 2},
                       {'accuracy_kind': 'measurement'}, {'anchor_kind': 'gps'},
                       {'zero_speed_assumed': 1}, {'zero_speed_assumed': False},
                       {'anchor_source': 'gps'}, {'anchor_source': 'fused'}):
            with self.subTest(change=change):
                self.assertIsNone(worker.validate_fix(dict(fix, **change), 'run', 'fusion', 100.2))
        for key in ('anchor_kind', 'zero_speed_assumed'):
            missing = dict(fix)
            del missing[key]
            self.assertIsNone(worker.validate_fix(missing, 'run', 'fusion', 100.2))
        self.assertIsNone(worker.validate_fix(fix, 'run', 'fusion', 100.501))
        gps = dict(fix, anchor_source='gps')
        del gps['anchor_kind'], gps['zero_speed_assumed']
        self.assertIsNotNone(worker.validate_fix(gps, 'run', 'fusion', 100.2))
        for key, flag in (('anchor_kind', 'align_on_ref'), ('zero_speed_assumed', True),
                          ('anchor_kind', None), ('zero_speed_assumed', False)):
            with self.subTest(key=key, flag=flag):
                self.assertIsNone(worker.validate_fix(dict(gps, **{key: flag}), 'run', 'fusion', 100.2))

    def test_hybrid_source_restrictions(self):
        gps = dict(self.fix, source='gps')
        network = dict(self.fix, source='network')
        test = dict(self.fix, source='test')
        self.assertIsNotNone(worker.validate_fix(gps, 'run', 'hybrid', 105))
        self.assertIsNotNone(worker.validate_fix(network, 'run', 'hybrid', 105))
        self.assertIsNone(worker.validate_fix(test, 'run', 'hybrid', 105))
        self.assertIsNone(worker.validate_fix(network, 'run', 'gps', 105))
        self.assertIsNotNone(worker.validate_fix(test, 'run', 'test', 105))

    def test_valid_and_expiry_boundary(self):
        self.assertIsNotNone(self.check(now=109.5))
        self.assertIsNone(self.check(now=109.501))

    def test_wrong_run_source_and_future(self):
        for key, value in [('run_id', 'old'), ('source', 'test'), ('received_monotonic', 106.0)]:
            obj = dict(self.fix, **{key: value})
            self.assertIsNone(self.check(obj))

    def test_rejects_bad_values(self):
        for key, value in [('latitude',91), ('longitude',181), ('accuracy_m',-1), ('age_at_receive_ms',-1), ('sequence',True), ('sequence',-1), ('longitude',math.nan), ('received_monotonic', math.inf)]:
            self.assertIsNone(self.check(dict(self.fix, **{key:value})))

    def test_coordinate_and_age_bounds(self):
        self.assertIsNotNone(self.check(dict(self.fix, latitude=-90, longitude=180, age_at_receive_ms=10000), now=100))
        self.assertIsNone(self.check(dict(self.fix, age_at_receive_ms=10001), now=100))

    def test_status_persists_clear_pending(self):
        with tempfile.TemporaryDirectory() as d:
            status = worker.Status(Path(d), 'run')
            status.write(state='running', clear_pending=True)
            state = json.loads((Path(d) / 'worker.state.json').read_text())
            self.assertEqual(state['run_id'], 'run')
            self.assertTrue(state['clear_pending'])
            self.assertNotIn('latitude', state)

    def test_status_heartbeat_and_changes(self):
        from unittest.mock import patch
        # Mock the worker clock boundary on both BOOTTIME and monotonic platforms.
        with tempfile.TemporaryDirectory() as d, patch.object(worker, 'elapsed_time', side_effect=[0.0, 0.25, 0.5, 1.1, 1.2]), patch.object(worker, 'atomic_json') as write:
            status = worker.Status(Path(d), 'run')
            status.write(state='waiting')
            status.write(connected=False)
            self.assertEqual(write.call_count, 1)
            status.write()
            self.assertEqual(write.call_count, 2)
            status.write(clear_pending=False)
            self.assertEqual(write.call_count, 3)

    def test_ins_telemetry_is_coalesced_without_delaying_withdrawal(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as d, patch.object(worker, 'elapsed_time') as clock:
            clock.return_value=10.0
            status=worker.Status(Path(d),'run')
            status.write(connected=True,state='running',last_source='inertial',last_sequence=1)
            clock.return_value=10.1
            status.write(state='running',last_sequence=2,last_accuracy_m=12)
            self.assertEqual(worker.read_json(status.path)['last_sequence'],1)
            clock.return_value=10.21
            status.write(state='running')
            self.assertEqual(worker.read_json(status.path)['last_sequence'],2)
            clock.return_value=10.22
            status.write(last_sequence=3)
            status.write(state='stale')
            saved=worker.read_json(status.path)
            self.assertEqual((saved['state'],saved['last_sequence']),('stale',3))
            status.write(connected=False,state='error',last_error='ClearUnconfirmed')
            self.assertEqual(worker.read_json(status.path)['last_error'],'ClearUnconfirmed')

    def test_worker_durability_on_control_changes_only(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as d, patch.object(worker, 'elapsed_time') as clock, \
                patch.object(worker.os,'fsync',wraps=worker.os.fsync) as fsync:
            clock.return_value=1
            status=worker.Status(Path(d),'run')
            status.write(state='running',last_source='gps',last_sequence=1)
            fsync.reset_mock()
            for i in range(2,8):
                clock.return_value=i
                status.write(last_sequence=i,last_sample_monotonic=i-.1)
                self.assertEqual(worker.read_json(status.path)['last_sequence'],i)
            self.assertEqual(fsync.call_count,0)
            status.write(clear_pending=False,state='stopped')
            self.assertGreater(fsync.call_count,0)

    def test_read_fix_distinguishes_missing_and_malformed(self):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / 'fix.json'
            self.assertEqual(worker.read_fix(path), (False, None))
            path.write_text('{')
            self.assertEqual(worker.read_fix(path), (True, None))

    def test_rejects_missing_and_non_object(self):
        self.assertIsNone(self.check({}))
        self.assertIsNone(self.check([]))


if __name__ == '__main__': unittest.main()

class WorkerLifecycleTests(unittest.IsolatedAsyncioTestCase):
    async def test_stop_clear_and_reconnect(self):
        await self.exercise_worker()

    async def test_released_supervisor_lease_clears_under_the_target_lock(self):
        await self.exercise_worker(lose_lease=True)

    async def test_worker_exits_on_lease_loss_while_the_target_is_locked(self):
        await self.exercise_worker(lose_lease=True, target_busy=True)

    async def test_worker_honors_stop_while_the_target_is_locked(self):
        await self.exercise_worker(target_busy=True)

    async def test_worker_waits_for_previous_target_owner_to_leave(self):
        await self.exercise_worker(target_busy=True, handoff=True)

    async def test_failed_clear_leaves_the_previous_target_obligation_pending(self):
        await self.exercise_worker(clear_fails=True)

    async def test_disconnect_before_clear_leaves_the_target_pending(self):
        await self.exercise_worker(disconnect='before_clear')

    async def test_disconnect_during_clear_leaves_the_target_pending(self):
        await self.exercise_worker(disconnect='during_clear')

    async def test_disconnect_after_clear_leaves_the_target_pending(self):
        await self.exercise_worker(disconnect='after_clear')

    async def test_dtx_disconnect_after_clear_leaves_the_target_pending(self):
        await self.exercise_worker(disconnect='dtx_after_clear')

    async def exercise_worker(self, *, lose_lease=False, target_busy=False, handoff=False, clear_fails=False,
                              disconnect=None):
        import asyncio
        import fcntl
        import sys
        import time
        import types
        from unittest.mock import patch

        events = []
        modules = {}
        for name in ('pymobiledevice3', 'pymobiledevice3.lockdown', 'pymobiledevice3.remote',
                     'pymobiledevice3.remote.userspace_tunnel', 'pymobiledevice3.remote.tunnel_service',
                     'pymobiledevice3.services', 'pymobiledevice3.services.dvt',
                     'pymobiledevice3.services.dvt.instruments',
                     'pymobiledevice3.services.dvt.instruments.dvt_provider',
                     'pymobiledevice3.services.dvt.instruments.location_simulation', 'pymobiledevice3.usbmux'):
            modules[name] = types.ModuleType(name)
        userspace = modules['pymobiledevice3.remote.userspace_tunnel']
        modules['pymobiledevice3.remote'].userspace_tunnel = userspace
        userspace.USERSPACE_ACTIVE = True
        userspace._create_no_root_tunnel_provider = None
        attempts = 0

        class Service:
            remote_identifier = 'target'
            async def close(self): events.append('provider_close')

        async def wifi_services(**kwargs):
            self.assertEqual(kwargs['udid'], 'target')
            return [Service()]

        class Tunnel:
            def __init__(self, serial, autopair, remotepairing_fallback):
                self.serial = serial
            async def aopen(self):
                nonlocal attempts
                attempts += 1
                if attempts == 1 and disconnect is None and not clear_fails:
                    raise OSError('connection lost')
                await userspace._create_no_root_tunnel_provider(self.serial, False, False)
                return object()
            async def aclose(self): events.append('tunnel_close')

        class Dvt:
            def __init__(self, rsd): self.dtx = SimpleNamespace(_closed=False)
            async def __aenter__(self): events.append('dvt_open'); return self
            async def __aexit__(self, *args): events.append('dvt_close')

        class Location:
            def __init__(self, dvt): self.dvt = dvt
            async def __aenter__(self): return self
            async def __aexit__(self, *args): events.append('location_close')
            async def clear(self):
                with target_lock.open('a+') as competing_worker:
                    with self_test.assertRaises(BlockingIOError):
                        fcntl.flock(competing_worker, fcntl.LOCK_EX | fcntl.LOCK_NB)
                events.append('clear')
                if clear_fails:
                    (directory / 'stop.json').write_text(json.dumps({'run_id': 'run'}))
                    raise OSError('clear did not reach the device')
                if 'set' in events:
                    if disconnect == 'during_clear':
                        userspace.USERSPACE_ACTIVE = False
                        await asyncio.sleep(.01)
                    elif disconnect == 'after_clear':
                        asyncio.get_running_loop().call_later(.05, setattr, userspace, 'USERSPACE_ACTIVE', False)
                    elif disconnect == 'dtx_after_clear':
                        asyncio.get_running_loop().call_later(.05, setattr, self.dvt.dtx, '_closed', True)
            async def set(self, lat, lon):
                current = json.loads((directory / 'worker.state.json').read_text())
                self_test.assertTrue(current['clear_pending'])
                self_test.assertEqual(current.get('test_ack_count', 0), 0)
                events.append((current['state'], current['last_sequence'], current['last_source']))
                events.append('set')
                self_test.assertTrue(json.loads(pending_record.read_text())['clear_pending'])
                if lose_lease:
                    fcntl.flock(supervisor, fcntl.LOCK_UN)
                else:
                    (directory / 'stop.json').write_text(json.dumps({'run_id': 'run'}))
                if disconnect == 'before_clear':
                    userspace.USERSPACE_ACTIVE = False

        self_test = self
        userspace.UserspaceRsdTunnel = Tunnel
        tunnel_service = modules['pymobiledevice3.remote.tunnel_service']
        tunnel_service.CoreDeviceTunnelProxy = type('CoreDeviceTunnelProxy', (), {})
        tunnel_service.get_remote_pairing_tunnel_services = wifi_services
        modules['pymobiledevice3.services.dvt.instruments.dvt_provider'].DvtProvider = Dvt
        modules['pymobiledevice3.services.dvt.instruments.location_simulation'].LocationSimulation = Location
        modules['pymobiledevice3.lockdown'].create_using_usbmux = None
        modules['pymobiledevice3.usbmux'].select_device = None

        with tempfile.TemporaryDirectory() as d:
            directory = Path(d) / 'target'
            directory.mkdir()
            fix_file = Path(d) / 'fix.json'
            args = types.SimpleNamespace(session_dir=directory, fix_file=fix_file, run_id='run',
                                         identifier='target', transport='wifi', mode='test')
            fix_file.write_text(json.dumps(dict(run_id='run', sequence=1, source='test', route='nemo',
                latitude=1, longitude=2, accuracy_m=0, received_monotonic=time.monotonic(), age_at_receive_ms=0)))
            with patch.dict(sys.modules, modules), (Path(d) / 'supervisor.lock').open('a+') as supervisor:
                args.supervisor_lock = Path(supervisor.name)
                fcntl.flock(supervisor, fcntl.LOCK_EX)
                args.target_dir = Path(d) / 'targets'
                args.target_dir.mkdir()
                target_lock = args.target_dir / 'target.lock'
                pending_record = args.target_dir / 'target.json'
                if target_busy or clear_fails:
                    pending_record.write_text(json.dumps({'clear_pending': True}))
                if target_busy:
                    with target_lock.open('a+') as competing_worker:
                        fcntl.flock(competing_worker, fcntl.LOCK_EX)
                        task = asyncio.create_task(worker.run_worker(args))
                        await asyncio.sleep(.4)
                        self.assertEqual(attempts, 0)
                        if handoff:
                            fcntl.flock(competing_worker, fcntl.LOCK_UN)
                        elif lose_lease:
                            fcntl.flock(supervisor, fcntl.LOCK_UN)
                        else:
                            (directory / 'stop.json').write_text(json.dumps({'run_id': 'run'}))
                        await asyncio.wait_for(task, 8 if handoff else 1)
                else:
                    await asyncio.wait_for(worker.run_worker(args), 8)
            state = json.loads((directory / 'worker.state.json').read_text())
            if target_busy and not handoff:
                self.assertEqual(attempts, 0)
                self.assertTrue(state['clear_pending'])
                self.assertTrue(json.loads(pending_record.read_text())['clear_pending'])
                return
            if clear_fails:
                self.assertEqual(events.count('clear'), 1)
                self.assertNotIn('set', events)
                self.assertTrue(state['clear_pending'])
                self.assertTrue(json.loads(pending_record.read_text())['clear_pending'])
                return
            if disconnect:
                self.assertEqual(events.count('set'), 1)
                self.assertEqual(events.count('clear'), 1 if disconnect == 'before_clear' else 2)
                self.assertEqual((state['state'], state['last_error']), ('error', 'ClearUnconfirmed'))
                self.assertTrue(state['clear_pending'])
                self.assertTrue(json.loads(pending_record.read_text())['clear_pending'])
                return
            self.assertFalse(json.loads(pending_record.read_text())['clear_pending'])
            self.assertEqual(attempts, 2)
            self.assertEqual(events.count('set'), 1)
            self.assertEqual(events.count('clear'), 2)
            self.assertLess(events.index('clear'), events.index('set'))
            self.assertEqual(events[events.index('set') - 1], ('waiting', None, None))
            self.assertEqual(state['state'], 'stopped')
            self.assertFalse(state['clear_pending'])
            self.assertEqual(state['last_sequence'], 1)
            self.assertEqual(state['last_source'], 'test')
            self.assertEqual(state['last_accuracy_m'], 0)
            self.assertEqual(state['test_ack_count'], 1)
            self.assertEqual(state['last_sample_monotonic'], json.loads(fix_file.read_text())['received_monotonic'])

class InertialLifecycleTests(unittest.IsolatedAsyncioTestCase):
    async def test_collected_continuous_ins_expires_during_set(self):
        await self.exercise_expired_send(previous_gps=False)

    async def test_expired_ins_send_keeps_previous_gps_metadata(self):
        await self.exercise_expired_send(previous_gps=True)

    async def test_revocation_interrupts_a_slow_gps_send_and_clears(self):
        await self.exercise_expired_send(previous_gps=False, during_send='revoke')

    async def test_revocation_at_return_cannot_publish_running(self):
        await self.exercise_expired_send(previous_gps=False, during_send='at_return')

    async def test_new_fix_preserves_missed_revocation(self):
        await self.exercise_expired_send(previous_gps=False, during_send='replaced')

    async def test_ordinary_new_sample_does_not_cancel_active_send(self):
        await self.exercise_expired_send(previous_gps=False, during_send='continuous')

    async def test_expired_ins_send_recovers_on_same_connection_with_fresh_updates(self):
        with self.assertLogs(level='INFO') as captured:
            await self.exercise_expired_send(previous_gps=False, during_send='expired_then_new')
        self.assertTrue(any('location_delivery_expired count=' in line for line in captured.output))

    async def test_gps_to_ins_expiry_keeps_healthy_connection(self):
        await self.exercise_expired_send(previous_gps=True, during_send='expired_then_new')

    async def test_expired_send_clear_failure_reconnects(self):
        await self.exercise_expired_send(previous_gps=False, during_send='expired_clear_fail')

    async def test_newer_ins_is_used_after_pending_write(self):
        await self.exercise_expired_send(previous_gps=False, during_send='refresh_pending')

    async def test_replacement_withdrawal_still_clears_before_sending(self):
        await self.exercise_expired_send(previous_gps=False, during_send='revoked_pending')

    async def test_applied_source_withdrawal_clears_before_replacement(self):
        await self.exercise_expired_send(previous_gps=True, during_send='revoked_applied')

    async def test_transport_timeout_still_reconnects(self):
        with self.assertLogs(level='WARNING') as captured:
            await self.exercise_expired_send(previous_gps=False, during_send='transport_timeout')
        self.assertTrue(any('TimeoutError (transport_timeout)' in line for line in captured.output))

    async def exercise_expired_send(self, *, previous_gps, during_send=None):
        import asyncio
        import fcntl
        import sys
        import types
        from unittest.mock import patch

        import bridge_fusion
        import bridge_service
        names=('pymobiledevice3', 'pymobiledevice3.lockdown', 'pymobiledevice3.remote',
               'pymobiledevice3.remote.userspace_tunnel', 'pymobiledevice3.remote.tunnel_service',
               'pymobiledevice3.services', 'pymobiledevice3.services.dvt',
               'pymobiledevice3.services.dvt.instruments',
               'pymobiledevice3.services.dvt.instruments.dvt_provider',
               'pymobiledevice3.services.dvt.instruments.location_simulation', 'pymobiledevice3.usbmux')
        modules={name:types.ModuleType(name) for name in names}
        userspace=modules['pymobiledevice3.remote.userspace_tunnel']
        userspace.USERSPACE_ACTIVE = True
        modules['pymobiledevice3.remote'].userspace_tunnel=userspace
        userspace._create_no_root_tunnel_provider=None
        events=[]
        class Tunnel:
            def __init__(self,*args,**kwargs): pass
            async def aopen(self):
                if during_send in ('expired_then_new', 'expired_clear_fail', 'transport_timeout'): events.append('open')
                return object()
            async def aclose(self): pass
        class Dvt:
            def __init__(self,rsd): self.dtx=SimpleNamespace(_closed=False)
            async def __aenter__(self): return self
            async def __aexit__(self,*args): pass
        class Location:
            def __init__(self,dvt): pass
            async def __aenter__(self): return self
            async def __aexit__(self,*args): pass
            async def clear(self):
                events.append('clear')
                if during_send == 'expired_clear_fail' and events.count('clear') == 2:
                    state = json.loads((directory / 'worker.state.json').read_text())
                    events.append(('clear_pending', state['clear_pending']))
                    raise OSError('clear failed')
                if 'set' in events and during_send not in ('expired_then_new', 'expired_clear_fail', 'transport_timeout', 'refresh_pending', 'revoked_pending'):
                    state = json.loads((directory / 'worker.state.json').read_text())
                    events.append((state['last_sequence'], state['last_source']))
                    (directory/'stop.json').write_text(json.dumps({'run_id':'run'}))
            async def set(self,lat,lon):
                if previous_gps and lat == 3:
                    events.append('gps')
                    return
                if lat == 5:
                    events.append('next')
                    (directory/'stop.json').write_text(json.dumps({'run_id':'run'}))
                    return
                if during_send == 'transport_timeout' and 'set' in events:
                    events.append('retry_set')
                    (directory/'stop.json').write_text(json.dumps({'run_id':'run'}))
                    return
                events.append('set')
                try:
                    if during_send in ('refresh_pending', 'revoked_pending'):
                        return
                    if during_send == 'transport_timeout':
                        raise TimeoutError('underlying transport')
                    if during_send and during_send not in ('expired_then_new', 'expired_clear_fail', 'refresh_pending', 'revoked_pending'):
                        path = directory / 'fix.json'
                        original = worker.read_json(path)
                        if during_send != 'continuous':
                            worker.atomic_json(path, dict(run_id='run',unavailable=True,reason='no_fresh_sample'))
                        if during_send in ('continuous','replaced'):
                            replacement = dict(original, sequence=2, latitude=5)
                            if during_send == 'replaced':
                                replacement['revoked_through'] = 1
                            worker.atomic_json(path, replacement)
                        if during_send != 'revoke':
                            return
                    await asyncio.sleep(2)
                    events.append('slow_send_completed')
                finally: events.append('set_finished')
        userspace.UserspaceRsdTunnel=Tunnel
        tunnel=modules['pymobiledevice3.remote.tunnel_service']
        tunnel.CoreDeviceTunnelProxy=type('CoreDeviceTunnelProxy',(),{})
        tunnel.get_remote_pairing_tunnel_services=None
        modules['pymobiledevice3.services.dvt.instruments.dvt_provider'].DvtProvider=Dvt
        modules['pymobiledevice3.services.dvt.instruments.location_simulation'].LocationSimulation=Location
        modules['pymobiledevice3.lockdown'].create_using_usbmux=None
        modules['pymobiledevice3.usbmux'].select_device=None
        with tempfile.TemporaryDirectory() as d:
            directory=Path(d)
            args=types.SimpleNamespace(session_dir=directory,run_id='run',identifier='target',transport='wifi',mode='fusion')
            args.supervisor_lock = directory / 'supervisor.lock'
            args.target_dir = directory / 'targets'
            args.target_dir.mkdir()
            gps_time = worker.elapsed_time()
            def ins(seq, latitude):
                current = worker.elapsed_time()
                stamp = int(current * 1e9)
                return dict(run_id='run', sequence=seq, source='inertial', latitude=latitude,
                    longitude=2, accuracy_m=20, accuracy_kind='model_estimate', anchor_source='gps',
                    anchor_elapsed_realtime_nanos=stamp-9_000_000_000, elapsed_realtime_nanos=stamp,
                    prediction_age_ms=9000, received_monotonic=current, age_at_receive_ms=0)
            if previous_gps:
                worker.atomic_json(directory / 'fix.json', dict(
                    run_id='run', sequence=0, source='gps', latitude=3, longitude=4,
                    accuracy_m=7, received_monotonic=gps_time, age_at_receive_ms=250))
            async def provide():
                while True:
                    state = worker.read_json(directory / 'worker.state.json') or {}
                    if state.get('connected') and (not previous_gps or state.get('last_source') == 'gps'):
                        break
                    await asyncio.sleep(.01)
                now=worker.elapsed_time()
                if during_send == 'revoked_applied':
                    seq = 1
                    while 'next' not in events:
                        worker.atomic_json(directory/'fix.json', dict(ins(seq, 5), revoked_through=0))
                        seq += 1
                        await asyncio.sleep(.08)
                    return
                if during_send in ('expired_then_new', 'expired_clear_fail', 'refresh_pending', 'revoked_pending'):
                    worker.atomic_json(directory/'fix.json', ins(1, 1))
                    if during_send == 'refresh_pending': return
                    if during_send == 'revoked_pending':
                        while not replaced: await asyncio.sleep(.01)
                        seq = 3
                        while 'next' not in events:
                            worker.atomic_json(directory/'fix.json', dict(ins(seq, 5), revoked_through=1))
                            seq += 1
                            await asyncio.sleep(.08)
                        return
                    while 'set' not in events: await asyncio.sleep(.01)
                    seq = 2
                    while 'next' not in events:
                        worker.atomic_json(directory/'fix.json', ins(seq, 5))
                        seq += 1
                        await asyncio.sleep(.08)
                    return
                if during_send:
                    worker.atomic_json(directory/'fix.json',dict(run_id='run', sequence=1,
                        source='gps',latitude=1,longitude=2,accuracy_m=10,
                        received_monotonic=now,age_at_receive_ms=0))
                    return
                ns=int(now*1e9)
                sample=dict(sequence=1,source='inertial',latitude=1,longitude=2,
                    accuracy_m=20,accuracy_kind='model_estimate',anchor_source='gps',coordinate_system='WGS84',
                    anchor_elapsed_realtime_nanos=ns-9_000_000_000,elapsed_realtime_nanos=ns,
                    prediction_age_ms=9000,timestamp_ms=1000,is_mock=False)
                raw=dict(protocol=1,session_id='1c68b7a8-506c-4dc9-a137-810a20b8e5c2',
                    running=True,elapsed_realtime_nanos=ns,sample=sample,
                    providers={name:dict(available=True,enabled=True,error=None)
                        for name in ('gps','fused','network')})
                done=asyncio.Event()
                with patch.object(bridge_fusion,'request_snapshot',return_value=raw):
                    collector=asyncio.create_task(bridge_service.collect_fusion(directory,'run',done,'key'))
                    try:
                        while (worker.read_json(directory/'fix.json') or {}).get('source') != 'inertial':
                            await asyncio.sleep(.01)
                    finally:
                        done.set()
                        await collector
            write_pending=worker.write_clear_pending
            replaced = []
            def update_pending(*arguments):
                write_pending(*arguments)
                if during_send in ('refresh_pending', 'revoked_pending') and arguments[-1] and not replaced:
                    value = ins(2, 5)
                    if during_send == 'revoked_pending': value['revoked_through'] = 1
                    worker.atomic_json(directory/'fix.json', value)
                    replaced.append(True)
            with patch.dict(sys.modules,modules), patch.object(worker,'write_clear_pending',side_effect=update_pending), args.supervisor_lock.open('a+') as supervisor:
                fcntl.flock(supervisor, fcntl.LOCK_EX)
                await asyncio.wait_for(asyncio.gather(worker.run_worker(args),provide()),8 if during_send in ('expired_then_new', 'expired_clear_fail', 'transport_timeout') else 5)
            if during_send == 'refresh_pending':
                self.assertNotIn('set', events, 'use the newer fix after the pending write')
                self.assertIn('next', events)
                return
            if during_send == 'revoked_pending':
                self.assertNotIn('set', events)
                self.assertIn('next', events)
                self.assertGreaterEqual(events[:events.index('next')].count('clear'), 2)
                return
            if during_send == 'revoked_applied':
                self.assertIn('gps', events)
                self.assertIn('next', events)
                self.assertGreaterEqual(events[:events.index('next')].count('clear'), 2,
                                        'withdraw the previously applied source first')
                return
            self.assertIn('set',events)
            if during_send == 'expired_then_new':
                self.assertEqual(events.count('open'), 1, 'an expired fix must not reconnect a healthy transport')
                self.assertNotIn('slow_send_completed', events)
                self.assertLess(events.index('set_finished'), events.index('next'))
                self.assertGreaterEqual(events.count('clear'), 2)
                return
            if during_send == 'expired_clear_fail':
                self.assertEqual(events.count('open'), 2)
                self.assertIn(('clear_pending', True), events)
                self.assertIn('next', events)
                return
            if during_send == 'transport_timeout':
                self.assertEqual(events.count('open'), 2)
                self.assertIn('retry_set', events)
                return
            self.assertLess(events.index('set_finished'),len(events)-1)
            if during_send=='continuous':
                self.assertEqual(events, ['clear','set','set_finished','next','clear',(2,'gps')])
                return
            self.assertNotIn('slow_send_completed',events)
            self.assertNotIn('next',events)
            self.assertEqual(events[-2:], ['clear', (0, 'gps') if previous_gps else (None, None)])
            state = worker.read_json(directory / 'worker.state.json')
            if previous_gps:
                self.assertEqual(events.count('gps'), 1)
                self.assertEqual(state['last_sample_monotonic'], gps_time - .25)
                self.assertEqual(state['last_accuracy_m'], 7)
            else:
                self.assertIsNone(state['last_sample_monotonic'])
