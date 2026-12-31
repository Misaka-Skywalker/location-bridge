"""Local, authenticated, coordinate-free bridge status messages."""
import base64
import hashlib
import hmac
import json
import math


def last_fix_age_ms(worker, fix, now):
    """Age of the last successfully sent position, including time spent in transit."""
    sequence, source = worker.get('last_sequence'), worker.get('last_source')
    if type(sequence) is not int or sequence < 0 or source not in ('gps','network','fused','test','inertial','ble_lns'):
        return None
    if 'last_sample_monotonic' in worker:
        sample = worker['last_sample_monotonic']
        if type(sample) in (int, float) and now - 1e9 <= sample <= now:
            return (now - sample) * 1000
        return None
    # Older workers can only identify the sample if the collector still has it.
    if (not isinstance(fix, dict) or not worker.get('run_id') or fix.get('run_id') != worker.get('run_id')
            or type(fix.get('sequence')) is not int or fix['sequence'] != sequence or fix.get('source') != source):
        return None
    received = fix.get('received_monotonic')
    age_at_receive = fix.get('age_at_receive_ms')
    if (type(received) not in (int, float) or not now - 1e9 <= received <= now
            or type(age_at_receive) not in (int, float) or not 0 <= age_at_receive <= 1e12):
        return None
    age = (now - received) * 1000 + age_at_receive
    if source in ('inertial', 'ble_lns'):
        sample = fix.get('elapsed_realtime_nanos')
        if type(sample) is not int or not 0 < sample <= received * 1e9:
            return None
        age = max(age, (now - sample / 1e9) * 1000)
    return age if age <= 1e12 else None


def make_status(info, worker, fix, *, phase, issue, now, utc_ms):
    worker = worker if isinstance(worker,dict) and worker.get('run_id') == info.get('run_id') else {}
    stamp=worker.get('updated_monotonic')
    fresh=(type(stamp) in (int,float) and math.isfinite(stamp) and 0 <= now-stamp <= 5)
    if phase not in ('stopping','stopped','error','not_started'):
        if worker and not fresh: phase,issue='unknown','worker_stale'
        elif fresh:
            if worker.get('connected') is True: phase='connected'
            elif worker.get('state')=='reconnecting': phase='reconnecting'
            elif worker.get('state')=='error': phase,issue='error','worker_error'
    connected=True if phase=='connected' else False if phase in ('stopped','not_started') else None
    state=worker.get('state') if fresh else 'unknown'
    if state not in ('waiting','running','stale','reconnecting','stopped','error'): state='unknown'
    source=worker.get('last_source') if fresh else 'unknown'
    if source not in ('gps','network','fused','test','inertial','ble_lns'): source='unknown'
    accuracy=worker.get('last_accuracy_m') if fresh else None
    if type(accuracy) not in (float,int) or not math.isfinite(accuracy) or accuracy<0: accuracy=None
    kind='model_estimate' if source=='inertial' and worker.get('last_accuracy_kind')=='model_estimate' else 'reported' if source in ('gps','network','fused','ble_lns') and accuracy is not None else 'unknown'
    sequence=worker.get('last_sequence') if fresh else None
    if type(sequence) is not int or sequence<0: sequence=None
    pending=worker.get('clear_pending') if fresh else None
    if type(pending) is not bool: pending=None
    if pending and phase in ('stopping','stopped','error'): issue='clear_unconfirmed'
    if worker.get('failed_cleanup') is True:
        issue = 'clear_unconfirmed'
    age=last_fix_age_ms(worker, fix, now) if fresh else None
    report = {'protocol':1,'run_id':info.get('run_id') or 'none','sent_elapsed_ms':int(now*1000), 'sent_utc_ms':utc_ms,
            'phase':phase,'transport':info.get('transport','none'),'mode':info.get('mode','none'),
            'connected':connected,'worker_state':state,'source':source,'accuracy_m':accuracy,
            'accuracy_kind':kind,'fix_age_ms':age,'last_sequence':sequence,'clear_pending':pending,'issue':issue}
    total, online = worker.get('target_count'), worker.get('connected_count')
    if fresh and type(total) is int and type(online) is int and 2 <= total <= 8 and 0 <= online <= total:
        report.update(target_count=total, connected_count=online)
    return report


def encode(status,key):
    data=json.dumps(status,ensure_ascii=True,separators=(',',':'),allow_nan=False).encode('ascii')
    payload=base64.b64encode(data).decode('ascii')
    if len(payload)>4096: raise ValueError('status too large')
    return payload,hmac.new(bytes.fromhex(key),('bridge_status\n'+payload).encode(),hashlib.sha256).hexdigest()


def brief(status):
    phases={'not_started':'未启动','connecting':'连接中','connected':'已连接','reconnecting':'正在重连',
            'stopping':'正在停止','stopped':'已停止','error':'连接异常','unknown':'状态未知'}
    sources={'gps':'GPS','network':'网络','fused':'系统融合','test':'测试轨迹','inertial':'惯性推算','ble_lns':'外部定位','unknown':'未知'}
    issues={'waiting_usb':'等待 USB 授权','usb_missing':'未找到 USB 目标设备','waiting_helper':'等待定位助手',
            'usb_role':'正在检查 USB 主机角色','usb_permission':'USB 自动纠正尚未授权','usb_role_failed':'USB 主机角色未就绪','usb_busy':'USB 接口被占用',
            'source_unavailable':'暂无可用位置','worker_error':'工作进程异常','clear_unconfirmed':'清除状态未确认',
            'bridge_error':'桥接异常','worker_stale':'工作进程状态过期'}
    phase=phases.get(status['phase'],'状态未知')
    transport={'usb':'USB','wifi':'Wi-Fi'}.get(status['transport'])
    result=f"目标设备 {phase}" + (f'（{transport}）' if transport else '')
    if 'target_count' in status:
        result += f" · {status['connected_count']}/{status['target_count']}"
    source=sources.get(status['source'],'未知')
    max_age={'inertial':500,'fused':5000}.get(status['source'],10000)
    if status['phase']=='connected' and status['worker_state']=='running' and status['fix_age_ms'] is not None and status['fix_age_ms'] <= max_age:
        result+=f' · 正在发送{source}位置'
    elif status['worker_state']=='stale': result+=' · 位置已过期'
    elif status['phase']=='connected': result+=f' · 等待定位（来源：{source}）'
    message=issues.get(status['issue'])
    if message: result+=' · '+message
    return result
