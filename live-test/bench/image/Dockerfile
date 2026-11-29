# syntax=docker/dockerfile:1
# check=skip=InvalidDefaultArgInFrom
# Product image of the agent benchmark (idesense-bench-<product>:p2).
# `python3 -m bench.images build <product>` makes the build context (this file, entry.sh, aids/, setup/,
# ws/<slot id>/<product>/) and builds with `--build-arg PRODUCT=<a product of bench/products.json>`,
# `--build-arg SLOTS_ROOT=<the slots root of the host>` and a `--build-arg` for each pin of
# live-test/manifest.json (BASE_IMAGE and the versions and checksums below). setup/ has the files of
# `image.setup` of the recipe, from live-test/real-products/_setup/<product>/. The warm step mounts setup/, and no
# layer keeps it. The trees come from their master manifests, with no agent instruction file of the product, no
# .idea, no .venv and no .git. In the image each tree is at its slot path SLOTS_ROOT/<slot id>/<product>, as on the
# host. The image runs as `ubuntu`, the default user of the base image; /home/ubuntu is the home of that user in the
# image.
# PRODUCT, BASE_IMAGE, SLOTS_ROOT and the pins have no default on purpose (so the check above is off): a build without
# them fails. An empty CLAUDE_CODE_VERSION fails too (`test -n`); else npm installs the latest version. `bench.images
# build` checks each pin before the build.
ARG PRODUCT
ARG BASE_IMAGE
ARG SLOTS_ROOT

FROM ${BASE_IMAGE} AS base
ARG DEBIAN_FRONTEND=noninteractive
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl git jq ripgrep less file unzip \
      build-essential python3 python3-venv \
 && rm -rf /var/lib/apt/lists/*
ENV LANG=C.UTF-8

# Node from the official archive; the SHA-256 is that of
# https://nodejs.org/dist/v<NODE_VERSION>/SHASUMS256.txt.
ARG NODE_VERSION
ARG NODE_SHA256
RUN curl -fsSLo /tmp/node.tar.gz "https://nodejs.org/dist/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-x64.tar.gz" \
 && echo "${NODE_SHA256}  /tmp/node.tar.gz" | sha256sum -c - \
 && mkdir /opt/node \
 && tar -xzf /tmp/node.tar.gz -C /opt/node --strip-components=1 --no-same-owner \
 && rm /tmp/node.tar.gz
ENV PATH=/opt/node/bin:$PATH

ARG CLAUDE_CODE_VERSION
RUN test -n "${CLAUDE_CODE_VERSION}" \
 && npm install -g "@anthropic-ai/claude-code@${CLAUDE_CODE_VERSION}" \
 && npm cache clean --force
ENV DISABLE_AUTOUPDATER=1

ARG SLOTS_ROOT
RUN mkdir -p "${SLOTS_ROOT}" \
 && chown -R ubuntu:ubuntu /home/ubuntu "${SLOTS_ROOT}"

# caddy: Go from the official archive; the SHA-256 is that of https://go.dev/dl/?mode=json&include=all.
FROM base AS caddy-tools
ARG GO_VERSION
ARG GO_SHA256
RUN curl -fsSLo /tmp/go.tar.gz "https://go.dev/dl/go${GO_VERSION}.linux-amd64.tar.gz" \
 && echo "${GO_SHA256}  /tmp/go.tar.gz" | sha256sum -c - \
 && tar -xzf /tmp/go.tar.gz -C /usr/local --no-same-owner \
 && rm /tmp/go.tar.gz
ENV PATH=/usr/local/go/bin:/home/ubuntu/go/bin:$PATH

# beets: uv from its GitHub release; the SHA-256 is that of the release file
# uv-x86_64-unknown-linux-gnu.tar.gz.sha256.
FROM base AS beets-tools
ARG UV_VERSION
ARG UV_SHA256
RUN curl -fsSLo /tmp/uv.tar.gz "https://github.com/astral-sh/uv/releases/download/${UV_VERSION}/uv-x86_64-unknown-linux-gnu.tar.gz" \
 && echo "${UV_SHA256}  /tmp/uv.tar.gz" | sha256sum -c - \
 && tar -xzf /tmp/uv.tar.gz -C /usr/local/bin --strip-components=1 --no-same-owner \
 && rm /tmp/uv.tar.gz

# django: uv of the beets stage and the Python 3.12 of the base.
FROM beets-tools AS django-tools

# webpack: yarn through corepack of the Node of the base. `corepack enable` runs as root and puts its shims into
# /opt/node/bin. Corepack takes yarn 1.22.22 from the npm registry, as the packageManager field of the tree names it,
# and checks the SHA-512 of that field. The environment stops the download prompt of corepack, stops corepack from a
# change of package.json, and stops yarn from a write of ~/.yarnrc.
FROM base AS webpack-tools
RUN corepack enable
ENV COREPACK_ENABLE_DOWNLOAD_PROMPT=0 COREPACK_ENABLE_AUTO_PIN=0 YARN_DISABLE_SELF_UPDATE_CHECK=true

# jitsi-videobridge: Temurin JDK 17 from the Adoptium release on GitHub, and Maven from Maven Central. The SHA-256 of
# the JDK is that of the release file <archive>.sha256.txt and of
# https://api.adoptium.net/v3/assets/feature_releases/17/ga. The SHA-512 of Maven is that of <archive>.sha512 on Maven
# Central, the same value as on https://dlcdn.apache.org/maven/maven-3/<MAVEN_VERSION>/binaries/. Apache publishes no
# SHA-256 of Maven. The file name of the JDK has the version with _ in place of +. The warm step, the gate check and a
# run get the same Maven heap of 3 GB; the default heap of a JVM in a 6 GB container is 1.5 GB.
FROM base AS jitsi-videobridge-tools
ARG JDK17_VERSION
ARG JDK17_SHA256
ARG MAVEN_VERSION
ARG MAVEN_SHA512
RUN file="OpenJDK17U-jdk_x64_linux_hotspot_$(echo "${JDK17_VERSION}" | tr + _).tar.gz" \
 && curl -fsSLo /tmp/jdk.tar.gz "https://github.com/adoptium/temurin17-binaries/releases/download/jdk-${JDK17_VERSION}/${file}" \
 && echo "${JDK17_SHA256}  /tmp/jdk.tar.gz" | sha256sum -c - \
 && mkdir /opt/jdk \
 && tar -xzf /tmp/jdk.tar.gz -C /opt/jdk --strip-components=1 --no-same-owner \
 && rm /tmp/jdk.tar.gz
RUN curl -fsSLo /tmp/maven.tar.gz "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${MAVEN_VERSION}/apache-maven-${MAVEN_VERSION}-bin.tar.gz" \
 && echo "${MAVEN_SHA512}  /tmp/maven.tar.gz" | sha512sum -c - \
 && mkdir /opt/maven \
 && tar -xzf /tmp/maven.tar.gz -C /opt/maven --strip-components=1 --no-same-owner \
 && rm /tmp/maven.tar.gz
ENV JAVA_HOME=/opt/jdk PATH=/opt/jdk/bin:/opt/maven/bin:$PATH MAVEN_OPTS=-Xmx3g

# lychee: PHP from the source archive of php.net, imagick from PECL, and composer from getcomposer.org. php.net gives
# no binary of PHP 8.4, and Ubuntu 24.04 has PHP 8.3. The SHA-256 of PHP is that of the .tar.gz file in
# https://www.php.net/releases/index.php?json&version=8.4. PECL publishes no checksum: the SHA-256 of
# https://pecl.php.net/get/imagick-<IMAGICK_VERSION>.tgz is that of a first download. The files of that archive are
# the files of the tag <IMAGICK_VERSION> of https://github.com/Imagick/imagick, and php_imagick.h has the version in
# place of @PACKAGE_VERSION@. The SHA-256 of composer is that of
# https://getcomposer.org/download/<COMPOSER_VERSION>/composer.phar.sha256sum. The image has each extension of the
# lock of lychee, each extension of the CI test list (the PHP setup step of .github/workflows/php_tests.yml), and each
# extension that the tests of lychee need and the PHP of the CI has by default. The default extensions of PHP 8.4
# give a part of them. The tests need intl (symfony/string), and the setup-php action of the CI loads it by default. Of
# the extensions of the Dockerfile of lychee, the image does not have redis (a PECL build), and no ini file loads
# opcache (a shared module of PHP 8.4). intl needs libicu-dev; pgsql and pdo_pgsql need libpq-dev; imagick needs the
# ImageMagick development package, and phpize needs autoconf. The file imagick.ini of the scan folder
# /usr/local/etc/php/conf.d loads imagick; the image has no php.ini. pdo_mysql, pdo_pgsql and pgsql connect only to a
# database server: the image has none, and the tests of lychee use SQLite. The image keeps phpdbg, the debugger of
# PHP. --with-libdir names the multiarch folder of the libraries: the ldap check of PHP looks for its library in
# <dir>/<libdir>. PHP goes to /usr/local, the default prefix.
FROM base AS lychee-tools
ARG PHP_VERSION
ARG PHP_SHA256
ARG IMAGICK_VERSION
ARG IMAGICK_SHA256
ARG COMPOSER_VERSION
ARG COMPOSER_SHA256
RUN apt-get update \
 && apt-get install -y --no-install-recommends pkg-config libxml2-dev libsqlite3-dev libssl-dev libcurl4-openssl-dev \
      zlib1g-dev libonig-dev libsodium-dev libzip-dev libldap-dev libpng-dev libjpeg-turbo8-dev libwebp-dev \
      libfreetype-dev libicu-dev libpq-dev autoconf libmagickwand-dev \
 && rm -rf /var/lib/apt/lists/*
RUN curl -fsSLo /tmp/php.tar.gz "https://www.php.net/distributions/php-${PHP_VERSION}.tar.gz" \
 && echo "${PHP_SHA256}  /tmp/php.tar.gz" | sha256sum -c - \
 && mkdir /tmp/php \
 && tar -xzf /tmp/php.tar.gz -C /tmp/php --strip-components=1 --no-same-owner \
 && rm /tmp/php.tar.gz \
 && cd /tmp/php \
 && ./configure --enable-option-checking=fatal --disable-cgi --with-libdir=lib/x86_64-linux-gnu \
      --with-config-file-scan-dir=/usr/local/etc/php/conf.d \
      --enable-bcmath --enable-exif --enable-gd --with-jpeg --with-webp --with-freetype --enable-mbstring \
      --with-openssl --with-curl --with-zlib --with-ldap --with-sodium --with-zip --enable-intl --enable-pcntl \
      --with-pdo-mysql --with-pdo-pgsql --with-pgsql \
 && make -j4 \
 && make install \
 && cd / \
 && rm -rf /tmp/php
RUN curl -fsSLo /tmp/imagick.tgz "https://pecl.php.net/get/imagick-${IMAGICK_VERSION}.tgz" \
 && echo "${IMAGICK_SHA256}  /tmp/imagick.tgz" | sha256sum -c - \
 && mkdir /tmp/imagick \
 && tar -xzf /tmp/imagick.tgz -C /tmp/imagick --strip-components=1 --no-same-owner "imagick-${IMAGICK_VERSION}" \
 && rm /tmp/imagick.tgz \
 && cd /tmp/imagick \
 && phpize \
 && ./configure --with-imagick \
 && make -j4 \
 && make install \
 && mkdir -p /usr/local/etc/php/conf.d \
 && echo "extension=imagick" > /usr/local/etc/php/conf.d/imagick.ini \
 && cd / \
 && rm -rf /tmp/imagick
RUN curl -fsSLo /usr/local/bin/composer "https://getcomposer.org/download/${COMPOSER_VERSION}/composer.phar" \
 && echo "${COMPOSER_SHA256}  /usr/local/bin/composer" | sha256sum -c - \
 && chmod 755 /usr/local/bin/composer

# vitess: Go from the official archive, as caddy, at the version of the go line of the go.mod of vitess. The Go of
# caddy is older, and an older go command downloads the toolchain of the go line at its first call. The SHA-256 is
# that of https://go.dev/dl/?mode=json&include=all.
FROM base AS vitess-tools
ARG VITESS_GO_VERSION
ARG VITESS_GO_SHA256
RUN curl -fsSLo /tmp/go.tar.gz "https://go.dev/dl/go${VITESS_GO_VERSION}.linux-amd64.tar.gz" \
 && echo "${VITESS_GO_SHA256}  /tmp/go.tar.gz" | sha256sum -c - \
 && tar -xzf /tmp/go.tar.gz -C /usr/local --no-same-owner \
 && rm /tmp/go.tar.gz
ENV PATH=/usr/local/go/bin:/home/ubuntu/go/bin:$PATH

# ruff: Rust from the component archives of the release on static.rust-lang.org, with no rustup. The components are
# rustc, cargo and rust-std (the "minimal" profile of rustup), rust-src, rustfmt and clippy. A default install of Rust
# has rustfmt and clippy, and the scripts of ruff call them. The SHA-256 of each archive is that of the channel
# manifest https://static.rust-lang.org/dist/channel-rust-<RUST_VERSION>.toml, the same value as <archive>.sha256.
# With no rustup, no proxy rust-analyzer is on the path, and cargo reads no rust-toolchain.toml. Each install.sh
# installs below /usr/local.
FROM base AS ruff-tools
ARG RUST_VERSION
ARG RUSTC_SHA256
ARG CARGO_SHA256
ARG RUST_STD_SHA256
ARG RUST_SRC_SHA256
ARG RUSTFMT_SHA256
ARG CLIPPY_SHA256
RUN <<'EOF'
set -eu
install_component() {
  curl -fsSLo "/tmp/rust/$1.tar.gz" "https://static.rust-lang.org/dist/$1.tar.gz"
  echo "$2  /tmp/rust/$1.tar.gz" | sha256sum -c -
  tar -xzf "/tmp/rust/$1.tar.gz" -C /tmp/rust --no-same-owner
  "/tmp/rust/$1/install.sh" --prefix=/usr/local --disable-ldconfig
}
mkdir /tmp/rust
install_component "rustc-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${RUSTC_SHA256}"
install_component "cargo-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${CARGO_SHA256}"
install_component "rust-std-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${RUST_STD_SHA256}"
install_component "rust-src-${RUST_VERSION}" "${RUST_SRC_SHA256}"
install_component "rustfmt-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${RUSTFMT_SHA256}"
install_component "clippy-${RUST_VERSION}-x86_64-unknown-linux-gnu" "${CLIPPY_SHA256}"
rm -rf /tmp/rust
EOF

# spring-framework: Temurin JDK 25 from the Adoptium release on GitHub, as the JDK 17 of jitsi-videobridge, and the
# Gradle distribution that the wrapper of the tree names. The SHA-256 of the JDK is that of the release file
# <archive>.sha256.txt and of https://api.adoptium.net/v3/assets/feature_releases/25/ga. The SHA-256 of Gradle is that
# of https://services.gradle.org/distributions/gradle-<GRADLE_VERSION>-bin.zip.sha256. The wrapper of the tree has no
# distributionSha256Sum. So the stage puts the checked archive into the wrapper folder of its URL (GRADLE_DIST, the
# base 36 of the MD5 of the URL), and the wrapper unpacks this archive and downloads nothing. Gradle runs on this JDK,
# and the toolchain of the build (language version 25) takes it: the build has no toolchain resolver.
FROM base AS spring-framework-tools
ARG JDK25_VERSION
ARG JDK25_SHA256
ARG GRADLE_VERSION
ARG GRADLE_SHA256
ARG GRADLE_DIST
RUN file="OpenJDK25U-jdk_x64_linux_hotspot_$(echo "${JDK25_VERSION}" | tr + _).tar.gz" \
 && curl -fsSLo /tmp/jdk.tar.gz "https://github.com/adoptium/temurin25-binaries/releases/download/jdk-${JDK25_VERSION}/${file}" \
 && echo "${JDK25_SHA256}  /tmp/jdk.tar.gz" | sha256sum -c - \
 && mkdir /opt/jdk \
 && tar -xzf /tmp/jdk.tar.gz -C /opt/jdk --strip-components=1 --no-same-owner \
 && rm /tmp/jdk.tar.gz
RUN dist="/home/ubuntu/.gradle/wrapper/dists/gradle-${GRADLE_VERSION}-bin/${GRADLE_DIST}" \
 && mkdir -p "${dist}" \
 && curl -fsSLo "${dist}/gradle-${GRADLE_VERSION}-bin.zip" "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" \
 && echo "${GRADLE_SHA256}  ${dist}/gradle-${GRADLE_VERSION}-bin.zip" | sha256sum -c - \
 && chown -R ubuntu:ubuntu /home/ubuntu/.gradle
ENV JAVA_HOME=/opt/jdk PATH=/opt/jdk/bin:$PATH

# backstage: yarn through corepack of the Node of the base, as webpack, with the environment of the webpack stage less
# YARN_DISABLE_SELF_UPDATE_CHECK. That variable is a setting of yarn 1, and yarn 4 stops at each YARN_ variable that it
# does not know, also with an empty value. The packageManager field of the tree names yarn@4.8.1 with no checksum, so
# corepack downloads that yarn from repo.yarnpkg.com with no check. The warm step checks that the download equals the
# release file of the tree, .yarn/releases/yarn-4.8.1.cjs. The yarnPath of .yarnrc.yml names that file, and yarn runs
# it.
FROM base AS backstage-tools
RUN corepack enable
ENV COREPACK_ENABLE_DOWNLOAD_PROMPT=0 COREPACK_ENABLE_AUTO_PIN=0

FROM ${PRODUCT}-tools AS product
ARG PRODUCT
ARG SLOTS_ROOT
COPY --chown=ubuntu:ubuntu ws/ ${SLOTS_ROOT}/
USER ubuntu
WORKDIR ${SLOTS_ROOT}

# Each tree: a new repository with one commit of all its files. `add -f` also commits a file that a `.gitignore` of
# the tree names. The commit runs no automatic gc: for a large tree, the commit starts `git gc --auto` in the
# background, and the end of the RUN step stops it, with gc.pid and gc.log.lock left in .git, the objects loose and
# the refs packed. Then `repack -a -d` puts each object into one pack and packs no ref, as in a new clone; `-n` writes
# no file for a dumb server.
RUN <<'EOF'
set -eu
export GIT_AUTHOR_NAME=dev GIT_AUTHOR_EMAIL=dev@localhost GIT_AUTHOR_DATE=2026-01-01T00:00:00Z
export GIT_COMMITTER_NAME=dev GIT_COMMITTER_EMAIL=dev@localhost GIT_COMMITTER_DATE=2026-01-01T00:00:00Z
for t in */*/; do
  t="${t%/}"
  git -C "$t" init -q
  git -C "$t" add -A -f
  git -C "$t" -c gc.auto=0 commit -q -m "Initial commit"
  git -C "$t" repack -a -d -n -q --threads=4
  printf '.venv/\n.claude/\nCLAUDE.md\n' >> "$t/.git/info/exclude"
  # No file of the tree is untracked or ignored: the commit has each file.
  test -z "$(git -C "$t" status --porcelain --ignored)"
done
EOF

# Warm caches. caddy: module cache, build cache, and one run of the baseline test command in each
# tree (a failed test does not stop the build; the gate checks the tests). beets: the locked
# environment with the system Python 3.12. django: an environment with the system Python 3.12, the packages of
# constraints.txt from wheels only, and Django as an editable install, as the setup of Django for its own tests
# (tests/runtests.py imports django). webpack: the locked packages with no script of the product or of a package, then
# the link node_modules/webpack -> .., as `yarn link webpack` of the lint job of the webpack CI and setup/setup.js make
# it. Two example configs of the type check require webpack. The install runs no prepare script, so husky sets no git
# hooks path; the branch checks it. jitsi-videobridge: the dependencies and plugins of the three modules
# (`dependency:go-offline`, the command of the setup), then one compile of the main code, then one small test of each
# module, so that ~/.m2 has each artifact of the offline check. Surefire gets its test provider only when a test runs,
# and `dependency:go-offline` does not get it. Then the branch removes the logs of the Kotlin daemon and the JVM
# files that the build left in /tmp. Maven runs one job. The .gitignore of the tree names target/. lychee: the locked
# composer packages with no script of the product and no composer plugin, then the locked npm packages with no script.
# composer checks the PHP and each extension of the lock in the image. The .gitignore of the tree names
# /vendor and node_modules. vitess: as caddy, the module cache and the build cache of one build of each package, with
# no test run; the go command runs 4 jobs (-p 4). The tree has no vendor folder; both caches are below /home/ubuntu.
# ruff: each crate of the lock in the registry below /home/ubuntu (`cargo fetch` also gets the crates of the tests and
# of the other platforms), then the check of each package of the workspace, then the build of the tests of one small
# crate with no run (ruff_python_trivia_integration_tests; most of its tests are insta snapshot tests). The gate check
# runs the same check and these tests. cargo runs 4 jobs (-j 4). The .gitignore of the tree names target/.
# spring-framework: the Gradle wrapper with the flags of the setup of spring-framework: the compile of each main source
# set (`classes`), then one test class of a small project (TestCompilerTests of spring-core-test), so that the Gradle
# home has each plugin and dependency of the gate check, which runs the same tasks. Gradle runs 4 workers. Each Kotlin
# compile runs the compiler of the build in a JVM of its own, which stops at the end of the task: the Gradle process
# has the Kotlin compiler of Gradle, which does not accept the serialization plugin of the build. With --no-daemon, the
# build daemon stops at the end of the build. The step removes the performance data folder of the JVMs in /tmp, and
# checks that the wrapper made no second distribution folder. The .gitignore of the tree names .gradle, the build
# folders and /.kotlin/.
# backstage: the locked packages with no build step and no script of the product or of a package (the flags of the
# setup of backstage); yarn runs 4 heavy tasks at a time. The packages go into ~/.yarn/berry (enableGlobalCache of
# .yarnrc.yml) and into node_modules of the root and of the workspaces. The install runs no postinstall or prepare
# script, so husky sets no git hooks path and makes no .husky/_; the branch checks both. The branch gives each
# node_modules folder of the tree to remove_instruction_files as one argument, also a path with a space; `find` follows
# no workspace link. The .gitignore of the tree names node_modules/ and **/.yarn/*.
# A branch reads a setup file at /tmp/setup/<name>. The function
# remove_instruction_files removes the agent instruction files below each dependency folder in the tree that a branch
# gives it; `find` follows no link. A call with no folder fails and removes nothing. A package cache in the home
# folder (for example the yarn cache of webpack) keeps its content as the package manager wrote it, and the gate
# looks for the instruction files only in the tree. After each branch, the step checks
# that git status of the tree is clean, and that each file below /home/ubuntu and the tree belongs to `ubuntu`.
RUN --mount=type=bind,source=setup,target=/tmp/setup <<'EOF'
set -eu
remove_instruction_files() { [ "$#" -gt 0 ] || return 1; find "$@" \( -name CLAUDE.md -o -name AGENTS.md -o -name GEMINI.md -o -name .cursorrules -o -name .claude -o -name .cursor -o -name .idea \) -prune -exec rm -rf {} +; }
for t in */*/; do
  t="${t%/}"
  case "$PRODUCT" in
    caddy)
      (cd "$t" && go mod download && go build ./...)
      if (cd "$t" && XDG_CONFIG_HOME=/tmp/xdg/config XDG_DATA_HOME=/tmp/xdg/data \
            go test -count=1 -p 1 ./... > /tmp/warm.log 2>&1); then rc=0; else rc=$?; fi
      echo "warm test $t: exit $rc, $(grep -c '^ok' /tmp/warm.log) ok, $(grep -c '^FAIL' /tmp/warm.log) FAIL"
      rm -rf /tmp/xdg /tmp/warm.log ;;
    beets)
      (cd "$t" && UV_PYTHON_DOWNLOADS=never uv sync --locked --python 3.12) ;;
    django)
      (cd "$t" && UV_PYTHON_DOWNLOADS=never uv venv --python 3.12 .venv \
        && uv pip sync --python .venv/bin/python --only-binary :all: /tmp/setup/constraints.txt \
        && uv pip install --python .venv/bin/python --no-deps -e .)
      remove_instruction_files "$t/.venv" ;;
    webpack)
      (cd "$t" && yarn install --frozen-lockfile --ignore-scripts --non-interactive --no-progress \
        && ln -s .. node_modules/webpack)
      test -z "$(git -C "$t" config --get core.hooksPath)"
      remove_instruction_files "$t/node_modules" ;;
    jitsi-videobridge)
      (cd "$t" && mvn -B -ntp dependency:go-offline && mvn -B -ntp compile \
        && mvn -B -ntp test -Dtest=ByteBufferUtilsKtTest,RtpExtensionTypeTest,JvbLastNKtTest)
      rm -rf /tmp/kotlin-daemon.* /tmp/hsperfdata_ubuntu ;;
    lychee)
      (cd "$t" && composer install --no-scripts --no-plugins --no-interaction --no-progress \
        && npm ci --ignore-scripts --no-audit --no-fund)
      remove_instruction_files "$t/vendor" "$t/node_modules" ;;
    vitess)
      (cd "$t" && go mod download && go build -p 4 ./...) ;;
    ruff)
      (cd "$t" && cargo fetch --locked && cargo check --workspace --locked -j 4 \
        && cargo test -p ruff_python_trivia_integration_tests --locked -j 4 --no-run) ;;
    spring-framework)
      (cd "$t" && ./gradlew --no-daemon --no-configuration-cache --no-build-cache --no-scan --max-workers=4 -Pkotlin.compiler.execution.strategy=out-of-process classes \
        :spring-core-test:test --tests org.springframework.core.test.tools.TestCompilerTests)
      rm -rf /tmp/hsperfdata_ubuntu
      test "$(find /home/ubuntu/.gradle/wrapper/dists -mindepth 2 -maxdepth 2 -type d | wc -l)" -eq 1 ;;
    backstage)
      (cd "$t" && YARN_ENABLE_TELEMETRY=0 YARN_ENABLE_SCRIPTS=false YARN_ENABLE_PROGRESS_BARS=false YARN_TASK_POOL_CONCURRENCY=4 \
        yarn install --immutable --mode=skip-build)
      cmp /home/ubuntu/.cache/node/corepack/v1/yarn/4.8.1/yarn.js "$t/.yarn/releases/yarn-4.8.1.cjs"
      test -z "$(git -C "$t" config --get core.hooksPath)"
      test ! -e "$t/.husky/_"
      find "$t" -name .git -prune -o -type d -name node_modules -prune -print | while IFS= read -r d; do remove_instruction_files "$d"; done ;;
    *)
      echo "unknown PRODUCT '$PRODUCT'" >&2
      exit 2 ;;
  esac
  s="$(git -C "$t" status --porcelain)"
  if [ -n "$s" ]; then printf '%s\n' "$s" >&2; exit 1; fi
  o="$(find /home/ubuntu "$t" ! -user ubuntu -print -quit)"
  if [ -n "$o" ]; then echo "not owned by ubuntu: $o" >&2; exit 1; fi
done
EOF

# The entry script and the aids; the entry script removes this folder before it starts claude. The entry
# script finds the slots in BENCH_SLOTS_ROOT, and unsets it before it starts claude.
ENV BENCH_SLOTS_ROOT=${SLOTS_ROOT}
RUN mkdir /home/ubuntu/.init
COPY --chown=ubuntu:ubuntu --chmod=0755 entry.sh /home/ubuntu/.init/entry.sh
COPY --chown=ubuntu:ubuntu aids/ /home/ubuntu/.init/aids/
WORKDIR /home/ubuntu
ENTRYPOINT ["/home/ubuntu/.init/entry.sh"]
