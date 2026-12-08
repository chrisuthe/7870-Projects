#!/system/bin/sh
# SIM watchdog for the FYT UIS7870 head unit (Magisk service.d, runs as root).
#
# The modem sometimes loses the SIM while the unit sleeps, and then gives up retrying. Android
# then reports the SIM slot ABSENT until a reboot. An airplane toggle does not help; a modem
# restart does. When the SIM slot stays ABSENT, this script restarts the modem by forcing an
# assert (the modem auto-resets because persist.vendor.sys.modemreset=1), then deletes the
# crash dump files that the forced assert wrote.
#
# See README.md next to this script.
#
# Test hooks (environment): SIMWD_STATE_FILE reads the SIM state from a file instead of
# gsm.sim.state, SIMWD_DRY_RUN=1 logs the restart and the deletions instead of doing them,
# SIMWD_DUMP_DIR and SIMWD_LOG replace the folders, SIMWD_FOREGROUND=1 keeps the loop in the
# foreground, and SIMWD_INTERVAL, SIMWD_COOLDOWN and SIMWD_RECOVER_WAIT shorten the timings.

SIM_SLOT=1                       # index in gsm.sim.state; slot 0 is empty on this unit
AT_TTY=/dev/stty_nr30            # an AT channel no other process holds open
DUMP_DIR=${SIMWD_DUMP_DIR:-/data/media/0/ylog/modem}
LOG=${SIMWD_LOG:-/data/adb/sim-watchdog.log}
INTERVAL=${SIMWD_INTERVAL:-20}         # seconds between checks (the loop pauses while the unit sleeps)
CHECKS_NEEDED=3                        # consecutive ABSENT checks before a restart
COOLDOWN=${SIMWD_COOLDOWN:-1800}       # seconds between restarts
MAX_TRIES=3                            # restarts without a loaded SIM in between, then stop
RECOVER_WAIT=${SIMWD_RECOVER_WAIT:-240} # seconds to wait for the SIM after a restart
BOOT_GRACE=120                         # seconds of uptime before the first check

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

dump_files() {
    ls "$DUMP_DIR" 2>/dev/null | grep -E '^(etb_.*\.log|md_.*\.dmp|minidump_.*\.mem)$'
}

restart_modem() {
    local before state waited=0
    if [ "$(getprop persist.vendor.sys.modemreset)" != "1" ]; then
        log_msg "modem auto-reset is off (persist.vendor.sys.modemreset); not forcing an assert"
        return 1
    fi
    before=$(dump_files)
    log_msg "SIM slot $SIM_SLOT ABSENT for $CHECKS_NEEDED checks; restarting the modem (try $tries)"
    if [ "$SIMWD_DRY_RUN" = "1" ]; then
        log_msg "dry run: would write AT+SPATASSERT=1 to $AT_TTY"
    else
        printf 'AT+SPATASSERT=1\r' > "$AT_TTY"
    fi
    while [ $waited -lt "$RECOVER_WAIT" ]; do
        sleep 10
        waited=$((waited + 10))
        state=$(sim_state)
        [ "$state" = "LOADED" ] && break
    done
    log_msg "after ${waited}s the SIM state is $state"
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
    tries=0
    last_restart=0
    while true; do
        state=$(sim_state)
        case "$state" in
            ABSENT) absent=$((absent + 1)) ;;
            LOADED) absent=0; [ $tries -gt 0 ] && log_msg "SIM loaded again; reset the try count"; tries=0 ;;
            *) absent=0 ;;
        esac
        now=$(date +%s)
        if [ $absent -ge $CHECKS_NEEDED ] && [ $tries -lt $MAX_TRIES ] && [ $((now - last_restart)) -ge "$COOLDOWN" ]; then
            tries=$((tries + 1))
            last_restart=$now
            restart_modem
            absent=0
            [ $tries -ge $MAX_TRIES ] && [ "$(sim_state)" != "LOADED" ] && \
                log_msg "$MAX_TRIES restarts did not bring the SIM back; stopping until it loads again"
        fi
        sleep "$INTERVAL"
    done
}

if [ "$SIMWD_FOREGROUND" = "1" ]; then
    main
else
    main &
fi
