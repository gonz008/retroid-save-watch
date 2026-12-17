#!/system/bin/sh
# vrwatch.sh - watch one game's RetroArch save file and log every change.
# Start in background:  su -c "nohup sh $HOME/vrwatch.sh >/dev/null 2>&1 &"
# Stop:                 su -c "touch /data/media/0/RetroArch/vrwatch.stop"
# Stops by itself after 30 min (MAXMIN). Log: /storage/emulated/0/RetroArch/vrwatch.log
# Other game:           su -c "sh $HOME/vrwatch.sh 'Tony Hawk'\''s Pro Skater 2 (USA_ Europe)'"

GAME="${1:-${GAME:-V-Rally 3 (USA) (En_Fr_Es)}}"
R="${R:-/data/media/0/RetroArch}"
A="${A:-/data/media/0/Android/data/com.retroarch.aarch64/files}"
SAVEDIR="${SAVEDIR:-mgba}"
STATEDIR="${STATEDIR:-mGBA}"
SAVE="$R/saves/$SAVEDIR/$GAME.srm"
STATES="$R/states/$STATEDIR"
LOG="$R/vrwatch.log"
TMP="${TMP:-/data/local/tmp/vrwatch}"
MAXMIN="${MAXMIN:-30}"                 # stops by itself after this many minutes
STOPFILE="$R/vrwatch.stop"            # or create this file to stop it
mkdir -p "$TMP"
rm -f "$STOPFILE"
END=$(( $(date +%s) + MAXMIN * 60 ))

log() { echo "$(date +%H:%M:%S) $*" | tee -a "$LOG"; }

# size, modified time, fingerprint, and real data bytes (non-0xFF)
snap() {
  if [ -f "$1" ]; then
    s=$(stat -c %s "$1")
    m=$(stat -c %y "$1" | cut -c12-19)
    h=$(md5sum < "$1" | cut -c1-8)
    d=$(tr -d '\377' < "$1" | wc -c | tr -d ' ')
    echo "size=$s mtime=$m md5=$h data=$d"
  else
    echo "missing"
  fi
}

# which processes have the save file open right now
openby() {
  for p in /proc/[0-9]*; do
    if ls -l "$p/fd" 2>/dev/null | grep -qF "$GAME.srm"; then
      echo "$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null | cut -c1-50)[pid ${p#/proc/}]"
    fi
  done
}

newest_ralog() {
  ls -t "$R"/logs/*.log "$A"/logs/*.log "$A"/*.log 2>/dev/null | head -n 1
}

log "===== START watching: $SAVE"
prev=$(snap "$SAVE")
log "save: $prev"
[ -f "$SAVE" ] && cp "$SAVE" "$TMP/prev"
prevst=$(ls -l "$STATES" 2>/dev/null | grep -F "$GAME")
[ -n "$prevst" ] && echo "$prevst" | while read -r l; do log "state: $l"; done
prevpid=""
plf=""; pl=0

while true; do
  if [ -f "$STOPFILE" ]; then rm -f "$STOPFILE"; log "===== STOPPED (stop command)"; exit 0; fi
  if [ "$(date +%s)" -ge "$END" ]; then log "===== STOPPED (after $MAXMIN min)"; exit 0; fi

  # RetroArch start / stop
  pid=$(pidof com.retroarch.aarch64 2>/dev/null)
  if [ "$pid" != "$prevpid" ]; then
    if [ -n "$pid" ]; then log "RetroArch: running (pid $pid)"; else log "RetroArch: not running"; fi
    prevpid="$pid"
  fi

  # save file change
  cur=$(snap "$SAVE")
  if [ "$cur" != "$prev" ]; then
    log "SAVE CHANGED: $cur"
    if [ -f "$TMP/prev" ] && [ -f "$SAVE" ]; then
      ps=$(stat -c %s "$TMP/prev"); ns=$(stat -c %s "$SAVE")
      [ "$ps" != "$ns" ] && log "  size $ps -> $ns"
      head -c 512 "$TMP/prev" > "$TMP/a"; head -c 512 "$SAVE" > "$TMP/b"
      n=$(cmp -l "$TMP/a" "$TMP/b" 2>/dev/null | wc -l | tr -d ' ')
      log "  first 512 bytes: $n bytes differ (0 = same game data, only padding/size changed)"
      cmp -l "$TMP/a" "$TMP/b" 2>/dev/null | head -n 8 | while read -r o a b; do
        log "    offset $o: $a -> $b (octal)"
      done
    fi
    w=$(openby)
    [ -n "$w" ] && log "  open by: $w"
    [ -f "$SAVE" ] && cp "$SAVE" "$TMP/prev"
    prev="$cur"
  fi

  # save state changes for this game
  st=$(ls -l "$STATES" 2>/dev/null | grep -F "$GAME")
  if [ "$st" != "$prevst" ]; then
    log "STATES CHANGED:"
    echo "$st" | while read -r l; do log "  $l"; done
    prevst="$st"
  fi

  # RetroArch log lines about saving (needs Log to File on)
  lf=$(newest_ralog)
  if [ -n "$lf" ]; then
    [ "$lf" != "$plf" ] && { plf="$lf"; pl=0; log "RetroArch log: $lf"; }
    n=$(wc -l < "$lf" | tr -d ' ')
    if [ "$n" -gt "$pl" ]; then
      tail -n +"$((pl + 1))" "$lf" | grep -i -E "sram|save|eeprom|flash|state|override|mgba|gb player|gbp" \
        | while read -r l; do log "  RA: $l"; done
      pl=$n
    fi
  fi

  sleep 1
done
