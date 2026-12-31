#!/usr/bin/env python3
"""Run a bounded-I/O DVT location worker for a single native-supervisor session."""
import argparse
import asyncio
import fcntl
import json
import logging
import math
import os
import signal
import sys
import tempfile
import time
from importlib.metadata import version
from pathlib import Path

from bridge_group import clear_pending, target_key, write_clear_pending
from bridge_fusion import valid_inertial_anchor
from bridge_targets import canonical_udid, guest_target_id

MAX_AGE = 10.0
SOURCE_MAX_AGE = {'fused': 5.0, 'inertial': .5}
USBMUX_SOCKET = '/mnt/usbmuxd'


def elapsed_time():
    # Same kernel boot clock in native Termux and PRoot; includes device sleep.
    if hasattr(time, 'CLOCK_BOOTTIME'):
        return time.clock_gettime(time.CLOCK_BOOTTIME)
    return time.monotonic()  # Desktop tests; these clocks coincide without suspend.


def validate_fix(data, run_id, mode, now):
    sources = {'gps': ('gps',), 'test': ('test',), 'hybrid': ('gps', 'network'),
               'fusion': ('fused', 'gps', 'network', 'inertial', 'ble_lns')}
    if not isinstance(data, dict) or data.get('run_id') != run_id or data.get('source') not in sources.get(mode, ()):
        return None
    sequence = data.get('sequence')
    if type(sequence) is not int or sequence < 0 or data.get('unavailable') is not None:
        return None
    if 'revoked_through' in data:
        revoked = data['revoked_through']
        if type(revoked) is not int or not 0 <= revoked < sequence:
            return None
    fields = ('latitude', 'longitude', 'received_monotonic', 'age_at_receive_ms')
    values = [data.get(key) for key in fields]
    if any(type(x) not in (int, float) or not math.isfinite(x) for x in values):
        return None
    lat, lon, received, age_ms = values
    if not (-90 <= lat <= 90 and -180 <= lon <= 180 and age_ms >= 0 and received <= now):
        return None
    source = data['source']
    accuracy = data.get('accuracy_m')
    if not (source == 'ble_lns' and 'accuracy_m' in data and accuracy is None):
        if type(accuracy) not in (int, float) or not math.isfinite(accuracy) or accuracy < 0:
            return None
    if source == 'ble_lns':
        sample = data.get('elapsed_realtime_nanos')
        if (type(sample) is not int or not 0 < sample <= received * 1e9
                or now - sample / 1e9 > MAX_AGE or 'is_mock' not in data
                or data['is_mock'] is not False and data['is_mock'] is not None):
            return None
    if source == 'inertial':
        anchor = data.get('anchor_elapsed_realtime_nanos')
        sample = data.get('elapsed_realtime_nanos')
        predicted = data.get('prediction_age_ms')
        if (data.get('accuracy_kind') != 'model_estimate' or not valid_inertial_anchor(data)
                or type(anchor) is not int or type(sample) is not int or anchor <= 0 or sample <= anchor
                or type(predicted) not in (int, float) or not math.isfinite(predicted)
                or not predicted > (0 if data['anchor_source'] == 'reference' or data.get('manual_ins_priority') is True else 1500)
                or not math.isclose(predicted, (sample-anchor)/1e6, rel_tol=0, abs_tol=1e-6)):
            return None
        if (sample / 1e9 > received or now - sample / 1e9 > .5
                or now - received + age_ms / 1000 > .500000001):
            return None
    elif now - received + age_ms / 1000 > SOURCE_MAX_AGE.get(source, MAX_AGE):
        return None
    return sequence, lat, lon


def read_json(path):
    try:
        with path.open(encoding='utf-8') as f:
            return json.load(f)
    except (OSError, ValueError, UnicodeError):
        return None


def read_fix(path):
    try:
        with path.open(encoding='utf-8') as f:
            return True, json.load(f)
    except FileNotFoundError:
        return False, None
    except (OSError, ValueError, UnicodeError):
        return True, None


def supervisor_active(lease):
    try:
        with lease.open('rb') as handle:
            fcntl.flock(handle, fcntl.LOCK_SH | fcntl.LOCK_NB)
    except BlockingIOError:
        return True
    except OSError:
        pass
    return False


def atomic_json(path, data, *, durable=True):
    fd, temp = tempfile.mkstemp(prefix='.worker-', dir=path.parent)
    try:
        with os.fdopen(fd, 'w', encoding='utf-8') as f:
            json.dump(data, f, separators=(',', ':'))
            f.flush()
            if durable:
                os.fsync(f.fileno())
        os.replace(temp, path)
    finally:
        try:
            os.unlink(temp)
        except FileNotFoundError:
            pass


class Status:
    # These can be superseded by the next receipt. Connection, source, error,
    # cleanup and link-test changes are committed immediately.
    TELEMETRY = frozenset(('last_sequence', 'last_sample_monotonic', 'last_accuracy_m',
                           'last_prediction_age_ms'))

    def __init__(self, directory, run_id, pending=True):
        self.path = directory / 'worker.state.json'
        self.data = dict(run_id=run_id, state='waiting', updated_monotonic=0, connected=False,
                         last_sequence=None, last_source=None, last_accuracy_m=None, last_accuracy_kind=None,
                         last_prediction_age_ms=None, last_sample_monotonic=None, clear_pending=pending, last_error=None)
        self._last_write = float('-inf')
        self._dirty = False
        self.write()

    def write(self, **changes):
        changed = {key for key, value in changes.items() if self.data.get(key) != value}
        urgent = self._last_write == float('-inf') or not changed.issubset(self.TELEMETRY)
        self._dirty |= bool(changed)
        self.data.update(changes)
        now = elapsed_time()
        interval = .2 if self._dirty else 1.0
        if urgent or now - self._last_write >= interval:
            self.data['updated_monotonic'] = now
            atomic_json(self.path, self.data, durable=urgent)
            self._last_write = now
            self._dirty = False


class DeliveryExpiryLog:
    """Bound log volume while retaining a count of expired location sends."""
    def __init__(self):
        self.last = float('-inf')
        self.pending = 0

    def record(self, now):
        self.pending += 1
        if now - self.last >= 30:
            self.flush()
            self.last = now

    def flush(self):
        if self.pending:
            logging.info('location_delivery_expired count=%d', self.pending)
            self.pending = 0


async def bounded(coro, timeout=10):
    return await asyncio.wait_for(coro, timeout)


def matching_identifier(expected, reported):
    if reported == expected:
        return True
    canonical = canonical_udid(expected)
    return canonical is not None and canonical_udid(reported) == canonical


async def usb_target(identifier):
    from pymobiledevice3.usbmux import list_devices

    devices = await list_devices(usbmux_address=USBMUX_SOCKET)
    matches = [device for device in devices if device.connection_type == 'USB'
               and matching_identifier(identifier, device.serial)]
    return matches[0] if len(matches) == 1 else None


async def run_worker(args):
    directory = args.session_dir
    target_dir = args.target_dir
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        loop.add_signal_handler(sig, stop.set)

    def stopping():
        request = read_json(directory / 'stop.json')
        return (stop.is_set() or isinstance(request, dict) and request.get('run_id') == args.run_id
                or not supervisor_active(args.supervisor_lock))

    try:
        with (target_dir / (target_key(args.identifier) + '.lock')).open('a+') as ownership:
            while not stopping():
                try:
                    fcntl.flock(ownership, fcntl.LOCK_EX | fcntl.LOCK_NB)
                except BlockingIOError:
                    await asyncio.sleep(.25)
                else:
                    status = Status(directory, args.run_id, clear_pending(target_dir, args.identifier))
                    await work_session(args, status, stop, stopping)
                    return
        pending = clear_pending(target_dir, args.identifier)
        Status(directory, args.run_id, pending).write(
            state='error' if pending else 'stopped', last_error='ClearUnconfirmed' if pending else None)
    finally:
        for sig in (signal.SIGINT, signal.SIGTERM):
            loop.remove_signal_handler(sig)


async def work_session(args, status, stop, stopping):
    from pymobiledevice3.lockdown import create_using_usbmux
    from pymobiledevice3.remote import userspace_tunnel
    from pymobiledevice3.remote.tunnel_service import CoreDeviceTunnelProxy, get_remote_pairing_tunnel_services
    from pymobiledevice3.services.dvt.instruments.dvt_provider import DvtProvider
    from pymobiledevice3.services.dvt.instruments.location_simulation import LocationSimulation

    directory = args.session_dir
    fix_file = getattr(args, 'fix_file', None) or directory / 'fix.json'
    canonical = canonical_udid(args.identifier)
    loop = asyncio.get_running_loop()
    initial_provider = userspace_tunnel._create_no_root_tunnel_provider
    backoff = 2
    expiry_log = DeliveryExpiryLog()

    class StopRequested(Exception):
        pass

    class FixRevoked(Exception):
        pass

    class FixExpired(Exception):
        pass

    def check_delivery(sequence, expires_at):
        # Normal updates need not cancel an earlier send. A withdrawal between
        # updates must still be observed if a newer fix has replaced it.
        _, current = read_fix(fix_file)
        if (not isinstance(current, dict) or type(current.get('sequence')) is not int
                or current['sequence'] < sequence or current.get('unavailable') is not None
                or type(current.get('revoked_through', -1)) is not int
                or current.get('revoked_through', -1) >= sequence):
            raise FixRevoked()
        now = elapsed_time()
        if now >= expires_at:
            raise FixExpired()
        if validate_fix(current, args.run_id, args.mode, now) is None:
            raise FixRevoked()

    async def interruptible(coro, timeout, *, delivery=None, expires_at=None):
        task = asyncio.create_task(coro)
        deadline = loop.time() + timeout
        try:
            while True:
                if stopping():
                    raise StopRequested()
                if delivery is not None:
                    check_delivery(delivery, expires_at)
                interval = .1 if delivery is not None else .25
                done, _ = await asyncio.wait({task}, timeout=min(interval, max(0, deadline - loop.time())))
                if task in done:
                    return await task
                if loop.time() >= deadline:
                    if delivery is not None:
                        raise FixExpired()
                    raise TimeoutError()
        finally:
            if not task.done():
                task.cancel()
            await asyncio.gather(task, return_exceptions=True)

    async def provider(serial, autopair, remotepairing_fallback=True):
        if serial != args.identifier or autopair:
            raise RuntimeError('unexpected provider parameters')
        if args.transport == 'usb':
            if remotepairing_fallback:
                raise RuntimeError('USB fallback forbidden')
            device = await usb_target(serial)
            if device is None:
                raise RuntimeError('USB target not found')
            record_id = guest_target_id(serial, 'usb') or device.serial
            client = await create_using_usbmux(serial=device.serial, identifier=record_id,
                                              connection_type='USB', autopair=False, usbmux_address=USBMUX_SOCKET)
            try:
                if not matching_identifier(serial, client.udid):
                    raise RuntimeError('USB identifier mismatch')
                if not client.paired:
                    raise RuntimeError('USB lockdown pairing required')
                return await CoreDeviceTunnelProxy.create(client), client
            except BaseException:
                await client.close()
                raise
        record_id = guest_target_id(serial, 'wifi') if canonical else serial
        if record_id is None:
            raise RuntimeError('paired wireless device not found')
        services = await get_remote_pairing_tunnel_services(bonjour_timeout=5, udid=record_id)
        if not services:
            raise RuntimeError('paired wireless device not found')
        try:
            if any(not matching_identifier(serial, service.remote_identifier) for service in services):
                raise RuntimeError('wireless identifier mismatch')
            for extra in services[1:]:
                await bounded(extra.close(), 5)
        except BaseException:
            for service in services:
                try:
                    await bounded(service.close(), 5)
                except Exception:
                    logging.warning("wireless provider close failed")
            raise
        return services[0], None

    async def cleanup_step(name, coro):
        try:
            await bounded(coro, 5)
            return True
        except Exception as exc:
            logging.warning('%s failed: %s', name, type(exc).__name__)
            return False

    def set_pending(pending):
        if pending != status.data['clear_pending']:
            write_clear_pending(args.target_dir, args.identifier, pending)
        status.write(clear_pending=pending)

    def transport_open():
        # In the pinned DTX version, _closed changes when shutdown starts.
        # wait_disconnected() only completes after the stream has been closed.
        return userspace_tunnel.USERSPACE_ACTIVE and not dvt.dtx._closed

    def require_transport():
        if not transport_open():
            raise ConnectionError('location transport closed')

    async def send_clear():
        require_transport()
        await location.clear()

    async def clear():
        nonlocal can_clear
        # A failed or interrupted clear can only be retried on a new connection.
        can_clear = False
        await bounded(send_clear(), 5)
        require_transport()
        # stopLocationSimulation has no reply. Keep the obligation on any
        # observed disconnect during the send or the settling period.
        await asyncio.sleep(0.5)
        require_transport()
        set_pending(False)
        can_clear = True

    try:
        while not stopping():
            tunnel = userspace_tunnel.UserspaceRsdTunnel(serial=args.identifier, autopair=False, remotepairing_fallback=False)
            dvt = location = None
            can_clear = False
            first_error = None
            try:
                status.write(state='reconnecting' if backoff > 2 else 'waiting', connected=False)
                userspace_tunnel._create_no_root_tunnel_provider = provider
                try:
                    rsd = await interruptible(tunnel.aopen(), 20)
                finally:
                    userspace_tunnel._create_no_root_tunnel_provider = initial_provider
                if canonical and not matching_identifier(args.identifier, rsd.udid):
                    raise RuntimeError('tunnel identifier mismatch')
                dvt = DvtProvider(rsd)
                await interruptible(dvt.__aenter__(), 15)
                location = LocationSimulation(dvt)
                await interruptible(location.__aenter__(), 15)
                # Clear first even if the previous process/transport died unexpectedly.
                await clear()
                status.write(connected=True, state='waiting', last_error=None)
                applied_sequence = None
                while not stopping():
                    require_transport()
                    present, raw_fix = read_fix(fix_file)
                    fix = validate_fix(raw_fix, args.run_id, args.mode, elapsed_time())
                    if fix is None:
                        status.write(state='stale' if present else 'waiting', last_error=None)
                        if status.data['clear_pending']:
                            await clear()
                    else:
                        seq, lat, lon = fix
                        if (applied_sequence is not None and status.data['clear_pending']
                                and raw_fix.get('revoked_through', -1) >= applied_sequence):
                            status.write(state='stale')
                            await clear()
                            applied_sequence = None
                            continue
                        if applied_sequence is None or seq > applied_sequence:
                            # Durable write precedes any call which might inject a position.
                            had_live_position = status.data['clear_pending']
                            set_pending(True)
                            # The collector may advance while the pending write is
                            # in progress. Prefer its newest still-fresh sample,
                            # but honor any withdrawal before sending it.
                            _, latest = read_fix(fix_file)
                            latest_fix = validate_fix(latest, args.run_id, args.mode, elapsed_time())
                            if latest_fix is not None:
                                boundary = latest.get('revoked_through', -1)
                                if (boundary >= seq or (had_live_position and applied_sequence is not None
                                                        and boundary >= applied_sequence)):
                                    status.write(state='stale')
                                    await clear()
                                    applied_sequence = None
                                    continue
                                if latest_fix[0] > seq:
                                    raw_fix = latest
                                    seq, lat, lon = latest_fix
                            source = raw_fix['source']
                            sample_time = raw_fix['received_monotonic'] - raw_fix['age_at_receive_ms'] / 1000
                            if source in ('inertial', 'ble_lns'):
                                sample_time = min(sample_time, raw_fix['elapsed_realtime_nanos'] / 1e9)
                            expires = sample_time + SOURCE_MAX_AGE.get(source, MAX_AGE)
                            set_timeout = expires - elapsed_time()
                            if set_timeout <= 0:
                                expiry_log.record(elapsed_time())
                                status.write(state='stale')
                                await clear()
                            else:
                                try:
                                    await interruptible(location.set(lat, lon), set_timeout, delivery=seq, expires_at=expires)
                                    check_delivery(seq, expires)
                                except FixExpired:
                                    expiry_log.record(elapsed_time())
                                    status.write(state='stale')
                                    await clear()
                                    continue
                                except FixRevoked:
                                    # Cancellation alone cannot guarantee the device did not
                                    # receive the set. Clear before sending a newer point.
                                    status.write(state='stale')
                                    await clear()
                                    continue
                                applied_sequence = seq
                                expired = elapsed_time() >= expires
                                connected = transport_open()
                                receipt = {}
                                if (args.mode == 'test' and raw_fix.get('route') == 'nemo'
                                        and (status.data['last_sequence'] is None or seq > status.data['last_sequence'])):
                                    receipt['test_ack_count'] = status.data.get('test_ack_count', 0) + 1
                                state = ('stale' if expired else 'running') if connected else 'reconnecting'
                                status.write(last_sequence=seq, last_source=source, last_sample_monotonic=sample_time,
                                             last_accuracy_m=raw_fix['accuracy_m'],
                                             last_accuracy_kind=raw_fix.get('accuracy_kind'),
                                             last_prediction_age_ms=raw_fix.get('prediction_age_ms'), state=state,
                                             connected=connected, last_error=None, **receipt)
                                require_transport()
                                if expired:
                                    expiry_log.record(elapsed_time())
                                    await clear()
                                backoff = 2
                        elif status.data['clear_pending']:
                            status.write(state='running')
                        else:
                            status.write(state='waiting')
                    try:
                        await asyncio.wait_for(stop.wait(), 0.1 if isinstance(raw_fix, dict) and raw_fix.get('source') == 'inertial' else 0.25)
                    except TimeoutError:
                        pass
            except asyncio.CancelledError:
                raise
            except StopRequested:
                pass
            except Exception as exc:
                first_error = type(exc).__name__
                if isinstance(exc, TimeoutError):
                    logging.warning('connection cycle failed: %s (transport_timeout)', first_error)
                else:
                    logging.warning('connection cycle failed: %s', first_error)
                status.write(state='reconnecting', connected=False, last_error=first_error)
            finally:
                userspace_tunnel._create_no_root_tunnel_provider = initial_provider
                if location is not None:
                    if can_clear and status.data['clear_pending']:
                        try:
                            await clear()
                        except Exception as exc:
                            first_error = first_error or type(exc).__name__
                            logging.warning('clear failed: %s', type(exc).__name__)
                    if not await cleanup_step('location close', location.__aexit__(None, None, None)):
                        first_error = first_error or 'LocationCloseError'
                if dvt is not None and not await cleanup_step('DVT close', dvt.__aexit__(None, None, None)):
                    first_error = first_error or 'DvtCloseError'
                if not await cleanup_step('tunnel close', tunnel.aclose()):
                    first_error = first_error or 'TunnelCloseError'
                status.write(connected=False, last_error=first_error)
            if stopping():
                break
            status.write(state='reconnecting', connected=False, last_error=first_error)
            deadline = loop.time() + backoff
            while not stopping() and loop.time() < deadline:
                try:
                    await asyncio.wait_for(stop.wait(), min(0.25, max(0.001, deadline - loop.time())))
                except TimeoutError:
                    pass
            backoff = min(10, backoff * 2)
        pending = status.data['clear_pending']
        status.write(state='error' if pending else 'stopped', connected=False,
                     last_error='ClearUnconfirmed' if pending else status.data['last_error'])
    finally:
        userspace_tunnel._create_no_root_tunnel_provider = initial_provider
        expiry_log.flush()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--identifier', required=True)
    parser.add_argument('--probe-usb', action='store_true')
    parser.add_argument('--transport', choices=('usb', 'wifi'))
    parser.add_argument('--session-dir', type=Path)
    parser.add_argument('--fix-file', type=Path)
    parser.add_argument('--supervisor-lock', type=Path)
    parser.add_argument('--target-dir', type=Path)
    parser.add_argument('--run-id')
    parser.add_argument('--mode', choices=('gps', 'test', 'hybrid', 'fusion'))
    args = parser.parse_args()
    if not args.identifier:
        parser.error('identifier must be nonempty')
    if (args.probe_usb or args.transport == 'usb') and os.environ.get('USBMUXD_SOCKET_ADDRESS') != USBMUX_SOCKET:
        parser.error(f'USBMUXD_SOCKET_ADDRESS must be {USBMUX_SOCKET}')
    if version('pymobiledevice3') != '11.52.1':
        parser.error('requires pymobiledevice3 11.52.1')
    if args.probe_usb:
        return 0 if asyncio.run(usb_target(args.identifier)) is not None else 3
    if not args.transport or not args.run_id or len(args.run_id) > 128 or not args.mode:
        parser.error('transport, run-id and mode are required; run-id must be at most 128 characters')
    if args.session_dir is None or not args.session_dir.is_dir():
        parser.error('session-dir must already exist')
    if args.supervisor_lock is None or args.target_dir is None or not args.target_dir.is_dir():
        parser.error('supervisor-lock and an existing target-dir are required')
    logging.basicConfig(level=logging.INFO, format='%(asctime)s %(levelname)s %(message)s')
    if args.transport == 'wifi' and sys.platform == 'linux':
        import bridge_discovery
        bridge_discovery.configure()
    asyncio.run(run_worker(args))


if __name__ == '__main__':
    sys.exit(main())
