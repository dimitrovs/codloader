#!/bin/bash
# Convenience launcher for BrickBreaker (see ./codloader for the generic launcher).
cd "$(dirname "$0")"
exec ./codloader "$@" \
  cods/net_rim_device_apps_games_brickbreaker.cod \
  cods/net_rim_device_apps_games_brickbreaker480x800Resources_t_r.cod \
  --overlay=cods/resources_overlay
