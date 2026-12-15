#!/bin/sh
# Generate typed references at build time so app code never names a camera SDK.
set -eu
sources=$1
output=$2
{
    echo '// Generated from CaptureKit/Sources. Do not edit.'
    echo 'import CaptureCore'
    for directory in "$sources"/*Capture; do
        [ -d "$directory" ] || continue
        module=$(basename "$directory")
        case "$module" in *[!A-Za-z0-9_]*) echo "Invalid provider module: $module" >&2; exit 1 ;; esac
        echo "import $module"
    done
    echo '@MainActor func linkedProviders() -> [any CaptureProvider] {'
    echo '    ['
    for directory in "$sources"/*Capture; do
        [ -d "$directory" ] || continue
        echo "        $(basename "$directory").Provider(),"
    done
    echo '    ]'
    echo '}'
} > "$output"
