#!/usr/bin/env bash
# BikeScreen ride simulator — plays fake rides into the MAIN phone over adb, so ride-aware
# behaviour can be tested on the bench. Works with debug builds only.
#
#   tools/ride-sim.sh city     stop-and-go: pull away, turns counting down, brake for a light
#   tools/ride-sim.sh cruise   steady 70 km/h with a far-away turn
#   tools/ride-sim.sh stop     speed 0 (parked)
#   tools/ride-sim.sh <kmh>    hold a fixed speed, e.g.  tools/ride-sim.sh 45
#   tools/ride-sim.sh gps      stop simulating: real GPS and real Maps again
#
# Set ANDROID_SERIAL (or pass it as the 2nd argument) to pick the main phone.

ADB="${ADB:-adb}"
DEV="${2:-$ANDROID_SERIAL}"

# One broadcast to the main phone. The whole remote command is one string so spaces and the
# '|' in turn text survive adb's shell.
sim() { "$ADB" ${DEV:+-s "$DEV"} shell "am broadcast -a dev.bikescreen.SIM $*" >/dev/null; }

speed()  { sim "--ei kmh $1"; echo "  speed $1 km/h"; }
nav()    { sim "--es nav '$1'"; echo "  turn: $1"; }
navoff() { sim "--ez navoff true"; echo "  navigation ended"; }

# ramp FROM TO SECONDS — change speed smoothly, one update per second
ramp() {
  local from=$1 to=$2 secs=$3 i
  for ((i = 1; i <= secs; i++)); do
    speed $(( from + (to - from) * i / secs ))
    sleep 1
  done
}

# hold KMH SECONDS — steady speed with a little natural wobble
hold() {
  local kmh=$1 secs=$2 i
  for ((i = 0; i < secs; i++)); do
    speed $(( kmh + (RANDOM % 5) - 2 ))
    sleep 1
  done
}

case "$1" in
  city)
    echo "City ride: lights, pull-aways and turns"
    speed 0;                                nav "400 m|Turn right onto Ring Road"; sleep 4
    ramp 0 35 6;                            nav "250 m|Turn right onto Ring Road"
    hold 35 4;                              nav "100 m|Turn right onto Ring Road"
    ramp 35 12 3;                           nav "Turn right onto Ring Road"
    ramp 12 30 4;                           nav "1.2 km|Continue on Ring Road"
    hold 48 8;                              nav "300 m|Red light ahead, then left onto Park Street"
    ramp 48 0 6;                            echo "  -- stopped at the light (8 s) --"; sleep 8
    ramp 0 40 7;                            nav "150 m|Turn left onto Park Street"
    hold 40 3;                              nav "Turn left onto Park Street"
    ramp 40 18 3
    ramp 18 25 3;                           nav "50 m|You have arrived"
    ramp 25 0 4;                            nav "You have arrived"; sleep 3
    navoff
    ;;
  cruise)
    echo "Highway cruise"
    nav "18 km|Continue on National Highway 48"
    ramp 0 70 10
    hold 70 30
    ;;
  stop)  speed 0 ;;
  gps)   sim "--ez gps true"; navoff; echo "Back to real GPS and Maps" ;;
  ''|-h|--help) sed -n '2,12p' "$0" ;;
  *)     speed "$1" ;;
esac
