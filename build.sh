#!/bin/sh
# ./build.sh <папка сервера 1.21.8, который хоть раз запускался>
set -e
S=$(cd "${1:?укажи папку сервера}" && pwd); cd "$(dirname "$0")"
CP=$(find "$S/versions/1.21.8" "$S/libraries" -name '*.jar' | tr '\n' ':')
rm -rf out && mkdir out
javac -encoding UTF-8 --release 21 -proc:none -nowarn -cp "$CP" -d out src/main/java/morty/lazyghost/*.java
cp src/main/resources/* out/
printf 'paperweight-mappings-namespace: mojang\n' > manifest.txt
jar cfm LazyGhost.jar manifest.txt -C out . && rm -rf out manifest.txt && ls -la LazyGhost.jar
