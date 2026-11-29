# The warm script of webpack. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The locked packages with no script of the product or of a package, then the link node_modules/webpack -> .., as
# `yarn link webpack` of the lint job of the webpack CI and setup/setup.js make it. Two example configs of the type
# check require webpack. The install runs no prepare script, so husky sets no git hooks path; the script checks it.
(cd "$t" && yarn install --frozen-lockfile --ignore-scripts --non-interactive --no-progress \
  && ln -s .. node_modules/webpack)
test -z "$(git -C "$t" config --get core.hooksPath)"
remove_instruction_files "$t/node_modules"
