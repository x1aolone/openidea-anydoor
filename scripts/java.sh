#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME=${ANYDOOR_JDK17:-$(/usr/libexec/java_home -v 17)}
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p .work/{lib,bridge,agent}
# 参数依次为本地文件、来源地址和预期摘要。
fetch_file() {
  if [[ ! -f "$1" ]]; then curl -fsSL --retry 2 "$2" -o "$1.part"; mv "$1.part" "$1"; fi
  echo "$3  $1" | shasum -a 256 -c -
}
fetch_file .work/lib/gson.jar https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.11.0/gson-2.11.0.jar 57928d6e5a6edeb2abd3770a8f95ba44dce45f3b23b7a9dc2b309c581552a78b
fetch_file .work/lib/vmtool.jar https://repo.maven.apache.org/maven2/com/taobao/arthas/arthas-vmtool/3.6.7/arthas-vmtool-3.6.7.jar 6fcbe8960c358e33c79a449a11706016e78f48b61b5853cba9f9ab615c4ebb78
fetch_file .work/lib/libArthasJniLibrary.dylib https://raw.githubusercontent.com/lgp547/any-door/bba5b6e7ce058e2b0d4c7e14f4335d78b51b33ba/any-door-attach/src/main/resources/vmlib/libArthasJniLibrary.dylib 0303596747e66963f327f28d10e9412b9ce275140e733fde09bb01b94bafabc6
fetch_file .work/spring-core.jar https://repo.maven.apache.org/maven2/org/springframework/spring-core/6.2.9/spring-core-6.2.9.jar 9fa0622baf738c9b46f484cdde35c4a97a2a65b1da4426dad0d707d0a8aa3d90
fetch_file .work/lib/asm.jar https://repo.maven.apache.org/maven2/org/ow2/asm/asm/9.7.1/asm-9.7.1.jar 8cadd43ac5eb6d09de05faecca38b917a040bb9139c7edeb4cc81c740b713281
mkdir -p .work/bootstrap
javac -encoding UTF-8 --release 17 -cp .work/lib/gson.jar:.work/spring-core.jar:.work/lib/asm.jar -d .work/bridge java/common/*.java java/bridge/*.java java/upstream/*.java
javac -encoding UTF-8 --release 11 -cp '.work/lib/gson.jar:.work/lib/asm.jar:.work/lib/vmtool.jar' -d .work/agent java/agent/*.java java/common/*.java
javac -encoding UTF-8 --release 11 -d .work/bootstrap java/bootstrap/*.java
printf 'Agent-Class: anydoor.v3.Entry\n' >.work/agent-manifest
jar --create --date=2026-01-01T00:00:00Z --file .work/lib/agent.jar --manifest .work/agent-manifest -C .work/bootstrap .
jar --create --date=2026-01-01T00:00:00Z --file .work/lib/worker.jar -C .work/agent .
printf 'Main-Class: anydoor.Bridge\nClass-Path: gson.jar asm.jar\n' >.work/manifest
jar --create --date=2026-01-01T00:00:00Z --file .work/lib/bridge.jar --manifest .work/manifest -C .work/bridge .
python - <<'CHECK'
from zipfile import ZipFile
for jar in ['agent','worker','vmtool','asm','gson']:
    with ZipFile('.work/lib/'+jar+'.jar') as f:
        for name in f.namelist():
            if name.endswith('.class') and not name.startswith('META-INF/versions/'):
                assert int.from_bytes(f.read(name)[6:8], 'big') <= 55, name
CHECK
