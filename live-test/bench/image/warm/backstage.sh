# The warm script of backstage. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The locked packages with the build scripts of the packages, as the install of a developer (`yarn install` of
# CONTRIBUTING.md of the product); yarn runs 4 heavy tasks at a time. The packages go into ~/.yarn/berry
# (enableGlobalCache of .yarnrc.yml) and into node_modules of the root and of the workspaces. These packages of the lock
# have a build script: better-sqlite3 (prebuild-install, else node-gyp: the addon of the SQLite test databases), keytar
# (prebuild-install, else node-gyp; optional), cpu-features (node-gyp; optional), ssh2 (node-gyp of an optional
# binding), tree-sitter, tree-sitter-json and @tree-sitter-grammars/tree-sitter-yaml (node-gyp-build), esbuild,
# @swc/core and unrs-resolver (a check of the binary of the platform), @embedded-postgres/linux-x64, protobufjs, msw,
# core-js, core-js-pure, @nestjs/core, @openapitools/openapi-generator-cli and @scarf/scarf; the root workspace has the
# postinstall script `husky || true`. In the environment of each yarn call, node-gyp takes the headers of the Node of
# the image and downloads no headers; @scarf/scarf sends no report; and husky sets no git hooks path and makes no
# .husky/_, which the script checks.
# The other form is the line `mode=--mode=skip-build`: no build script, and the addon of better-sqlite3 is built from
# its source with no prebuilt download.
# The script gives each node_modules folder of the tree to remove_instruction_files as one argument, also a path with a
# space; `find` follows no workspace link. Then the install with no network of yarn and corepack must pass, as the
# install of an agent in the image: it builds nothing again. The .gitignore of the tree names node_modules/ and
# **/.yarn/*.
mode=
yarn_env="HUSKY=0 SCARF_ANALYTICS=false npm_config_nodedir=/opt/node YARN_ENABLE_TELEMETRY=0 YARN_ENABLE_PROGRESS_BARS=false YARN_TASK_POOL_CONCURRENCY=4"
(cd "$t" && env $yarn_env yarn install --immutable $mode)
if [ -n "$mode" ]; then (cd "$t" && env $yarn_env npm_config_build_from_source=true yarn rebuild better-sqlite3); fi
cmp /home/ubuntu/.cache/node/corepack/v1/yarn/4.8.1/yarn.js "$t/.yarn/releases/yarn-4.8.1.cjs"
find "$t" -name .git -prune -o -type d -name node_modules -prune -print | while IFS= read -r d; do remove_instruction_files "$d"; done
(cd "$t" && env $yarn_env YARN_ENABLE_NETWORK=0 COREPACK_ENABLE_NETWORK=0 yarn install --immutable $mode)
test -z "$(git -C "$t" config --get core.hooksPath)"
test ! -e "$t/.husky/_"
