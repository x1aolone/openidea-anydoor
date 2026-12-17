#!/bin/bash
set -eu
cd "$(dirname "$0")/../examples/spring-demo"
export JAVA_HOME=$(/usr/libexec/java_home -v "${1:-17}")
mkdir -p ../../.work
if [[ ! -f target/cp.txt || ! -f target/classes/demo/Demo.class ]]; then
  mvn_bin="${MVN:-$HOME/Applications/IntelliJ IDEA.app/Contents/plugins/maven/lib/maven3/bin/mvn}"
  "$mvn_bin" -B clean compile org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath -Dmdep.outputFile=target/cp.txt >../../.work/demo-maven.log 2>&1 || { echo 'exit=1' >>../../.work/demo-maven.log; exit 1; }
  echo 'exit=0' >>../../.work/demo-maven.log
fi
exec "$JAVA_HOME/bin/java" -cp "$PWD/target/classes:$(cat target/cp.txt)" demo.Demo
