#!/usr/bin/env bash
# Deterministic end-to-end checks of handoff selection without downloading SDKs.
set -Eeuo pipefail

die() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }
assert_file() { [[ -f "$1" ]] || die "Missing: $1"; }
assert_absent() { [[ ! -e "$1" ]] || die "Unexpected file: $1"; }
should_fail() { if "$@" >/dev/null 2>&1; then die "Unexpected success: $*"; fi; }

work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

# Keep successful checks quiet, but report both output streams on failure.
run_checked() {
    local status
    if "$@" >"$work/command.log" 2>&1; then
        return 0
    else
        status=$?
        printf 'FAIL (exit %s):' "$status" >&2
        printf ' %q' "$@" >&2
        printf '\n' >&2
        cat -- "$work/command.log" >&2 || true
        return "$status"
    fi
}

source="$work/source"
mkdir -p "$source/scripts" "$source/src/backend/sharewise/.mvn/wrapper" "$source/src/frontend" \
    "$source/src/tests" \
    "$work/toolchain-content/jdk-test/bin" "$work/toolchain-content/node-test/bin" \
    "$work/toolchain-content/maven-test/bin" "$work/vendor"
cp "$(dirname "${BASH_SOURCE[0]}")/create-offline-handoff.sh" "$source/scripts/"
chmod +x "$source/scripts/create-offline-handoff.sh"
cat > "$source/src/backend/sharewise/pom.xml" <<'XML'
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <!-- Opt-in plugin must not be prefetched by a routine handoff build. -->
    <profiles><profile>
        <id>jooq-codegen-identity</id>
        <build><plugins><plugin>
            <groupId>org.jooq</groupId><artifactId>jooq-codegen-maven</artifactId>
        </plugin></plugins></build>
    </profile></profiles>
</project>
XML
printf 'wrapper descriptor\n' > "$source/src/backend/sharewise/.mvn/wrapper/maven-wrapper.properties"
mkdir -p "$source/src/backend/sharewise/hosts/modulith" "$source/src/backend/sharewise/target/ignored"
printf 'child descriptor\n' > "$source/src/backend/sharewise/hosts/modulith/pom.xml"
printf 'ignored generated descriptor\n' > "$source/src/backend/sharewise/target/ignored/pom.xml"
printf 'frontend descriptor\n' > "$source/src/frontend/package.json"
printf 'frontend lock\n' > "$source/src/frontend/package-lock.json"
printf 'shared test resource\n' > "$source/src/tests/shared-resource.txt"

cat > "$work/toolchain-content/jdk-test/bin/java" <<'EOF'
#!/usr/bin/env bash
printf 'openjdk version "25.0.1"\n' >&2
EOF
cat > "$work/toolchain-content/jdk-test/bin/javac" <<'EOF'
#!/usr/bin/env bash
exit 0
EOF
cat > "$work/toolchain-content/maven-test/bin/mvn" <<'EOF'
#!/usr/bin/env bash
set -eu
if [[ "${1:-}" == -version ]]; then echo 'Apache Maven 3.10.0'; exit; fi
for arg in "$@"; do case "$arg" in -Dmaven.repo.local=*) repo=${arg#*=} ;; esac; done
[[ -n "${repo:-}" ]] || exit 2
# A real build must replace the overbroad plugin prefetch.
[[ " $* " != *' dependency:go-offline '* ]] || exit 4
[[ " $* " != *' -Pjooq-codegen-identity '* ]] || exit 5
[[ " $* " != *' org.jooq:jooq-codegen-maven:generate '* ]] || exit 5
[[ " $* " == *' -Punit-tests clean verify'* ]] || exit 6
[[ -f ../../tests/shared-resource.txt ]] || { echo 'Missing shared test resource' >&2; exit 7; }
[[ -f hosts/modulith/pom.xml && ! -e target/ignored/pom.xml ]] || exit 8
if [[ " $* " == *' -o '* ]]; then
    [[ -f "$repo/cached-maven-artifact" ]] || exit 3
else
    mkdir -p "$repo"
    touch "$repo/cached-maven-artifact"
fi
EOF
cat > "$work/toolchain-content/node-test/bin/node" <<'EOF'
#!/usr/bin/env bash
[[ "${1:-}" == --version ]] && { echo 'v24.3.0'; exit; }
exit 2
EOF
cat > "$work/toolchain-content/node-test/bin/npm" <<'EOF'
#!/usr/bin/env bash
set -eu
if [[ "${1:-}" == ci ]]; then
    [[ -f ../tests/shared-resource.txt ]] || { echo 'Missing shared test resource' >&2; exit 7; }
    if [[ " $* " == *' --offline '* ]]; then
        [[ -f "$NPM_CONFIG_CACHE/cached-node-package" ]] || exit 3
    else
        mkdir -p "$NPM_CONFIG_CACHE"
        touch "$NPM_CONFIG_CACHE/cached-node-package"
    fi
fi
EOF
chmod +x "$work"/toolchain-content/*/bin/*
(cd "$work/toolchain-content" && tar -czf "$work/vendor/jdk.tar.gz" jdk-test)
(cd "$work/toolchain-content" && tar -cJf "$work/vendor/node.tar.xz" node-test)
python3 - "$work/toolchain-content/maven-test" "$work/vendor/maven.zip" <<'PY'
from pathlib import Path
from zipfile import ZipFile
import sys
root, target = map(Path, sys.argv[1:])
with ZipFile(target, 'w') as archive:
    for path in root.rglob('*'):
        archive.write(path, Path(root.name) / path.relative_to(root))
PY

pack() {
    local selection="$1"
    local -a args=(--output "$work/$selection/deps.tar.gz" --cache-dir "$work/vendor")
    # Test that omitting --deps retains the original combined behavior.
    if [[ "$selection" != all ]]; then args+=(--deps "$selection"); fi
    if [[ "$2" == yes ]]; then
        args+=(--jdk "$work/vendor/jdk.tar.gz" --maven "$work/vendor/maven.zip")
    fi
    if [[ "$3" == yes ]]; then args+=(--node "$work/vendor/node.tar.xz"); fi
    run_checked "$source/scripts/create-offline-handoff.sh" pack "${args[@]}"
    mkdir -p "$work/$selection/deps"
    tar -xzf "$work/$selection/deps.tar.gz" -C "$work/$selection/deps"
    run_checked "$work/$selection/deps/verify-offline.sh" verify "$work/$selection/deps" --source "$source" \
        --toolchains "$work/$selection/toolchains"
}

# Explicit local vendor archives make these runs network-independent.
pack all yes yes
pack maven yes no
pack node no yes

assert_file "$work/all/deps/cache/maven/cached-maven-artifact"
assert_file "$work/all/deps/cache/npm/cached-node-package"
[[ $(wc -l < "$work/all/deps/manifest/toolchain-files.txt") == 3 ]] || die 'all toolchains'
assert_file "$work/maven/deps/cache/maven/cached-maven-artifact"
assert_absent "$work/maven/deps/cache/npm"
assert_absent "$work/maven/toolchains/node.tar.xz"
[[ $(wc -l < "$work/maven/deps/manifest/toolchain-files.txt") == 2 ]] || die 'maven toolchains'
assert_file "$work/node/deps/cache/npm/cached-node-package"
assert_absent "$work/node/deps/cache/maven"
assert_absent "$work/node/toolchains/jdk.tar.gz"
assert_absent "$work/node/toolchains/maven.zip"
[[ $(wc -l < "$work/node/deps/manifest/toolchain-files.txt") == 1 ]] || die 'node toolchains'

# Every source POM is included; generated targets and unselected inputs are not.
manifest="$work/maven/deps/manifest/dependencies.sha256"
grep -q '  src/backend/sharewise/hosts/modulith/pom.xml$' "$manifest" || die 'missing child descriptor'
[[ $(wc -l < "$manifest") == 3 ]] || die 'unexpected Maven descriptors'
[[ $(wc -l < "$work/all/deps/manifest/dependencies.sha256") == 5 ]] || die 'unexpected combined descriptors'
[[ $(wc -l < "$work/node/deps/manifest/dependencies.sha256") == 2 ]] || die 'unexpected Node descriptors'

# Unselected descriptors/projects are not required for partial verification.
cp -a "$source" "$work/node-source"
rm -rf "$work/node-source/src/backend"
run_checked "$work/node/deps/verify-offline.sh" verify "$work/node/deps" --source "$work/node-source" \
    --toolchains "$work/node/toolchains"
printf 'changed node lock\n' > "$work/node-source/src/frontend/package-lock.json"
should_fail "$work/node/deps/verify-offline.sh" verify "$work/node/deps" --source "$work/node-source" \
    --toolchains "$work/node/toolchains"
cp -a "$source" "$work/maven-source"
rm -rf "$work/maven-source/src/frontend"
run_checked "$work/maven/deps/verify-offline.sh" verify "$work/maven/deps" --source "$work/maven-source" \
    --toolchains "$work/maven/toolchains"
printf 'changed backend POM\n' > "$work/maven-source/src/backend/sharewise/pom.xml"
should_fail "$work/maven/deps/verify-offline.sh" verify "$work/maven/deps" --source "$work/maven-source" \
    --toolchains "$work/maven/toolchains"

# The exact descriptor set matters even when all originally listed hashes match.
cp -a "$source/src/backend/sharewise/pom.xml" "$work/maven-source/src/backend/sharewise/pom.xml"
child="$work/maven-source/src/backend/sharewise/hosts/modulith/pom.xml"
printf 'changed child descriptor\n' > "$child"
should_fail "$work/maven/deps/verify-offline.sh" verify "$work/maven/deps" --source "$work/maven-source" \
    --toolchains "$work/maven/toolchains"
rm "$child"
should_fail "$work/maven/deps/verify-offline.sh" verify "$work/maven/deps" --source "$work/maven-source" \
    --toolchains "$work/maven/toolchains"
cp "$source/src/backend/sharewise/hosts/modulith/pom.xml" "$child"
mkdir -p "$work/maven-source/src/backend/sharewise/extra"
printf 'new child descriptor\n' > "$work/maven-source/src/backend/sharewise/extra/pom.xml"
should_fail "$work/maven/deps/verify-offline.sh" verify "$work/maven/deps" --source "$work/maven-source" \
    --toolchains "$work/maven/toolchains"

# The checksum manifest must not reference unrelated original archives.
printf '%064d  extraneous.tar.gz\n' 0 >> "$work/maven/deps/manifest/toolchain-archive-sha256.txt"
should_fail "$work/maven/deps/verify-offline.sh" verify "$work/maven/deps" --source "$source" \
    --toolchains "$work/maven/toolchains"

# Selected verification fails closed on missing toolchains or cache entries.
mv "$work/node/toolchains/node.tar.xz" "$work/node/toolchains/node.tar.xz.saved"
should_fail "$work/node/deps/verify-offline.sh" verify "$work/node/deps" --source "$source" \
    --toolchains "$work/node/toolchains"
mv "$work/node/toolchains/node.tar.xz.saved" "$work/node/toolchains/node.tar.xz"
rm "$work/node/deps/cache/npm/cached-node-package"
should_fail "$work/node/deps/verify-offline.sh" verify "$work/node/deps" --source "$source" \
    --toolchains "$work/node/toolchains"

# Older, complete handoffs without the selection file remain verifiable.
rm "$work/all/deps/manifest/dependency-selection.txt"
run_checked "$work/all/deps/verify-offline.sh" verify "$work/all/deps" --source "$source" \
    --toolchains "$work/all/toolchains"

# The opt-in code generator is not part of the offline build or its cache.
assert_absent "$work/all/deps/cache/maven/cached-jooq-codegen"
assert_absent "$work/maven/deps/cache/maven/cached-jooq-codegen"

# Default filenames keep partial variants separate from the original bundle.
run_checked "$source/scripts/create-offline-handoff.sh" pack --deps node \
    --node "$work/vendor/node.tar.xz" --cache-dir "$work/vendor"
assert_file "$source/.offline-handoff-cache/sharewise-offline-deps-node-linux-x64.tar.gz"

should_fail "$source/scripts/create-offline-handoff.sh" pack --deps invalid
should_fail "$source/scripts/create-offline-handoff.sh" pack --deps node --jdk "$work/vendor/jdk.tar.gz"
should_fail "$source/scripts/create-offline-handoff.sh" pack --deps maven --node "$work/vendor/node.tar.xz"
printf 'PASS: full, Maven-only and Node-only bundles; excluded optional jOOQ codegen; offline verification; selective manifests; legacy compatibility; invalid options\n'
