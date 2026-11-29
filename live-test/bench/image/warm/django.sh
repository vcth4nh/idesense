# The warm script of django. The warm step of ../Dockerfile runs it for each tree $t of the product.
# An environment with the system Python 3.12, the packages of constraints.txt from wheels only, and Django as an
# editable install, as the setup of Django for its own tests (tests/runtests.py imports django).
(cd "$t" && UV_PYTHON_DOWNLOADS=never uv venv --python 3.12 .venv \
  && uv pip sync --python .venv/bin/python --only-binary :all: /tmp/setup/constraints.txt \
  && uv pip install --python .venv/bin/python --no-deps -e .)
remove_instruction_files "$t/.venv"
