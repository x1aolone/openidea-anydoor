#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
bash scripts/java.sh
jdk=${ANYDOOR_JDK17:-$(/usr/libexec/java_home -v 17)}
mkdir -p .work/checks
cp=".work/checks:.work/bridge:.work/agent:.work/lib/*"
"$jdk/bin/javac" -encoding UTF-8 -cp "$cp" -d .work/checks tests/*.java
"$jdk/bin/java" -ea -cp "$cp" anydoor.Checks
node --check web/app.js
node --test tests/*.test.js
