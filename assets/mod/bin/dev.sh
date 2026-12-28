#!/system/bin/sh
# 逐设备限速：规则按 MAC 保存，应用时解析成当前 IP
# DEV_RULES 格式：MAC|下载|下载峰值|上传|上传峰值|延迟|抖动|丢包，用 ; 分隔
# 例：aa:bb:cc:dd:ee:ff|4mbit|8mbit|2mbit|4mbit|0|0|0;11:22:33:44:55:66|1mbit|2mbit|512kbit|1mbit|80|20|0
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
. "$MODDIR/bin/lib.sh"

IF=$(hotspot_iface)
NAMES=$STATEDIR/devnames.txt
DMAP=$STATEDIR/devmap.txt
NBR=$STATEDIR/.neigh

name_of() { $AWK -F'|' -v m="$1" '$1==m{print $2; exit}' "$NAMES" 2>/dev/null; }
cid_of()  { $AWK -v m="$1" '$1==m{print $3; exit}' "$DMAP" 2>/dev/null; }
ip_of()   { ip_for_mac "$1" "$IF"; }
is_blocked() { cfg_get BLOCKED "" | tr ';' '\n' | $AWK -v m="$1" '$0==m{f=1} END{exit(f?0:1)}'; }

# 类统计：Sent 字节数
class_sent() { # dev cid
  [ -z "$2" ] && { echo 0; return; }
  $TC -s class show dev "$1" classid 1:"$2" 2>/dev/null \
    | $AWK '/^ *Sent /{print $2; exit}' || echo 0
}
class_sent_ul() {
  [ -z "$2" ] && { echo 0; return; }
  $TC -s class show dev ifb0 classid 2:"$2" 2>/dev/null \
    | $AWK '/^ *Sent /{print $2; exit}' || echo 0
}

# 当前在线设备：MAC IP
neigh_dump() {
  [ -z "$IF" ] && return 0
  {
    $IP -4 neigh show dev "$IF" 2>/dev/null | $AWK '
      $0 !~ /^fe80/ && $1 ~ /^[0-9]+\./ {
        m=""; for(i=2;i<=NF;i++) if($i=="lladdr") m=$(i+1)
        if(m!="" && m!="00:00:00:00:00:00") printf "%s %s\n", tolower(m), $1
      }'
    $AWK -v d="$IF" 'NR>1 && $6==d && $4 !~ /^00:00/ {printf "%s %s\n", tolower($4), $1}' /proc/net/arp 2>/dev/null
  } | $AWK '!seen[$1]++'
}

rule_of() { # mac -> 7 字段
  cfg_get DEV_RULES "" | $AWK -F';' -v m="$1" '
    { for(i=1;i<=NF;i++){ if($i=="") continue; split($i,a,"|"); if(a[1]==m){ print a[2]"|"a[3]"|"a[4]"|"a[5]"|"a[6]"|"a[7]"|"a[8]; exit } } }'
}

# 纯数字补上 mbit，已是 4mbit/512kbit 这类原样保留
to_rate() {
  case "$1" in
    "") printf '%s' "" ;;
    *[!0-9.]*) printf '%s' "$1" ;;
    *) printf '%smbit' "$1" ;;
  esac
}

# 把旧的按 IP 的 RULES 迁成按 MAC 的 DEV_RULES（只在能解析到 MAC 时迁）
migrate() {
  R=$(cfg_get RULES "")
  [ -z "$R" ] && return 0
  [ -z "$IF" ] && return 0
  neigh_dump > "$NBR" 2>/dev/null
  KEEP=""
  MOVED=0
  OLDIFS=$IFS; IFS=';'
  for r in $R; do
    IFS=' '
    set -- $r
    IFS=';'
    rip=$1; rdl=$2; rdlc=$3; rul=$4; rulc=$5; rdly=$6; rjit=$7; rloss=$8
    [ -z "$rip" ] && continue
    rmac=$($AWK -v ip="$rip" '$2==ip{print $1; exit}' "$NBR" 2>/dev/null)
    if [ -n "$rmac" ]; then
      [ -z "$(rule_of "$rmac")" ] && SKIP_APPLY=1 /system/bin/sh "$MODDIR/bin/dev.sh" set "$rmac" \
        "${rdl:-4mbit}" "${rdlc:-8mbit}" "${rul:-2mbit}" "${rulc:-4mbit}" "${rdly:-0}" "${rjit:-0}" "${rloss:-0}" >/dev/null 2>&1
      MOVED=$((MOVED+1))
    else
      KEEP=$KEEP${KEEP:+;}${rip}${rdl:+ $rdl}${rdlc:+ $rdlc}${rul:+ $rul}${rulc:+ $rulc}${rdly:+ $rdly}${rjit:+ $rjit}${rloss:+ $rloss}
    fi
  done
  IFS=$OLDIFS
  if [ "$MOVED" -gt 0 ]; then
    /system/bin/sh "$MODDIR/bin/set_cfg.sh" "RULES=$KEEP" >/dev/null 2>&1
    [ -n "$IF" ] && /system/bin/sh "$MODDIR/bin/apply.sh" "$IF" >/dev/null 2>&1
  fi
  rm -f "$NBR"
  return 0
}

cmd_list() {
  [ -f "$NBR" ] || : > "$NBR"
  if [ -z "$IF" ]; then
    echo "# 未发现热点接口（先开热点；下面列出的是已保存的规则）"
  else
    neigh_dump > "$NBR" 2>/dev/null
    # 1) 在线设备
    while read -r mac ip; do
      [ -z "$mac" ] && continue
      rl=$(rule_of "$mac")
      cid=$(cid_of "$mac")
      nm=$(name_of "$mac")
      if [ -n "$rl" ]; then st="limited"; else st="default"; fi
      if [ -n "$rl" ]; then
        dl=$(printf '%s' "$rl" | cut -d'|' -f1); dlc=$(printf '%s' "$rl" | cut -d'|' -f2)
        ul=$(printf '%s' "$rl" | cut -d'|' -f3); ulc=$(printf '%s' "$rl" | cut -d'|' -f4)
        dly=$(printf '%s' "$rl" | cut -d'|' -f5); jit=$(printf '%s' "$rl" | cut -d'|' -f6); loss=$(printf '%s' "$rl" | cut -d'|' -f7)
      else
        dl=""; dlc=""; ul=""; ulc=""; dly=""; jit=""; loss=""
      fi
      rx=$(class_sent "$IF" "$cid"); tx=$(class_sent_ul "$IF" "$cid")
      if is_blocked "$mac"; then bl=1; else bl=0; fi
      printf '%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s\n' \
        "$mac" "$ip" "$st" "$dl" "$dlc" "$ul" "$ulc" "$dly" "$jit" "$loss" "${rx:-0}" "${tx:-0}" "$nm" "$bl"
    done < "$NBR"
  fi

  # 2) 有规则但当前不在线的设备（离线保留，方便改参数或删除）
  cfg_get DEV_RULES "" | $AWK -F';' '{for(i=1;i<=NF;i++){if($i=="")continue;split($i,a,"|");print a[1]}}' | while read -r mac; do
    [ -z "$mac" ] && continue
    $AWK -v m="$mac" '$1==m{f=1} END{exit f?0:1}' "$NBR" 2>/dev/null && continue
    rl=$(rule_of "$mac"); nm=$(name_of "$mac")
    dl=$(printf '%s' "$rl" | cut -d'|' -f1); dlc=$(printf '%s' "$rl" | cut -d'|' -f2)
    ul=$(printf '%s' "$rl" | cut -d'|' -f3); ulc=$(printf '%s' "$rl" | cut -d'|' -f4)
    dly=$(printf '%s' "$rl" | cut -d'|' -f5); jit=$(printf '%s' "$rl" | cut -d'|' -f6); loss=$(printf '%s' "$rl" | cut -d'|' -f7)
    if is_blocked "$mac"; then bl=1; else bl=0; fi
    printf '%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|0|0|%s|%s\n' \
      "$mac" "-" "offline" "$dl" "$dlc" "$ul" "$ulc" "$dly" "$jit" "$loss" "$nm" "$bl"
  done
  rm -f "$NBR"
  return 0
}

cmd_set() { # mac dl dlc ul ulc dly jit loss
  MAC=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  [ -z "$MAC" ] && { echo "ERR 缺少 MAC"; exit 1; }
  R_DL=$(to_rate "$2"); R_DLC=$(to_rate "$3"); R_UL=$(to_rate "$4"); R_ULC=$(to_rate "$5")
  LINE="$MAC|${R_DL:-4mbit}|${R_DLC:-${R_DL:-8mbit}}|${R_UL:-2mbit}|${R_ULC:-${R_UL:-4mbit}}|${6:-0}|${7:-0}|${8:-0}"
  set_line "$MAC" "$LINE"
  IFN=$(hotspot_iface)
  if [ "$SKIP_APPLY" = "1" ]; then
    echo "OK $MAC 已保存"
  elif [ -n "$IFN" ]; then
    /system/bin/sh "$MODDIR/bin/apply.sh" "$IFN" >/dev/null 2>&1
    echo "OK $MAC 已限速 下${R_DL:-4mbit}/上${R_UL:-2mbit} 延迟${6:-0}ms"
  else
    echo "OK $MAC 已保存，开热点后生效"
  fi
}

set_line() { # mac line -> 写入 DEV_RULES
  NEW=$(cfg_get DEV_RULES "" | $AWK -F';' -v m="$1" -v line="$2" '
    { o=""; for(i=1;i<=NF;i++){ if($i=="") continue; split($i,a,"|"); if(a[1]==m) continue; o=(o==""?$i:o";"$i) } }
    END{ if(o!="") o=o";"; printf "%s%s", o, line }')
  NEW=$(normalize "$NEW")
  /system/bin/sh "$MODDIR/bin/set_cfg.sh" "DEV_RULES=$NEW" >/dev/null 2>&1
}

# 只保留合法条目（mac|7 段），防止任何脏字符被写进配置
normalize() {
  printf '%s\n' "$1" | tr ';' '\n' | $AWK -F'|' '
    NF==8 && tolower($1) ~ /^([0-9a-f][0-9a-f]:){5}[0-9a-f][0-9a-f]$/ {
      printf "%s%s", (n++ ? ";" : ""), tolower($1)"|"$2"|"$3"|"$4"|"$5"|"$6"|"$7"|"$8
    }'
}

cmd_all() { # dl dlc ul ulc dly jit loss —— 对当前在线设备批量套用同一份参数
  [ -z "$IF" ] && { echo "ERR 未开热点"; exit 1; }
  R_DL=$(to_rate "$1"); R_DLC=$(to_rate "$2"); R_UL=$(to_rate "$3"); R_ULC=$(to_rate "$4")
  LINE_TAIL="|${R_DL:-4mbit}|${R_DLC:-${R_DL:-8mbit}}|${R_UL:-2mbit}|${R_ULC:-${R_UL:-4mbit}}|${5:-0}|${6:-0}|${7:-0}"
  neigh_dump > "$NBR" 2>/dev/null
  N=0
  SKIP_APPLY=1
  while read -r mac ip; do
    [ -z "$mac" ] && continue
    set_line "$mac" "$mac$LINE_TAIL"
    N=$((N+1))
  done < "$NBR"
  rm -f "$NBR"
  /system/bin/sh "$MODDIR/bin/apply.sh" "$IF" >/dev/null 2>&1
  echo "OK 已对 $N 台设备套用"
}

cmd_clear() {
  MAC=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  [ -z "$MAC" ] && { echo "ERR 缺少 MAC"; exit 1; }
  NEW=$(cfg_get DEV_RULES "" | $AWK -F';' -v m="$MAC" '
    { o=""; for(i=1;i<=NF;i++){ if($i=="") continue; split($i,a,"|"); if(a[1]==m) continue; o=(o==""?$i:o";"$i) } }
    END{ printf "%s", o }')
  NEW=$(normalize "$NEW")
  /system/bin/sh "$MODDIR/bin/set_cfg.sh" "DEV_RULES=$NEW" >/dev/null 2>&1
  IFN=$(hotspot_iface)
  if [ -n "$IFN" ]; then /system/bin/sh "$MODDIR/bin/apply.sh" "$IFN" >/dev/null 2>&1; fi
  echo "OK $MAC 已取消限速"
}

cmd_forget() { # 彻底移除一台设备：限速规则 + 备注名 + 拉黑
  MAC=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  [ -z "$MAC" ] && { echo "ERR 缺少 MAC"; exit 1; }
  NEW=$(cfg_get DEV_RULES "" | $AWK -F';' -v m="$MAC" '
    { o=""; for(i=1;i<=NF;i++){ if($i=="") continue; split($i,a,"|"); if(a[1]==m) continue; o=(o==""?$i:o";"$i) } }
    END{ printf "%s", o }')
  NEW=$(normalize "$NEW")
  /system/bin/sh "$MODDIR/bin/set_cfg.sh" "DEV_RULES=$NEW" >/dev/null 2>&1
  if [ -f "$NAMES" ]; then
    $AWK -F'|' -v m="$MAC" '$1!=m' "$NAMES" > "$NAMES.tmp" 2>/dev/null
    cat "$NAMES.tmp" > "$NAMES" 2>/dev/null
    rm -f "$NAMES.tmp"
  fi
  BK=$(cfg_get BLOCKED "" | tr ';' '\n' | $AWK -v m="$MAC" '$0!="" && $0!=m' | tr '\n' ';' | sed 's/;$//')
  /system/bin/sh "$MODDIR/bin/set_cfg.sh" "BLOCKED=$BK" >/dev/null 2>&1
  /system/bin/sh "$MODDIR/bin/block.sh" apply >/dev/null 2>&1
  IFN=$(hotspot_iface)
  [ -n "$IFN" ] && /system/bin/sh "$MODDIR/bin/apply.sh" "$IFN" >/dev/null 2>&1
  echo "OK $MAC 已从列表移除"
}

cmd_name() {
  MAC=$(printf '%s' "$1" | tr 'A-F' 'a-f')
  NM="$2"
  [ -z "$MAC" ] && { echo "ERR 缺少 MAC"; exit 1; }
  touch "$NAMES" 2>/dev/null
  NEW=$($AWK -F'|' -v m="$MAC" -v n="$NM" '
    { if($1==m) next; print }
    END{ if(n!="") printf "%s|%s\n", m, n }' "$NAMES" 2>/dev/null)
  printf '%s\n' "$NEW" > "$NAMES"
  echo "OK 已命名"
}

case "$1" in
  list)    cmd_list ;;
  set)     shift; cmd_set "$@" ;;
  all)     shift; cmd_all "$@" ;;
  clear)   shift; cmd_clear "$@" ;;
  forget)  shift; cmd_forget "$@" ;;
  name)    shift; cmd_name "$@" ;;
  migrate) migrate; echo "OK migrate" ;;
  *) echo "用法: dev.sh list|set <mac> <dl> <dlc> <ul> <ulc> <dly> <jit> <loss>|all <dl> <dlc> <ul> <ulc> <dly> <jit> <loss>|clear <mac>|name <mac> <名称>|migrate" ;;
esac
