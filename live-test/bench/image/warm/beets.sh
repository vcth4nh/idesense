# The warm script of beets. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The locked environment with the system Python 3.12. The environment is a dependency folder in the tree, so the
# script cleans it, as django does.
(cd "$t" && UV_PYTHON_DOWNLOADS=never uv sync --locked --python 3.12)
remove_instruction_files "$t/.venv"
