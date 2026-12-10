#!/usr/bin/env bash
set -e
export JAVA_HOME=${JAVA_HOME:-/home/user/android/jdk-17.0.12+7}
export PATH="$JAVA_HOME/bin:$PATH"
BT=${BT:-/home/user/android/android-14}
PLATFORM=${PLATFORM:-/home/user/android/pf/android-34/android.jar}
SRC=app/src/main
OUT=build
rm -rf $OUT && mkdir -p $OUT/gen $OUT/classes $OUT/dex
sed 's|<manifest xmlns:android="http://schemas.android.com/apk/res/android">|<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="io.github.bootimginspector">|' $SRC/AndroidManifest.xml > $OUT/AndroidManifest.xml

$BT/aapt2 compile --dir $SRC/res -o $OUT/res.zip
$BT/aapt2 link -o $OUT/base.apk -I $PLATFORM \
  --manifest $OUT/AndroidManifest.xml -R $OUT/res.zip \
  --java $OUT/gen --min-sdk-version 21 --target-sdk-version 34 \
  --version-code 2 --version-name 1.1 --auto-add-overlay

javac -nowarn -source 8 -target 8 -bootclasspath $PLATFORM -classpath $BT/core-lambda-stubs.jar -d $OUT/classes \
  $OUT/gen/io/github/bootimginspector/R.java \
  $SRC/java/io/github/bootimginspector/*.java

$BT/d8 --min-api 21 --lib $PLATFORM --output $OUT/dex $(find $OUT/classes -name '*.class')
(cd $OUT/dex && zip -q -u ../base.apk classes.dex)
$BT/zipalign -f 4 $OUT/base.apk $OUT/aligned.apk
echo "built $(ls -l $OUT/aligned.apk | awk '{print $5}') bytes"
