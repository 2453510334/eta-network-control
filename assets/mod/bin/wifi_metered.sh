#!/system/bin/sh
# WiFi 计费标记（netpolicy 直改版）
# 走 cmd netpolicy set metered-network <ssid> <true|false|undefined>
# 只改已保存网络配置的 MeteredOverride 标志，不重建配置、不断连、不需要密码。
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
. "$MODDIR/bin/lib.sh"

# 当前连接的 SSID：优先 cmd wifi status，回退 dumpsys
cur_ssid() {
  s=$(cmd wifi status 2>/dev/null | sed -n 's/^Wifi is connected to "\(.*\)"$/\1/p' | head -1)
  [ -z "$s" ] && s=$(cmd wifi status 2>/dev/null | sed -n 's/.*SSID: "\([^"]*\)".*/\1/p' | head -1)
  printf '%s' "$s"
}

# 某 SSID 的计费状态：1=计费 0=不计费 none=未设置
met_state() { # ssid
  st=$(cmd netpolicy list wifi-networks 2>/dev/null | grep -F "$1;" | head -1 | cut -d';' -f2)
  case "$st" in
    true)  echo 1 ;;
    false) echo 0 ;;
    *)     echo none ;;
  esac
}

# 当前连接网络的 NOT_METERED 能力标志：1=仍带(不计费) 0=已去掉(计费)
not_metered_cap() {
  dumpsys connectivity 2>/dev/null \
    | grep -o 'Transports: WIFI Capabilities: [A-Z_&]*' | head -1 \
    | grep -q NOT_METERED && echo 1 || echo 0
}

# 写入并校验。内部状态一律用 met_state 的 1/0/none 表示，避免 true/false 混用。
do_set() {
  SSID="$1"; WANT="$2"
  case "$WANT" in
    1)    WN=1 ;;
    0)    WN=0 ;;
    auto) WN=none ;;
    *) echo "ERR 值必须是 0 / 1 / auto"; return 1 ;;
  esac
  case "$WN" in
    1)    WV=true ;;
    0)    WV=false ;;
    *)    WV=undefined ;;
  esac

  if [ -z "$SSID" ]; then
    SSID=$(cur_ssid)
    [ -z "$SSID" ] && { echo "ERR 未连接 WiFi"; return 1; }
  fi

  if [ "$(met_state "$SSID")" = "$WN" ]; then
    echo "OK $SSID 已是目标状态"
    return 0
  fi

  cmd netpolicy set metered-network "$SSID" "$WV" >/dev/null 2>&1

  # netpolicy 命令即使成功也返回 255，用读回代替返回码，最多等 1 秒
  i=0
  while [ $i -lt 5 ]; do
    [ "$(met_state "$SSID")" = "$WN" ] && break
    sleep 0.2; i=$((i+1))
  done

  now=$(met_state "$SSID")
  if [ "$now" = "$WN" ]; then
    case "$WN" in
      1) echo "OK $SSID 已开启按流量计费" ;;
      0) echo "OK $SSID 已关闭按流量计费" ;;
      *) echo "OK $SSID 已恢复自动检测" ;;
    esac
  else
    echo "ERR $SSID 设置未生效"
  fi
  return 0
}

case "$1" in
  current)
    SSID=$(cur_ssid)
    echo "ssid=${SSID:-none}"
    m=$(met_state "$SSID")
    [ "$m" = "none" ] && m=0
    echo "metered=$m"
    echo "not_metered_cap=$(not_metered_cap)"
    ;;

  # 极轻量：只输出 key=value，不扫 WiFi、不做任何 dumpsys
  state)
    SSID="$2"
    [ -z "$SSID" ] && SSID=$(cur_ssid)
    echo "ssid=${SSID:-none}"
    echo "metered=$(met_state "$SSID")"
    ;;

  set)
    do_set "$2" "$3"
    ;;

  toggle)
    SSID=$(cur_ssid)
    [ -z "$SSID" ] && { echo "ERR 未连接 WiFi"; exit 1; }
    if [ "$(met_state "$SSID")" = "1" ]; then
      do_set "$SSID" 0
    else
      do_set "$SSID" 1
    fi
    ;;

  list)
    cmd netpolicy list wifi-networks 2>/dev/null | sort -u
    ;;

  *)
    echo "用法: wifi_metered.sh current|state <ssid>|set <ssid> <0|1|auto>|toggle|list"
    ;;
esac
