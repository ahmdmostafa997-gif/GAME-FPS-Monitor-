#!/bin/bash
# بيشتغل جوه GitHub Actions بس. بيستبدل ملفات البناء القديمة بنسخ حديثة
# من غير ما يغيّر الملفات اللي بتشتغل بيها في AndroidIDE.
set -e

cp ci/settings.gradle settings.gradle
cp ci/build.gradle build.gradle
cp ci/gradle.properties gradle.properties
cp ci/app-build.gradle app/build.gradle
rm -f local.properties

# الإصدارات الحديثة من أداة البناء بتستخدم namespace بدل package في الـ manifest
sed -i -E 's/[[:space:]]*package="[^"]*"//' app/src/main/AndroidManifest.xml

echo "--- manifest after patch ---"
head -n 6 app/src/main/AndroidManifest.xml
