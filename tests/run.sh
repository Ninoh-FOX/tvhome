#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
T=${ANDROID_TOOLCHAIN:-../android-toolchain}
cp="out/c:$T/json.jar:$T/platforms/android-35/android.jar"
mkdir -p out/tests
# El SDK de escritorio lanza Stub! incluso al construir un BufferInfo vacío.
echo 'package android.media; public class MediaCodec { public static class BufferInfo {} }' > out/tests/MediaCodec.java
echo 'package android.util; public class Log { public static int i(String t,String s){System.out.println(s);return 0;} public static int w(String t,String s,Throwable e){e.printStackTrace();return 0;} }' > out/tests/Log.java
javac --release 11 -cp "$cp" -d out/tests out/tests/*.java tests/*.java
java -ea -cp "out/tests:$cp" local.tv.home.RankingTest
java -ea -cp "out/tests:$cp" local.tv.home.EpisodesTest
java -ea -cp "out/tests:$cp" local.tv.home.MirrorTest "$@"
