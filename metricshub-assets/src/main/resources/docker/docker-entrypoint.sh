#!/bin/sh

set -e

copy_defaults() {
    TARGET_DIR="$1"
    DEFAULT_DIR="$2"

    if [ -d "$TARGET_DIR" ] && [ -z "$(ls -A $TARGET_DIR 2>/dev/null)" ]; then
        echo "Directory $TARGET_DIR is empty. Copying default configuration from $DEFAULT_DIR..."
        cp -r "$DEFAULT_DIR"/* "$TARGET_DIR"/
    else
        echo "Directory $TARGET_DIR has user content."
    fi
}

# An empty volume receives the example (config/example), from which the agent generates metricshub.yaml
copy_defaults "/opt/metricshub/lib/config" "/opt/metricshub/defaults/config"

exec "$@"