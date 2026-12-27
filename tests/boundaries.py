"""只在脚本自身新建的示例 JVM 验证返回边界、旧版及无留存模式。"""
import json
import os
import subprocess
import select
import tempfile
import shutil
import time
import uuid
from pathlib import Path
from integration import BASE, BRIDGE, DEMO, JAVA, inspect, send
from recovery import status, wait_result


def boundaries(legacy):
    """legacy 表示是否先用本机保留的 0.2.0 资源执行同一隔离示例。"""
    home = BASE / '.work'
    process = subprocess.Popen(['bash', 'scripts/multi-demo.sh', 'cglib'], env=dict(os.environ, SKIP_COMPILE='1'),
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, start_new_session=True)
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

        if not legacy:
            # 复现安装后带空格的真实 classpath，预览阶段不加载 Agent。
            with tempfile.TemporaryDirectory(dir=home, prefix='plugin files ') as temp:
                jars = []
                for name in ('bridge', 'gson', 'asm'):
                    jar = Path(temp) / ('v3-' + name + '.jar')
                    shutil.copyfile(BRIDGE.with_name(name + '.jar'), jar)
                    jars.append(str(jar))
                request, _ = inspect(home, 'echo(')
                target = job('echo(', '{}')['target']
                request['target'] = target
                reply = subprocess.run([JAVA, '-cp', os.pathsep.join(jars), 'anydoor.Bridge'], cwd=DEMO,
                                       input=json.dumps(request), text=True, capture_output=True, check=True, timeout=15)
                schema = json.loads(reply.stdout)['parameterSchema']
                assert schema == send(home, request)['parameterSchema']
                assert schema['fields']['filter']['fields']['state']['choices'] == ['READY', 'DONE']
                assert '循环' in schema['fields']['filter']['fields']['nested']['reason']
                print('安装布局与开发布局模板一致')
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
            failure = job('failure()', '{}')
            failed = invoke(failure)
            trace = '\n'.join(failed['stack'])
            assert failed['state'] == 'FAILED' and 'IllegalStateException: 校验失败' in trace
            assert 'Caused by: java.lang.IllegalArgumentException: 第 32 行格式错误' in trace
            assert 'Suppressed: java.lang.RuntimeException: 关闭失败' in trace
            assert 'QueryService.failure(QueryService.java:' in trace
            secrets = ('示例敏感异常', 'demo-private', 'demo-hidden')
            assert all(value not in str(failed) for value in secrets)
            # 提交后只等目标控制台输出，模拟面板关闭、没有轮询的情形。
            hidden = dict(job('failure()', '{}'), ephemeral=uuid.uuid4().hex)
            assert send(home, hidden)['requestId'] == hidden['requestId']
            # 第一条异常的输出可能已在管道内，读取到第二个请求号才算验证成功。
            captured = b''
            deadline = time.monotonic() + 8
            while hidden['requestId'].encode() not in captured:
                remaining = deadline - time.monotonic()
                assert remaining > 0 and select.select([process.stderr], [], [], remaining)[0]
                chunk = os.read(process.stderr.fileno(), 8192)
                assert chunk
                captured += chunk
            assert 'stack' not in wait_result(home, hidden, 8)
            assert status(home, hidden, ephemeral=hidden['ephemeral'])['stack'] == failed['stack']
            assert 'stack' not in status(home, hidden, redact=True, ephemeral=hidden['ephemeral'])
            assert status(home, hidden, delete=True)['deleted']
            invalid = job('echo(', '{"filter":{"ids":["bad"]}}')
            assert 'filter.ids[0]' in send(home, invalid)['error']
            assert not (BRIDGE.parent / ('task-' + invalid['requestId'])).exists()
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
    errors = ((captured if not legacy else b"") + process.stderr.buffer.read()).decode()
    if not legacy:
        for task in (failure, hidden):
            assert errors.count('[AnyDoor] ' + task['requestId'] + ' FAILED ') == 1
        assert errors.count(trace) == 2 and all(value not in errors + lines for value in secrets)
        assert ' FAILED ' not in lines
    assert lines.count('切面次数') == (1 if legacy else 8)


if __name__ == '__main__':
    boundaries(False)
    if os.environ.get('VERIFY_INSTALLED_V2') == '1':
        boundaries(True)
