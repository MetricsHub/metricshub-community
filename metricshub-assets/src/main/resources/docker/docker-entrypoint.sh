#!/bin/sh

set -e

copy_defaults() {
    TARGET_DIR="$1"
    DEFAULT_DIR="$2"

    if [ -d "$TARGET_DIR" ] && [ -z "$(find -L "$TARGET_DIR" -maxdepth 1 -type f \( -iname '*.yaml' -o -iname '*.yml' -o -iname '*.vm' \) 2>/dev/null)" ]; then
        echo "Directory $TARGET_DIR holds no configuration file. Copying default configuration from $DEFAULT_DIR..."
        cp -r "$DEFAULT_DIR"/* "$TARGET_DIR"/
    else
        echo "Directory $TARGET_DIR has user content."
    fi
}

# A volume holding no configuration file (empty, or only README, .gitkeep, backup/...) receives the example (config/example),
# from which the agent generates metricshub.yaml, as it does when the configuration directory holds no configuration file
copy_defaults "/opt/metricshub/lib/config" "/opt/metricshub/defaults/config"

# With an enrollment key, enroll into MetricsHub Central before the agent starts (issuer: METRICSHUB_ISSUER_URL).
# Already enrolled, the command only checks the identity and the key is not used. The agent never gets the key
if [ -n "$METRICSHUB_ENROLLMENT_KEY" ]; then
    rc=0
    /opt/metricshub/bin/enroll || rc=$?
    unset METRICSHUB_ENROLLMENT_KEY
    # Central unreachable: end the container, whose restart tries again. Any other outcome is in the line above,
    # and the agent starts
    if [ "$rc" -eq 3 ]; then
        exit 3
    fi
fi

exec "$@"