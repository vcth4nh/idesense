# The warm script of lychee. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The locked composer packages with no script of the product and no composer plugin, then the locked npm packages with
# no script. composer checks the PHP and each extension of the lock in the image. The .gitignore of the tree names
# /vendor and node_modules.
(cd "$t" && composer install --no-scripts --no-plugins --no-interaction --no-progress \
  && npm ci --ignore-scripts --no-audit --no-fund)
remove_instruction_files "$t/vendor" "$t/node_modules"
