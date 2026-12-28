#!/system/bin/sh
# 应用热点 QoS：AP 出向(dl) + ingress->ifb0(ul)，HTB 限速 + netem 延迟/丢包
# 两类规则：
#   RULES      旧的按 IP 规则（IP 下载 下载峰值 上传 上传峰值 [延迟] [抖动] [丢包]）
#   DEV_RULES  按设备 MAC 规则（MAC|下载|下载峰值|上传|上传峰值|延迟|抖动|丢包;...）
MODDIR=${MODDIR:-/data/adb/modules/eta_hotspot_qos}
. "$MODDIR/bin/lib.sh"

IF="$1"
[ -z "$IF" ] && IF=$(hotspot_iface)
[ -z "$IF" ] && { echo "[apply] 未发现热点接口，跳过"; exit 0; }

TDL=$(cfg_get TOTAL_DL 200mbit);  TUL=$(cfg_get TOTAL_UL 200mbit)
DL=$(cfg_get DEFAULT_DL 10mbit);  DLC=$(cfg_get DEFAULT_DL_CEIL 20mbit)
UL=$(cfg_get DEFAULT_UL 5mbit);   ULC=$(cfg_get DEFAULT_UL_CEIL 10mbit)
DELAY=$(cfg_get DELAY_MS 0);      JIT=$(cfg_get JITTER_MS 0)
LOSS=$(cfg_get LOSS_PCT 0);       RULES=$(cfg_get RULES "")
DEVR=$(cfg_get DEV_RULES "")
DMAP=$STATEDIR/devmap.txt

echo "[apply] iface=$IF dl=$DL/$DLC ul=$UL/$ULC delay=${DELAY}ms jitter=${JIT}ms loss=${LOSS}% dev=$(printf '%s' "$DEVR" | $AWK -F';' '{n=0; for(i=1;i<=NF;i++) if($i!="") n++; print n+0}')"

# 幂等清理：只清本模块会建的 qdisc
$TC qdisc del dev "$IF" root 2>/dev/null
$TC qdisc del dev "$IF" ingress 2>/dev/null
$TC qdisc del dev ifb0 root 2>/dev/null
$IP link set ifb0 up 2>/dev/null

add_netem() { # dev parent handle
  d=$1; p=$2; h=$3
  if [ "$DELAY" -gt 0 ] 2>/dev/null; then
    if [ "$LOSS" -gt 0 ] 2>/dev/null; then
      $TC qdisc add dev "$d" parent "$p" handle "$h" netem delay "${DELAY}ms" "${JIT}ms" loss "${LOSS}%" limit 2000
    else
      $TC qdisc add dev "$d" parent "$p" handle "$h" netem delay "${DELAY}ms" "${JIT}ms" limit 2000
    fi
  elif [ "$LOSS" -gt 0 ] 2>/dev/null; then
    $TC qdisc add dev "$d" parent "$p" handle "$h" netem loss "${LOSS}%" limit 2000
  fi
}

# 类号分配：从 11 起，跳过 30（默认类），不设上限
# 注意：必须写全局变量，不能 echo 到 $( )，命令替换是子 shell，计数器会丢
CIDSEQ=10
next_cid() {
  CIDSEQ=$((CIDSEQ+1))
  [ "$CIDSEQ" -eq 30 ] && CIDSEQ=31
  CID=$CIDSEQ
}

# ---------- 下载方向：手机 -> 客户端（AP 出向） ----------
$TC qdisc add dev "$IF" root handle 1: htb default 30 || { echo "[apply] root htb 失败"; exit 1; }
$TC class add dev "$IF" parent 1: classid 1:1 htb rate "$TDL" || exit 1
$TC class add dev "$IF" parent 1:1 classid 1:30 htb rate "$DL" ceil "$DLC"
add_netem "$IF" 1:30 30:

# ---------- 上传方向：客户端 -> 手机（ingress/clsact 重定向到 ifb0） ----------
# 系统可能已在 AP 接口上建了 clsact（tethering BPF offload），不能再加 ingress qdisc
Q=$($TC qdisc show dev "$IF" 2>/dev/null)
case "$Q" in
  *clsact*)
    INGP="ffff:fff2"
    $TC filter del dev "$IF" parent ffff:fff2 2>/dev/null
    ;;
  *"qdisc ingress"*)
    INGP="ffff:"
    $TC filter del dev "$IF" parent ffff: 2>/dev/null
    ;;
  *)
    $TC qdisc add dev "$IF" handle ffff: ingress 2>/dev/null
    INGP="ffff:"
    ;;
esac
$TC filter add dev "$IF" parent "$INGP" protocol ip prio 1 u32 match u32 0 0 action mirred egress redirect dev ifb0 \
  || echo "[apply] ingress 重定向挂载失败 (parent=$INGP)"
$TC qdisc add dev ifb0 root handle 2: htb default 30 || { echo "[apply] ifb0 htb 失败"; exit 1; }
$TC class add dev ifb0 parent 2: classid 2:1 htb rate "$TUL" || exit 1
$TC class add dev ifb0 parent 2:1 classid 2:30 htb rate "$UL" ceil "$ULC"
add_netem ifb0 2:30 30:

# 逐设备 netem：参数全部显式传，不依赖命令替换（循环里 IFS 是 ';'，
# 命令替换的分词会被 IFS 吃掉，导致 "loss 5%" 被当成一个参数）
add_dev_netem() { # dev parent handle delay jitter loss
  d=$1; p=$2; h=$3; dy=$4; jt=$5; ls=$6
  [ -z "$dy" ] && return 0
  [ "$dy" -gt 0 ] 2>/dev/null || return 0
  if [ "$ls" -gt 0 ] 2>/dev/null; then
    $TC qdisc add dev "$d" parent "$p" handle "$h" netem delay "${dy}ms" "${jt:-0}ms" loss "${ls}%" limit 2000
  else
    $TC qdisc add dev "$d" parent "$p" handle "$h" netem delay "${dy}ms" "${jt:-0}ms" limit 2000
  fi
}

# ---------- 逐设备（MAC）规则 ----------
: > "$DMAP"
ND=0
if [ -n "$DEVR" ]; then
  OLDIFS=$IFS
  IFS=';'
  for d in $DEVR; do
    IFS='|'
    set -- $d
    IFS=';'
    dmac=$(printf '%s' "$1" | tr 'A-F' 'a-f')
    ddl=$2; ddlc=$3; dul=$4; dulc=$5; ddly=$6; djit=$7; dloss=$8
    [ -z "$dmac" ] && continue
    [ -z "$ddl" ] && [ -z "$dul" ] && continue
    dip=$(ip_for_mac "$dmac" "$IF")
    [ -z "$dip" ] && continue
    next_cid
    okd=0
    if [ -n "$ddl" ]; then
      $TC class add dev "$IF" parent 1:1 classid 1:$CID htb rate "$ddl" ceil "${ddlc:-$ddl}" || continue
      $TC filter add dev "$IF" parent 1: protocol ip prio 1 u32 match ip dst "$dip/32" flowid 1:$CID || true
      add_dev_netem "$IF" 1:$CID $((CID+100)): "$ddly" "${djit:-0}" "${dloss:-0}"
      okd=1
    fi
    if [ -n "$dul" ]; then
      $TC class add dev ifb0 parent 2:1 classid 2:$CID htb rate "$dul" ceil "${dulc:-$dul}" || true
      $TC filter add dev ifb0 parent 2: protocol ip prio 1 u32 match ip src "$dip/32" flowid 2:$CID || true
      add_dev_netem ifb0 2:$CID $((CID+100)): "$ddly" "${djit:-0}" "${dloss:-0}"
      okd=1
    fi
    if [ "$okd" = "1" ]; then
      echo "$dmac $dip $CID" >> "$DMAP"
      ND=$((ND+1))
      echo "[apply] dev $dmac ip=$dip class=1:$CID dl=${ddl:-0} ul=${dul:-0} dly=${ddly:-0}"
    fi
  done
  IFS=$OLDIFS
fi

# ---------- 旧的按 IP 规则 ----------
N=0
if [ -n "$RULES" ]; then
  OLDIFS=$IFS
  IFS=';'
  for r in $RULES; do
    IFS=' '
    set -- $r
    IFS=';'
    rip=$1; rdl=$2; rdlc=$3; rul=$4; rulc=$5; rdly=$6; rjit=$7; rloss=$8
    [ -z "$rip" ] && continue
    N=$((N+1))
    next_cid
    if [ -n "$rdl" ] && [ -n "$rdlc" ]; then
      $TC class add dev "$IF" parent 1:1 classid 1:$CID htb rate "$rdl" ceil "$rdlc"
      $TC filter add dev "$IF" parent 1: protocol ip prio 1 u32 match ip dst "$rip/32" flowid 1:$CID
      if [ -n "$rdly" ] && [ "$rdly" -gt 0 ] 2>/dev/null; then
        $TC qdisc add dev "$IF" parent 1:$CID handle $((CID+100)): netem delay "${rdly}ms" "${rjit:-0}ms" limit 2000
      fi
    fi
    if [ -n "$rul" ] && [ -n "$rulc" ]; then
      $TC class add dev ifb0 parent 2:1 classid 2:$CID htb rate "$rul" ceil "$rulc"
      $TC filter add dev ifb0 parent 2: protocol ip prio 1 u32 match ip src "$rip/32" flowid 2:$CID
      if [ -n "$rdly" ] && [ "$rdly" -gt 0 ] 2>/dev/null; then
        $TC qdisc add dev ifb0 parent 2:$CID handle $((CID+100)): netem delay "${rdly}ms" "${rjit:-0}ms" limit 2000
      fi
    fi
  done
  IFS=$OLDIFS
fi

echo "$IF" > "$STATEDIR/applied"
echo "[apply] ok dev=$ND legacy=$N"
# 拉黑规则跟着重建（qdisc 重建不影响 iptables，但热点口可能变了）
/system/bin/sh "$MODDIR/bin/block.sh" apply "$IF" >/dev/null 2>&1
# VPN 共享跟着重建（VPN 接口可能换了，网段也可能变了）
/system/bin/sh "$MODDIR/bin/vpn_share.sh" apply >/dev/null 2>&1
$TC qdisc show dev "$IF"
$TC qdisc show dev ifb0
