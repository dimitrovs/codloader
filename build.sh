#!/bin/bash
# Build the codloader runtime. Downloads the ASM bytecode library on first run.
set -e
cd "$(dirname "$0")"

ASM_VER=9.7.1
mkdir -p lib
for jar in asm asm-util; do
    if [ ! -f "lib/$jar-$ASM_VER.jar" ]; then
        echo "fetching $jar-$ASM_VER.jar from Maven Central..."
        curl -sfL -o "lib/$jar-$ASM_VER.jar" \
            "https://repo1.maven.org/maven2/org/ow2/asm/$jar/$ASM_VER/$jar-$ASM_VER.jar"
    fi
done

rm -rf out/classes
mkdir -p out/classes
find src/main/java -name '*.java' > out/sources.txt
javac -g --release 17 -cp "lib/asm-$ASM_VER.jar:lib/asm-util-$ASM_VER.jar" -d out/classes @out/sources.txt
# bundled resources (open-source icons)
cp -r src/main/resources/. out/classes/
jar --create --file out/codloader.jar -C out/classes .
echo "Build OK"
