"""Per-target processes and status for a shared Wi-Fi bridge run."""
import asyncio
import contextlib
import json
import math
import os
import re
import signal
import uuid
from pathlib import Path

from bridge_targets import canonical_udid

MAX_TARGETS = 8
POLL_INTERVAL = .2


def valid_udid(value):
    return isinstance(value, str) and re.fullmatch(r'[A-Za-z0-9-]{1,128}', value) is not None


def atomic_json(path, value, *, durable=False):
    temp = path.with_name('.' + path.name + '.' + uuid.uuid4().hex)
    try:
        fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, 'w', encoding='utf-8') as handle:
            json.dump(value, handle, ensure_ascii=False)
            handle.flush()
            if durable:
                os.fsync(handle.fileno())
        os.replace(temp, path)
        if durable:
            directory = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
            try:
                os.fsync(directory)
            finally:
                os.close(directory)
    finally:
        with contextlib.suppress(FileNotFoundError):
            temp.unlink()


def read_json(path):
    try:
        with path.open(encoding='utf-8') as handle:
            return json.load(handle)
    except (OSError, ValueError):
        return None


def run_record(path, run_id):
    value = read_json(path)
    return value if isinstance(value, dict) and value.get('run_id') == run_id else {}


def request_stop(directory, run_id):
    atomic_json(directory / 'stop.json', {'run_id': run_id})


def stop_requested(directory, run_id):
    return bool(run_record(directory / 'stop.json', run_id))


def target_key(udid):
    if not valid_udid(udid):
        raise ValueError('invalid target identifier')
    return canonical_udid(udid) or udid


def clear_pending(target_dir, udid):
    path = target_dir / (target_key(udid) + '.json')
    record = read_json(path)
    return record.get('clear_pending') is not False if isinstance(record, dict) else path.exists()


def write_clear_pending(target_dir, udid, pending):
    atomic_json(target_dir / (target_key(udid) + '.json'), {'clear_pending': pending}, durable=True)


def pending_targets(target_dir):
    return {path.stem for path in target_dir.glob('*.json')
            if valid_udid(path.stem) and clear_pending(target_dir, path.stem)}


def target_sessions(info):
    """The old single-target run keeps its files at the root."""
    session = Path(info['session_dir'])
    ids = info.get('udids')
    if ids is None and valid_udid(info.get('udid')):
        ids = [info['udid']]
    if (not isinstance(ids, list) or len(ids) > MAX_TARGETS or not all(map(valid_udid, ids))
            or len(set(ids)) != len(ids)):
        return {}
    if len(ids) == 1:
        return {ids[0]: session}
    return {udid: session / ('target-' + udid) for udid in ids}


def fresh(state, now):
    stamp = state.get('updated_monotonic')
    return type(stamp) in (int, float) and math.isfinite(stamp) and 0 <= now - stamp <= 5


def target_state(directory, run_id, alive, global_stopping, now, pending=None):
    final = run_record(directory / 'final.status.json', run_id)
    if (not alive or final) and (pending is True or pending is None and final.get('clear_pending') is True):
        return 'clear_pending'
    if final.get('phase') == 'error':
        return 'error'
    if final.get('phase') == 'stopped' and final.get('clear_pending') is False:
        return 'stopped'
    if not alive:
        return 'clear_pending' if pending is None else 'error'
    if global_stopping or stop_requested(directory, run_id):
        return 'stopping'
    state = run_record(directory / 'worker.state.json', run_id)
    if state.get('connected') is True and fresh(state, now):
        return 'connected'
    return 'connecting'


def combined_worker(info, now):
    dirs = list(target_sessions(info).values())
    root = Path(info['session_dir'])
    run_id = info['run_id']
    if len(dirs) <= 1:
        return run_record(root / 'worker.state.json', run_id)
    active = []
    pending = []
    failed_cleanup = False
    for directory in dirs:
        final = run_record(directory / 'final.status.json', run_id)
        if final:
            pending.append(final.get('clear_pending'))
            # A live worker can also have a pending clear during normal sending.
            if final.get('clear_pending') is True:
                failed_cleanup = True
            continue
        state = run_record(directory / 'worker.state.json', run_id)
        pending.append(state.get('clear_pending') if fresh(state, now) else None)
        if state and not stop_requested(directory, run_id):
            active.append(state)

    def priority(state):
        sequence = state.get('last_sequence')
        return (fresh(state, now), state.get('connected') is True,
                sequence if type(sequence) is int else -1)

    connected = sum(state.get('connected') is True and fresh(state, now) for state in active)
    live = [state for state in active if fresh(state, now)]
    representative = max(live, key=priority) if live else {
        'run_id': run_id, 'state': 'reconnecting' if active else 'waiting', 'updated_monotonic': now}
    clear_pending = True if True in pending else False if all(item is False for item in pending) else None
    return dict(representative, clear_pending=clear_pending, target_count=len(dirs),
                connected_count=connected, failed_cleanup=failed_cleanup)


async def finish_worker(process):
    """Give the worker time to clear, then reap its separate process group."""
    try:
        await asyncio.wait_for(process.wait(), 35)
        return True
    except asyncio.TimeoutError:
        if process.returncode is None:
            with contextlib.suppress(ProcessLookupError):
                os.killpg(process.pid, signal.SIGTERM)
    try:
        await asyncio.wait_for(process.wait(), 10)
    except asyncio.TimeoutError:
        if process.returncode is None:
            with contextlib.suppress(ProcessLookupError):
                os.killpg(process.pid, signal.SIGKILL)
        await process.wait()
    return False


async def serve_target(root, directory, run_id, start_worker, pending_clear=None):
    """Restart a crashed worker independently until this target is stopped."""
    def stopping():
        return stop_requested(root, run_id) or stop_requested(directory, run_id)

    process = None
    launched = False
    attempt_failed = False
    cleanup_finished = True
    backoff = 1
    try:
        while not stopping():
            try:
                process = await start_worker()
            except (OSError, RuntimeError):
                attempt_failed = True
            else:
                launched = True
                while process.returncode is None and not stopping():
                    if run_record(directory / 'worker.state.json', run_id).get('connected') is True:
                        backoff = 1
                    await asyncio.sleep(POLL_INTERVAL)
                if stopping():
                    attempt_failed = process.returncode not in (None, 0)
                    break
                # PRoot and its guest share a group. An unexpected wrapper exit
                # must not leave a second guest running when we retry.
                if process.returncode != 0:
                    with contextlib.suppress(ProcessLookupError):
                        os.killpg(process.pid, signal.SIGKILL)
                attempt_failed = True
            if stopping():
                break
            state = run_record(directory / 'worker.state.json', run_id)
            atomic_json(directory / 'worker.state.json', dict(
                state, run_id=run_id, connected=False, state='reconnecting', last_error='WorkerExited'))
            for _ in range(int(backoff / POLL_INTERVAL)):
                if stopping():
                    break
                await asyncio.sleep(POLL_INTERVAL)
            backoff = min(10, backoff * 2)
    finally:
        if process is not None and process.returncode is None:
            request_stop(directory, run_id)
            cleanup_finished = await finish_worker(process)
            attempt_failed = process.returncode != 0 or not cleanup_finished
        state = run_record(directory / 'worker.state.json', run_id)
        pending = (pending_clear() if pending_clear is not None else
                   not cleanup_finished or launched and state.get('clear_pending') is not False)
        issue = 'clear_unconfirmed' if pending else 'worker_error' if attempt_failed else 'none'
        marker = {'run_id': run_id, 'phase': 'stopped' if issue == 'none' else 'error',
                  'issue': issue, 'clear_pending': pending}
        atomic_json(directory / 'final.status.json', marker)
    return marker


async def serve_group(info, start_worker, target_dir=None):
    root = Path(info['session_dir'])
    tasks = [asyncio.create_task(serve_target(root, directory, info['run_id'],
                 lambda udid=udid, directory=directory: start_worker(udid, directory),
                 (lambda udid=udid: clear_pending(target_dir, udid)) if target_dir is not None else None))
             for udid, directory in target_sessions(info).items()]
    try:
        await asyncio.gather(*tasks)
    except BaseException:
        request_stop(root, info['run_id'])
        await asyncio.gather(*tasks, return_exceptions=True)
        raise


def group_final(info):
    markers = [run_record(path / 'final.status.json', info['run_id'])
               for path in target_sessions(info).values()]
    pending = any(marker.get('clear_pending') is not False for marker in markers)
    issue = 'clear_unconfirmed' if pending else 'worker_error' if any(
        marker.get('phase') == 'error' for marker in markers) else 'none'
    return pending, issue
