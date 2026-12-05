#!/data/data/com.termux/files/usr/bin/bash
# Invoked from the signed helper's staged bundle. Exit codes are its setup API.
set -uo pipefail
umask 077
export LC_ALL=C
exec 2>/dev/null

action=${1:-}
udid=${2:-}
case "$action" in
  install|usb_pair|wifi_pair) ;;
  wifi_repair) [[ "$udid" =~ ^([a-fA-F0-9]{8}-[a-fA-F0-9]{16}|[a-fA-F0-9]{40})$ ]] || exit 23 ;;
  *) exit 23 ;;
esac
[[ $# -le 2 && ( -z "$udid" || "$udid" =~ ^[A-Za-z0-9-]{1,128}$ ) ]] || exit 23
command -v dpkg >/dev/null || exit 21
[[ "$(dpkg --print-architecture)" == aarch64 ]] || exit 28
bundle_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P) || exit 22
bridge_dir="$HOME/location-bridge"
mkdir -p -- "$bridge_dir/service" || exit 22

progress() {
  if [[ -t 1 ]]; then printf '%s\n' "$1"; fi
}

install_packages() (
  apt_sources=$(mktemp "$bridge_dir/.setup-apt.XXXXXXXX") || exit 1
  trap 'rm -f -- "$apt_sources"' EXIT
  printf '%s\n' 'deb https://packages.termux.dev/apt/termux-main stable main' >"$apt_sources" || exit 1
  apt_options=(-o "Dir::Etc::sourcelist=$apt_sources" -o Dir::Etc::sourceparts=- -o Acquire::Retries=2)
  export DEBIAN_FRONTEND=noninteractive
  apt-get "${apt_options[@]}" -o APT::Update::Error-Mode=any -qq update 9>&- >/dev/null || exit 1
  apt-get "${apt_options[@]}" -o Dpkg::Options::=--force-confold -qq --no-remove \
    --no-install-recommends -y install "$@" 9>&- >/dev/null
)

if ! command -v flock >/dev/null; then
  [[ "$action" == install ]] || exit 21
  progress 'Restoring Termux setup tools…'
  # apt serializes the bootstrap repair. Application files remain behind the service lock.
  install_packages util-linux || exit 21
  command -v flock >/dev/null || exit 21
fi
# The supervisor and every setup invocation use the same lock.
exec 9>>"$bridge_dir/service/service.lock" || exit 22
flock -n 9 || exit 20

guest_python=/opt/location-bridge/bin/python
if [[ "$action" != install ]]; then
  command -v python >/dev/null && command -v proot-distro >/dev/null || exit 22
  python "$bundle_dir/setup-target.py" "$action" "$udid" 9>&-
  result=$?
  case "$result" in
    0|22|23|24|25|26|27|29|30) exit "$result" ;;
    *) exit 26 ;;
  esac
fi

requirements="$bundle_dir/requirements.txt"
[[ -f "$requirements" ]] || requirements="$bundle_dir/wheels/requirements.txt"
[[ -s "$requirements" && -f "$bundle_dir/setup-target.py" && -f "$bundle_dir/configure-source.sh" ]] || exit 22
packages=(python curl proot-distro termux-api usbmuxd libimobiledevice)
missing=false
for package in "${packages[@]}"; do
  if [[ "$(dpkg-query -W -f='${db:Status-Status}' "$package")" != installed ]]; then
    missing=true
    break
  fi
done
if "$missing"; then
  progress 'Installing Termux dependencies…'
  install_packages "${packages[@]}" || exit 21
fi

progress 'Preparing the Linux runtime…'
image='docker.io/library/python@sha256:aed314f1f0c7e988b7aee5d889414ec977430bad37770966c52aff5366a13a06'
guests=$(proot-distro list --quiet 9>&-) || exit 22
if ! grep -Fxq lb-python <<<"$guests"; then
  proot-distro install --name lb-python --architecture aarch64 "$image" 9>&- >/dev/null || exit 22
fi
guest() {
  proot-distro login --isolated --bind "$requirements:/mnt/lb-requirements.txt" lb-python -- "$@" 9>&- >/dev/null
}
guest /usr/local/bin/python -c 'import platform, sys; assert sys.version_info[:2] == (3, 13) and platform.machine() == "aarch64"' || exit 22
guest /usr/local/bin/python -m venv /opt/location-bridge || exit 22
progress 'Verifying Python packages…'
guest "$guest_python" -m pip --isolated install --no-input --disable-pip-version-check --index-url https://pypi.org/simple \
  --require-hashes --only-binary=:all: -r /mnt/lb-requirements.txt || exit 22
guest "$guest_python" -m pip --isolated check || exit 22
guest "$guest_python" -c 'import av, cryptography, pymobiledevice3, qh3; import pymobiledevice3.remote.tunnel_service' || exit 22

python "$bundle_dir/setup-target.py" deploy '' 9>&- >/dev/null
result=$?
case "$result" in
  0) ;;
  23|26) exit "$result" ;;
  *) exit 22 ;;
esac
if [[ -t 1 ]]; then
  # The local pairing script prints and flushes the fingerprint before it opens the helper.
  bash "$bundle_dir/configure-source.sh" 9>&- || exit 26
else
  bash "$bundle_dir/configure-source.sh" 9>&- >/dev/null || exit 26
fi
python "$bundle_dir/setup-target.py" source-fingerprint '' 9>&- || exit 26
