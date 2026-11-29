# The warm script of caddy. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The module cache, the build cache of one build of each package (the go command runs 4 jobs, -p 4), and one run of
# the baseline test command in the tree. A failed test does not stop the build; the gate checks the tests.
(cd "$t" && go mod download && go build -p 4 ./...)
if (cd "$t" && XDG_CONFIG_HOME=/tmp/xdg/config XDG_DATA_HOME=/tmp/xdg/data \
      go test -count=1 -p 1 ./... > /tmp/warm.log 2>&1); then rc=0; else rc=$?; fi
echo "warm test $t: exit $rc, $(grep -c '^ok' /tmp/warm.log) ok, $(grep -c '^FAIL' /tmp/warm.log) FAIL"
