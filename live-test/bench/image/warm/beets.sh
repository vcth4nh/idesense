# The warm script of beets. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The locked environment with the system Python 3.12.
(cd "$t" && UV_PYTHON_DOWNLOADS=never uv sync --locked --python 3.12)
