"""只读检查当前 OpenIDEA 的 AnyDoor 安装，记录或核对重启前后的进程及配置。"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PLUGINS = Path.home() / 'Library/Application Support/ai.l0ng.openidea/plugins'
BASELINE = ROOT / '.work/restart.json'


def require(condition, message):
    """检查未通过时终止，不把缺少证据当成通过。"""
    if not condition:
        raise SystemExit(message)


def snapshot():
    """只保留进程标识、插件摘要和授权程序摘要，不写入其他项目或插件信息。"""
    lines = subprocess.check_output(['/bin/ps', '-axo', 'pid,lstart,comm'], text=True).splitlines()
    instances = [line.strip() for line in lines if line.endswith('/OpenIDEA.app/Contents/MacOS/openidea')]
    require(len(instances) == 1, '需要恰好一个运行中的 OpenIDEA 主进程')
    manifest = tomllib.loads((ROOT / 'plugin.toml').read_text())
    plugin, version = manifest['id'], manifest['version']
    installed = PLUGINS / plugin / version
    package = ROOT / 'dist' / f'{plugin}-{version}.oiplugin'
    digest = hashlib.sha256(package.read_bytes()).hexdigest()
    require(digest == Path(str(package) + '.sha256').read_text().split()[0], '安装包摘要不匹配')
    with zipfile.ZipFile(package) as archive:
        for name in archive.namelist():
            if not name.endswith('/'):
                require(archive.read(name) == (installed / name).read_bytes(), f'安装文件不符 {name}')
    require((installed / 'plugin.toml').read_bytes() == (ROOT / 'plugin.toml').read_bytes(), '清单或快捷键声明已变化')
    state = json.loads((PLUGINS / 'state.json').read_text())
    require(plugin not in json.dumps(state['disabled']), '插件已停用')
    grants = json.loads((PLUGINS / 'grants.json').read_text())['grants']
    records = [g for row in grants for g in row if isinstance(g, dict)
               and g.get('pluginId') == plugin and g.get('version') == version]
    require(len(records) == 1 and records[0]['confirmed'], '未确认当前版本授权')
    record = records[0]
    require(set(record['granted']) == set(manifest['capabilities']['required']), '权限变化')
    java = record['binaries']['process:java']
    require(Path(java['path']).parent.name == 'bin', '未绑定真实 JDK')
    # 宿主用 BLAKE3 校验授权。单独记录文件 SHA-256，重启后分别比较两项。
    java_digest = hashlib.sha256(Path(java['path']).read_bytes()).hexdigest()
    print('安装包、安装文件、快捷键声明与权限清单通过，已读取 Java 文件摘要')
    return {'process': instances[0], 'package': digest, 'java': java_digest, 'grant': java['hash'], 'path': java['path']}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--before', action='store_true', help='在重启前保存一次基线')
    args = parser.parse_args()
    current = snapshot()
    if args.before:
        BASELINE.parent.mkdir(exist_ok=True)
        BASELINE.write_text(json.dumps(current))
        print('重启前基线已保存')
    else:
        require(BASELINE.exists(), '缺少重启前基线')
        previous = json.loads(BASELINE.read_text())
        require(previous['process'] != current['process'], '尚未观察到 OpenIDEA 完整重启')
        require(all(previous[k] == current[k] for k in ('java', 'grant', 'path', 'package')), '重启后安装包或 Java 授权变化')
        print('主进程已更换，静态检查通过。仍需实按快捷键并核对示例回执。')
