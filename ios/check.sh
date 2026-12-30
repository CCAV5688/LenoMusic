#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build
xcrun swiftc -swift-version 5 LenoMusic/{Models,Catalog,Import,Lyrics}.swift Tests/main.swift -o build/check
build/check
xcodebuild -project LenoMusic.xcodeproj -target LenoMusic -configuration Debug \
    -sdk iphonesimulator CODE_SIGNING_ALLOWED=NO build
