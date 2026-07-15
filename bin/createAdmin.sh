#!/usr/bin/env bash
#
# Create or update an admin user in the database. Uses the app's BCryptPasswordEncoder
# and connects directly to PostgreSQL using doci.url, doci.username, doci.password
# from application.properties.
#
# Usage:
#   ./bin/createAdmin.sh                    # prompt for username and password
#   ./bin/createAdmin.sh icrtest mypass     # create/update user icrtest with password mypass
# If the username already exists, only the password is updated (same username = password reset).
#
# Requires: application.properties with doci.url, doci.username, doci.password
# Run from the project root (directory containing pom.xml and src/).
#
# Config: application.properties (doci.url, doci.username, doci.password)
# Or use env vars to override: DOCI_URL, DOCI_USERNAME, DOCI_PASSWORD
# Example: DOCI_PASSWORD=mysecret ./bin/createAdmin.sh icrtest adminpass

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

if [[ ! -f "$PROJECT_ROOT/pom.xml" ]]; then
  echo "Error: Project root not found (expected pom.xml in $PROJECT_ROOT)" >&2
  exit 1
fi

cd "$PROJECT_ROOT"

USERNAME="${1:-}"
PASSWORD="${2:-}"

if [[ -z "$USERNAME" ]]; then
  read -p "Admin username [icrtest]: " USERNAME
  USERNAME="${USERNAME:-icrtest}"
fi

if [[ -z "$PASSWORD" ]]; then
  read -s -p "Password for $USERNAME: " PASSWORD
  echo
  if [[ -z "$PASSWORD" ]]; then
    echo "Error: Password cannot be empty." >&2
    exit 1
  fi
fi

MVN_CMD=""
if [[ -x "$PROJECT_ROOT/mvnw" ]]; then
  MVN_CMD="$PROJECT_ROOT/mvnw"
elif command -v mvn >/dev/null 2>&1; then
  MVN_CMD="mvn"
else
  echo "Error: neither ./mvnw nor mvn found. Install Maven 3.8+ or add a Maven Wrapper." >&2
  exit 1
fi

"$MVN_CMD" -q exec:java \
  -Dexec.mainClass="edu.rice.mea.icr.auth.CreateAdminUtil" \
  -Dexec.args="$USERNAME $PASSWORD"
