#!/usr/bin/env bash
# Make a plain Debian image usable under proot and install the base packages.
# CI gets the packages from debootstrap; the dev path (phone) runs this instead.
#   base-setup.sh <path-to-hermes.lock>
set -euo pipefail
# shellcheck disable=SC1090
source "${1:?usage: base-setup.sh <hermes.lock>}"
cat > /etc/apt/apt.conf.d/99hermes-android <<'APT'
# proot fakes root but can't really drop privileges; keep apt working.
APT::Sandbox::User "root";
Dpkg::Options { "--force-unsafe-io"; };
Acquire::Languages "none";
APT
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
# shellcheck disable=SC2086
apt-get install -y -q --no-install-recommends $BASE_PACKAGES
apt-get clean
rm -rf /var/lib/apt/lists/*
mkdir -p /opt/hermes
