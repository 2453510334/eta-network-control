#!/system/bin/sh
# 公共函数。只做 tc/ip 操作，不碰分区、不碰 system、不改属性。
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
CFG=$MODDIR/config.sh
STATEDIR=$MODDIR/state
TC=/system/bin/tc
AWK=/system/bin/awk
IP=/system/bin/ip
mkdir -p "$STATEDIR" 2>/dev/null

cfg_get() { # key default
  v=$($AWK -F= -v k="$1" '$1==k{sub(/^[^=]*=/,"");print;exit}' "$CFG" 2>/dev/null)
  [ -n "$v" ] && printf '%s' "$v" || printf '%s' "$2"
}

# 探测热点接口：排除当前 WiFi 上网口（client），只认 AP 形态命名
hotspot_iface() {
  ifc=$(cfg_get IFACE auto)
  case "$ifc" in
    auto|"")
      client=$(cmd wifi status 2>/dev/null | $AWK '/iface=/{for(i=1;i<=NF;i++) if($i ~ /^iface=/){sub(/^iface=/,"",$i); print $i; exit}}')
      _ifs=$IFS
      IFS=' '
      set -- $($IP -o link 2>/dev/null | $AWK -F': ' '{print $2}' | tr '\n' ' ')
      for i in "$@"; do
        case "$i" in
          wlan[1-9]*|softap[0-9]*|ap[0-9]*|ap_br_wlan*|ap_br_softap*)
            [ -n "$client" ] && [ "$i" = "$client" ] && continue
            IFS=$_ifs; echo "$i"; return 0;;
        esac
      done
      IFS=$_ifs
      ;;
    *)
      $IP link show "$ifc" >/dev/null 2>&1 && { echo "$ifc"; return 0; }
      ;;
  esac
  return 1
}

is_enabled() { [ "$(cfg_get ENABLED 1)" = "1" ]; }

# MAC -> 当前 IP：先 ip neigh，再 /proc/net/arp；查不到返回空
ip_for_mac() { # mac [iface]
  m=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  dev=$2
  [ -z "$m" ] && return 1
  [ -z "$dev" ] && return 1
  ip=$($IP -4 neigh show dev "$dev" 2>/dev/null | $AWK -v m="$m" 'tolower($0) ~ m && $0 !~ /^fe80/ {print $1; exit}')
  [ -z "$ip" ] && ip=$($AWK -v m="$m" -v d="$dev" 'NR>1 && tolower($4)==m && $6==d {print $1; exit}' /proc/net/arp 2>/dev/null)
  [ -n "$ip" ] && printf '%s' "$ip"
}

MD5=/system/bin/md5sum