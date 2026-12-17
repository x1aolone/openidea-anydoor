"""只在脚本自身新建的示例 JVM 验证返回边界、旧版及无留存模式。"""
import json
import os
import subprocess
import time
import uuid
from pathlib import Path
from integration import BASE, BRIDGE, DEMO, JAVA, inspect, send
from recovery import status, wait_result


def boundaries(legacy):
    """legacy 表示是否先用本机保留的 0.2.0 资源执行同一隔离示例。"""
    home = BASE / '.work'
    process = subprocess.Popen(['bash', 'scripts/multi-demo.sh', 'cglib'], env=dict(os.environ, SKIP_COMPILE='1'),
                               stdout=subprocess.PIPE, text=True, start_new_session=True)
    try:
        for line in process.stdout:
            if '示例已就绪' in line:
                pid = line.strip().split()[-1]
                break
        def job(method, content):
            """以子进程 PID、启动类及源码位置固定本次测试目标。"""
            request, preview = inspect(home, method)
            target, = [t for t in preview['targets'] if t['pid'] == pid and t['main'] == 'sample.Launch']
            return dict(request, v=3, op='submit', target=target, content=content,
                        requestId=str(uuid.uuid4()), secret=uuid.uuid4().hex)

        def invoke(request):
            """调用一次并按相同编号查询和清理。"""
            reply = send(home, request)
            assert reply.get('requestId') == request['requestId'], reply
            final = wait_result(home, request, 8)
            assert final['seq'] == 4, final
            assert status(home, request, delete=True)['deleted']
            print(request['requestId'], final['state'], final.get('returnKind'), final.get('displayError'))
            return final

        if legacy:
            old = Path.home() / 'Library/Application Support/ai.l0ng.openidea/plugins/.data/x1aolone.anydoor/files/bridge.jar'
            first = dict(job('lookup(Long', '{"userId":7}'), op='run')
            result = subprocess.run([JAVA, '-jar', old], cwd=DEMO, input=json.dumps(first), text=True, capture_output=True, check=True, timeout=15)
            assert json.loads(result.stdout)['resultText'] == '7'
            rejection = invoke(job('lookup(Long', '{"userId":8}'))
            assert rejection['state'] == 'REJECTED' and '旧版' in rejection['error']
            print('V2 已加载，V3 明确拒绝')
        else:
            assert invoke(job('lookup(Long', '{"userId":null}'))['returnKind'] == 'null'
            assert '循环' in invoke(job('cycle()', '{}'))['resultText']
            assert '截断' in invoke(job('large()', '{}'))['resultText']
            assert '展示失败' in invoke(job('nonFinite()', '{}'))['displayError']
            failed = invoke(job('failure()', '{}'))
            assert failed['state'] == 'FAILED' and '示例敏感异常' not in str(failed) and len(failed['stack']) <= 12
            assert 'filter.ids[0]' in invoke(job('echo(', '{"filter":{"ids":["bad"]}}'))['error']
            values = invoke(job('echo(', '{"filter":{"password":"sensitive","amount":123456789123.4500}}'))['resultText']
            assert 'sensitive' not in values and '***' in values and '123456789123.4500' in values
            private = dict(job('lookup(Long', '{"userId":123456789}'), ephemeral=uuid.uuid4().hex)
            assert send(home, private).get('requestId') == private['requestId']
            assert 'resultText' not in wait_result(home, private, 8)
            file = BRIDGE.parent / ('task-' + private['requestId']) / 'state'
            assert file.stat().st_mode & 0o777 == 0o600 and file.parent.stat().st_mode & 0o777 == 0o700
            assert b'123456789' not in file.read_bytes()
            assert status(home, private, ephemeral=private['ephemeral'])['resultText'] == '123456789'
            saved = file.with_name('saved')
            file.rename(saved)
            try:
                file.symlink_to(saved)
                assert status(home, private, delete=True)['state'] == 'UNKNOWN' and saved.is_file()
            finally:
                if file.is_symlink():
                    file.unlink()
                saved.rename(file)
            assert status(home, private, redact=True)['expired']
            assert status(home, private, delete=True)['deleted']
            print('类型、精度、脱敏、无留存、软链接拒绝与回执权限通过')
    finally:
        if process.poll() is None:
            os.killpg(process.pid, 15)
            process.wait(timeout=10)
        lines = process.stdout.read()
        print(lines)
    assert lines.count('切面次数') == (1 if legacy else 7)


if __name__ == '__main__':
    boundaries(False)
    if os.environ.get('VERIFY_INSTALLED_V2') == '1':
        boundaries(True)
