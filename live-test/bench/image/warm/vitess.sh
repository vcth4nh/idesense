# The warm script of vitess. The warm step of ../Dockerfile runs it for each tree $t of the product.
# As caddy, the module cache and the build cache of one build of each package, with no test run; the go command runs
# 4 jobs (-p 4). The tree has no vendor folder; both caches are below /home/ubuntu.
(cd "$t" && go mod download && go build -p 4 ./...)
