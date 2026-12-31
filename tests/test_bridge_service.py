import importlib.util
from pathlib import Path
import unittest
import tempfile
import subprocess
import os
import sys
import time
import json
import math
import contextlib
from io import StringIO
from unittest import mock
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'android/repo'))

spec = importlib.util.spec_from_file_location('bridge_service', Path(__file__).resolve().parents[1] / 'android/repo/bridge_service.py')
service = importlib.util.module_from_spec(spec)
spec.loader.exec_module(service)

class TargetTests(unittest.TestCase):
    def test_duplicate_spellings_and_more_than_eight_targets_are_rejected(self):
        with self.assertRaisesRegex(ValueError, '重复'):
            service.selected_udids(['A'*8 + '-' + '1'*16, 'a'*8 + '1'*16])
        with self.assertRaisesRegex(ValueError, '最多'):
            service.selected_udids([f'target-{i}' for i in range(9)])

    def test_explicit_target_and_local_configuration(self):
        with tempfile.TemporaryDirectory() as tmp:
            config = Path(tmp) / 'bridge-config.json'
            config.write_text(json.dumps({'udid': 'device-123'}))
            self.assertEqual(service.target_udid(config_path=config), 'device-123')
            self.assertEqual(service.target_udid('other-456', config), 'other-456')

    def test_missing_and_invalid_targets_fail_closed(self):
        with tempfile.TemporaryDirectory() as tmp:
            config = Path(tmp) / 'bridge-config.json'
            with self.assertRaises(ValueError): service.target_udid(config_path=config)
            for value in ('', 'bad target', '../device', 123, None):
                config.write_text(json.dumps({'udid': value}))
                with self.subTest(value=value), self.assertRaises(ValueError):
                    service.target_udid(config_path=config)

class FixTests(unittest.TestCase):
    def test_valid_fix_only_whitelisted_fields_and_age(self):
        raw = {'provider': 'gps', 'latitude': 30.7, 'longitude': 104.1, 'accuracy': 3.5, 'elapsedMs': 45, 'secret': 'ignored'}
        fix = service.parse_gps(raw, 'run', 2, 100.0)
        self.assertEqual(fix, {'run_id':'run', 'sequence':2, 'source':'gps', 'latitude':30.7, 'longitude':104.1, 'accuracy_m':3.5, 'received_monotonic':100.0, 'age_at_receive_ms':45})
        self.assertEqual(service.fix_age_seconds(fix, 102), 2.045)

    def test_rejects_invalid_or_unfresh_inputs(self):
        base = {'provider':'gps', 'latitude':30.7, 'longitude':104.1, 'accuracy':4, 'elapsedMs':45}
        for changes in ({'provider':'network'}, {'elapsedMs':-1}, {'elapsedMs':float('nan')}, {'latitude':float('nan')}, {'longitude':181}, {'accuracy':-1}, {'elapsedMs':None}, {'latitude':True}):
            with self.subTest(changes=changes):
                with self.assertRaises(ValueError): service.parse_gps(base | changes, 'run', 1, 1)

    def test_schedule_skips_old_ticks_and_holds_last_point(self):
        self.assertEqual(service.track_index(0,90), 0)
        self.assertEqual(service.track_index(5.9,90), 5)
        self.assertEqual(service.track_index(91,90), 90)
        self.assertTrue(service.track_done(95,90))
        self.assertFalse(service.track_done(94.9,90))
        first = service.track_point(0,90)
        last = service.track_point(90,90)
        self.assertAlmostEqual(first[0], last[0])
        self.assertAlmostEqual(first[1], last[1])
        self.assertNotEqual(first, service.track_point(45,90))

    def test_command_latency_is_counted_conservatively(self):
        raw = {'provider':'gps', 'latitude':30.7, 'longitude':104.1, 'accuracy':4, 'elapsedMs':45}
        fix = service.parse_gps(raw, 'run', 1, 100, 4)
        self.assertAlmostEqual(service.fix_age_seconds(fix, 101), 5.045)

class HybridTests(unittest.TestCase):
    def test_provider_selection_and_no_reissue(self):
        raw = {'latitude':30.7,'longitude':104.1,'accuracy':4,'elapsedMs':0}
        gps = service.parse_location(raw | {'provider':'gps'}, 'r', 1, 100, 'gps')
        net = service.parse_location(raw | {'provider':'network'}, 'r', 1, 105, 'network')
        arbiter = service.FixArbiter('r')
        arbiter.update('network', net); arbiter.update('gps', gps)
        first = arbiter.select(106)
        self.assertEqual(first['source'], 'gps'); self.assertEqual(first['sequence'], 1)
        self.assertIsNone(arbiter.select(106))
        second = arbiter.select(111)
        self.assertEqual(second['source'], 'network'); self.assertEqual(second['sequence'], 2)
        self.assertEqual(second['received_monotonic'], 105)
        self.assertIsNone(arbiter.select(111))
        self.assertIsNone(arbiter.select(116))
        self.assertEqual(arbiter.sequence, 2)

    def test_real_provider_validation(self):
        raw = {'provider':'network','latitude':30.7,'longitude':104.1,'accuracy':4,'elapsedMs':40}
        self.assertEqual(service.parse_location(raw,'r',1,1,'network')['source'], 'network')
        with self.assertRaises(ValueError): service.parse_location(raw,'r',1,1,'gps')

    def test_timeout_kills_inherited_pipe_child(self):
        import asyncio
        # A child keeps stdout open after the parent shell exits. Timeout must kill the group.
        async def run():
            start=time.monotonic()
            with self.assertRaises(asyncio.TimeoutError):
                await service.bounded('/bin/sh','-c','sleep 20 & wait',timeout=.2)
            self.assertLess(time.monotonic()-start, 3)
        asyncio.run(run())

class StatusTests(unittest.TestCase):
    def test_fusion_key_requires_exact_installed_package(self):
        self.assertEqual(service.fusion_key({'package':'org.locationbridge.source','helper_key':'11'*32}),'11'*32)
        for raw in (None, {}, {'package':'org.fake','helper_key':'11'*32},
                    {'package':'org.locationbridge.source','helper_key':True},
                    {'package':'org.locationbridge.source','helper_key':0}):
            with self.subTest(raw=raw), self.assertRaises(ValueError): service.fusion_key(raw)

    def test_fused_source_has_explicit_status_label(self):
        text = service.describe_worker({'last_source':'fused','last_accuracy_m':12}, None, 1,
                                       {'helper_error':'unavailable'})
        self.assertIn('来源：fused',text)
        self.assertIn('定位助手：unavailable',text)

    def test_inertial_status_labels_estimate(self):
        state={'last_source':'inertial','last_accuracy_m':25,'last_accuracy_kind':'model_estimate',
               'last_prediction_age_ms':2400}
        text=service.describe_worker(state,None,100)
        self.assertIn('来源：惯性推算',text)
        self.assertIn('模型误差估计 25.0米',text)
        self.assertIn('锚点预测时长：2.4秒',text)
        state['last_prediction_age_ms']=3_600_000
        self.assertIn('锚点预测时长：3600.0秒',service.describe_worker(state,None,100))

    def test_missing_clear_state_is_unknown_and_no_coordinates(self):
        text = service.describe_worker({}, None, 12)
        self.assertIn('清除：未知', text)
        self.assertNotIn('经纬', text)
        text = service.describe_worker(
            {'run_id':'run','connected':True,'state':'running','clear_pending':False,'last_sequence':4,'last_source':'gps'},
            {'run_id':'run','sequence':4,'source':'gps','received_monotonic':10,'age_at_receive_ms':45}, 12)
        self.assertIn('已连接', text)
        self.assertIn('2.0秒', text)
        self.assertIn('序号：4', text)

    def test_status_prefers_applied_provider_and_sanitized_errors(self):
        state = {'last_source':'network','last_accuracy_m':24.0,'last_sequence':5,'last_sample_monotonic':8}
        fix = {'sequence':6,'source':'gps','accuracy_m':3, 'received_monotonic':10, 'age_at_receive_ms':0, 'latitude':30.7}
        status = {'providers': {'gps': {'error':'timeout'}}}
        text = service.describe_worker(state, fix, 11, status)
        self.assertIn('来源：network', text)
        self.assertIn('精度：24.0米', text)
        self.assertIn('样本估计年龄：3.0秒', text)
        self.assertIn('来源：未知', service.describe_worker({}, fix, 11))
        self.assertIn('gps:timeout', text)
        self.assertNotIn('30.7', text)

    def test_usb_successful_callback_waits_for_socket(self):
        self.assertFalse(service.usb_exited_with_error(None))
        self.assertFalse(service.usb_exited_with_error(0))
        self.assertTrue(service.usb_exited_with_error(1))

class SupervisorTests(unittest.TestCase):
    def test_target_stays_connecting_on_retry_and_only_fails_at_final_status(self):
        group = service.bridge_group
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory)
            service.atomic_json(target / 'worker.state.json', {'run_id': 'run', 'state': 'error'})
            self.assertEqual(group.target_state(target, 'run', True, False, 10), 'connecting')
            group.request_stop(target, 'run')
            self.assertEqual(group.target_state(target, 'run', True, False, 10), 'stopping')
            service.atomic_json(target / 'final.status.json',
                                {'run_id': 'run', 'phase': 'error', 'clear_pending': True})
            self.assertEqual(group.target_state(target, 'run', True, False, 10), 'clear_pending')

    def test_shared_fix_retry_and_targeted_stop(self):
        source = Path(__file__).resolve().parents[1] / 'android/repo'
        first, second = 'A'*8 + '-' + '1'*16, 'B'*8 + '-' + '2'*16
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); bindir = root / 'bin'; bindir.mkdir()
            runner = root / 'runner.py'
            runner.write_text(f"""import sys, types
sys.path.insert(0, {str(source)!r})
targets = types.ModuleType('bridge_targets')
targets.canonical_udid = str
targets.catalog = lambda root: [dict(id=serial, wifi=True, usb=True) for serial in {(first, second)!r}]
sys.modules['bridge_targets'] = targets
import bridge_service
raise SystemExit(bridge_service.main())
""")
            worker = bindir / 'proot-distro'
            worker.write_text(f"""#!{sys.executable}
import json, os, sys, time
from pathlib import Path
def arg(name): return sys.argv[sys.argv.index(name)+1]
root = Path(os.environ['LOCATION_BRIDGE_DIR'])
directory = root / arg('--session-dir').removeprefix('/mnt/lb/')
fix = root / arg('--fix-file').removeprefix('/mnt/lb/')
rid, serial = arg('--run-id'), arg('--identifier')
attempt = directory / 'attempt'
if serial == {first!r} and not attempt.exists():
    attempt.touch()
    raise SystemExit(1)
def status(state, connected):
    path = directory / 'tmp-state.json'
    path.write_text(json.dumps(dict(run_id=rid, connected=connected, state=state, clear_pending=False,
                                    updated_monotonic=time.monotonic())))
    path.replace(directory / 'worker.state.json')
status('waiting', True)
while not (directory / 'stop.json').exists():
    if fix.exists():
        sample = json.loads(fix.read_text())
        path = directory / 'seen'
        if not path.exists(): path.write_text(json.dumps(sample))
    status('running', True)
    time.sleep(.04)
status('stopped', False)
""")
            worker.chmod(0o755)
            for command in ('termux-wake-lock', 'termux-wake-unlock'):
                path = bindir / command
                path.write_text(f'#!/bin/sh\necho {command} >> "$LOCATION_BRIDGE_DIR/wake.log"\n')
                path.chmod(0o755)
            env = os.environ | {'LOCATION_BRIDGE_DIR': str(root), 'PATH': str(bindir) + os.pathsep + os.environ['PATH']}
            cli = [sys.executable, str(runner)]
            proc = subprocess.Popen(cli + ['start', '--mode', 'test', '--transport', 'auto',
                                           '--udid', first, '--udid', second], env=env,
                                    stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            def states():
                result = subprocess.check_output([sys.executable, '-c',
                    'import bridge_service, json; print(json.dumps(bridge_service.target_states()))'],
                    env=env | {'PYTHONPATH': str(source)}, text=True, timeout=3)
                return json.loads(result)
            try:
                deadline = time.monotonic() + 10
                while time.monotonic() < deadline:
                    pointer = service.read_json(root / 'service/current.json')
                    if pointer:
                        root_session = Path(pointer['session_dir'])
                        seen = list(root_session.glob('*/seen'))
                        if len(seen) == 2:
                            break
                    if proc.poll() is not None:
                        self.fail(proc.communicate())
                    time.sleep(.05)
                else:
                    self.fail('both workers did not read the shared fix')
                self.assertEqual(pointer['transport'], 'wifi')
                self.assertEqual({json.loads(path.read_text())['run_id'] for path in seen}, {pointer['run_id']})
                self.assertEqual(states(), {first: 'connected', second: 'connected'})
                guard = ['--expected-run', pointer['run_id']]
                stop = subprocess.run(cli + ['stop', '--udid', first, *guard], env=env,
                                      capture_output=True, text=True, timeout=8)
                self.assertEqual(stop.returncode, 0, stop.stderr)
                self.assertEqual(states(), {first: 'stopped', second: 'connected'})
                self.assertEqual((root / 'wake.log').read_text().splitlines(), ['termux-wake-lock'])
                self.assertTrue((root_session / 'fix.json').is_file())
                stop = subprocess.run(cli + ['stop', *guard], env=env, capture_output=True, text=True, timeout=8)
                self.assertEqual(stop.returncode, 0, stop.stderr)
                self.assertEqual(proc.wait(timeout=5), 0)
                self.assertEqual(states(), {first: 'stopped', second: 'stopped'})
                self.assertFalse((root_session / 'fix.json').exists())
                self.assertEqual((root / 'wake.log').read_text().splitlines(),
                                 ['termux-wake-lock', 'termux-wake-unlock'])
            finally:
                if proc.poll() is None:
                    proc.terminate()
                    proc.wait(timeout=8)
                proc.stdout.close()
                proc.stderr.close()

    def test_start_duplicate_stop_with_fake_worker(self):
        script = Path(__file__).resolve().parents[1] / 'android/repo/bridge_service.py'
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp); bindir = home / 'bin'; bindir.mkdir()
            worker = bindir / 'proot-distro'
            worker.write_text("""#!%s
import json, os, sys, time
from pathlib import Path
args=sys.argv
rid=args[args.index('--run-id')+1]
p=Path(os.environ['LOCATION_BRIDGE_DIR'])/'service'/rid
assert args[args.index('--supervisor-lock')+1] == '/mnt/lb/service/' + rid + '/supervisor.lock'
(p/'worker.state.json').write_text(json.dumps({'run_id':rid,'connected':True,'state':'waiting','clear_pending':False}))
while not (p/'stop.json').exists(): time.sleep(.05)
(p/'worker.state.json').write_text(json.dumps({'run_id':rid,'connected':False,'state':'stopped','clear_pending':False}))
""" % sys.executable)
            worker.chmod(0o755)
            for name in ('termux-wake-lock','termux-wake-unlock'):
                f=bindir/name; f.write_text('#!/bin/sh\nexit 0\n'); f.chmod(0o755)
            env=os.environ | {'LOCATION_BRIDGE_DIR':str(home/'location-bridge'),'PATH':str(bindir)+os.pathsep+os.environ['PATH']}
            proc=subprocess.Popen([sys.executable,str(script),'start','--mode','test','--transport','wifi','--duration','30','--udid','test-target'], env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            try:
                deadline=time.monotonic()+5
                while time.monotonic()<deadline:
                    pointer=service.read_json(home/'location-bridge/service/current.json')
                    if pointer and (Path(pointer['session_dir'])/'fix.json').exists(): break
                    time.sleep(.05)
                else: self.fail('simulated track did not start')
                duplicate=subprocess.run([sys.executable,str(script),'start','--mode','gps','--transport','wifi','--udid','test-target'],env=env,capture_output=True,text=True,timeout=5)
                self.assertIn('先停止',duplicate.stdout)
                stopped=subprocess.run([sys.executable,str(script),'stop'],env=env,capture_output=True,text=True,timeout=10)
                self.assertEqual(stopped.returncode,0)
                self.assertIn('停止请求已完成',stopped.stdout)
                self.assertEqual(proc.wait(timeout=5),0)
                self.assertFalse((Path(pointer['session_dir'])/'fix.json').exists())
                state=json.loads((Path(pointer['session_dir'])/'worker.state.json').read_text())
                self.assertEqual(state['state'],'stopped')
                self.assertFalse(state['clear_pending'])
            finally:
                if proc.poll() is None: proc.kill(); proc.wait()
                proc.stdout.close(); proc.stderr.close()


class NemoReplacementTests(unittest.TestCase):
    def setUp(self):
        temp = self.enterContext(tempfile.TemporaryDirectory())
        self.app = Path(temp)
        self.enterContext(mock.patch.object(service, 'APP', self.app))
        self.run_id = 'run-' + 'a' * 32
        self.other_id = 'run-' + 'b' * 32
        self.first = 'A' * 8 + '-' + '1' * 16
        self.second = 'B' * 8 + '-' + '2' * 16
        self.active = self.publish(self.run_id)
        self.argv = ['bridge', 'start', '--mode', 'test', '--route', 'nemo',
                     '--transport', 'wifi', '--udid', self.first, '--replace-run', self.run_id]
        self.supervise = self.enterContext(mock.patch.object(service, 'supervise', new_callable=mock.AsyncMock))
        self.supervise.return_value = 0
        self.catalog = self.enterContext(mock.patch.object(service, 'catalog', return_value=[
            dict(id=self.first, usb=True, wifi=True), dict(id=self.second, usb=False, wifi=True)]))

    def publish(self, run_id):
        session = self.app / run_id
        session.mkdir()
        info = {'run_id': run_id, 'session_dir': str(session), 'mode': 'fusion', 'transport': 'wifi',
                'udids': [self.first, self.second]}
        for directory in service.bridge_group.target_sessions(info).values():
            directory.mkdir()
        service.atomic_json(self.app / 'current.json', info)
        return info

    def finish_run(self, *, pending_target=None):
        directories = [Path(self.active['session_dir']), *service.bridge_group.target_sessions(self.active).values()]
        for directory in directories:
            service.atomic_json(directory / 'final.status.json',
                                dict(run_id=self.run_id, phase='stopped', clear_pending=directory == pending_target))

    def run_cli(self, argv=None):
        with mock.patch.object(sys, 'argv', argv or self.argv), contextlib.redirect_stderr(StringIO()):
            return service.main()

    @contextlib.contextmanager
    def hold_active_run(self):
        lease_path = Path(self.active['session_dir']) / 'supervisor.lock'
        with service.lock_file() as lock, lease_path.open('a+') as lease:
            for handle in (lock, lease):
                service.fcntl.flock(handle, service.fcntl.LOCK_EX)
            yield lock, lease

    def test_waits_for_confirmed_cleanup_and_lock_release_before_starting(self):
        session = Path(self.active['session_dir'])
        with self.hold_active_run() as (old_lock, old_lease):
            def stop_finished(_):
                self.assertTrue(service.bridge_group.stop_requested(session, self.run_id))
                self.supervise.assert_not_called()
                self.finish_run()
                service.fcntl.flock(old_lease, service.fcntl.LOCK_UN)
                service.fcntl.flock(old_lock, service.fcntl.LOCK_UN)
            with mock.patch.object(service.time, 'sleep', side_effect=stop_finished):
                self.assertEqual(self.run_cli(), 0)
        self.supervise.assert_awaited_once()
        self.assertEqual(service.current()['route'], 'nemo')

    def test_allows_the_same_run_to_finish_before_replacement(self):
        self.finish_run()
        self.assertEqual(self.run_cli(), 0)
        self.supervise.assert_awaited_once()
        self.assertFalse((Path(self.active['session_dir']) / 'stop.json').exists())

    def test_replacement_reports_busy_if_setup_takes_the_lock_after_stop(self):
        session = Path(self.active['session_dir'])
        with self.hold_active_run() as (old_lock, old_lease), service.lock_file() as setup_lock:
            def stop_finished(_):
                self.assertTrue(service.bridge_group.stop_requested(session, self.run_id))
                self.finish_run()
                service.fcntl.flock(old_lease, service.fcntl.LOCK_UN)
                service.fcntl.flock(old_lock, service.fcntl.LOCK_UN)
                service.fcntl.flock(setup_lock, service.fcntl.LOCK_EX | service.fcntl.LOCK_NB)
            with mock.patch.object(service.time, 'sleep', side_effect=stop_finished) as sleep, \
                    mock.patch.object(service, 'REPLACE_STOP_TIMEOUT', .1):
                self.assertEqual(self.run_cli(), 30)
                sleep.assert_called_once()
        self.supervise.assert_not_called()

    def test_rejects_unconfirmed_target_cleanup_even_when_group_marker_is_clear(self):
        self.finish_run(pending_target=service.bridge_group.target_sessions(self.active)[self.second])
        self.assertEqual(self.run_cli(), 30)
        self.assertEqual(service.current()['run_id'], self.run_id)
        self.supervise.assert_not_called()

    def test_rejects_missing_target_cleanup_marker(self):
        self.finish_run()
        missing = service.bridge_group.target_sessions(self.active)[self.second] / 'final.status.json'
        missing.unlink()
        self.assertEqual(self.run_cli(), 30)
        self.assertEqual(service.current()['run_id'], self.run_id)
        self.supervise.assert_not_called()

    def test_rejects_unknown_expected_run_without_stopping_the_current_run(self):
        other = self.publish(self.other_id)
        with service.lock_file() as old_lock:
            service.fcntl.flock(old_lock, service.fcntl.LOCK_EX)
            self.assertEqual(self.run_cli(), 30)
        self.assertFalse((Path(other['session_dir']) / 'stop.json').exists())
        self.supervise.assert_not_called()

    def test_stale_picker_cannot_stop_reused_device_or_new_group(self):
        self.active = self.publish(self.other_id)
        with self.hold_active_run(), mock.patch.object(service.time, 'sleep', side_effect=AssertionError):
            for selection in ([], ['--udid', self.first]):
                with self.subTest(selection=selection):
                    self.assertEqual(self.run_cli(['bridge', 'stop', *selection, '--expected-run', self.run_id]), 31)
            self.assertFalse(list(self.app.rglob('stop.json')))
        (self.app / 'current.json').unlink()
        self.assertNotEqual(self.run_cli(['bridge', 'stop', '--expected-run', self.run_id]), 0)
        with self.assertRaises(SystemExit):
            self.run_cli(['bridge', 'stop', '--expected-run', 'invalid'])

    def test_stop_republishes_unconfirmed_cleanup_when_the_supervisor_has_already_exited(self):
        session = Path(self.active['session_dir'])
        service.atomic_json(session / 'final.status.json', dict(
            run_id=self.run_id, phase='error', issue='clear_unconfirmed', clear_pending=True))
        service.target_store().mkdir()
        service.bridge_group.write_clear_pending(service.target_store(), self.first, True)
        service.atomic_json(self.app / 'source-config.json',
                            {'package': 'org.locationbridge.source', 'helper_key': '11' * 32})
        async def confirm_selection_is_locked(*_):
            with (self.app / 'selection.lock').open('a+') as selection:
                with self.assertRaises(BlockingIOError):
                    service.fcntl.flock(selection, service.fcntl.LOCK_EX | service.fcntl.LOCK_NB)

        with mock.patch.object(service, 'TASK', self.app), \
                mock.patch.object(service, 'publish_status', side_effect=confirm_selection_is_locked) as publish, \
                contextlib.redirect_stdout(StringIO()):
            self.assertEqual(self.run_cli(['bridge', 'stop', '--expected-run', self.run_id]), 1)
        publish.assert_awaited_once()
        report, _ = publish.await_args.args
        self.assertEqual(report['run_id'], self.run_id)
        self.assertEqual(report['phase'], 'error')
        self.assertEqual(report['issue'], 'clear_unconfirmed')
        self.assertIs(report['clear_pending'], True)
        self.assertFalse((session / 'stop.json').exists())

    def test_stop_does_not_republish_if_a_new_run_replaces_the_stopped_run(self):
        self.finish_run()
        next_info = self.publish(self.other_id)
        with mock.patch.object(service, 'current', side_effect=[self.active, self.active, next_info]), \
                mock.patch.object(service, 'report_status') as report, contextlib.redirect_stdout(StringIO()):
            self.assertEqual(self.run_cli(['bridge', 'stop', '--expected-run', self.run_id]), 0)
        report.assert_not_called()

    def test_new_start_removes_only_abandoned_fixes(self):
        session = Path(self.active['session_dir'])
        self.finish_run()
        service.target_store().mkdir()
        service.bridge_group.write_clear_pending(service.target_store(), self.second, True)
        abandoned = [session / 'fix.json', session / ('.fix.json.' + 'd' * 32)]
        protected = [session / 'flight.log', session / '.fix.json.notes']
        for name in ('run-other', self.other_id):
            directory = self.app / name
            directory.mkdir()
            protected.append(directory / 'fix.json')
        (self.app / ('run-' + 'c' * 32)).symlink_to(self.app / 'run-other', target_is_directory=True)
        for path in abandoned + protected:
            path.write_text('test-data')
        with (self.app / self.other_id / 'supervisor.lock').open('a+') as lease:
            service.fcntl.flock(lease, service.fcntl.LOCK_EX)
            self.assertEqual(self.run_cli(['bridge', 'start', '--mode', 'gps', '--udid', self.first]), 0)
        for path in abandoned:
            self.assertFalse(path.exists(), path.name)
        for path in protected:
            self.assertEqual(path.read_text(), 'test-data')
        self.assertTrue(service.bridge_group.clear_pending(service.target_store(), self.second))
        self.assertTrue((session / 'final.status.json').is_file())

    def test_unresolved_device_record_prevents_replacement_even_with_clean_final_marker(self):
        self.finish_run()
        service.target_store().mkdir()
        service.bridge_group.write_clear_pending(service.target_store(), self.second, True)
        self.assertEqual(self.run_cli(), 30)
        self.supervise.assert_not_called()

    def test_rejects_run_change_between_cleanup_and_start(self):
        self.finish_run()
        same_run_prepared = service.prepare_replacement
        def start_interleaved(run_id):
            same_run_prepared(run_id)
            self.publish(self.other_id)
        with mock.patch.object(service, 'prepare_replacement', side_effect=start_interleaved):
            self.assertEqual(self.run_cli(), 30)
        self.assertEqual(service.current()['run_id'], self.other_id)
        self.assertFalse((self.app / self.other_id / 'stop.json').exists())
        self.supervise.assert_not_called()

    def test_rejects_replacement_without_nemo_and_explicit_targets(self):
        for argv in (self.argv[:4] + self.argv[6:], self.argv[:8] + self.argv[10:],
                     self.argv[:-1] + ['invalid']):
            with self.subTest(argv=argv), self.assertRaises(SystemExit) as error:
                self.run_cli(argv)
            self.assertEqual(error.exception.code, 2)
        self.assertFalse((Path(self.active['session_dir']) / 'stop.json').exists())
        self.supervise.assert_not_called()

    def test_timeout_does_not_start_new_run(self):
        with self.hold_active_run():
            with mock.patch.object(service, 'REPLACE_STOP_TIMEOUT', .001):
                self.assertEqual(self.run_cli(), 30)
        self.assertEqual(service.current()['run_id'], self.run_id)
        self.supervise.assert_not_called()

    def test_snapshot_returns_id_only_while_current_run_holds_service_lock(self):
        with self.hold_active_run():
            self.assertEqual(service.target_snapshot(), (self.run_id,
                             {self.first: 'connecting', self.second: 'connecting'}))
        self.finish_run()
        self.assertEqual(service.target_snapshot(), (None, {self.first: 'stopped', self.second: 'stopped'}))

    def test_setup_lock_does_not_make_old_run_active_or_signal_it(self):
        with service.lock_file() as setup_lock:
            service.fcntl.flock(setup_lock, service.fcntl.LOCK_EX)
            self.assertIsNone(service.target_snapshot()[0])
            with mock.patch.object(service, 'REPLACE_STOP_TIMEOUT', .01):
                self.assertEqual(self.run_cli(), 30)
        self.assertFalse((Path(self.active['session_dir']) / 'stop.json').exists())
        self.supervise.assert_not_called()

    def test_setup_lock_reports_busy_during_start_status_and_stop(self):
        self.finish_run()
        duplicate = ['bridge', 'start', '--mode', 'fusion', '--transport', 'wifi',
                     '--udid', self.first, '--udid', self.second]
        with service.lock_file() as setup_lock:
            service.fcntl.flock(setup_lock, service.fcntl.LOCK_EX)
            for command in (duplicate, ['bridge', 'status'], ['bridge', 'stop']):
                with self.subTest(command=command[1]), mock.patch.object(sys, 'argv', command), \
                        contextlib.redirect_stdout(StringIO()) as stdout, contextlib.redirect_stderr(StringIO()) as stderr:
                    self.assertEqual(service.main(), 1)
                    self.assertIn('占用', stdout.getvalue() + stderr.getvalue())
                    self.assertNotIn('运行中', stdout.getvalue())
        self.assertFalse((Path(self.active['session_dir']) / 'stop.json').exists())

    def test_target_cleanup_survives_unrelated_and_unconnected_later_runs(self):
        self.finish_run(pending_target=service.bridge_group.target_sessions(self.active)[self.first])

        async def fail_before_connection(args, info):
            session = Path(info['session_dir'])
            service.atomic_json(session / 'final.status.json', dict(
                run_id=info['run_id'], phase='error', issue='bridge_error', clear_pending=False))
            return 1

        self.supervise.side_effect = fail_before_connection
        for serial in (self.second, self.first):
            with self.subTest(serial=serial):
                self.assertEqual(self.run_cli(['bridge', 'start', '--mode', 'fusion',
                    '--transport', 'wifi', '--udid', serial]), 1)
                self.assertEqual(service.target_snapshot()[1].get(self.first), 'clear_pending')
        with contextlib.redirect_stdout(StringIO()) as output:
            service.status()
        self.assertIn('清除：待确认', output.getvalue())

    def test_pairing_removed_since_selection_does_not_stop_active_run(self):
        self.catalog.return_value = [dict(id=self.first, usb=True, wifi=False)]
        with self.hold_active_run(), mock.patch.object(service, 'REPLACE_STOP_TIMEOUT', .01):
            self.assertEqual(self.run_cli(), 30)
        self.assertFalse((Path(self.active['session_dir']) / 'stop.json').exists())
        self.supervise.assert_not_called()


class NemoTests(unittest.IsolatedAsyncioTestCase):
    def test_nemo_route_closes_clockwise_at_one_nautical_mile(self):
        center_lat, center_lon = math.radians(-48.87666666666667), math.radians(-123.39333333333333)
        points = [service.nemo_point(tick, 60) for tick in range(61)]
        self.assertEqual(points[0], points[-1])
        self.assertGreater(points[0][0], math.degrees(center_lat))
        self.assertGreater(points[15][1], math.degrees(center_lon))
        self.assertLess(points[30][0], math.degrees(center_lat))
        self.assertLess(points[45][1], math.degrees(center_lon))
        for lat, lon in points:
            self.assertTrue(-90 <= lat <= 90 and -180 <= lon <= 180)
            lat, lon = math.radians(lat), math.radians(lon)
            half_chord = math.sin((lat-center_lat)/2)**2 + (
                math.cos(center_lat) * math.cos(lat) * math.sin((lon-center_lon)/2)**2)
            self.assertAlmostEqual(2 * 6371008.8 * math.asin(math.sqrt(half_chord)), 1852, places=4)

    async def test_nemo_times_out_without_injecting_when_no_target_is_ready(self):
        import asyncio
        from unittest import mock

        with tempfile.TemporaryDirectory() as directory:
            session = Path(directory)
            info = {'run_id': 'run', 'session_dir': str(session), 'udids': ['offline']}
            with mock.patch.object(service, 'NEMO_CONNECT_TIMEOUT', .02):
                outcome = await asyncio.wait_for(service.generate_nemo_track(info, 60, asyncio.Event()), 1)
            self.assertEqual(outcome, 'connect_timeout')
            self.assertTrue(service.bridge_group.stop_requested(session, 'run'))
            self.assertFalse((session / 'fix.json').exists())

    async def test_nemo_honors_stop_before_sending_first_point(self):
        import asyncio

        with tempfile.TemporaryDirectory() as directory:
            session = Path(directory)
            info = {'run_id': 'run', 'session_dir': str(session), 'udids': ['selected']}
            service.atomic_json(session / 'worker.state.json', {'run_id': 'run', 'connected': True,
                'clear_pending': False, 'updated_monotonic': service.elapsed_time()})
            service.bridge_group.request_stop(session, 'run')
            outcome = await asyncio.wait_for(service.generate_nemo_track(info, 60, asyncio.Event()), 1)
            self.assertIsNone(outcome)
            self.assertFalse((session / 'fix.json').exists())

    def test_nemo_clear_is_required_for_confirmation(self):
        with tempfile.TemporaryDirectory() as directory:
            session = Path(directory)
            info = {'run_id': 'run', 'session_dir': str(session), 'udids': ['target']}
            state = {'run_id': 'run', 'state': 'stopped', 'test_ack_count': 61,
                     'last_sequence': 61, 'clear_pending': False}
            service.atomic_json(session / 'worker.state.json', state)
            stopped = {'phase': 'stopped', 'clear_pending': False}
            passed = service.nemo_result(info, 60, True, False, stopped)
            self.assertEqual(passed, {'result': 'passed', 'confirmed': 1, 'total': 1})
            self.assertEqual(service.nemo_result(info, 60, False, True, stopped),
                             {'result': 'cancelled', 'confirmed': 0, 'total': 1})
            pending = {'phase': 'error', 'clear_pending': True}
            self.assertEqual(service.nemo_result(info, 60, True, False, pending),
                             {'result': 'failed', 'confirmed': 0, 'total': 1})

    async def test_only_targets_with_the_full_track_and_clear_are_confirmed(self):
        import asyncio
        import types
        from unittest import mock

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); session = root / 'run'; session.mkdir()
            info = {'run_id': 'run', 'session_dir': str(session), 'mode': 'test',
                    'transport': 'wifi', 'route': 'nemo', 'udids': ['healthy', 'misses-a-point'],
                    'clear_tracking': True}
            for target_dir in service.bridge_group.target_sessions(info).values():
                target_dir.mkdir()
            history = root / 'target-clear'
            history.mkdir()
            service.atomic_json(history / 'other-target.json', {'clear_pending': True})
            (root / 'source-config.json').write_text(json.dumps(
                {'package': 'org.locationbridge.source', 'helper_key': '11'*32}))
            now = lambda: time.monotonic() * 3
            calls = []
            published = []
            attempts = {}
            async def bounded(*args, **kwargs):
                calls.append(args[0])
                return 0, b'', b''
            async def publish(view, key):
                published.append(view)

            class Process:
                returncode = None

                def __init__(self, child, identifier):
                    self.task = asyncio.create_task(self.receive(child, identifier))

                async def receive(self, child, identifier):
                    state = {'run_id': 'run', 'connected': True, 'clear_pending': False, 'state': 'waiting'}
                    received = []
                    while not service.bridge_group.stop_requested(child, 'run'):
                        fix = service.read_json(session / 'fix.json')
                        if fix and fix['sequence'] not in received and (
                                identifier == 'healthy' or fix['sequence'] != 2):
                            received.append(fix['sequence'])
                            state.update(state='running', clear_pending=True, last_sequence=fix['sequence'],
                                         last_source='test', test_ack_count=len(received))
                        service.atomic_json(child / 'worker.state.json', dict(state, updated_monotonic=now()))
                        await asyncio.sleep(.01)
                    attempts[identifier] = received
                    service.atomic_json(child / 'worker.state.json', dict(
                        state, connected=False, state='stopped', clear_pending=False, updated_monotonic=now()))
                    self.returncode = 0

                async def wait(self):
                    await self.task
                    return self.returncode

            async def launch(*args, **kwargs):
                identifier = args[args.index('--identifier') + 1]
                return Process(service.bridge_group.target_sessions(info)[identifier], identifier)

            options = types.SimpleNamespace(mode='test', route='nemo', transport='wifi', duration=2)
            with mock.patch.object(service, 'TASK', root), mock.patch.object(service, 'APP', root), \
                 mock.patch.object(service, 'elapsed_time', now), mock.patch.object(service, 'bounded', bounded), \
                 mock.patch.object(service, 'publish_status', publish), \
                 mock.patch.object(asyncio, 'create_subprocess_exec', launch):
                result = await asyncio.wait_for(service.supervise(options, info), 8)
            self.assertNotEqual(result, 0)
            self.assertEqual(attempts, {'healthy': [1, 2, 3], 'misses-a-point': [1, 3]})
            self.assertEqual(calls, ['termux-wake-lock', 'termux-wake-unlock'])
            expected = {'result': 'partial', 'confirmed': 1, 'total': 2}
            final = service.read_json(session / 'final.status.json')
            self.assertEqual(final['link_test'], expected)
            self.assertFalse(final['clear_pending'])
            self.assertEqual(published[-1]['link_test'], expected)
            self.assertFalse(published[-1]['clear_pending'])
            self.assertTrue(all('link_test' not in update for update in published[:-1]))
            with mock.patch.object(service, 'TASK', root), mock.patch.object(service, 'APP', root), \
                 mock.patch.object(service, 'current', return_value=info), \
                 mock.patch.object(service, 'running', return_value=False), \
                 mock.patch.object(service, 'publish_status', publish), \
                 contextlib.redirect_stdout(StringIO()) as output:
                await asyncio.to_thread(service.status)
            self.assertEqual(published[-1]['link_test'], expected)
            self.assertFalse(published[-1]['clear_pending'])
            self.assertIn('历史目标设备的模拟位置待确认清除', output.getvalue())

if __name__ == '__main__': unittest.main()

class FusionOrderingTests(unittest.TestCase):
    def test_ordering_is_per_source_and_survives_helper_restart(self):
        gate = service.FusionOrder()
        self.assertTrue(gate.accept('gps', 100))
        self.assertFalse(gate.accept('gps', 99))
        self.assertFalse(gate.accept('gps', 100))
        self.assertTrue(gate.accept('gps', 101))
        self.assertTrue(gate.accept('fused', 99))
        self.assertTrue(gate.accept('fused', 102))

    def test_lease_deadline_uses_boottime(self):
        import unittest.mock
        with unittest.mock.patch.object(service, 'boottime_ms', return_value=1000):
            self.assertEqual(service.helper_start_deadline(), 9000)

class FusionCollectorIntegration(unittest.IsolatedAsyncioTestCase):
    async def test_previously_published_gps_fallback_preserves_age_and_blocks_replay(self):
        import asyncio
        class Client:
            count = 0
            def request_snapshot(self, key):
                self.count += 1
                source, stamp, seq, session = [('gps',100,1,'s'), ('fused',101,2,'s'),
                    ('fused',102,3,'s'), ('gps',100,4,'s'), ('gps',99,5,'s'),
                    ('fused',103,6,'s'), ('gps',100,7,'other')][min(self.count-1,6)]
                return {'running':True,'session_id':session,'sample':{'elapsed_realtime_nanos':stamp},
                        'providers':{},'source':source,'seq':seq}
            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                return ({'run_id':run_id,'sequence':sequence,'source':raw['source'],
                         'latitude':1,'longitude':2,'accuracy_m':3,
                         'received_monotonic':now,'age_at_receive_ms':250}, (raw['session_id'],raw['seq']))
        async def wait_count(client,n):
            async with asyncio.timeout(4):
                while client.count < n: await asyncio.sleep(.01)
            await asyncio.sleep(.02)
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp); done=asyncio.Event(); client=Client()
            task=asyncio.create_task(service.collect_fusion(path,'run',done,'key',client))
            try:
                await wait_count(client,1)
                first=json.loads((path/'fix.json').read_text())
                await wait_count(client,4)
                fallback=json.loads((path/'fix.json').read_text())
                self.assertEqual(fallback['source'],'gps')
                self.assertEqual(fallback['sequence'],4)
                self.assertEqual(fallback['received_monotonic'],first['received_monotonic'])
                self.assertEqual(fallback['age_at_receive_ms'],first['age_at_receive_ms'])
                await wait_count(client,5)
                self.assertEqual(json.loads((path/'fix.json').read_text()),fallback)
                await wait_count(client,7)
                self.assertTrue(json.loads((path/'fix.json').read_text()).get('unavailable'))
            finally:
                done.set(); await task

    async def test_inertial_sample_is_not_restored_as_measured_fallback(self):
        import asyncio
        class Client:
            count=0
            def request_snapshot(self, key):
                self.count+=1
                source, stamp = [('inertial',100),('gps',101),('inertial',100)][min(self.count-1,2)]
                return {'running':True,'session_id':'s','sample':{'source':source,'elapsed_realtime_nanos':stamp},
                        'providers':{},'source':source,'seq':self.count}
            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                return ({'run_id':run_id,'sequence':sequence,'source':raw['source'],
                         'latitude':1,'longitude':2,'accuracy_m':3,'received_monotonic':now,
                         'age_at_receive_ms':0}, ('s',raw['seq']))
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp); done=asyncio.Event(); client=Client()
            task=asyncio.create_task(service.collect_fusion(path,'run',done,'key',client))
            try:
                async with asyncio.timeout(3):
                    while client.count<3: await asyncio.sleep(.01)
                await asyncio.sleep(.03)
                self.assertTrue(json.loads((path/'fix.json').read_text()).get('unavailable'))
            finally:
                done.set(); await task

    async def test_unseen_older_android_sequence_cannot_restore_gps(self):
        import asyncio
        class Client:
            count=0
            def request_snapshot(self, key):
                self.count+=1
                source, stamp, seq = [('gps',100,1),('fused',101,5),('gps',100,3)][min(self.count-1,2)]
                return {'running':True,'session_id':'s','sample':{'elapsed_realtime_nanos':stamp},
                        'providers':{},'source':source,'seq':seq}
            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                return ({'run_id':run_id,'sequence':sequence,'source':raw['source'],
                         'latitude':1,'longitude':2,'accuracy_m':3,'received_monotonic':now,
                         'age_at_receive_ms':0}, ('s',raw['seq']))
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp); done=asyncio.Event(); client=Client()
            task=asyncio.create_task(service.collect_fusion(path,'run',done,'key',client))
            try:
                async with asyncio.timeout(3):
                    while client.count<3: await asyncio.sleep(.01)
                await asyncio.sleep(.03)
                self.assertTrue(json.loads((path/'fix.json').read_text()).get('unavailable'))
            finally:
                done.set(); await task

    async def test_older_sample_from_same_provider_is_not_written(self):
        import asyncio
        class Client:
            count = 0
            def request_snapshot(self, uid):
                self.count += 1
                samples = [(100,'fused'), (99,'fused'), (101,'gps')]
                stamp, source = samples[min(self.count - 1, 2)]
                return {'running':True, 'session_id':'same', 'sample':{'elapsed_realtime_nanos':stamp}, 'providers':{}, 'source':source}
            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                return ({'run_id':run_id,'sequence':sequence,'source':raw['source'], 'received_monotonic':now, 'age_at_receive_ms':0}, ('same',raw['sample']['elapsed_realtime_nanos']))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp); done = asyncio.Event(); client = Client()
            task = asyncio.create_task(service.collect_fusion(path,'run',done,12345,client))
            try:
                await asyncio.sleep(.35)
                old = json.loads((path/'fix.json').read_text())
                self.assertEqual(old['sequence'],1)
                self.assertEqual(old['source'],'fused')
                await asyncio.sleep(.3)
                new = json.loads((path/'fix.json').read_text())
                self.assertEqual(new['sequence'],2)
                self.assertEqual(new['source'],'gps')
            finally:
                done.set()
                await task

    async def test_helper_selected_sources_reach_worker_input(self):
        import asyncio
        from unittest.mock import patch

        import bridge_fusion
        from bridge_worker import read_fix, validate_fix

        started = service.elapsed_time()
        ticks = int(started * 1e9)
        utc_ms = int(time.time() * 1000)
        session_id = '1c68b7a8-506c-4dc9-a137-810a20b8e5c2'
        stage = 'gps'
        stage_calls = {}
        def read_snapshot(key):
            phase = stage
            stage_calls[phase] = stage_calls.get(phase, 0) + 1
            now = int(service.elapsed_time() * 1e9)
            providers = {name: {'available': True, 'enabled': True, 'error': None}
                         for name in ('gps', 'fused', 'network')}
            sample = None
            measured = {'gps': (1, ticks, 1, 5), 'fused': (2, ticks - 300_000_000, 2, 20),
                        'network': (3, ticks - 600_000_000, 3, 90)}
            if phase in measured:
                seq, stamp, latitude, accuracy = measured[phase]
                sample = {'sequence': seq, 'elapsed_realtime_nanos': stamp, 'source': phase,
                          'latitude': latitude, 'longitude': 104, 'accuracy_m': accuracy,
                          'timestamp_ms': utc_ms, 'is_mock': False, 'coordinate_system': 'WGS84'}
            elif phase.startswith('gps_return'):
                sample = {'sequence': int(phase[-1]), 'elapsed_realtime_nanos': now, 'source': 'gps',
                          'latitude': 1, 'longitude': 104, 'accuracy_m': 5,
                          'timestamp_ms': utc_ms, 'is_mock': False, 'coordinate_system': 'WGS84'}
            elif phase in ('inertial', 'ble_over_inertial'):
                sample = {'sequence': 8 if phase == 'inertial' else 5, 'elapsed_realtime_nanos': now, 'source': 'inertial',
                          'latitude': 5, 'longitude': 104, 'accuracy_m': 42,
                          'timestamp_ms': utc_ms, 'is_mock': False, 'coordinate_system': 'WGS84',
                          'accuracy_kind': 'model_estimate', 'anchor_source': 'gps',
                          'anchor_elapsed_realtime_nanos': now - 9_000_000_000, 'prediction_age_ms': 9000}
            manual = phase in ('manual', 'gps_return7')
            reason = 'manual_excluded' if manual else 'static_txt' if phase == 'txt' else 'eligible'
            sample_time = None if phase == 'no_time' else utc_ms - (10_000 if phase == 'stale' else 200)
            external = {'protocol': 1, 'kind': 'external_gnss', 'state': 'receiving', 'connected': True,
                        'receiver_id': 'selected-receiver', 'elapsed_realtime_nanos': now,
                        'selection': {'eligible': reason == 'eligible', 'reason': reason,
                                      'manual_excluded': manual,
                                      'waiting_after_txt': phase == 'txt'},
                        'sample': {'source_type': 'ble_lns', 'sequence': 7, 'latitude': 4, 'longitude': 104,
                                   'coordinate_system': 'WGS84', 'position_status': 1, 'accuracy_m': None,
                                   'is_mock': None, 'timestamp_ms': sample_time,
                                   'received_timestamp_ms': utc_ms, 'received_elapsed_realtime_nanos': ticks,
                                   'altitude_m': None, 'altitude_datum': None, 'speed_m_s': None,
                                   'course_deg': None},
                        'quality': {'association': 'unverified', 'horizontal_error_m': 1}}
            return {'protocol': 1, 'session_id': session_id, 'running': phase != 'stopped',
                    'elapsed_realtime_nanos': now, 'providers': providers, 'sample': sample,
                    'external': external}

        async def until(predicate):
            async with asyncio.timeout(3):
                while not predicate():
                    await asyncio.sleep(.01)

        with tempfile.TemporaryDirectory() as tmp, patch.object(bridge_fusion, 'request_snapshot', read_snapshot):
            path = Path(tmp)
            done = asyncio.Event()
            task = asyncio.create_task(service.collect_fusion(path, 'run', done, 'key'))
            try:
                for expected_sequence, (stage, source, latitude, accuracy) in enumerate(
                        [('gps', 'gps', 1, 5), ('fused', 'fused', 2, 20), ('network', 'network', 3, 90),
                         ('ble', 'ble_lns', 4, None)], 1):
                    await until(lambda: (read_fix(path / 'fix.json')[1] or {}).get('source') == source)
                    _, fix = read_fix(path / 'fix.json')
                    self.assertEqual(validate_fix(fix, 'run', 'fusion', service.elapsed_time()),
                                     (expected_sequence, latitude, 104))
                    self.assertEqual(fix['accuracy_m'], accuracy)
                saved = fix
                await until(lambda: stage_calls.get('ble', 0) >= 3)
                self.assertEqual(read_fix(path / 'fix.json')[1], saved)
                # A still-eligible receiver can resume across phone measurements.
                # Its age remains anchored at the original reception.
                for stage, source, sequence in [('gps_return4', 'gps', 5), ('ble_over_inertial', 'inertial', 6),
                                                ('gps_return6', 'gps', 7), ('ble_return', 'ble_lns', 8),
                                                ('gps_return7', 'gps', 9)]:
                    await until(lambda: stage_calls.get(stage, 0) >= 2)
                    _, fix = read_fix(path / 'fix.json')
                    self.assertEqual((fix.get('source'), fix.get('sequence')), (source, sequence))
                    if source == 'ble_lns':
                        self.assertEqual(fix, dict(saved, sequence=sequence))
                        self.assertEqual(validate_fix(fix, 'run', 'fusion', service.elapsed_time()), (sequence, 4, 104))
                # Even a brief exclusion while GPS has priority invalidates the old sample.
                for stage in ('replay', 'manual', 'txt', 'no_time', 'stale'):
                    await until(lambda: stage_calls.get(stage, 0) >= 2)
                    _, fix = read_fix(path / 'fix.json')
                    self.assertTrue(fix.get('unavailable'))
                    self.assertIsNone(validate_fix(fix, 'run', 'fusion', service.elapsed_time()))
                stage = 'inertial'
                await until(lambda: (read_fix(path / 'fix.json')[1] or {}).get('source') == 'inertial')
                _, fix = read_fix(path / 'fix.json')
                self.assertEqual(validate_fix(fix, 'run', 'fusion', service.elapsed_time()), (10, 5, 104))
                stage = 'stopped'
                await until(lambda: (read_fix(path / 'fix.json')[1] or {}).get('reason') == 'stopped')
            finally:
                done.set()
                await task

class FusionRevocationTests(unittest.IsolatedAsyncioTestCase):
    async def test_unchanged_collector_metadata_has_a_bounded_heartbeat(self):
        import asyncio
        with tempfile.TemporaryDirectory() as d:
            class Client:
                calls=0
                def request_snapshot(self,key):
                    self.calls+=1
                    return {'running':True,'session_id':'s','sample':None,'providers':{
                        'gps':{'enabled':self.calls<3}}}
                def parse_snapshot(self,*args):
                    return None,None
            client=Client()
            times=[0,.1,.2,.4,1.3]
            writes=[]
            def save(path,data):
                if path.name=='collector.status.json':
                    writes.append((client.calls,data['providers']['gps']['enabled']))
            class Ticks:
                def is_set(self):
                    return client.calls>=5
                async def wait(self):
                    raise asyncio.TimeoutError
            with mock.patch.object(service,'atomic_json',save), \
                    mock.patch.object(service,'elapsed_time',side_effect=lambda:times[min(client.calls,4)]):
                await service.collect_fusion(Path(d),'run',Ticks(),'key',client)
            self.assertEqual(writes,[(1,True),(3,False),(5,False)])

    async def test_invalid_response_revokes_and_old_token_does_not_restore(self):
        import asyncio
        class Client:
            count = 0
            def request_snapshot(self, key):
                self.count += 1
                if self.count == 2: return {'running':True, 'sample':None, 'providers':{}}
                stamp = 101 if self.count >= 4 else 100
                return {'running':True, 'session_id':'s', 'sample':{'elapsed_realtime_nanos':stamp}, 'providers':{}, 'selection':{'reason':'gps_better','rejected_count':2,'switch_count':1}}
            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                if raw['sample'] is None: return None, None
                stamp = raw['sample']['elapsed_realtime_nanos']
                return ({'run_id':run_id,'sequence':sequence,'source':'gps','latitude':1,'longitude':2,
                         'accuracy_m':3,'received_monotonic':now,'age_at_receive_ms':0}, ('s',stamp))
        async def wait_count(client,n):
            async with asyncio.timeout(4):
                while client.count < n: await asyncio.sleep(.02)
            await asyncio.sleep(.03)
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp); done=asyncio.Event(); client=Client()
            task=asyncio.create_task(service.collect_fusion(path,'run',done,'key',client))
            try:
                await wait_count(client,1)
                self.assertEqual(json.loads((path/'fix.json').read_text())['source'],'gps')
                selection=json.loads((path/'collector.status.json').read_text())['selection']
                self.assertEqual(selection,{'reason':'gps_better','rejected_count':2,'switch_count':1})
                self.assertIn('选源：gps_better 拒绝:2 切换:1', service.describe_worker({},None,1,{'selection':selection}))
                await wait_count(client,2)
                revoked=json.loads((path/'fix.json').read_text())
                self.assertEqual(revoked['run_id'],'run')
                self.assertNotIn('source',revoked)
                self.assertNotIn('latitude',revoked)
                self.assertEqual(revoked['reason'],'no_fresh_sample')
                worker_spec=importlib.util.spec_from_file_location('bridge_worker_for_revocation', Path(__file__).resolve().parents[1] / 'android/repo/bridge_worker.py')
                worker=importlib.util.module_from_spec(worker_spec); worker_spec.loader.exec_module(worker)
                self.assertIsNone(worker.validate_fix(revoked,'run','fusion',service.elapsed_time()))
                await wait_count(client,3)
                self.assertEqual(json.loads((path/'fix.json').read_text()),revoked)
                await wait_count(client,4)
                replacement = json.loads((path/'fix.json').read_text())
                self.assertEqual(replacement['sequence'],2)
                self.assertEqual(replacement.get('revoked_through'),1)
            finally:
                done.set(); await task

    async def test_revoked_gps_cannot_return_after_fused_takes_over(self):
        import asyncio
        class Client:
            count=0
            def request_snapshot(self, key):
                self.count+=1
                stage=min(self.count,4)
                if stage==2: return {'running':True,'session_id':'s','sample':None,'providers':{}}
                source, stamp = ('fused',101) if stage==3 else ('gps',100)
                return {'running':True,'session_id':'s','sample':{'elapsed_realtime_nanos':stamp},
                        'providers':{},'source':source,'stage':stage}
            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                if raw['sample'] is None: return None,None
                return ({'run_id':run_id,'sequence':sequence,'source':raw['source'],
                         'latitude':1,'longitude':2,'accuracy_m':3,
                         'received_monotonic':now,'age_at_receive_ms':0}, ('s',raw['stage']))
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp); done=asyncio.Event(); client=Client()
            task=asyncio.create_task(service.collect_fusion(path,'run',done,'key',client))
            try:
                async with asyncio.timeout(3):
                    while client.count<4: await asyncio.sleep(.01)
                await asyncio.sleep(.03)
                self.assertTrue(json.loads((path/'fix.json').read_text()).get('unavailable'))
            finally:
                done.set(); await task

    async def test_new_session_with_replayed_sample_revokes_old_fix(self):
        import asyncio
        class Client:
            count = 0
            def request_snapshot(self, key):
                self.count += 1
                return {'running': True, 'session_id': 's' if self.count == 1 else 'new',
                        'sample': {'elapsed_realtime_nanos': 100}, 'providers': {}}
            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                return ({'run_id': run_id, 'sequence': sequence, 'source': 'gps',
                         'latitude': 1, 'longitude': 2, 'accuracy_m': 3,
                         'received_monotonic': now, 'age_at_receive_ms': 0},
                        (raw['session_id'], 1))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp); done = asyncio.Event(); client = Client()
            task = asyncio.create_task(service.collect_fusion(path, 'run', done, 'key', client))
            try:
                async with asyncio.timeout(3):
                    while client.count < 2: await asyncio.sleep(.01)
                await asyncio.sleep(.03)
                self.assertTrue(json.loads((path / 'fix.json').read_text()).get('unavailable'))
            finally:
                done.set(); await task

    async def test_rpc_failure_revokes_existing_fix(self):
        import asyncio
        class Client:
            count=0
            def request_snapshot(self, key):
                self.count+=1
                if self.count > 1: raise ValueError('timeout')
                return {'running':True,'session_id':'s','sample':{'elapsed_realtime_nanos':100},'providers':{}}
            def parse_snapshot(self, raw, run_id, sequence, now, rtt):
                return ({'run_id':run_id,'sequence':sequence,'source':'gps'},('s',100))
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp); done=asyncio.Event(); client=Client()
            task=asyncio.create_task(service.collect_fusion(path,'run',done,'key',client))
            try:
                async with asyncio.timeout(3):
                    while client.count<2: await asyncio.sleep(.02)
                await asyncio.sleep(.03)
                self.assertNotIn('source',json.loads((path/'fix.json').read_text()))
                self.assertEqual(json.loads((path/'collector.status.json').read_text())['helper_error'],'timeout')
            finally: done.set(); await task

class FusionStartupTests(unittest.IsolatedAsyncioTestCase):
    async def test_stop_during_launch_waits_out_deadline_and_sends_stop(self):
        import asyncio
        import types
        from unittest import mock
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); session = root/'run'; session.mkdir()
            (root/'source-config.json').write_text(json.dumps({'package':'org.locationbridge.source','helper_key':'11'*32}))
            times = []
            fake_client = types.SimpleNamespace(request_snapshot=lambda uid, op='snapshot': (times.append((op,time.monotonic())), {'running':False})[1])
            info = {'run_id':'run-test', 'session_dir':str(session)}
            async def fake_bounded(*args, timeout=5):
                if args[:2] == ('am','start'):
                    (session/'stop.json').write_text(json.dumps({'run_id':'run-test'}))
                return 0, b'', b''
            deadline = time.monotonic()+.2
            with mock.patch.object(service,'TASK',root), mock.patch.object(service,'bounded',fake_bounded), \
                 mock.patch.object(service,'boottime_ms',side_effect=lambda:int(time.monotonic()*1000)), \
                 mock.patch.object(service,'helper_start_deadline',return_value=int(deadline*1000)), \
                 mock.patch.dict(sys.modules, {'bridge_fusion':fake_client}), \
                 mock.patch.object(asyncio,'create_subprocess_exec',side_effect=AssertionError('worker must not start')):
                args = types.SimpleNamespace(mode='fusion',transport='wifi',duration=90)
                await service.supervise(args,info)
            self.assertEqual([call[0] for call in times], ['stop'])
            self.assertGreaterEqual(times[0][1], deadline-.005)

class UsbLogTests(unittest.TestCase):
    BUSY = 'Could not set configuration 4: LIBUSB_ERROR_BUSY\nCould not claim interface 1\n'
    SUCCESS = 'Connected to v2.0 device 1\n'

    def test_busy_requires_claim_and_busy_without_success(self):
        self.assertTrue(service.usb_log_busy(self.BUSY))
        self.assertFalse(service.usb_log_busy('LIBUSB_ERROR_BUSY\n'))
        self.assertFalse(service.usb_log_busy(self.BUSY + self.SUCCESS))
        self.assertFalse(service.usb_log_busy('Could not claim interface 1\n'))

    def test_old_history_and_fallback_success(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/'usbmuxd.log'; path.write_text(self.BUSY)
            position = service.usb_log_position(path)
            with path.open('a') as log: log.write(self.SUCCESS)
            self.assertFalse(service.usb_log_busy(service.usb_current_log(path, position)))
            with path.open('a') as log: log.write(self.BUSY)
            self.assertFalse(service.usb_log_busy(service.usb_current_log(path, position)))

    def test_rotation_truncation_and_bound(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/'usbmuxd.log'; path.write_text('history'*30)
            position = service.usb_log_position(path)
            path.write_text(self.BUSY + 'x'*200)
            self.assertTrue(service.usb_log_busy(service.usb_current_log(path, position)))
            path.unlink(); path.write_text(self.BUSY)
            self.assertTrue(service.usb_log_busy(service.usb_current_log(path, position)))
            path.write_text('z'*70000 + self.BUSY)
            self.assertLessEqual(len(service.usb_current_log(path, position).encode()), 65536)

    def test_new_claim_failure_stops_before_worker_launch(self):
        import asyncio
        import types
        from unittest import mock
        async def run():
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp); session = root/'run'; session.mkdir()
                log = root/'usbmuxd.log'; log.write_text('older successful history\n')
                info = {'run_id':'run-'+'a'*32,'session_dir':str(session),'mode':'hybrid','transport':'usb'}
                proc = mock.Mock(returncode=None, wait=mock.AsyncMock())
                async def bounded(*args, **kwargs):
                    if args[:2] == ('termux-usb','-l'): return 0,b'["/dev/bus/usb/001/002"]',b''
                    return 0,b'',b''
                async def launch(*args, **kwargs):
                    with log.open('a') as output: output.write(self.BUSY)
                    return proc
                with mock.patch.object(service,'TASK',root), mock.patch.object(service,'APP',root), \
                     mock.patch.object(service,'bounded',bounded), mock.patch.object(service,'prepare_socket'), \
                     mock.patch.object(Path,'is_socket',return_value=True), \
                     mock.patch.object(asyncio,'create_subprocess_exec',side_effect=launch) as spawned:
                    await service.supervise(types.SimpleNamespace(mode='hybrid',transport='usb',duration=90,udid='test'),info)
                self.assertEqual(spawned.call_count,1)
                self.assertEqual(json.loads((session/'final.status.json').read_text())['issue'], 'usb_busy')
        asyncio.run(run())

    def test_auto_falls_back_after_usb_authorization_or_identity_failure(self):
        import asyncio
        import types
        from unittest import mock
        import bridge_usb

        async def run(denied):
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp); session = root / 'run'; session.mkdir()
                info = {'run_id': 'run-' + 'a'*32, 'session_dir': str(session),
                        'mode': 'hybrid', 'transport': 'none', 'udids': ['selected']}
                (root / 'source-config.json').write_text(json.dumps(
                    {'package': 'org.locationbridge.source', 'helper_key': '11'*32}))
                calls = []
                async def bounded(*args, **kwargs):
                    if '--probe-usb' in args:
                        calls.append(('probe', args[args.index('--identifier') + 1]))
                        return 3, b'', b''
                    return 0, b'', b''
                async def launch(*args, **kwargs):
                    if args[0] == 'termux-usb':
                        return types.SimpleNamespace(returncode=1 if denied else 0)
                    calls.append(('worker', args[args.index('--transport') + 1],
                                  args[args.index('--identifier') + 1]))
                    service.atomic_json(session / 'worker.state.json',
                                        {'run_id': info['run_id'], 'clear_pending': False})
                    return types.SimpleNamespace(returncode=0)
                with mock.patch.object(service, 'TASK', root), mock.patch.object(service, 'APP', root), \
                     mock.patch.object(service, 'bounded', bounded), mock.patch.object(service, 'prepare_socket'), \
                     mock.patch.object(Path, 'is_socket', return_value=not denied), \
                     mock.patch.object(bridge_usb, 'request', return_value={'devices': ['/dev/bus/usb/001/002']}), \
                     mock.patch.object(asyncio, 'create_subprocess_exec', launch):
                    result = await service.supervise(
                        types.SimpleNamespace(mode='hybrid', transport='auto', duration=90, udid='selected'), info)
                self.assertEqual(result, 0)
                expected = [] if denied else [('probe', 'selected')]
                self.assertEqual(calls, expected + [('worker', 'wifi', 'selected')])
                self.assertEqual(info['transport'], 'wifi')
        for denied in (False, True):
            with self.subTest(denied=denied):
                asyncio.run(run(denied))
