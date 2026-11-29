# The warm script of backstage. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The locked packages with no build step and no script of the product or of a package (the flags of the setup of
# backstage); yarn runs 4 heavy tasks at a time. The packages go into ~/.yarn/berry (enableGlobalCache of .yarnrc.yml)
# and into node_modules of the root and of the workspaces. The install runs no postinstall or prepare script, so husky
# sets no git hooks path and makes no .husky/_; the script checks both. The script gives each node_modules folder of
# the tree to remove_instruction_files as one argument, also a path with a space; `find` follows no workspace link. The
# .gitignore of the tree names node_modules/ and **/.yarn/*.
(cd "$t" && YARN_ENABLE_TELEMETRY=0 YARN_ENABLE_SCRIPTS=false YARN_ENABLE_PROGRESS_BARS=false YARN_TASK_POOL_CONCURRENCY=4 \
  yarn install --immutable --mode=skip-build)
cmp /home/ubuntu/.cache/node/corepack/v1/yarn/4.8.1/yarn.js "$t/.yarn/releases/yarn-4.8.1.cjs"
test -z "$(git -C "$t" config --get core.hooksPath)"
test ! -e "$t/.husky/_"
find "$t" -name .git -prune -o -type d -name node_modules -prune -print | while IFS= read -r d; do remove_instruction_files "$d"; done
