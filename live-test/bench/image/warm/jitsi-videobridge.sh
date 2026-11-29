# The warm script of jitsi-videobridge. The warm step of ../Dockerfile runs it for each tree $t of the product.
# The dependencies and plugins of the three modules (`dependency:go-offline`, the command of the setup), then one
# compile of the main code, then one small test of each module, so that ~/.m2 has each artifact of the offline check.
# Surefire gets its test provider only when a test runs, and `dependency:go-offline` does not get it. The logs of the
# Kotlin daemon and the JVM files of the build stay in /tmp, and the warm step removes them. Maven runs one job. The
# .gitignore of the tree names target/.
(cd "$t" && mvn -B -ntp dependency:go-offline && mvn -B -ntp compile \
  && mvn -B -ntp test -Dtest=ByteBufferUtilsKtTest,RtpExtensionTypeTest,JvbLastNKtTest)
