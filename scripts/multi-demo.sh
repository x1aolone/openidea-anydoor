#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../examples/multi-demo"
jdk=${DEMO_JAVA_HOME:-/Library/Java/JavaVirtualMachines/jdk-11.0.2.jdk/Contents/Home}
cp="launcher/target/classes:service/target/classes"
for lib in context aop core beans expression jcl; do
  jar="$HOME/.m2/repository/org/springframework/spring-$lib/5.3.23/spring-$lib-5.3.23.jar"
  [[ -f "$jar" ]] || { echo "请先用 Maven 编译 multi-demo"; exit 1; }
  cp="$cp:$jar"
done
mkdir -p launcher/target/classes service/target/classes
if [[ ${SKIP_COMPILE:-0} != 1 ]]; then
  "$jdk/bin/javac" --release 11 -g -encoding UTF-8 -d service/target/classes service/src/main/java/sample/*.java
  "$jdk/bin/javac" --release 11 -g -encoding UTF-8 -cp "$cp" -d launcher/target/classes launcher/src/main/java/sample/*.java
fi
if [[ ${COMPILE_ONLY:-0} == 1 ]]; then exit 0; fi
printf '%s\n' '-classpath' "\"$cp\"" >"launcher/target/java-analyzer-cp-$$.args"
"$jdk/bin/java" "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0" "@launcher/target/java-analyzer-cp-$$.args" sample.Launch "${1:-cglib}"
