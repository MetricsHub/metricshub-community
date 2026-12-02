#!/bin/sh

set -e

copy_defaults() {
    TARGET_DIR="$1"
    DEFAULT_DIR="$2"

    if [ -d "$TARGET_DIR" ] && [ -z "$(find "$TARGET_DIR" -maxdepth 1 -type f 2>/dev/null)" ]; then
        echo "Directory $TARGET_DIR holds no file. Copying default configuration from $DEFAULT_DIR..."
        cp -r "$DEFAULT_DIR"/* "$TARGET_DIR"/
    else
        echo "Directory $TARGET_DIR has user content."
    fi
}

# A volume holding no file (empty, or only directories such as backup/) receives the example (config/example),
# from which the agent generates metricshub.yaml, as it does when the configuration directory holds no file
copy_defaults "/opt/metricshub/lib/config" "/opt/metricshub/defaults/config"

exec "$@"