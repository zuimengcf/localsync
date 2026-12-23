#!/bin/bash
set -e
source /workspace/tools/kt.sh
cd "$(dirname "$0")"
J=/workspace/tools/jars
CP=$J/gson-2.13.2.jar
B=${LOCALSYNC_BUILD:-/workspace/work/localsync-build}; rm -rf $B; mkdir -p $B
kotlinc src/main/kotlin -cp $CP -d $B/main -jvm-target 17 -nowarn 2>&1 | grep -v "^warning" || true
[ -d $B/main/io ] || exit 1
if [ "$1" = test ]; then
  TCP=$CP:$J/junit-4.13.2.jar:$J/hamcrest-core-1.3.jar:$B/main
  kotlinc src/test/kotlin -cp $TCP -d $B/test -jvm-target 17 -nowarn 2>&1 | grep -v "^warning" || true
  CLASSES=$(cd $B/test && find . -name "*Test.class" | sed 's#^\./##; s#\.class$##; s#/#.#g' | grep -v '\$')
  java -cp $TCP:$B/test:/workspace/tools/kotlinc/lib/kotlin-stdlib.jar org.junit.runner.JUnitCore $CLASSES
fi
