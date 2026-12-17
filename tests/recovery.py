"""隔离示例上的 V3 受理、忙拒绝、退出与恢复。"""
from integration import BASE, DEMO, inspect, send, BRIDGE
import json
import subprocess
import time
import uuid
import os


def status(home, task, **options):
    """仅按原编号查询，不发起新的调用。"""
    meta = {key: task[key] for key in ('requestId', 'secret', 'target')}
    return send(home, dict(op='status', tasks=[dict(meta, detail=True, **options)]))['records'][0]


def wait_result(home, task, timeout):
    """按单调时间上限轮询指定任务。"""
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        reply = status(home, task)
        if reply.get('seq') == 4 or reply.get('state') == 'UNKNOWN':
            return reply
        time.sleep(min(2, timeout / 20))
    raise TimeoutError(task['requestId'])


def exercise(mode, seconds):
    """mode 指定代理类型，seconds 指定示例等待时长。"""
    home = BASE / '.work'
    process = subprocess.Popen(['bash', 'scripts/multi-demo.sh', mode], env=dict(os.environ, SKIP_COMPILE='1'),
                               stdout=subprocess.PIPE, text=True, start_new_session=True)
    try:
        for line in process.stdout:
            if '示例已就绪' in line:
                pid = line.strip().split()[-1]
                break
        req, preview = inspect(home, 'lookup(Long' if mode == 'jdk' else 'waitFor(')
        target, = [t for t in preview['targets'] if t['pid'] == pid]
        content = '{"userId":7}' if mode == 'jdk' else json.dumps(dict(seconds=seconds))
        req.update(v=3, op='submit', target=target, content=content, requestId=str(uuid.uuid4()), secret=uuid.uuid4().hex)
        start = time.monotonic()
        reply = send(home, req)
        print(mode, seconds, pid, '首次回执', round(time.monotonic()-start, 3), reply, flush=True)
        assert reply.get('requestId') == req['requestId']
        if seconds:
            assert time.monotonic()-start < 6
            for _ in range(8):
                progress = status(home, req)
                print(progress, flush=True)
                if progress['state'] not in ('SUBMITTING', 'ACCEPTED'):
                    break
                time.sleep(.15)
            assert progress['state'] == 'RUNNING', progress
            assert send(home, req).get('error')
            busy = dict(req, requestId=str(uuid.uuid4()))
            assert send(home, busy)['state'] == 'REJECTED'
            assert status(home, busy, delete=True)['deleted']
            assert status(home, dict(req, secret='invalid'))['state'] == 'UNKNOWN'
            if seconds == 10:
                os.kill(int(pid), 15)
                process.wait(timeout=10)
                assert status(home, req)['state'] == 'UNKNOWN'
                print('目标退出后为未知')
                return
        final = wait_result(home, req, seconds+10)
        assert final['state'] == 'SUCCEEDED' and final['resultText'] == str(seconds or 7), final
        assert status(home, req) == final
        assert 'resultText' not in status(home, req, redact=True)
        assert status(home, req, delete=True)['deleted']
        print('回执恢复与清理通过', final, flush=True)
    finally:
        if process.poll() is None:
            os.killpg(process.pid, 15)
            process.wait(timeout=10)
        lines = process.stdout.read()
        print(lines, flush=True)
        assert lines.count('切面次数') == 1, lines


if __name__ == '__main__':
    exercise('cglib', 8)
    exercise('cglib', 90)
    exercise('cglib', 10)
    exercise('jdk', 0)
