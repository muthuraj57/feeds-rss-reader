#!/bin/sh
# RSS reader service loop: start it at boot (a NAS task scheduler entry, cron @reboot, ...) as an ordinary user:
#   sh /path/to/rss-reader/run.sh
# Settings in rss-reader.config (chmod 600). The loop restarts the reader 10 s after it exits.
cd "$(dirname "$0")" || exit 1
PY="$(command -v python3 || echo /usr/bin/python3)"
while true; do
  nice -n 10 "$PY" app.py >> reader.log 2>&1
  echo "[run.sh] app exited (code $?), restarting in 10s at $(date)" >> reader.log
  [ "$(wc -c < reader.log)" -gt 5000000 ] && tail -c 1000000 reader.log > reader.log.tmp && mv reader.log.tmp reader.log
  sleep 10
done
