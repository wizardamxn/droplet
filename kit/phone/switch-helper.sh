#!/system/bin/sh
# Runs on the phone, started from a computer over USB debugging.
#
#   setup   allow Droplet's switches and start the helper
#   stop    stop the helper and take the permission back
#   report  show what the phone says about Wi-Fi and Droplet
#   run     the helper itself: waits for Droplet and switches Wi-Fi, mobile data and the like when asked
#
# The helper knows how to turn seven things on and off and nothing else. It ends when the phone restarts.

APP=dev.droplet.launcher
DOOR=content://$APP.switches
HERE=${DROPLET_HERE:-/data/local/tmp}
SELF=$HERE/droplet-switches.sh
NOTE=$HERE/droplet-switches.pid

# No command of Android switches the hotspot as it is set up, so a small part of Droplet itself does it, started from here.
hotspot() {
  CLASSPATH=$(pm path $APP | sed -n 's/^package://p' | head -n 1) app_process /system/bin $APP.HotspotTool "$1" 2>&1
}

run() {
  echo $$ > "$NOTE"
  # Leave the group of USB debugging, so unplugging the cable does not end the helper.
  for g in /acct /dev/cg2_bpf /sys/fs/cgroup; do
    [ -w $g/cgroup.procs ] && echo $$ > $g/cgroup.procs
  done 2>/dev/null
  missed=0
  while [ $missed -lt 24 ]; do
    answer=$(content call --uri $DOOR --method next --arg 3 2>/dev/null)
    case "$answer" in
      *wish=wifi-on*) svc wifi enable ;;
      *wish=wifi-off*) svc wifi disable ;;
      *wish=bluetooth-on*) svc bluetooth enable ;;
      *wish=bluetooth-off*) svc bluetooth disable ;;
      *wish=data-on*) svc data enable ;;
      *wish=data-off*) svc data disable ;;
      *wish=airplane-on*) cmd connectivity airplane-mode enable ;;
      *wish=airplane-off*) cmd connectivity airplane-mode disable ;;
      *wish=dark-on*) cmd uimode night yes ;;
      *wish=dark-off*) cmd uimode night no ;;
      *wish=nfc-on*) svc nfc enable ;;
      *wish=nfc-off*) svc nfc disable ;;
      *wish=hotspot-on*) hotspot on ;;
      *wish=hotspot-off*) hotspot off ;;
      *wish=none*) ;;
      *)
        # Droplet is being updated, or was removed.
        missed=$((missed + 1))
        sleep 5
        continue
        ;;
    esac
    missed=0
  done
}

end_old() {
  old=$(cat "$NOTE" 2>/dev/null)
  case "$old" in ''|*[!0-9]*) return ;; esac
  # Make sure the number still belongs to the helper.
  if tr '\0' ' ' < "/proc/$old/cmdline" 2>/dev/null | grep -q droplet-switches; then
    kill -9 "-$old" 2>/dev/null || kill -9 "$old" 2>/dev/null
  fi
  rm -f "$NOTE"
}

version() {
  dumpsys package $APP 2>/dev/null | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -n 1
}

# Turning Wi-Fi on while it is on changes nothing, but shows whether the phone accepts the request.
try_wifi() {
  [ "$(settings get global wifi_on)" = 1 ] || return
  said=$(svc wifi enable 2>&1)
  case "$said" in
    *xception*|*denied*|*"not allowed"*)
      echo "PROBLEM  This phone refuses to switch Wi-Fi even for a computer:"
      echo "         $(echo "$said" | grep -v '^$' | head -n 1 | cut -c 1-220)"
      exit 5
      ;;
  esac
}

setup() {
  if [ -z "$(pm path $APP 2>/dev/null)" ]; then
    echo "PROBLEM  Droplet is not installed on this phone."
    exit 3
  fi
  v=$(version)
  if [ "${v:-0}" -lt 8 ]; then
    echo "PROBLEM  Install Droplet 0.7 on the phone first, then try again."
    exit 3
  fi

  said=$(pm grant $APP android.permission.WRITE_SECURE_SETTINGS 2>&1)
  if dumpsys package $APP 2>/dev/null | grep -q 'WRITE_SECURE_SETTINGS: granted=true'; then
    echo "OK       Location and battery saver can switch directly."
  else
    echo "PROBLEM  The phone refused the permission for location and battery saver."
    echo "         In Developer options, look for a switch named like \"USB debugging (Security settings)\","
    echo "         turn it on and run this again."
    # The line that names the reason, not the ones around it.
    [ -n "$said" ] && echo "         The phone said: $(echo "$said" | grep 'Exception:' | head -n 1 | cut -c 1-220)"
  fi

  appops set $APP CHANGE_WIFI_STATE allow >/dev/null 2>&1

  end_old
  setsid sh "$SELF" run </dev/null >/dev/null 2>&1 &
  tries=0
  while [ $tries -lt 10 ]; do
    sleep 1
    case "$(content call --uri $DOOR --method state 2>/dev/null)" in
      *helper=ready*)
        try_wifi
        echo "OK       The helper is running, for Wi-Fi, Bluetooth, mobile data, airplane mode, hotspot, dark mode and NFC. After a restart of the phone, run this again."
        exit 0
        ;;
    esac
    tries=$((tries + 1))
  done
  echo "PROBLEM  The helper did not start."
  echo
  report
  exit 4
}

stop() {
  end_old
  pm revoke $APP android.permission.WRITE_SECURE_SETTINGS >/dev/null 2>&1
  rm -f "$SELF"
  echo "OK       The helper is stopped and the permission is taken back."
}

report() {
  echo "Phone:         $(getprop ro.product.manufacturer) $(getprop ro.product.model), Android $(getprop ro.build.version.release)"
  echo "Droplet:       version code $(version), $(dumpsys package $APP 2>/dev/null | grep -o 'targetSdk=[0-9]*' | head -n 1)"
  echo "Airplane mode: $(settings get global airplane_mode_on)"
  echo "Wi-Fi setting: $(settings get global wifi_on)"
  echo "Wi-Fi rule:    $(appops get $APP CHANGE_WIFI_STATE 2>&1 | head -n 1)"
  echo "Hotspot tool:  $(hotspot check | head -n 1)"
  echo "Helper:        $(content call --uri $DOOR --method state 2>&1 | head -n 1)"
  echo "Last Wi-Fi switching messages:"
  logcat -d -t 20000 2>/dev/null | grep -i 'setWifiEnabled' | tail -n 8
}

case "$1" in
  setup) setup ;;
  stop) stop ;;
  report) report ;;
  run) run ;;
  *) echo "Use setup, stop or report." ; exit 2 ;;
esac
