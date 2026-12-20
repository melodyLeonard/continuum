#!/usr/bin/env bash
# Continuum installer — turns an Android / Google TV into an Apple TV–style home with an AirPlay receiver.
#
#   curl -fsSL https://raw.githubusercontent.com/melodyLeonard/continuum/main/install.sh | bash
#
# Options:
#   install.sh [--tv IP] [--apk FILE] [--wallpapers DIR] [--no-home] [--debloat|--no-debloat] [--yes]
#   install.sh uninstall [--tv IP]      undo everything this script changed
#   install.sh status    [--tv IP]
#
# Runs on macOS and Linux. Everything it changes on the TV is recorded in ~/.continuum so it can be undone.
set -euo pipefail

REPO="melodyLeonard/continuum"
PKG="app.continuum.tv"
HOME_ACTIVITY="$PKG/.MainActivity"
DREAM="$PKG/$PKG.AmbientDream"
REMOTE_SVC="com.google.android.tv.remote.service"
STATE_DIR="$HOME/.continuum"
APK_URL="https://github.com/$REPO/releases/latest/download/continuum-tv.apk"

# Google TV launcher and the setup app that takes over Home when the launcher is disabled.
STOCK_LAUNCHERS="com.google.android.apps.tv.launcherx com.google.android.tungsten.setupwraith"

# Preinstalled apps that are safe to disable (all reversible). Only those present on the TV are offered.
DEBLOAT_CANDIDATES="
android.autoinstalls.config.google.gtvpai
com.google.android.youtube.tvkids
com.google.android.youtube.tvmusic
com.google.android.play.games
com.google.android.feedback
com.android.camera2
com.android.messaging
org.chromium.webview_shell
com.tcl.magiconnectfree
com.tcl.browser
com.tcl.gallery
com.tcl.guard.ui
com.tcl.ocean.instructions
com.tcl.suspension
com.tcl.t_solo
com.tcl.waterfall.overseas
com.tcl.channelplus
com.tcl.esticker
com.tcl.smartalexa
com.tcl.bi
com.tcl.logkit
com.tcl.messagebox
com.tcl.gamebar
com.tcl.overseasappshow
com.tcl.usercenter
com.tcl.partnercustomizer
com.tcl.MultiScreenInteraction_TV
com.hisense.vidaa.store
com.netflix.partner.activation
com.amazon.amazonvideo.livingroom.partner
"

# ---------- ui ----------
bold=$'\033[1m'; dim=$'\033[2m'; green=$'\033[32m'; yellow=$'\033[33m'; red=$'\033[31m'; reset=$'\033[0m'
say()  { printf '%s\n' "$*"; }
step() { printf '\n%s==>%s %s%s%s\n' "$green" "$reset" "$bold" "$*" "$reset"; }
warn() { printf '%s!%s %s\n' "$yellow" "$reset" "$*"; }
die()  { printf '%s✗%s %s\n' "$red" "$reset" "$*" >&2; exit 1; }
TTY=/dev/tty; [ -r "$TTY" ] || TTY=/dev/stdin
ask() { # ask "question" default(y/n)
  local q="$1" def="${2:-n}" a
  if [ "$YES" = 1 ]; then [ "$def" = y ]; return; fi
  printf '%s [%s] ' "$q" "$([ "$def" = y ] && echo Y/n || echo y/N)"
  read -r a <"$TTY" || a=""
  a="${a:-$def}"; [[ "$a" =~ ^[Yy] ]]
}

# ---------- args ----------
CMD=install; TV=""; APK=""; WALLS=""; SET_HOME=1; DEBLOAT=ask; YES=0
while [ $# -gt 0 ]; do
  case "$1" in
    install|uninstall|status) CMD="$1";;
    --tv) TV="$2"; shift;;
    --apk) APK="$2"; shift;;
    --wallpapers) WALLS="$2"; shift;;
    --no-home) SET_HOME=0;;
    --debloat) DEBLOAT=yes;;
    --no-debloat) DEBLOAT=no;;
    --yes|-y) YES=1;;
    -h|--help) sed -n '2,12p' "$0" 2>/dev/null || true; exit 0;;
    *) die "Unknown option: $1";;
  esac; shift
done

# ---------- adb ----------
ADB=""
need_adb() {
  if command -v adb >/dev/null 2>&1; then ADB=$(command -v adb); return; fi
  for p in "$HOME/Library/Android/sdk/platform-tools/adb" "$HOME/Android/Sdk/platform-tools/adb" "$STATE_DIR/platform-tools/adb"; do
    [ -x "$p" ] && { ADB="$p"; return; }
  done
  step "Downloading Android platform-tools (adb) from Google"
  local os; case "$(uname -s)" in Darwin) os=darwin;; Linux) os=linux;; *) die "Unsupported OS: $(uname -s)";; esac
  mkdir -p "$STATE_DIR"; local zip="$STATE_DIR/platform-tools.zip"
  curl -fsSL "https://dl.google.com/android/repository/platform-tools-latest-$os.zip" -o "$zip"
  (cd "$STATE_DIR" && unzip -qo "$zip" && rm -f "$zip")
  ADB="$STATE_DIR/platform-tools/adb"
}
a()  { "$ADB" -s "$TV:5555" "$@"; }
sh() { "$ADB" -s "$TV:5555" shell "$@" </dev/null; }

# ---------- find the TV ----------
port_open() { # port_open ip port -> 0 if open (1s timeout, no nc needed)
  ( exec 3<>"/dev/tcp/$1/$2" ) 2>/dev/null &
  local pid=$! i
  for i in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$pid" 2>/dev/null || { wait "$pid"; return $?; }; sleep 0.1; done
  kill "$pid" 2>/dev/null; wait "$pid" 2>/dev/null; return 1
}
local_subnet() {
  local ip=""
  if [ "$(uname -s)" = Darwin ]; then
    for i in en0 en1 en2; do ip=$(ipconfig getifaddr "$i" 2>/dev/null || true); [ -n "$ip" ] && break; done
  else
    ip=$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i=="src") print $(i+1)}' | head -1)
  fi
  [ -n "$ip" ] || die "Couldn't find this computer's Wi-Fi address. Pass the TV's IP with --tv 192.168.x.x"
  echo "${ip%.*}"
}
find_tv() {
  [ -n "$TV" ] && return
  step "Looking for Android / Google TVs on your network"
  local net; net=$(local_subnet); local tmp; tmp=$(mktemp -d)
  for i in $(seq 1 254); do ( port_open "$net.$i" 6466 && touch "$tmp/$net.$i" ) & done; wait
  local found=(); for f in "$tmp"/*; do [ -e "$f" ] && found+=("$(basename "$f")"); done; rm -rf "$tmp"
  if [ ${#found[@]} -eq 0 ]; then
    die "No Android/Google TV found on $net.0/24. Make sure the TV is on and on the same Wi-Fi, or pass --tv IP."
  elif [ ${#found[@]} -eq 1 ]; then TV="${found[0]}"; say "Found a TV at $TV"
  else
    say "Found these TVs:"; local n=1; for t in "${found[@]}"; do say "  $n) $t"; n=$((n+1)); done
    local c; printf 'Which one? [1] '; read -r c <"$TTY" || c=1; TV="${found[$(( ${c:-1} - 1 ))]}"
  fi
}

connect_tv() {
  if ! port_open "$TV" 5555; then
    warn "The TV isn't accepting setup connections yet. On the TV:"
    say "  1. Settings → System → About → click ${bold}Android TV OS build${reset} 7 times (enables Developer options)"
    say "  2. Settings → System → Developer options → turn on ${bold}USB debugging${reset} (and ${bold}Network/Wireless debugging${reset} if listed)"
    say "Waiting for the TV…"
    until port_open "$TV" 5555; do sleep 2; done
  fi
  "$ADB" connect "$TV:5555" >/dev/null 2>&1 || true
  local st; st=$("$ADB" -s "$TV:5555" get-state 2>&1 || true)
  if [ "$st" != device ]; then
    say "${bold}On the TV, choose "Always allow from this computer" and press Allow.${reset}"
    local t=0
    while [ "$("$ADB" -s "$TV:5555" get-state 2>/dev/null || true)" != device ]; do
      sleep 2; t=$((t+2)); [ $((t % 20)) = 0 ] && { "$ADB" disconnect "$TV:5555" >/dev/null 2>&1 || true; "$ADB" connect "$TV:5555" >/dev/null 2>&1 || true; }
      [ $t -ge 300 ] && die "Timed out waiting for Allow on the TV. Run the command again."
    done
  fi
  SERIAL=$(sh getprop ro.serialno | tr -d '\r'); [ -n "$SERIAL" ] || SERIAL="$TV"
  STATE="$STATE_DIR/tv-$SERIAL"; mkdir -p "$STATE"
  MODEL=$(sh getprop ro.product.model | tr -d '\r')
  say "Connected to ${bold}${MODEL:-TV}${reset} (Android $(sh getprop ro.build.version.release | tr -d '\r'))"
}

installed() { grep -qx "package:$1" <<<"$(sh pm list packages "$1" 2>/dev/null | tr -d '\r')"; }
enabled()   { grep -qx "package:$1" <<<"$(sh pm list packages -e "$1" 2>/dev/null | tr -d '\r')"; }
record()    { grep -qx "$2" "$STATE/$1" 2>/dev/null || echo "$2" >> "$STATE/$1"; }

# ---------- install ----------
do_install() {
  step "Installing the Continuum TV app"
  local apk="$APK"
  if [ -z "$apk" ]; then
    apk="$STATE_DIR/continuum-tv.apk"
    curl -fsSL "$APK_URL" -o "$apk" || die "Couldn't download the TV app from $APK_URL (pass --apk FILE to use a local build)."
  fi
  a install -r -t "$apk" >/dev/null || die "Install failed."
  say "Installed $(sh dumpsys package $PKG | tr -d '\r' | awk -F= '/versionName/{print $2; exit}')"

  step "Granting permissions"
  sh appops set $PKG SYSTEM_ALERT_WINDOW allow
  sh appops set $PKG GET_USAGE_STATS allow
  sh appops set $PKG RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
  sh cmd deviceidle whitelist +$PKG >/dev/null
  # Some TVs (TCL, Hisense…) kill background apps aggressively; these ops only exist there.
  for op in APP_AUTO_START APP_ASSOC_START; do
    sh appops set $PKG $op allow 2>/dev/null || true
    sh appops set $REMOTE_SVC $op allow 2>/dev/null || true
  done
  sh cmd deviceidle whitelist +$REMOTE_SVC >/dev/null 2>&1 || true
  record whitelisted $REMOTE_SVC

  step "Screensaver"
  if [ -n "$WALLS" ]; then
    local wd=/sdcard/Android/data/$PKG/files/wallpapers n=0
    sh mkdir -p "$wd"
    for v in "$WALLS"/*.mp4; do [ -e "$v" ] || continue; say "  copying $(basename "$v")"; a push "$v" "$wd/" >/dev/null && n=$((n+1)); done
    say "Copied $n screensaver videos."
  else
    say "The 4K screensaver videos download to the TV by themselves over Wi-Fi in the next few minutes (or pass --wallpapers DIR with your own 4K .mp4 files)."
  fi
  [ -s "$STATE/screensaver" ] || sh settings get secure screensaver_components | tr -d '\r' > "$STATE/screensaver"
  sh settings put secure screensaver_components "$DREAM"

  if [ "$SET_HOME" = 1 ]; then
    step "Making Continuum the Home screen"
    for p in $STOCK_LAUNCHERS; do
      if installed "$p" && enabled "$p"; then sh pm disable-user --user 0 "$p" >/dev/null && record disabled "$p"; fi
    done
    sh cmd package set-home-activity "$HOME_ACTIVITY" >/dev/null
  fi

  maybe_debloat

  step "Starting"
  sh am start -n "$HOME_ACTIVITY" >/dev/null
  sh am start-foreground-service -n "$PKG/.AirPlayService" >/dev/null 2>&1 || true
  local name; name=$(sh settings get global device_name | tr -d '\r')
  say ""
  say "${green}${bold}Done.${reset} Your TV now shows up as ${bold}${name}${reset} in AirPlay / Screen Mirroring on your Mac, iPhone and iPad."
  say "Android phones can cast with Google Cast (built in). Undo everything with:  ${dim}curl -fsSL https://raw.githubusercontent.com/$REPO/main/install.sh | bash -s uninstall${reset}"
}

maybe_debloat() {
  [ "$DEBLOAT" = no ] && return
  local list=()
  for p in $DEBLOAT_CANDIDATES; do installed "$p" && enabled "$p" && list+=("$p"); done
  [ ${#list[@]} -eq 0 ] && return
  step "Optional: disable ${#list[@]} preinstalled apps"
  for p in "${list[@]}"; do say "  ${dim}$p${reset}"; done
  say "They're disabled, not deleted — the uninstall command turns them back on."
  if [ "$DEBLOAT" = yes ] || ask "Disable them?" n; then
    for p in "${list[@]}"; do sh pm disable-user --user 0 "$p" >/dev/null 2>&1 && record disabled "$p" || warn "couldn't disable $p"; done
    say "Disabled ${#list[@]} apps."
  fi
}

# ---------- uninstall ----------
do_uninstall() {
  step "Restoring the TV"
  if [ -f "$STATE/disabled" ]; then
    while read -r p; do [ -n "$p" ] && sh pm enable "$p" >/dev/null 2>&1 || true; done < "$STATE/disabled"
  fi
  # Always bring the stock home screen back, even if it was already disabled before Continuum was installed.
  for p in $STOCK_LAUNCHERS; do installed "$p" && { sh pm enable "$p" >/dev/null 2>&1 || true; }; done
  sh cmd package set-home-activity com.google.android.apps.tv.launcherx/.home.HomeActivity >/dev/null 2>&1 || true
  if [ -s "$STATE/screensaver" ] && [ "$(cat "$STATE/screensaver")" != null ]; then
    sh settings put secure screensaver_components "$(cat "$STATE/screensaver")"
  else sh settings delete secure screensaver_components >/dev/null 2>&1 || true; fi
  for op in APP_AUTO_START APP_ASSOC_START; do sh appops set $REMOTE_SVC $op default 2>/dev/null || true; done
  sh cmd deviceidle whitelist -$REMOTE_SVC >/dev/null 2>&1 || true
  a uninstall $PKG >/dev/null 2>&1 || true
  rm -rf "$STATE"
  sh input keyevent KEYCODE_HOME
  say "${green}${bold}Restored.${reset} The TV is back to its original home screen and apps."
}

do_status() {
  installed $PKG && say "Continuum: installed ($(sh dumpsys package $PKG | tr -d '\r' | awk -F= '/versionName/{print $2; exit}'))" || say "Continuum: not installed"
  sh pidof $PKG >/dev/null && say "Running: yes" || say "Running: no"
  say "Home: $(sh cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -1)"
  [ -f "$STATE/disabled" ] && say "Disabled apps: $(wc -l < "$STATE/disabled" | tr -d ' ')"
}

need_adb
find_tv
connect_tv
case "$CMD" in
  install) do_install;;
  uninstall) do_uninstall;;
  status) do_status;;
esac
