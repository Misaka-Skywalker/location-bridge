#!/data/data/com.termux/files/usr/bin/python
"""Local Termux supervisor for the Location Bridge worker."""
import argparse
import asyncio
from collections import deque
import contextlib
from copy import deepcopy
import fcntl
import json
import hashlib
import hmac
import math
import os
from pathlib import Path
import re
import signal
import shutil
import socket
import stat
import subprocess
import sys
import time
import uuid

import bridge_group
from bridge_group import atomic_json, read_json
from bridge_targets import canonical_udid, catalog

TASK = Path(os.environ.get('LOCATION_BRIDGE_DIR', str(Path.home() / 'location-bridge')))
APP = TASK / 'service'
NEMO_CONNECT_TIMEOUT = 60
REPLACE_STOP_TIMEOUT = 50
REPLACE_FAILED = 30
STOP_SESSION_CHANGED = 31
RUN_ID = re.compile(r'run-[0-9a-f]{32}')


def target_udid(explicit=None, config_path=None):
    """Select exactly one explicitly configured device for either transport."""
    if explicit is None:
        path = config_path or TASK / 'bridge-config.json'
        try:
            with open(path, encoding='utf-8') as config_file:
                config = json.load(config_file)
        except (OSError, ValueError) as exc:
            raise ValueError('请通过 --udid 参数或本地 bridge-config.json 指定目标设备。') from exc
        if not isinstance(config, dict):
            raise ValueError('bridge-config.json 必须是 JSON 对象。')
        explicit = config.get('udid')
    if not bridge_group.valid_udid(explicit):
        raise ValueError('设备 UDID 无效。')
    return explicit


def selected_udids(values):
    if not 0 < len(values) <= bridge_group.MAX_TARGETS:
        raise ValueError(f'最多可选择 {bridge_group.MAX_TARGETS} 台目标设备。')
    selected = [target_udid(value) for value in values]
    selected = [canonical_udid(udid) or udid for udid in selected]
    if len(set(selected)) != len(selected):
        raise ValueError('目标设备不能重复。')
    return selected


def elapsed_time():
    # Same kernel boot clock in native Termux and PRoot; includes device sleep.
    if hasattr(time, 'CLOCK_BOOTTIME'):
        return time.clock_gettime(time.CLOCK_BOOTTIME)
    return time.monotonic()  # Desktop tests; these clocks coincide without suspend.


def fusion_key(config):
    if (not isinstance(config, dict) or config.get('package') != 'org.locationbridge.source'
            or not isinstance(config.get('helper_key'), str) or not re.fullmatch(r'[0-9a-f]{64}', config['helper_key'])):
        raise ValueError('无法验证定位助手身份，请先安装定位助手并运行配置脚本。')
    return config['helper_key']


def number(value, name, low, high):
    if isinstance(value, bool) or not isinstance(value, (float, int)) or not math.isfinite(value) or not low <= value <= high:
        raise ValueError('invalid ' + name)
    return value


def parse_location(raw, run_id, sequence, now, provider, command_elapsed=0):
    if provider not in ('gps', 'network') or not isinstance(raw, dict) or raw.get('provider') != provider:
        raise ValueError('requested provider mismatch')
    return {'run_id': run_id, 'sequence': sequence, 'source': provider,
            'latitude': number(raw.get('latitude'), 'latitude', -90, 90),
            'longitude': number(raw.get('longitude'), 'longitude', -180, 180),
            'accuracy_m': number(raw.get('accuracy'), 'accuracy', 0, 1e9),
            'received_monotonic': now,
            # Count the whole command duration as a conservative upper bound on
            # API-to-CLI delay. Slow initial acquisitions may be rejected.
            'age_at_receive_ms': number(raw.get('elapsedMs'), 'elapsedMs', 0, 1e12) +
                1000 * number(command_elapsed, 'command_elapsed', 0, 600)}


def parse_gps(raw, run_id, sequence, now, command_elapsed=0):
    return parse_location(raw, run_id, sequence, now, 'gps', command_elapsed)


def fix_age_seconds(fix, now):
    return now - fix['received_monotonic'] + fix['age_at_receive_ms'] / 1000


class FixArbiter:
    def __init__(self, run_id):
        self.run_id = run_id
        self.latest = {}
        self.emitted = {}
        self.sequence = 0

    def update(self, provider, fix):
        if provider not in ('gps', 'network') or fix['source'] != provider or fix['run_id'] != self.run_id:
            raise ValueError('invalid provider')
        self.latest[provider] = fix

    def select(self, now):
        for provider in ('gps', 'network'):
            fix = self.latest.get(provider)
            if fix is None: continue
            age = fix_age_seconds(fix, now)
            if not math.isfinite(age) or not 0 <= age <= 10: continue
            token = fix['sequence']
            if self.emitted.get(provider) == token: return None
            self.sequence += 1
            self.emitted[provider] = token
            return dict(fix, sequence=self.sequence)
        return None


def track_index(elapsed, duration):
    return min(duration, max(0, math.floor(elapsed)))


def track_done(elapsed, duration):
    return elapsed >= duration + 5


def track_point(index, duration):
    # Smooth closed ellipse, followed by a five-second hold at the west point.
    theta = 2 * math.pi * min(1, max(0, index / duration))
    return 30.5700 + .0150 * math.sin(theta), 104.0800 - .0200 * math.cos(theta)


def nemo_point(index, duration):
    # NOAA Point Nemo, with bearings increasing clockwise from true north.
    lat, lon = map(math.radians, (-(48 + 52.6 / 60), -(123 + 23.6 / 60)))
    distance = 1852 / 6371008.8
    bearing = 2 * math.pi * (index % duration) / duration
    destination_lat = math.asin(math.sin(lat) * math.cos(distance) +
                                math.cos(lat) * math.sin(distance) * math.cos(bearing))
    destination_lon = lon + math.atan2(math.sin(bearing) * math.sin(distance) * math.cos(lat),
                                      math.cos(distance) - math.sin(lat) * math.sin(destination_lat))
    return math.degrees(destination_lat), math.degrees(destination_lon)


def normalize_final_worker_state(run_id, value):
    return value if isinstance(value, dict) and value.get('run_id') == run_id else {}


def current():
    value = read_json(APP / 'current.json')
    if not isinstance(value, dict): return None
    run_id = value.get('run_id', '')
    if not RUN_ID.fullmatch(str(run_id)): return None
    if value.get('session_dir') != str(APP / run_id): return None
    return value


def lock_file():
    APP.mkdir(parents=True, exist_ok=True, mode=0o700)
    os.chmod(APP, 0o700)
    return (APP / 'service.lock').open('a+')


@contextlib.contextmanager
def selection_lock(*, read_only=False):
    # Serialize publishing a new run with selecting which run to stop.
    path = APP / 'selection.lock'
    if read_only:
        try:
            lock = path.open('rb')
        except FileNotFoundError:
            yield
            return
    else:
        APP.mkdir(parents=True, exist_ok=True, mode=0o700)
        lock = path.open('a+')
    with lock:
        fcntl.flock(lock, fcntl.LOCK_SH if read_only else fcntl.LOCK_EX)
        yield


def running():
    try:
        with (APP / 'service.lock').open('rb') as lock:
            fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
    except BlockingIOError:
        return True
    except FileNotFoundError:
        pass
    return False


def active_supervisor(info):
    """Identify the run holding the service lock, which setup can also acquire."""
    lease = Path(info['session_dir']) / 'supervisor.lock'
    try:
        with lease.open('rb') as lock:
            fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
        return False
    except BlockingIOError:
        return True
    except FileNotFoundError:
        # Older single-target supervisors did not hold a session lease.
        pid = info.get('pid')
        final = bridge_group.run_record(lease.parent / 'final.status.json', info['run_id'])
        if type(pid) is not int or pid <= 0 or final:
            return False
        try:
            command = (Path('/proc') / str(pid) / 'cmdline').read_bytes().split(b'\0')
        except OSError:
            return False
        return command[1:3] == [os.fsencode(TASK / 'bridge_service.py'), b'start']
    except OSError:
        return False


def target_store():
    return APP / 'target-clear'


def remove_session_fix(session):
    # A kill between writing and renaming an atomic_json file can leave its temporary copy.
    try:
        (session / 'fix.json').unlink(missing_ok=True)
        for path in session.glob('.fix.json.*'):
            if re.fullmatch(r'\.fix\.json\.[0-9a-f]{32}', path.name):
                path.unlink(missing_ok=True)
    except OSError:
        print('未能删除会话的临时定位文件，下次启动时将重试。', file=sys.stderr)


def prune_abandoned_fixes():
    """Called only while holding the service lock, including for pre-lease runs."""
    for session in APP.glob('run-*'):
        if not RUN_ID.fullmatch(session.name) or session.is_symlink() or not session.is_dir():
            continue
        try:
            with (session / 'supervisor.lock').open('rb') as lock:
                fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
                remove_session_fix(session)
        except FileNotFoundError:
            remove_session_fix(session)
        except BlockingIOError:
            continue
        except OSError:
            print('无法检查旧会话的临时定位文件，下次启动时将重试。', file=sys.stderr)


def legacy_pending_targets(info):
    if not info or info.get('clear_tracking') is True:
        return set()
    run_id = info['run_id']
    return {bridge_group.target_key(udid)
            for udid, directory in bridge_group.target_sessions(info).items()
            if bridge_group.run_record(directory / 'final.status.json', run_id).get('clear_pending') is not False}


def preserve_legacy_cleanup(info):
    # The old format recorded cleanup only inside the current session.
    for udid in legacy_pending_targets(info):
        bridge_group.write_clear_pending(target_store(), udid, True)


def target_snapshot():
    """Read the active run ID and target states without contacting devices."""
    with selection_lock(read_only=True):
        info = current()
        pending = bridge_group.pending_targets(target_store())
        if info is None:
            return None, dict.fromkeys(sorted(pending), 'clear_pending')
        alive = running() and active_supervisor(info)
        session = Path(info['session_dir'])
        run_id = info['run_id']
        stopping = bridge_group.stop_requested(session, run_id)
        now = elapsed_time()
        states = dict.fromkeys(sorted(pending), 'clear_pending')
        for udid, directory in bridge_group.target_sessions(info).items():
            key = bridge_group.target_key(udid)
            clear_pending = key in pending if info.get('clear_tracking') is True or key in pending else None
            states[key] = bridge_group.target_state(directory, run_id, alive, stopping, now, clear_pending)
    return run_id if alive else None, states


def target_states():
    return target_snapshot()[1]


def nemo_result(info, duration, completed, cancelled, final):
    directories = list(bridge_group.target_sessions(info).values())
    run_id = info['run_id']
    confirmed = 0
    if completed:
        for directory in directories:
            state = bridge_group.run_record(directory / 'worker.state.json', run_id)
            marker = final if len(directories) == 1 else bridge_group.run_record(
                directory / 'final.status.json', run_id)
            if (marker.get('phase') == 'stopped' and marker.get('clear_pending') is False
                    and state.get('state') == 'stopped' and state.get('clear_pending') is False
                    and state.get('last_sequence') == duration + 1 and state.get('test_ack_count') == duration + 1):
                confirmed += 1
    if cancelled:
        result = 'cancelled'
    elif directories and confirmed == len(directories):
        result = 'passed'
    elif confirmed:
        result = 'partial'
    else:
        result = 'failed'
    return {'result': result, 'confirmed': confirmed, 'total': len(directories)}


def stored_link_test(info, marker):
    test = marker.get('link_test')
    if info.get('route') != 'nemo' or not isinstance(test, dict):
        return None
    result, confirmed, total = test.get('result'), test.get('confirmed'), test.get('total')
    if (result not in ('passed', 'partial', 'failed', 'cancelled') or type(confirmed) is not int
            or type(total) is not int or not 0 <= confirmed <= total
            or not 1 <= total <= bridge_group.MAX_TARGETS):
        return None
    return {'result': result, 'confirmed': confirmed, 'total': total}


def usb_log_position(path):
    """Mark the existing log so failures from an earlier run are ignored."""
    try:
        with path.open('rb') as log:
            info = os.fstat(log.fileno())
            log.seek(max(0, info.st_size - 64))
            anchor = log.read(min(info.st_size, 64))
            return (info.st_dev, info.st_ino, info.st_size, anchor)
    except FileNotFoundError:
        return None


def usb_current_log(path, position, limit=65536):
    """Read only bounded new bytes, including after rotation or truncation."""
    try:
        with path.open('rb') as log:
            info = os.fstat(log.fileno())
            start = 0
            if position and (info.st_dev, info.st_ino) == position[:2] and info.st_size >= position[2]:
                log.seek(max(0, position[2] - len(position[3])))
                if log.read(len(position[3])) == position[3]:
                    start = position[2]
            log.seek(max(start, info.st_size - limit))
            return log.read(limit).decode('utf-8', 'replace')
    except FileNotFoundError:
        return ''


def usb_log_busy(text):
    """A final claim failure with BUSY is actionable unless a connection succeeded."""
    if 'Connected to v2.0 device' in text:
        return False
    busy = text.find('LIBUSB_ERROR_BUSY')
    if busy < 0:
        return False
    return ('Could not claim interface' in text[busy:] or
            'Cannot find device entry while removing USB device' in text[busy:])


def usb_exited_with_error(returncode):
    return returncode is not None and returncode != 0


def worker_launcher(bind, env):
    return ['proot-distro','login','--isolated','--bind',f'{TASK}:/mnt/lb',*bind,'lb-python','--','env',*env,
            '/opt/location-bridge/bin/python','/mnt/lb/bridge_worker.py']


def describe_worker(state, fix, now, collector=None):
    from bridge_status import last_fix_age_ms
    labels = {'waiting':'等待中', 'running':'运行中', 'stale':'样本过期',
              'reconnecting':'正在重连', 'stopped':'已停止', 'error':'错误'}
    state_label = labels.get(state.get('state'), '未知')
    connected = state.get('connected')
    connection = '已连接' if connected is True else '未连接' if connected is False else '未知'
    pending = state.get('clear_pending')
    clear = '待确认' if pending is True else '无待清除' if pending is False else '未知'
    seq = state.get('last_sequence')
    seq_text = str(seq) if isinstance(seq, int) and not isinstance(seq, bool) else '无'
    age_ms = last_fix_age_ms(state, fix, now)
    age = '未知' if age_ms is None else f'{age_ms / 1000:.1f}秒'
    error = state.get('last_error')
    source = state.get('last_source')
    accuracy = state.get('last_accuracy_m')
    sources = ('gps', 'network', 'fused', 'test', 'inertial', 'ble_lns')
    if source not in sources: source, accuracy = '未知', None
    if source == 'ble_lns': source = '外部定位'
    if isinstance(accuracy, bool) or not isinstance(accuracy, (int, float)) or not math.isfinite(accuracy) or accuracy < 0:
        accuracy_text = '未知'
    else: accuracy_text = f'{accuracy:.1f}米'
    prediction = ''
    if source == 'inertial':
        source = '惯性推算'
        accuracy_text = '模型误差估计 ' + accuracy_text
        predicted = state.get('last_prediction_age_ms')
        if type(predicted) in (int, float) and math.isfinite(predicted) and predicted >= 0:
            prediction = f'；锚点预测时长：{predicted / 1000:.1f}秒'
    errors = []
    if isinstance(collector, dict) and isinstance(collector.get('providers'), dict):
        for provider in ('gps', 'network'):
            item = collector['providers'].get(provider)
            if isinstance(item, dict) and item.get('error') in ('timeout', 'command_unavailable', 'command_failed', 'invalid_response', 'invalid_sample', 'stale_sample'):
                errors.append(f"{provider}:{item['error']}")
    helper = ''
    if isinstance(collector, dict) and 'helper_error' in collector:
        allowed = {'unavailable','invalid_response','authentication_failed',
                   'timeout','no_fresh_sample','stopped','protocol_error','invalid_sample'}
        issue = collector.get('helper_error')
        helper = '；定位助手：' + (issue if issue in allowed else '正常' if issue is None else '响应异常')
    selection_text = ''
    if isinstance(collector, dict) and isinstance(collector.get('selection'), dict):
        choice = collector['selection']
        reason = choice.get('reason')
        if isinstance(reason, str) and re.fullmatch(r'[a-z_]{1,64}', reason):
            selection_text = f'；选源：{reason}'
            for key, label in (('rejected_count','拒绝'), ('switch_count','切换')):
                value = choice.get(key)
                if type(value) is int and 0 <= value <= 1_000_000_000:
                    selection_text += f' {label}:{value}'
    return f'工作：{state_label}；连接：{connection}；来源：{source}；精度：{accuracy_text}；样本估计年龄：{age}；序号：{seq_text}；清除：{clear}；错误：{str(error)[:100] if error else "无"}；采集错误：{",".join(errors) if errors else "无"}{helper}{selection_text}{prediction}'


async def publish_status(view, key):
    from bridge_status import encode
    try:
        payload,signature=encode(view,key)
        await bounded('am','broadcast','--user','0','--receiver-foreground','-a',
            'org.locationbridge.source.BRIDGE_STATUS','-n','org.locationbridge.source/.BridgeStatusReceiver',
            '--es','payload',payload,'--es','signature',signature,timeout=2)
    except (OSError, ValueError, asyncio.TimeoutError):
        pass


def status(expected_stopped_run=None):
    with selection_lock(read_only=True):
        info = current()
        locked = running()
        alive = bool(info and locked and active_supervisor(info))
        if expected_stopped_run is not None and (not info or info['run_id'] != expected_stopped_run or alive):
            return 0
        pending = bridge_group.pending_targets(target_store())
        if not alive:
            pending.update(legacy_pending_targets(info))
        if expected_stopped_run is not None:
            # Keep the run pinned until its terminal report has been sent.
            return report_status(info, locked, alive, pending)
    return report_status(info, locked, alive, pending)


def report_status(info, locked, alive, pending):
    from bridge_status import make_status, brief
    busy = locked and not alive
    if busy:
        print('桥接环境正被占用，请稍后重试。', file=sys.stderr)
    now=elapsed_time()
    if info is None:
        info={'run_id':None,'mode':'none','transport':'none'}
        view=make_status(info,{},None,phase='not_started',issue='none',now=now,utc_ms=int(time.time()*1000))
        if pending:
            view['clear_pending'] = True
            view['issue'] = 'clear_unconfirmed'
        print('桥接：未启动')
        print(brief(view))
    else:
        session=Path(info['session_dir'])
        state=bridge_group.combined_worker(info, now)
        fix=read_json(session/'fix.json')
        marker=read_json(session/'final.status.json') if not alive else None
        valid_marker=(isinstance(marker,dict) and marker.get('run_id')==info['run_id']
                      and marker.get('phase') in ('stopped','error')
                      and marker.get('issue') in ('none','worker_error','clear_unconfirmed','bridge_error','usb_missing','usb_role_failed','usb_permission','usb_busy')
                      and type(marker.get('clear_pending')) is bool
                      and (marker['phase'] != 'stopped' or (marker['clear_pending'] is False and marker['issue']=='none')))
        if alive:
            phase = 'stopping' if bridge_group.stop_requested(session, info['run_id']) else 'connecting'
            issue = 'none'
        elif valid_marker: phase,issue=marker['phase'],marker['issue']
        else: phase,issue='unknown','bridge_error' if info.get('clear_tracking') is True else 'clear_unconfirmed'; state={}; fix=None
        view=make_status(info,state,fix,phase=phase,issue=issue,now=now,utc_ms=int(time.time()*1000))
        if valid_marker:
            view['clear_pending'] = marker['clear_pending']
            view['issue'] = marker['issue']
            link_test = stored_link_test(info, marker)
            if link_test is not None:
                view['link_test'] = link_test
        current_targets = {bridge_group.target_key(udid) for udid in bridge_group.target_sessions(info)}
        if pending & current_targets:
            view['clear_pending'] = True
            if not alive:
                view['issue'] = 'clear_unconfirmed'
        elif not alive and info.get('clear_tracking') is True:
            view['clear_pending'] = False
            if view['issue'] == 'clear_unconfirmed':
                view['issue'] = 'bridge_error'
        mode={'gps':'真实 GPS','hybrid':'混合定位','fusion':'系统融合定位','test':'模拟轨迹'}.get(info['mode'],'未知')
        bridge='运行中' if alive else '已停止' if valid_marker and phase=='stopped' else '异常' if valid_marker else '状态未知'
        print(f"桥接：{bridge}；模式：{mode}；连接：{info['transport'].upper()}")
        print(brief(view))
        log = session if len(bridge_group.target_sessions(info)) > 1 else session / 'worker.log'
        print(f"清除：{ '待确认' if view['clear_pending'] is True else '无待清除' if view['clear_pending'] is False else '未知' }；日志：{log}")
        if pending - current_targets:
            print('另有历史目标设备的模拟位置待确认清除。')
    try: key=fusion_key(read_json(TASK/'source-config.json'))
    except ValueError: return int(busy)
    asyncio.run(publish_status(view,key))
    return int(busy)


def stop(udids=None, expected_run=None):
    with selection_lock():
        info = current()
        if expected_run is not None and (not info or info['run_id'] != expected_run):
            print('桥接会话已变化，请重新选择要断开的设备。', file=sys.stderr)
            return STOP_SESSION_CHANGED
        locked = running()
        alive = bool(info and locked and active_supervisor(info))
        if locked and not alive:
            print('桥接环境正被占用，请稍后重试。', file=sys.stderr)
            return 1
        if not info:
            print('服务当前未运行；若上次异常退出，请检查模拟位置的清除状态。')
            return 1 if udids else 0
        session = Path(info['session_dir'])
        run_id = info['run_id']
        sessions = bridge_group.target_sessions(info)
        if udids and any(udid not in sessions for udid in udids):
            print('指定的目标设备不在当前桥接会话中。', file=sys.stderr)
            return 1
        selected = [sessions[udid] for udid in udids] if udids else [session]
        if alive:
            for directory in selected:
                if not bridge_group.run_record(directory / 'final.status.json', run_id):
                    bridge_group.request_stop(directory, run_id)
        wait_for_run = (not udids or len(sessions) <= 1) or all(
            bridge_group.stop_requested(directory, run_id)
            or bridge_group.run_record(directory / 'final.status.json', run_id)
            for directory in sessions.values())
    # A last-target stop also waits for collector and wake-lock cleanup.
    for _ in range(500):
        current_info = current()
        same_run = current_info is not None and current_info['run_id'] == run_id
        alive = same_run and running() and active_supervisor(current_info)
        markers = [bridge_group.run_record(directory / 'final.status.json', run_id)
                   for directory in selected]
        if not alive or (all(markers) and not wait_for_run):
            cleared = all(marker.get('phase') == 'stopped' and marker.get('clear_pending') is False
                          for marker in markers)
            if cleared:
                print('停止请求已完成。')
            else:
                print('无法确认模拟位置清除命令是否送达，请检查目标设备。', file=sys.stderr)
            # The supervisor may have exited before Android received its final broadcast.
            if same_run and not alive:
                status(expected_stopped_run=run_id)
            return 0 if cleared else 1
        time.sleep(.1)
    print('停止过程仍在清理中，请稍后查看状态。', file=sys.stderr)
    return 1


def replacement_run(run_id):
    info = current()
    if info is None or info['run_id'] != run_id:
        raise ValueError('当前桥接状态已变化，请重新选择测试设备。')
    return info


def replacement_error(message):
    print(str(message), file=sys.stderr)
    return REPLACE_FAILED


def check_replacement_cleanup(info):
    targets = bridge_group.target_sessions(info)
    for directory in {Path(info['session_dir']), *targets.values()}:
        marker = bridge_group.run_record(directory / 'final.status.json', info['run_id'])
        if marker.get('phase') not in ('stopped', 'error') or marker.get('clear_pending') is not False:
            raise ValueError('旧桥接的模拟位置清除状态待确认，无法开始链路测试。')
    if any(bridge_group.clear_pending(target_store(), udid) for udid in targets):
        raise ValueError('有设备的模拟位置清除状态待确认，无法开始链路测试。')


def prepare_replacement(run_id):
    """Stop the confirmed session and wait for its workers to clear and exit."""
    deadline = elapsed_time() + REPLACE_STOP_TIMEOUT
    requested = False
    while elapsed_time() < deadline:
        with selection_lock():
            info = replacement_run(run_id)
            session = Path(info['session_dir'])
            alive = running()
            if alive and not active_supervisor(info):
                # The old supervisor might have exited between the two probes.
                alive = running()
                if alive:
                    raise ValueError('桥接环境正被占用，请稍后重新选择测试设备。')
            if not alive:
                check_replacement_cleanup(info)
                return
            if not requested:
                bridge_group.request_stop(session, run_id)
                requested = True
        remaining = deadline - elapsed_time()
        if remaining > 0:
            time.sleep(min(.1, remaining))
    raise ValueError('等待旧桥接停止超时，无法开始链路测试。')


def prepare_socket(path):
    if not os.path.lexists(path): return
    if not stat.S_ISSOCK(os.lstat(path).st_mode): raise RuntimeError('USB socket 路径已被非 socket 文件占用。')
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(2)
        try: sock.connect(str(path))
        except (ConnectionRefusedError, FileNotFoundError):
            with contextlib.suppress(FileNotFoundError): path.unlink()
        else: raise RuntimeError('已有 USB 服务占用 socket，无法覆盖。')


async def bounded(*args, timeout=5):
    proc = await asyncio.create_subprocess_exec(*args, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE, start_new_session=True)
    try:
        out, err = await asyncio.wait_for(proc.communicate(), timeout)
    except (asyncio.TimeoutError, asyncio.CancelledError):
        with contextlib.suppress(ProcessLookupError): os.killpg(proc.pid, signal.SIGKILL)
        await proc.communicate()
        raise
    return proc.returncode, out, err


async def collect_locations(session, run_id, done, providers):
    arbiter = FixArbiter(run_id)
    records = {p: {'provider':p, 'last_success_monotonic':None, 'accuracy_m':None,
                   'error':None, 'command_elapsed':None, 'attempts':0} for p in providers}
    def write_status():
        atomic_json(session / 'collector.status.json', {'run_id':run_id, 'providers':records})

    async def provider_loop(provider):
        sample_id = 0
        record = records[provider]
        while not done.is_set():
            started = elapsed_time()
            record['attempts'] += 1
            record['error'] = None
            write_status()
            error = None
            try:
                code, out, _ = await bounded('termux-location', '-p', provider, '-r', 'once', timeout=45)
                now = elapsed_time()
                if code: raise RuntimeError('command_failed')
                try: raw = json.loads(out)
                except (ValueError, UnicodeError): raise ValueError('invalid_response') from None
                try: fix = parse_location(raw, run_id, sample_id + 1, now, provider, now - started)
                except ValueError: raise ValueError('invalid_sample') from None
                if fix_age_seconds(fix, now) > 10: raise ValueError('stale_sample')
                sample_id += 1
                arbiter.update(provider, fix)
                record.update(last_success_monotonic=now, accuracy_m=fix['accuracy_m'])
            except asyncio.TimeoutError:
                error = 'timeout'
            except OSError:
                error = 'command_unavailable'
            except (RuntimeError, ValueError) as exc:
                error = str(exc) if str(exc) in ('command_failed', 'invalid_response', 'invalid_sample', 'stale_sample') else 'invalid_sample'
            record['error'] = error
            record['command_elapsed'] = elapsed_time() - started
            write_status()
            try: await asyncio.wait_for(done.wait(), 15 if error else 1)
            except asyncio.TimeoutError: pass

    tasks = [asyncio.create_task(provider_loop(provider)) for provider in providers]
    write_status()
    try:
        while not done.is_set():
            fix = arbiter.select(elapsed_time())
            if fix is not None: atomic_json(session / 'fix.json', fix)
            try: await asyncio.wait_for(done.wait(), .2)
            except asyncio.TimeoutError: pass
    finally:
        for task in tasks: task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)


async def generate_track(session, run_id, duration, done, info=None):
    while not done.is_set():
        state = bridge_group.combined_worker(info, elapsed_time()) if info else (
            read_json(session / 'worker.state.json') or {})
        if state.get('run_id') == run_id and state.get('connected'): break
        try: await asyncio.wait_for(done.wait(), .25)
        except asyncio.TimeoutError: pass
    if done.is_set(): return
    start = elapsed_time(); last = -1; seq = 0
    while not done.is_set():
        now = elapsed_time(); elapsed = now - start
        if track_done(elapsed, duration):
            atomic_json(session / 'stop.json', {'run_id':run_id})
            return
        tick = math.floor(elapsed)
        if tick != last:
            lat, lon = track_point(track_index(elapsed, duration), duration)
            seq += 1
            atomic_json(session / 'fix.json', {'run_id':run_id, 'sequence':seq, 'source':'test', 'latitude':lat, 'longitude':lon, 'accuracy_m':0, 'received_monotonic':now, 'age_at_receive_ms':0})
            last = tick
        try: await asyncio.wait_for(done.wait(), .1)
        except asyncio.TimeoutError: pass


async def generate_nemo_track(info, duration, done):
    session = Path(info['session_dir'])
    run_id = info['run_id']
    directories = bridge_group.target_sessions(info).values()
    def running_track():
        return not done.is_set() and not bridge_group.stop_requested(session, run_id)

    deadline = elapsed_time() + NEMO_CONNECT_TIMEOUT
    while running_track():
        now = elapsed_time()
        active = [bridge_group.run_record(path / 'worker.state.json', run_id) for path in directories
                  if not bridge_group.stop_requested(path, run_id)]
        ready = sum(state.get('connected') is True and state.get('clear_pending') is False
                    and bridge_group.fresh(state, now) for state in active)
        if ready and ready == len(active):
            break
        if now >= deadline:
            if ready:
                break
            bridge_group.request_stop(session, run_id)
            return 'connect_timeout'
        try: await asyncio.wait_for(done.wait(), .1)
        except asyncio.TimeoutError: pass

    start = elapsed_time()
    last_index = None
    while running_track():
        now = elapsed_time()
        elapsed = now - start
        if track_done(elapsed, duration):
            bridge_group.request_stop(session, run_id)
            return 'complete'
        index = track_index(elapsed, duration)
        if index != last_index:
            latitude, longitude = nemo_point(index, duration)
            atomic_json(session / 'fix.json', {
                'run_id': run_id, 'sequence': index + 1, 'source': 'test', 'route': 'nemo',
                'latitude': latitude, 'longitude': longitude, 'accuracy_m': 0,
                'received_monotonic': now, 'age_at_receive_ms': 0})
            last_index = index
        try: await asyncio.wait_for(done.wait(), .1)
        except asyncio.TimeoutError: pass


class FusionOrder:
    # Providers may report on different schedules. Keep a high-water mark for
    # each source on the shared boot clock, including across helper restarts.
    def __init__(self): self.last_elapsed = {}
    def newer(self, source, elapsed):
        return type(elapsed) is int and elapsed > self.last_elapsed.get(source, 0)
    def accept(self, source, elapsed):
        if not self.newer(source, elapsed): return False
        self.last_elapsed[source] = elapsed
        return True


def boottime_ms():
    return int(time.clock_gettime(time.CLOCK_BOOTTIME) * 1000)


def helper_start_deadline():
    return boottime_ms() + 8000


class DeliveryControls:
    """Track user actions independently of ordinary, uninterrupted source changes."""
    def __init__(self):
        self.stamps = {}
        self.issued = {}

    def withdrawals(self, raw):
        def fields(value):
            return value if isinstance(value, dict) else {}

        def advanced(key, stamp):
            limit = raw.get('elapsed_realtime_nanos')
            if not (type(stamp) is int and type(limit) is int and self.stamps.get(key, 0) < stamp <= limit):
                return False
            self.stamps[key] = stamp
            return True

        prefs = fields(raw.get('source_preferences'))
        rejected = fields(prefs.get('rejected'))
        times = fields(prefs.get('last_rejected_elapsed_realtime_nanos'))
        sources = {s for s in ('gps', 'fused', 'network', 'inertial')
                   if advanced(s, times.get(s)) or rejected.get(s) is True}
        external = fields(fields(raw.get('external')).get('selection'))
        if (advanced('ble_lns', external.get('last_manual_exclusion_elapsed_nanos'))
                or external.get('manual_excluded') is True):
            sources.add('ble_lns')
        inertial = fields(raw.get('inertial'))
        if inertial.get('enabled') is False:
            sources.add('inertial')
        alignment = inertial.get('last_reference_alignment_elapsed_realtime_nanos')
        if alignment is None and inertial.get('reference_aligned') is True and inertial.get('last_anchor_kind') == 'align_on_ref':
            alignment = inertial.get('last_anchor_elapsed_realtime_nanos')
        return sources, advanced('alignment', alignment)


async def collect_fusion(session, run_id, done, helper_key, client=None):
    from bridge_external import parse_external_bridge_fix

    if client is None:
        import bridge_fusion as client
    seen = set()
    recent = deque()
    sequence = 0
    order = FusionOrder()
    last_revocation = None
    revoked_through = 0
    current_source = None
    current_fix = None
    controls = DeliveryControls()
    held_external = None
    published = {}
    active_session = None
    native_sequence = -1
    previous_record = None
    last_report = float('-inf')
    measured_sources = ('gps', 'fused', 'network')
    def revoke(reason):
        nonlocal last_revocation, current_source, current_fix, held_external, revoked_through
        # A slow worker may still be inside set() when the next fix replaces
        # the tombstone. Carry this boundary forward for the rest of the run.
        revoked_through = sequence
        # Retain one tombstone until a new sample is accepted; never extend its age.
        if last_revocation != reason:
            atomic_json(session / 'fix.json', {'run_id':run_id, 'unavailable':True, 'reason':reason})
            last_revocation = reason
        if current_source is not None: published.pop(current_source, None)
        current_source = None
        current_fix = None
        held_external = None
    while not done.is_set():
        record = {'run_id':run_id, 'helper_error':None, 'providers':{}}
        started = elapsed_time()
        poll_interval = .25
        try:
            raw = await asyncio.to_thread(client.request_snapshot, helper_key)
            if isinstance(raw.get('sample'), dict) and raw['sample'].get('source') == 'inertial': poll_interval = .1
            now = elapsed_time()
            fix, token = client.parse_snapshot(raw, run_id, sequence + 1, now, now - started)
            session_id = raw.get('session_id')
            if active_session != session_id:
                if active_session is not None: revoke('no_fresh_sample')
                controls = DeliveryControls()
                published.clear()
                held_external = None
                native_sequence = -1
            active_session = session_id
            withdrawn, realigned = controls.withdrawals(raw)
            if realigned:
                withdrawn.update(controls.issued)
            boundary = revoked_through
            for source in withdrawn:
                boundary = max(boundary, controls.issued.pop(source, 0))
                published.pop(source, None)
                if source == 'ble_lns':
                    held_external = None
            if boundary > revoked_through:
                if current_fix is None or current_fix['sequence'] <= boundary:
                    revoke('reference_realigned' if realigned else 'source_rejected')
                else:
                    # Slow workers may still be sending the withdrawn source.
                    # Keep an unaffected newer fix at its original sequence and age.
                    revoked_through = boundary
                    current_fix = dict(current_fix, revoked_through=boundary)
                    atomic_json(session / 'fix.json', current_fix)
            native_token = token
            native_sequence_newer = (isinstance(native_token, tuple) and len(native_token) == 2
                                     and native_token[0] == session_id
                                     and type(native_token[1]) is int and native_token[1] > native_sequence)
            if native_sequence_newer: native_sequence = native_token[1]
            stamp = raw['sample']['elapsed_realtime_nanos'] if fix is not None else None
            # Check eligibility even while a phone measurement has priority.
            # Only an uninterrupted, unchanged BLE observation can resume.
            external = raw.get('external')
            external_fix = external_token = None
            resume_external = False
            if raw.get('running') and external is not None:
                try:
                    external_fix, external_token = parse_external_bridge_fix(
                        external, run_id, sequence + 1, now_utc_s=time.time(), now_boottime_s=now)
                except (ValueError, OverflowError):
                    pass
            if held_external:
                held_token, held_sample, held_fix = held_external
                if external_fix is None or external_token != held_token or external['sample'] != held_sample:
                    held_external = None
            if external_fix is not None and fix is None:
                external_stamp = external_fix['elapsed_realtime_nanos']
                if held_external:
                    resume_external = current_source != external_fix['source']
                    fix = dict(held_fix, sequence=sequence + 1)
                    token, stamp = external_token, external_stamp
                elif external_token not in seen and order.newer(external_fix['source'], external_stamp):
                    fix, token, stamp = external_fix, external_token, external_stamp
            # Only protocol metadata is persisted here; actual positions stay in fix.json.
            record['providers'] = raw.get('providers', {})
            selection = raw.get('selection')
            if isinstance(selection, dict):
                reason = selection.get('reason')
                selected = {}
                if isinstance(reason, str) and re.fullmatch(r'[a-z_]{1,64}', reason): selected['reason'] = reason
                for key in ('rejected_count', 'switch_count'):
                    value = selection.get(key)
                    if type(value) is int and 0 <= value <= 1_000_000_000: selected[key] = value
                if selected: record['selection'] = selected
            if fix is None:
                record['helper_error'] = 'no_fresh_sample' if raw.get('running') else 'stopped'
                revoke(record['helper_error'])
            else:
                source = fix['source']
                accepted = resume_external or (token not in seen and order.accept(source, stamp))
                if (not accepted and source in measured_sources and source in published
                        and current_source is not None and current_source != source
                        and token == native_token and native_sequence_newer and token not in seen):
                    old_stamp, old_fix = published[source]
                    age_limit = 5000 if source == 'fused' else 10000
                    matches = all(fix.get(k) == old_fix.get(k) for k in
                                  ('latitude', 'longitude', 'accuracy_m'))
                    if (stamp == old_stamp and matches and now >= old_fix['received_monotonic']
                            and old_fix['age_at_receive_ms'] + (now-old_fix['received_monotonic'])*1000 <= age_limit):
                        fix = old_fix.copy()
                        fix['sequence'] = sequence + 1
                        accepted = True
                if accepted:
                    sequence += 1
                    if not resume_external:
                        seen.add(token)
                        recent.append(token)
                        if len(recent) > 256: seen.discard(recent.popleft())
                    if revoked_through:
                        fix['revoked_through'] = revoked_through
                    atomic_json(session / 'fix.json', fix)
                    current_fix = fix.copy()
                    controls.issued[source] = sequence
                    last_revocation = None
                    current_source = source
                    if source in measured_sources:
                        published[source] = (stamp, fix.copy())
                    elif source == 'ble_lns':
                        held_external = (token, external['sample'].copy(), fix.copy())
                elif current_source != source:
                    # A superseded or withdrawn sample cannot restore forwarding.
                    revoke('no_fresh_sample')
            # Never refresh received time or sample age when polling the same sample.
        except (OSError, ValueError) as exc:
            issue = str(exc)
            record['helper_error'] = issue if issue in {'authentication_failed','timeout'} else 'unavailable' if isinstance(exc,OSError) or issue == 'socket_error' else 'invalid_response'
            revoke(record['helper_error'])
        # A heartbeat is enough when only the fix has changed. Never throttle
        # the position, withdrawal or error paths along with diagnostic data.
        if record != previous_record or started-last_report >= 1:
            atomic_json(session / 'collector.status.json', record)
            previous_record = deepcopy(record)
            last_report = started
        try: await asyncio.wait_for(done.wait(), poll_interval)
        except asyncio.TimeoutError: pass


async def supervise(args, info):
    session = Path(info['session_dir']); run_id = info['run_id']; done = asyncio.Event()
    target_sessions = bridge_group.target_sessions(info)
    multiple = len(target_sessions) > 1
    tracked = target_store() if info.get('clear_tracking') is True else None
    nemo = args.mode == 'test' and getattr(args, 'route', None) == 'nemo'
    route_outcome = link_test = None
    transport = args.transport
    auto_transport = transport == 'auto'
    if auto_transport: info['transport'] = 'none'
    worker = usb = collector = group = None
    helper_key = None
    helper_deadline = None
    helper_activated = False
    from bridge_status import make_status, encode, brief
    status_phase = 'connecting'
    status_issue = 'none'
    final_pending = None
    status_wakeup = asyncio.Event()
    status_key = None
    try: status_key = fusion_key(read_json(TASK / 'source-config.json'))
    except ValueError: pass
    def status_view():
        now = elapsed_time()
        state = bridge_group.combined_worker(info, now)
        fix = read_json(session / 'fix.json')
        view=make_status(info,state,fix,phase=status_phase,issue=status_issue,
                         now=now,utc_ms=int(time.time()*1000))
        if status_phase in ('stopped','error') and final_pending is not None:
            view['clear_pending'] = final_pending
            view['issue'] = status_issue
        if link_test is not None:
            view['link_test'] = link_test
        return view
    async def send_status():
        if status_key is None: return
        await publish_status(status_view(),status_key)
    async def status_loop():
        while not done.is_set():
            status_wakeup.clear()
            await send_status()
            try: await asyncio.wait_for(status_wakeup.wait(),2)
            except asyncio.TimeoutError: pass
    broadcaster = asyncio.create_task(status_loop()) if status_key else None
    final_phase = 'stopped'
    sock = session / 'mux.sock'
    usb_lease = None
    def set_state(message):
        atomic_json(session / 'supervisor.state.json', {'run_id':run_id, 'message':message, 'updated_monotonic':elapsed_time()})
        print(message, flush=True)
    loop = asyncio.get_running_loop()
    def request_stop(): bridge_group.request_stop(session, run_id)
    def stopped():
        if bridge_group.stop_requested(session, run_id):
            return True
        return multiple and all(bridge_group.stop_requested(path, run_id)
            or bridge_group.run_record(path / 'final.status.json', run_id)
            for path in bridge_group.target_sessions(info).values())

    async def finish_collection():
        nonlocal collector, route_outcome
        if collector is None:
            return
        if nemo and collector.done() and not collector.cancelled() and collector.exception() is None:
            route_outcome = collector.result()
        collector.cancel()
        await asyncio.gather(collector, return_exceptions=True)
        collector = None

    async def close_usb():
        nonlocal usb, usb_lease
        if usb_lease is not None:
            usb_lease.close()
            usb_lease = None
        if usb is not None and usb.returncode is None:
            try:
                await asyncio.wait_for(usb.wait(), 2)
            except asyncio.TimeoutError:
                with contextlib.suppress(ProcessLookupError):
                    usb.terminate()
                try: await asyncio.wait_for(usb.wait(), 5)
                except asyncio.TimeoutError:
                    with contextlib.suppress(ProcessLookupError): usb.kill()
                    await usb.wait()
        usb = None

    async def open_usb(devices):
        nonlocal usb, usb_lease, status_issue
        prepare_socket(sock)
        async def list_usb(timeout=15):
            code, out, _ = await bounded('termux-usb', '-l', timeout=timeout)
            try: devices = json.loads(out)
            except (ValueError, UnicodeError): raise RuntimeError('无法读取 USB 设备列表。') from None
            if code or not isinstance(devices, list): raise RuntimeError('无法读取 USB 设备列表。')
            return devices
        if devices is None: devices = await list_usb()
        if not devices and status_key:
            import bridge_usb
            status_issue = 'usb_role'; status_wakeup.set()
            set_state('正在检查 USB 控制权，请保持目标设备处于连接状态。')
            try:
                role = await bridge_usb.request(status_key, stop_requested=stopped)
            except InterruptedError:
                raise
            except (OSError, ValueError, asyncio.TimeoutError):
                status_issue = 'usb_role_failed'
                raise RuntimeError('无法检查 USB 控制权；请打开定位助手并检查 USB 连接。') from None
            atomic_json(session / 'usb-role.json', role)
            if role['result'] != 'host' or role['data_role'] != 'host':
                status_issue = 'usb_permission' if role['result'] == 'permission_required' else 'usb_role_failed'
                if role['result'] == 'permission_required':
                    raise RuntimeError('USB 自动纠正未获得授权；请在电脑上为定位助手一次性授予 DUMP 权限，或在系统 USB 设置中手动选择由本机控制。')
                raise RuntimeError('无法切换 USB 控制权；请检查数据线、OTG 和系统 USB 设置。')
            set_state('USB 主机角色已就绪，正在等待识别设备。')
            end = asyncio.get_running_loop().time() + 5
            while not devices and asyncio.get_running_loop().time() < end:
                if stopped(): raise InterruptedError('已停止')
                remaining = end - asyncio.get_running_loop().time()
                try: devices = await list_usb(timeout=max(.01, remaining))
                except asyncio.TimeoutError: break
                if not devices: await asyncio.sleep(min(.2, max(0, end - asyncio.get_running_loop().time())))
        if stopped(): raise InterruptedError('已停止')
        if len(devices) != 1 or not isinstance(devices[0], str) or not re.fullmatch(r'/dev/bus/usb/\d+/\d+', devices[0]):
            status_issue = 'usb_missing'
            raise RuntimeError('未找到唯一的 USB 设备；请连接目标设备，将 USB 控制权设为本机并开启 OTG。')
        status_issue = 'waiting_usb'; status_wakeup.set()
        set_state('正在等待 USB 授权；若提示设备正忙，请关闭文件或照片传输。')
        usb_log = APP / 'usbmuxd.log'
        usb_log_start = usb_log_position(usb_log)
        # The callback may be delivered after a USB permission prompt outlives this attempt.
        # Its unique path identifies the lease and socket even if a new run has started.
        callback = session / 'open-usb'
        shutil.copyfile(Path(__file__).with_name('bridge-usb-daemon.sh'), callback)
        callback.chmod(0o700)
        usb_lease = (session / 'usb.lock').open('a+')
        fcntl.flock(usb_lease, fcntl.LOCK_EX)
        usb = await asyncio.create_subprocess_exec('termux-usb', '-r', '-E', '-e', str(callback), devices[0],
                                                  stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.DEVNULL)
        for _ in range(600):
            if stopped(): raise InterruptedError('已停止')
            if sock.is_socket():
                break
            if usb_exited_with_error(usb.returncode): raise RuntimeError('USB 授权或服务启动失败；若设备正忙，请关闭文件或照片传输后重试。')
            await asyncio.sleep(.1)
        else: raise RuntimeError('等待 USB 服务超时，请检查 USB 授权与控制权设置。')
        # Socket creation alone does not mean the device interface was claimed.
        # Let configuration fallback complete before classifying a busy failure.
        settle_end = asyncio.get_running_loop().time() + 1
        while asyncio.get_running_loop().time() < settle_end:
            if stopped(): raise InterruptedError('已停止')
            await asyncio.sleep(min(.1, max(0, settle_end - asyncio.get_running_loop().time())))
        if usb_log_busy(usb_current_log(usb_log, usb_log_start)):
            status_issue = 'usb_busy'; status_wakeup.set()
            raise RuntimeError('USB 接口正被占用；请关闭手机上的文件或照片传输后重试。')
        status_issue = 'none'; status_wakeup.set()
        bind = ['--bind', f'{sock}:/mnt/usbmuxd']
        env = ['USBMUXD_SOCKET_ADDRESS=/mnt/usbmuxd']
        if auto_transport:
            code, _, _ = await bounded(*worker_launcher(bind, env),
                                       '--probe-usb', '--identifier', args.udid, timeout=8)
            if stopped(): raise InterruptedError('已停止')
            if code:
                raise RuntimeError('USB 未识别出所选设备。')
        return bind, env

    for sig in (signal.SIGTERM, signal.SIGINT): loop.add_signal_handler(sig, request_stop)
    try:
        if args.mode == 'fusion':
            helper_key = fusion_key(read_json(TASK / 'source-config.json'))
        set_state('正在连接目标设备。')
        try: await bounded('termux-wake-lock', timeout=5)
        except (OSError, asyncio.TimeoutError): set_state('无法获取唤醒锁，后台运行可能会中断。')
        if stopped(): raise InterruptedError('已停止')
        bind = []; env = []
        devices = None
        if auto_transport:
            devices = []
            if status_key:
                import bridge_usb
                status_issue = 'usb_role'; status_wakeup.set()
                set_state('正在检查是否已通过 USB 连接目标设备。')
                try:
                    role = await bridge_usb.request(status_key, operation='auto', stop_requested=stopped)
                except (OSError, ValueError, asyncio.TimeoutError):
                    set_state('无法检查 USB 控制权。')
                else:
                    atomic_json(session / 'usb-role.json', role)
                    devices = role['devices']
            if stopped(): raise InterruptedError('已停止')
            transport = 'usb' if devices else 'wifi'
            info['transport'] = transport
            atomic_json(APP / 'current.json', info)
            status_issue = 'none'; status_wakeup.set()
            if transport == 'wifi': set_state('未通过 USB 识别到目标设备；正在改用 Wi-Fi 连接。')
        if transport == 'usb':
            try:
                bind, env = await open_usb(devices)
            except InterruptedError:
                raise
            except (RuntimeError, OSError) as exc:
                if not auto_transport or status_issue in ('usb_missing', 'usb_busy'):
                    raise
                await close_usb()
                if stopped(): raise InterruptedError('已停止')
                transport = 'wifi'
                info['transport'] = transport
                atomic_json(APP / 'current.json', info)
                status_issue = 'none'; status_wakeup.set()
                set_state(f"{str(exc).removesuffix('。')}；正在改用 Wi-Fi 连接所选设备。")
        if args.mode == 'fusion':
            import bridge_fusion
            helper_deadline = helper_start_deadline()
            code, out, err = await bounded('am', 'start', '-n', 'org.locationbridge.source/.MainActivity',
                                           '--ez', 'bridge_start', 'true', '--el', 'bridge_deadline',
                                           str(helper_deadline), '--es', 'bridge_auth',
                                           hmac.new(bytes.fromhex(helper_key), ('start\n'+str(helper_deadline)).encode(),hashlib.sha256).hexdigest(), timeout=10)
            if code or b'Error' in out or b'Exception' in err:
                raise RuntimeError('无法打开定位助手，请先授予精确位置权限。')
            status_issue = 'waiting_helper'; status_wakeup.set()
            set_state('正在等待定位助手就绪。')
            while boottime_ms() < helper_deadline:
                if stopped():
                    raise InterruptedError('已停止')
                try:
                    ready = await asyncio.to_thread(bridge_fusion.request_snapshot, helper_key)
                    if ready.get('running'):
                        if stopped():
                            raise InterruptedError('已停止')
                        response = await asyncio.to_thread(bridge_fusion.request_snapshot, helper_key, 'activate')
                        if not response.get('running'): raise RuntimeError('定位助手未启动。')
                        helper_activated = True
                        break
                except ValueError:
                    pass
                await asyncio.sleep(.2)
            else:
                raise RuntimeError('定位助手启动超时，请检查精确位置权限与系统定位设置。')
            if stopped():
                raise InterruptedError('已停止')
        if stopped(): raise InterruptedError('已停止')
        cmd = worker_launcher(bind, env)
        guest_session = f'/mnt/lb/service/{run_id}'

        async def start_worker(udid, directory):
            guest_directory = guest_session + '/' + directory.name if multiple else guest_session
            options = ['--identifier', udid, '--transport', transport, '--session-dir', guest_directory,
                       '--run-id', run_id, '--mode', args.mode,
                       '--supervisor-lock', guest_session + '/supervisor.lock',
                       '--target-dir', '/mnt/lb/service/target-clear']
            if multiple:
                options.extend(['--fix-file', guest_session + '/fix.json'])
            log_path = directory / 'worker.log'
            fd = os.open(log_path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
            with os.fdopen(fd, 'ab') as log:
                return await asyncio.create_subprocess_exec(*cmd, *options, stdout=log, stderr=log,
                                                            start_new_session=True)

        status_issue = 'none'; status_wakeup.set()
        if multiple:
            group = asyncio.create_task(bridge_group.serve_group(info, start_worker, tracked))
        else:
            worker = await start_worker(args.udid, session)
        print(f'工作日志：{session if multiple else session / "worker.log"}', flush=True)
        if nemo:
            collection = generate_nemo_track(info, args.duration, done)
        elif args.mode == 'test':
            collection = generate_track(session, run_id, args.duration, done, info)
        elif args.mode == 'fusion':
            collection = collect_fusion(session, run_id, done, helper_key)
        else:
            collection = collect_locations(session, run_id, done, ('gps', 'network') if args.mode == 'hybrid' else ('gps',))
        collector = asyncio.create_task(collection)
        set_state('服务已启动；正在等待连接。')
        previous = None
        def workers_running():
            return not group.done() if multiple else worker.returncode is None

        while workers_running():
            if collector.done():
                # A crashed collector must not leave an unsupervised injection session.
                failure = collector.exception()
                if failure: raise RuntimeError('定位采集异常，正在停止桥接。')
            if stopped(): break
            view = status_view()
            signature = (view['phase'], view['worker_state'], view['source'], view['issue'], view['clear_pending'],
                         view.get('connected_count'))
            if signature != previous:
                print(brief(view), flush=True)
                status_wakeup.set()
                previous = signature
            await asyncio.sleep(.2)
        status_phase = 'stopping'; status_wakeup.set()
        await finish_collection()
        if multiple:
            set_state('正在停止并清除模拟位置。')
        elif worker.returncode is not None:
            if worker.returncode != 0: final_phase = 'error'; status_issue = 'worker_error'
            set_state(f'工作进程已退出（退出码 {worker.returncode}）；请检查模拟位置清除状态。')
        else:
            set_state('正在停止并清除模拟位置。')
    except (OSError, ValueError, RuntimeError, asyncio.TimeoutError, InterruptedError) as exc:
        if not isinstance(exc, InterruptedError):
            final_phase = 'error'
            if status_issue not in ('usb_missing','usb_role_failed','usb_permission','usb_busy'): status_issue = 'bridge_error'
            print(str(exc), file=sys.stderr, flush=True)
        status_phase = 'stopping'; status_wakeup.set()
        set_state(str(exc))
    finally:
        status_phase = 'stopping'; status_wakeup.set()
        await finish_collection()
        test_cancelled = (nemo and route_outcome is None and stopped() and
                          (group is None or not group.done() or group.exception() is None))
        if multiple:
            if group is not None:
                request_stop()
                results = await asyncio.gather(group, return_exceptions=True)
                if isinstance(results[0], BaseException):
                    final_phase, status_issue = 'error', 'bridge_error'
            else:
                for udid, directory in target_sessions.items():
                    pending = tracked is not None and bridge_group.clear_pending(tracked, udid)
                    atomic_json(directory / 'final.status.json',
                                {'run_id': run_id, 'phase': 'error' if pending else final_phase,
                                 'issue': 'clear_unconfirmed' if pending else status_issue,
                                 'clear_pending': pending})
            final_pending, group_issue = bridge_group.group_final(info)
            if group_issue != 'none' and (status_issue == 'none' or final_pending):
                final_phase, status_issue = 'error', group_issue
        if worker and worker.returncode is None:
            request_stop()
            if not await bridge_group.finish_worker(worker):
                final_phase = 'error'; status_issue = 'worker_error'
                set_state('清理超时，已结束工作进程。')
        remove_session_fix(session)
        await close_usb()
        if helper_deadline is not None:
            # Unactivated launch expires on Android's boot clock, even if its
            # Activity or service receives the request after the bridge stops.
            if not helper_activated:
                while boottime_ms() <= helper_deadline:
                    await asyncio.sleep(.1)
            try:
                import bridge_fusion
                reply = await asyncio.to_thread(bridge_fusion.request_snapshot, helper_key, 'stop')
                if reply.get('running') is not False: raise ValueError('stop_unconfirmed')
            except (OSError, ValueError):
                if helper_activated: set_state('无法确认定位助手是否已停止；可在助手界面或系统通知中点击“停止”。')
                else: set_state('启动已超时；若定位助手仍在运行，请在助手界面或系统通知中点击“停止”。')
        try: await bounded('termux-wake-unlock', timeout=5)
        except (OSError, asyncio.TimeoutError): pass
        if not multiple:
            if tracked is not None:
                final_pending = bridge_group.clear_pending(tracked, args.udid)
            elif worker is None:
                final_pending = False
            else:
                final_state = normalize_final_worker_state(run_id, read_json(session / 'worker.state.json'))
                final_pending = final_state.get('clear_pending') is not False
            if final_pending:
                final_phase = 'error'; status_issue = 'clear_unconfirmed'
            elif worker is not None and worker.returncode != 0:
                final_phase = 'error'; status_issue = 'worker_error'
        done.set()
        if broadcaster:
            broadcaster.cancel()
            await asyncio.gather(broadcaster, return_exceptions=True)
        status_phase = final_phase
        status_issue = status_issue if status_issue in ('none','worker_error','clear_unconfirmed','bridge_error','usb_missing','usb_role_failed','usb_permission','usb_busy') else 'none'
        final = {'run_id': run_id, 'phase': final_phase, 'issue': status_issue, 'clear_pending': final_pending}
        if nemo:
            link_test = nemo_result(info, args.duration, route_outcome == 'complete', test_cancelled, final)
            final['link_test'] = link_test
            print(f"尼莫点链路测试 {link_test['result']}（{link_test['confirmed']}/{link_test['total']}）", flush=True)
        atomic_json(session / 'final.status.json', final)
        await send_status()
        for sig in (signal.SIGTERM, signal.SIGINT): loop.remove_signal_handler(sig)
    if final_phase == 'error':
        if final_pending:
            print('尚未确认已清除目标设备上的模拟位置。', file=sys.stderr)
        elif status_issue == 'worker_error':
            print('桥接工作进程异常退出。', file=sys.stderr)
        return 1
    if nemo and link_test['result'] in ('failed', 'partial'):
        print('部分目标设备未确认完成尼莫点测试轨迹或模拟位置清除。', file=sys.stderr)
        return 1
    return 0


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest='command', required=True)
    start = sub.add_parser('start')
    start.add_argument('--mode', choices=['gps','hybrid','fusion','test'], required=True)
    start.add_argument('--transport', choices=['auto','usb','wifi'], default='usb')
    start.add_argument('--duration', type=int)
    start.add_argument('--route', choices=['nemo'], help='为 test 模式选择尼莫点路线')
    start.add_argument('--udid', action='append', help='目标设备 UDID；可多次指定，默认读取本地 bridge-config.json')
    start.add_argument('--replace-run', help='开始尼莫点测试前，先停止当前已确认的桥接会话')
    stop_command = sub.add_parser('stop')
    stop_command.add_argument('--udid', action='append', help='仅停止指定目标设备；省略时停止全部设备')
    stop_command.add_argument('--expected-run', help='仅在当前会话 ID 与选择设备时一致时停止')
    sub.add_parser('status')
    args = parser.parse_args()
    if args.command == 'status': return status()
    if args.command == 'stop':
        if args.expected_run is not None and not RUN_ID.fullmatch(args.expected_run):
            stop_command.error('expected-run 必须为有效的会话 ID。')
        try:
            ids = selected_udids(args.udid) if args.udid else None
        except ValueError as exc:
            stop_command.error(str(exc))
        return stop(ids, args.expected_run)
    if args.route and (args.mode != 'test' or not args.udid):
        start.error('使用尼莫点测试路线时，需同时指定 test 模式与目标设备。')
    if args.replace_run is not None and (args.route != 'nemo' or not RUN_ID.fullmatch(args.replace_run)):
        start.error('使用 replace-run 时，需同时指定尼莫点测试、目标设备及有效的会话 ID。')
    if args.duration is None:
        args.duration = 60 if args.route == 'nemo' else 90
    if not 30 <= args.duration <= 180: start.error('duration 必须介于 30 至 180 秒之间。')
    try:
        ids = selected_udids(args.udid or [target_udid()])
        multiple = len(ids) > 1
        if multiple:
            if args.transport == 'usb':
                raise ValueError('USB 一次只能连接一台目标设备；多台设备请选择自动或 Wi-Fi。')
            args.transport = 'wifi'
        if multiple or args.replace_run:
            transport = args.transport
            paired = {item['id'] for item in catalog(TASK)
                      if transport == 'auto' or item[transport]}
            if any(udid not in paired for udid in ids):
                raise ValueError('多设备连接要求所选的每台设备均已完成 Wi-Fi 配对。' if multiple
                                 else '测试设备的配对状态已变更，请重新选择测试设备。')
    except (OSError, RuntimeError, ValueError, ImportError) as exc:
        if args.replace_run:
            return replacement_error(exc)
        start.error(str(exc))
    args.udid = ids[0]
    if args.replace_run:
        try:
            prepare_replacement(args.replace_run)
        except (OSError, ValueError) as exc:
            return replacement_error(exc)
    with lock_file() as lock, contextlib.ExitStack() as resources:
        with selection_lock():
            if args.replace_run:
                # Another caller could have acquired the service lock and
                # published a new run while the previous one was clearing.
                try:
                    check_replacement_cleanup(replacement_run(args.replace_run))
                except ValueError as exc:
                    return replacement_error(exc)
            try: fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                if args.replace_run:
                    return replacement_error('桥接环境正被占用；请重新选择测试设备。')
                old = current() or {}
                if not old or not active_supervisor(old):
                    print('桥接环境正被占用，请稍后重试。', file=sys.stderr)
                    return 1
                if (old.get('mode') == args.mode and old.get('requested_transport', old.get('transport')) == args.transport
                        and set(old.get('udids', [])) == set(ids) and old.get('route') == args.route):
                    print('相同模式与目标设备的会话已在运行。')
                    return 0
                message = '服务已在运行，请先停止后再切换模式或目标设备。'
                print(message)
                print(message, file=sys.stderr)
                return 1
            prune_abandoned_fixes()
            target_store().mkdir(mode=0o700, exist_ok=True)
            preserve_legacy_cleanup(current())
            run_id = 'run-' + uuid.uuid4().hex
            session = APP / run_id
            session.mkdir(mode=0o700)
            lease = resources.enter_context((session / 'supervisor.lock').open('a+'))
            fcntl.flock(lease, fcntl.LOCK_EX | fcntl.LOCK_NB)
            info = {'run_id': run_id, 'session_dir': str(session), 'pid': os.getpid(), 'mode': args.mode,
                    'transport': 'none' if args.transport == 'auto' else args.transport,
                    'requested_transport': args.transport, 'udids': ids, 'clear_tracking': True}
            if args.route:
                info['route'] = args.route
            for directory in bridge_group.target_sessions(info).values():
                if directory != session:
                    directory.mkdir(mode=0o700)
            atomic_json(APP / 'current.json', info)
        return asyncio.run(supervise(args, info))


if __name__ == '__main__':
    sys.exit(main())
