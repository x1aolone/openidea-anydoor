#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -x .work/cargo/bin/cargo ]]; then
  export CARGO_HOME="$PWD/.work/cargo" RUSTUP_HOME="$PWD/.work/rustup" PATH="$PWD/.work/cargo/bin:$PATH"
fi
if [[ ! -d .work/sdk/.git ]]; then
  git clone --sparse --filter=blob:none --depth=1 -b v0.1.58 https://github.com/l0ng-ai/openidea .work/sdk
  git -C .work/sdk sparse-checkout set sdk/rust/openidea-plugin wit
fi
[[ $(git -C .work/sdk rev-parse HEAD) = df1af844087375e459b6cfb366c10e3e76ee990c ]] || exit 1
# 清除本项目的旧编译目录，避免打进已移除的类或页面。
rm -rf .work/bridge .work/agent .work/bootstrap dist/stage
bash scripts/java.sh
cargo build --locked --target wasm32-wasip2 --release
mkdir -p dist/stage/dist
cp target/wasm32-wasip2/release/openidea_anydoor.wasm dist/stage/dist/plugin.wasm
cp plugin.toml CHANGELOG.md CHANGELOG.zh-CN.md dist/stage/
cp -R web dist/stage/
cp LICENSE NOTICE dist/stage/web/
pkg=x1aolone.anydoor-0.3.2.oiplugin
scripts/cli.sh check stage
scripts/cli.sh pack stage --out "$pkg"
scripts/cli.sh check "$pkg"
(cd dist && shasum -a 256 "$pkg" > "$pkg.sha256")
