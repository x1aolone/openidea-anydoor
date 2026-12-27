"""只启动和调用本仓库的多模块示例。缓存模型放在隔离的示例 target 下。"""
from pathlib import Path
import json
import shutil
import subprocess
import tempfile
import uuid

BASE = Path(__file__).resolve().parents[1]
DEMO = BASE / 'examples/multi-demo'
BRIDGE = BASE / '.work/lib/bridge.jar'
SOURCE = DEMO / 'service/src/main/java/sample/QueryService.java'
JDK = Path('/Library/Java/JavaVirtualMachines')
JAVA = JDK / 'zulu-21.jdk/Contents/Home/bin/java'


def send(home, request):
    """旧版回归用例通过 V3 提交后按原编号查询，保持原断言。"""
    if request['op'] != 'run':
        return exchange(home, request)
    import time
    job = dict(request, op='submit', v=3, secret=request['requestId'] + '-fixture')
    reply = exchange(home, job)
    for _ in range(30):
        if reply.get('error') or reply.get('seq') == 4:
            return reply
        time.sleep(.1)
        task = dict(requestId=job['requestId'], secret=job['secret'], target=job['target'], detail=True)
        reply = exchange(home, dict(op='status', tasks=[task]))['records'][0]
    raise TimeoutError(job['requestId'])


def exchange(home, request):
    """固定 Bridge 和工作目录，不接受外部可执行文件。"""
    process = subprocess.run([JAVA, f'-Duser.home={home}', '-jar', BRIDGE], cwd=DEMO,
                             input=json.dumps(request), text=True, capture_output=True, timeout=20, check=True)
    return json.loads(process.stdout)


def inspect(home, method):
    """生成指定示例方法的只读请求和候选。"""
    text = SOURCE.read_text()
    request = dict(op='inspect', path=str(SOURCE), text=text, cursor=text.index(method))
    result = send(home, request)
    assert 'targets' in result, result
    return request, result


def exercise(home, jdk, disabled, variant):
    """校验参数文件、隔离缓存映射、进程失效、动态加载限制和请求去重。"""
    build = home / 'Library/Application Support/ai.l0ng.openidea/cache/0123456789abcdef/build/java-build/_root'
    model = build / 'model.json'
    projects, cp = [], []
    for module in ['launcher', 'service']:
        folder = DEMO / module
        output = build / f'out/demo.{module}/classes'
        shutil.copytree(folder / 'target/classes', output)
        cp.append(str(output))
        projects.append(dict(dir=str(folder), main=dict(output=str(output), sourceRoots=[str(folder / 'src/main/java')])))
    if variant:
        # 仅改变隔离编译副本，保持编辑器源码和时间戳不变。
        copy = home / SOURCE.name
        original = SOURCE.read_text()
        assert 'long first, long second' in original
        if variant == 'swapped':
            original = original.replace('long first, long second', 'long second, long first')
        if variant == 'renamed':
            original = original.replace('first', 'renamed')
        copy.write_text(original)
        flags = ['-g:none'] if variant == 'missing' else ['-parameters', '-g'] if variant == 'renamed' else ['-g']
        subprocess.run([JDK / jdk / 'Contents/Home/bin/javac', '--release', '11', *flags,
                        '-cp', cp[1], '-d', cp[1], copy], check=True, timeout=20)
    model.write_text(json.dumps(dict(version=1, projects=projects)))
    for lib in ['context', 'aop', 'beans', 'core', 'expression', 'jcl']:
        cp.append(str(Path.home() / f'.m2/repository/org/springframework/spring-{lib}/5.3.23/spring-{lib}-5.3.23.jar'))
    argfile = home / 'debug args.txt'
    argfile.write_text('# 示例参数文件\n-classpath\n"' + ':'.join(cp) + '"\n')
    args = [JDK / jdk / 'Contents/Home/bin/java']
    if disabled:
        args.append('-XX:-EnableDynamicAgentLoading')
    args.extend(['@' + str(argfile), 'sample.Launch', 'cglib'])
    with subprocess.Popen(args, cwd=DEMO, stdout=subprocess.PIPE, text=True) as process:
        try:
            assert process.stdout.readline().strip() == f'示例已就绪 {process.pid}'
            request, result = inspect(home, 'lookup(Long')
            matches = [item for item in result['targets'] if item['pid'] == str(process.pid)]
            if disabled:
                assert not matches and '目标禁止 Attach 或动态加载' in result['diagnostics'], result['diagnostics']
                print(jdk, '动态加载限制识别通过')
                return
            assert len(matches) == 1, result['diagnostics']
            target = matches[0]
            ordered, _ = inspect(home, 'ordered(')
            ordered.update(op='run', target=target, requestId=str(uuid.uuid4()), content='{"second":1,"first":10}')
            bound = send(home, ordered)
            if variant:
                assert '参数名缺失或顺序不符' in bound.get('error', ''), bound
                print(jdk, variant, '不可靠参数绑定已拒绝')
                return
            assert bound.get('resultText') == '9', bound
            tool = SOURCE.with_name('StaticAssembler.java')
            text = tool.read_text()
            for signature, content, expected in [
                ('format(long', '{"state":"READY","second":1.5,"first":10}', 'READY:8.5'),
                ('format(String', '{"value":"Ada"}', 'private:Ada'),
                ('label(StaticAssembler.Row', '{"row":{"name":"Ada"}}', 'Ada'),
                ('first(Page', '{"page":{"original":{"name":"Ada"},"rows":[{"name":"Bob"}]}}', 'Ada:Bob'),
                ('upper(java', '{"rows":[{"name":"Ada"}]}', 'Ada'),
                ('fail()', '{}', None),
            ]:
                call = dict(op='inspect', path=str(tool), text=text, cursor=text.index(signature))
                preview = send(home, call)
                assert preview['source']['staticAccess'] == ('private' if signature == 'format(String' else 'public')
                instance, = [t for t in preview['targets'] if t['pid'] == str(process.pid)]
                selected = send(home, dict(call, target=instance))
                fields = selected['parameterSchema']['fields']
                if signature.startswith('first'):
                    page = fields['page']['fields']
                    assert page['original']['fields']['name']['type'] == 'java.lang.String'
                    assert 'name' in page['rows']['element']['fields']
                if signature.startswith('upper'):
                    assert 'name' in fields['rows']['element']['fields']
                final = send(home, dict(call, op='run', target=instance, content=content, requestId=str(uuid.uuid4())))
                if expected is None:
                    assert final['state'] == 'FAILED' and '静态调用失败' in final['stack'][0], final
                else:
                    assert final['state'] == 'SUCCEEDED' and json.loads(final['resultText']) == expected, final
            print(jdk, '非 Bean 静态方法、私有重载、宽参数、嵌套枚举、DTO 及异常通过')
            request.update(op='run', target=target, requestId=str(uuid.uuid4()), content='{"userId":9223372036854775807}')
            assert send(home, dict(request, target=dict(target, start='invalid'))).get('error')
            projects[1]['dir'] = str(BASE)
            model.write_text(json.dumps(dict(version=1, projects=projects)))
            assert send(home, request).get('error')
            projects[1]['dir'] = str(DEMO / 'service')
            model.write_text(json.dumps(dict(version=1, projects=projects)))
            result = send(home, request)
            assert result.get('resultText') == '9223372036854775807', result
            assert '编号已用' in send(home, request)['error']
            assert '重复' in send(home, dict(request, content='{"userId":1,"userId":2}'))['error']
            assert '未保存' in send(home, dict(request, text=request['text']+' '))['error']
            renamed = dict(request, requestId=str(uuid.uuid4()), content='{"userId":4}')
            assert send(home, renamed)['resultText'] == '4'
            print(jdk, '外部输出映射、错误项目、重复请求、源码不一致、连续执行通过')
        finally:
            process.terminate()
            process.wait(timeout=10)
    assert send(home, request).get('error')
    print(jdk, '进程退出后拒绝旧选择')


if __name__ == '__main__':
    assert SOURCE.is_file() and BRIDGE.is_file()
    for version in ['jdk-11.0.2.jdk', 'zulu-17.jdk', 'zulu-21.jdk']:
        for deny in [False, True]:
            with tempfile.TemporaryDirectory(dir=DEMO / 'launcher/target', prefix='fixture ') as directory:
                exercise(Path(directory), version, deny, None)
    for variant in ['swapped', 'renamed', 'missing']:
        with tempfile.TemporaryDirectory(dir=DEMO / 'launcher/target', prefix='binding ') as directory:
            exercise(Path(directory), 'jdk-11.0.2.jdk', False, variant)
