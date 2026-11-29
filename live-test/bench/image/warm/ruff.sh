# The warm script of ruff. The warm step of ../Dockerfile runs it for each tree $t of the product.
# Each crate of the lock in the registry below /home/ubuntu (`cargo fetch` also gets the crates of the tests and of the
# other platforms), then the check of each package of the workspace, then the build of the tests of one small crate
# with no run (ruff_python_trivia_integration_tests; most of its tests are insta snapshot tests). The gate check runs
# the same check and these tests. cargo runs 4 jobs (-j 4). The .gitignore of the tree names target/.
(cd "$t" && cargo fetch --locked && cargo check --workspace --locked -j 4 \
  && cargo test -p ruff_python_trivia_integration_tests --locked -j 4 --no-run)
