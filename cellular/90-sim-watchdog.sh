#!/system/bin/sh
# Cellular watchdog for the FYT UIS7870 head unit (Magisk service.d, runs as root).
#
# The modem sometimes comes up without cellular service and stays that way until a reboot:
# - the SIM is lost while the unit sleeps, and the modem gives up retrying (slot ABSENT), or
# - the SIM is fine, but the modem camps in limited service on another carrier and rescans
#   only slowly (one case took 23 minutes).
# An airplane toggle does not fix the first; a modem restart fixes it. So when either lasts,
# this script restarts the modem by forcing an assert (the modem auto-resets because
# persist.vendor.sys.modemreset=1), then deletes the crash dump files of that restart.
#
# "Registered" means the cellular (WWAN) packet registration of the SIM's slot is HOME or
# ROAMING. The overall service state is not used: Wi-Fi calling (IWLAN) reports IN_SERVICE
# even while the modem is in limited service.
#
# See README.md next to this script.
#
# Test hooks (environment): SIMWD_STATE_FILE and SIMWD_REG_FILE read the SIM state and the
# registration state from files, SIMWD_DRY_RUN=1 logs the restart and the deletions instead
# of doing them, SIMWD_DUMP_DIR and SIMWD_LOG replace the folders, SIMWD_FOREGROUND=1 keeps
# the loop in the foreground, and SIMWD_INTERVAL, SIMWD_COOLDOWN, SIMWD_SLOW_RETRY and SIMWD_RECOVER_WAIT
# shorten the timings.

SIM_SLOT=1                       # index in gsm.sim.state and the telephony Phone Id; slot 0 is empty here
AT_TTY=/dev/stty_nr30            # an AT channel no other process holds open
DUMP_DIR=${SIMWD_DUMP_DIR:-/data/media/0/ylog/modem}
LOG=${SIMWD_LOG:-/data/adb/sim-watchdog.log}
INTERVAL=${SIMWD_INTERVAL:-20}           # seconds between checks (the loop pauses while the unit sleeps)
ABSENT_CHECKS=3                          # consecutive checks with the SIM slot ABSENT before a restart
NOREG_CHECKS=9                           # consecutive checks with the SIM loaded but not registered
COOLDOWN=${SIMWD_COOLDOWN:-600}          # seconds between restarts for limited service (none for an absent SIM)
MAX_TRIES=4                              # quick restarts; then limited service waits for registration
SLOW_RETRY=${SIMWD_SLOW_RETRY:-900}      # after MAX_TRIES, seconds between restarts while the SIM stays absent
RECOVER_WAIT=${SIMWD_RECOVER_WAIT:-150}  # seconds to wait for registration after a restart
BOOT_GRACE=120                           # seconds of uptime before the first check

log_msg() {
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"
    log -t SimWatchdog "$*"
    if [ "$(wc -l < "$LOG")" -gt 1000 ]; then
        tail -n 500 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
    fi
}

sim_state() {
    local all
    all=$([ -n "$SIMWD_STATE_FILE" ] && cat "$SIMWD_STATE_FILE" || getprop gsm.sim.state)
    echo "$all" | cut -d, -f$((SIM_SLOT + 1))
}

# Cellular packet registration of the slot: HOME, ROAMING, NOT_REG_OR_SEARCHING,
# NOT_REG_SEARCHING, DENIED, UNKNOWN, ... Empty when airplane mode is on, the radio is off
# (voice state POWER_OFF), or the state cannot be read.
wwan_reg() {
    local ss
    [ -n "$SIMWD_REG_FILE" ] && { cat "$SIMWD_REG_FILE"; return; }
    [ "$(settings get global airplane_mode_on)" = "1" ] && return
    ss=$(dumpsys telephony.registry 2>/dev/null \
        | sed -n "/Phone Id=$SIM_SLOT\$/,/Phone Id=/p" | grep -m1 'mServiceState=')
    case "$ss" in *"mVoiceRegState=3(POWER_OFF)"*) return ;; esac
    echo "$ss" | grep -oE 'domain=PS transportType=WWAN registrationState=[A-Z_]+' | sed 's/.*=//'
}

registered() {
    case "$1" in HOME|ROAMING) return 0 ;; *) return 1 ;; esac
}

# The radio is on, but the modem has no cellular registration. UNKNOWN is left out: the
# logs show it mostly while the radio is powering on or off.
unregistered() {
    case "$1" in NOT_REG*|DENIED) return 0 ;; *) return 1 ;; esac
}

dump_files() {
    ls "$DUMP_DIR" 2>/dev/null | grep -E '^(etb_.*\.log|md_.*\.dmp|minidump_.*\.mem)$'
}

restart_modem() {
    local before state reg waited=0
    if [ "$(getprop persist.vendor.sys.modemreset)" != "1" ]; then
        log_msg "modem auto-reset is off (persist.vendor.sys.modemreset); not forcing an assert"
        return 1
    fi
    before=$(dump_files)
    log_msg "$1; restarting the modem (try $tries)"
    if [ "$SIMWD_DRY_RUN" = "1" ]; then
        log_msg "dry run: would write AT+SPATASSERT=1 to $AT_TTY"
    else
        printf 'AT+SPATASSERT=1\r' > "$AT_TTY"
    fi
    while [ $waited -lt "$RECOVER_WAIT" ]; do
        sleep 10
        waited=$((waited + 10))
        state=$(sim_state)
        reg=""
        [ "$state" = "LOADED" ] && reg=$(wwan_reg)
        registered "$reg" && break
    done
    log_msg "after ${waited}s: SIM $state, cellular registration ${reg:-unknown}"
    for f in $(dump_files); do
        echo "$before" | grep -qxF "$f" && continue
        if [ "$SIMWD_DRY_RUN" = "1" ]; then
            log_msg "dry run: would delete $f"
        else
            rm -f "$DUMP_DIR/$f" && log_msg "deleted $f"
        fi
    done
}

main() {
    if [ -z "$SIMWD_STATE_FILE" ]; then
        while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 5; done
        while [ "$(cut -d. -f1 /proc/uptime)" -lt "$BOOT_GRACE" ]; do sleep 10; done
    fi
    log_msg "started"

    absent=0
    noreg=0
    tries=0
    last_restart=0
    while true; do
        state=$(sim_state)
        reason=""
        case "$state" in
            ABSENT)
                absent=$((absent + 1)); noreg=0
                [ $absent -ge $ABSENT_CHECKS ] && reason="SIM slot $SIM_SLOT ABSENT for $absent checks"
                # No cooldown: after a fresh modem start the modem reads the card once and does not
                # retry when that read fails, so waiting longer does not help (2026-12-09). The card
                # reads again once it has warmed up, which can take longer than the quick tries, so
                # keep trying slowly after them; the loop pauses while the unit sleeps.
                wait_for=0
                [ $tries -ge $MAX_TRIES ] && wait_for=$SLOW_RETRY
                ;;
            LOADED)
                absent=0
                reg=$(wwan_reg)
                if registered "$reg"; then
                    noreg=0
                    [ $tries -gt 0 ] && log_msg "cellular registration is back ($reg); reset the try count"
                    tries=0
                elif unregistered "$reg"; then
                    noreg=$((noreg + 1))
                    [ $noreg -ge $NOREG_CHECKS ] && \
                        reason="SIM loaded but cellular registration is $reg for $noreg checks"
                    wait_for=$COOLDOWN
                else
                    noreg=0     # radio off, airplane mode, or the state could not be read
                fi
                ;;
            *) absent=0; noreg=0 ;;
        esac
        now=$(date +%s)
        if [ -n "$reason" ] && { [ $tries -lt $MAX_TRIES ] || [ "$state" = "ABSENT" ]; } && \
                [ $((now - last_restart)) -ge "$wait_for" ]; then
            tries=$((tries + 1))
            last_restart=$now
            restart_modem "$reason"
            absent=0
            noreg=0
            if [ $tries -eq $MAX_TRIES ] && ! registered "$(wwan_reg)"; then
                if [ "$(sim_state)" = "ABSENT" ]; then
                    log_msg "$MAX_TRIES restarts did not help; retrying every ${SLOW_RETRY}s while the SIM stays absent"
                else
                    log_msg "$MAX_TRIES restarts did not help; no more until cellular registration comes back"
                fi
            fi
        fi
        sleep "$INTERVAL"
    done
}

if [ "$SIMWD_FOREGROUND" = "1" ]; then
    main
else
    main &
fi
