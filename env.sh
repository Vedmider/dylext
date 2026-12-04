# Source this to put the pinned JDK 21 + Maven on PATH for this repo.
#   source env.sh && mvn -B clean verify
# only when that pinned toolchain exists; otherwise the java/mvn already on PATH are used
if [ -d "$HOME/tools/jdk-21.0.13+9" ]; then
  export JAVA_HOME="$HOME/tools/jdk-21.0.13+9"
  export PATH="$JAVA_HOME/bin:$PATH"
fi
if [ -d "$HOME/tools/apache-maven-3.9.9" ]; then
  export M2_HOME="$HOME/tools/apache-maven-3.9.9"
  export PATH="$M2_HOME/bin:$PATH"
fi
