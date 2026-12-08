#!/usr/bin/env bash
# Drive the sleep test on the head unit.
#
#   ./st.sh setup     install, grant SMS, start, sleep airplane OFF, RTC alarm every 15 min
#   ./st.sh status    the last log lines, and what the unit reports now
#   ./st.sh log       pull the whole log to ./sleeptest-<time>.log (git-ignored)
#   ./st.sh restore   sleep airplane back ON, RTC alarms off, app stopped
#
# Uses ../../scripts/_common.sh to find adb and the unit (DEVICE=<ip>:<port> overrides).
set -e
export MSYS_NO_PATHCONV=1   # Git Bash would turn /sdcard/... into a Windows path for adb.exe
here="$(cd "$(dirname "$0")" && pwd)"
. "$here/../../scripts/_common.sh"
TARGET="$(hu_connect)" || exit 1
PKG=com.android.wk2sleeptest
CTL="am broadcast -a $PKG.CTL"
LOG=/sdcard/Android/data/$PKG/files/sleeptest.log

# Refuse anything that is not the head unit: other Android devices share this LAN.
plat="$(hus getprop ro.fyt.platform | tr -d '\r')"
[ "$plat" = "6318" ] || { echo "$TARGET is not the head unit (ro.fyt.platform='$plat')"; exit 1; }
echo "unit: $TARGET"

case "$1" in
  setup)
    [ -f "$here/build/sleeptest.apk" ] || bash "$here/build.sh"
    "$ADB" -s "$TARGET" install -r "$here/build/sleeptest.apk" | tail -1
    hus pm grant $PKG android.permission.RECEIVE_SMS
    hus am start -n $PKG/.MainActivity >/dev/null
    sleep 4
    hus $CTL --ei airplane 0 >/dev/null
    hus $CTL --ei rtc 15 >/dev/null
    sleep 2
    echo "settings: airplane_mode_on=$(hus settings get global airplane_mode_on | tr -d '\r')"
    hus tail -n 20 $LOG 2>/dev/null || hus logcat -d -s SleepTest | tail -n 20
    ;;
  status)
    echo "airplane_mode_on=$(hus settings get global airplane_mode_on | tr -d '\r')" \
         "sys.sleeptimes=$(hus getprop sys.sleeptimes | tr -d '\r')" \
         "uptime: $(hus uptime | tr -d '\r')"
    hus tail -n 40 $LOG 2>/dev/null || hus logcat -d -s SleepTest | tail -n 40
    ;;
  log)
    out="$here/sleeptest-$(date +%Y%m%d-%H%M%S).log"
    "$ADB" -s "$TARGET" exec-out cat $LOG > "$out"
    echo "$out ($(wc -l < "$out") lines)"
    ;;
  restore)
    hus $CTL --ei airplane 1 >/dev/null
    hus $CTL --ei rtc 0 >/dev/null
    sleep 2
    hus tail -n 5 $LOG
    hus am force-stop $PKG
    echo "sleep airplane is back on; uninstall with: adb -s $TARGET uninstall $PKG"
    ;;
  *)
    sed -n '2,9p' "$0"; exit 1 ;;
esac
