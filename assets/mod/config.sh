# Eta 网络控制 配置（改完点 WebUI「保存并应用」立即生效）
# 单位：mbit / ms / %
ENABLED=1
# auto = 自动探测热点接口；也可写死 wlan1 / softap0 / ap0
IFACE=auto

# 总带宽上限（HTB 根类，防止类配额之和超过链路）
TOTAL_DL=200mbit
TOTAL_UL=200mbit

# 默认每个客户端的下载（手机 -> 客户端）
DEFAULT_DL=4mbit
DEFAULT_DL_CEIL=8mbit
# 默认每个客户端的上传（客户端 -> 手机）
DEFAULT_UL=2mbit
DEFAULT_UL_CEIL=4mbit

# 人为增加的延迟与抖动，0 = 不加（保持系统默认队列）
DELAY_MS=0
JITTER_MS=0
# 丢包百分比，0 = 不丢
LOSS_PCT=0

# 逐客户端覆盖，格式：IP 下载 下载上限 上传 上传上限 [延迟ms] [抖动ms]，用 ; 分隔
# 例：192.168.43.5 2mbit 4mbit 1mbit 2mbit 120 30;192.168.43.6 4mbit 8mbit 2mbit 4mbit
RULES=
# 逐设备限速（按 MAC，WebUI 设备页写入）：MAC|下载|下载峰值|上传|上传峰值|延迟|抖动|丢包;...
DEV_RULES=
# 拉黑名单（按 MAC，WebUI 设备长按页写入）：MAC;MAC
BLOCKED=
# 把本机 VPN 共享给热点客户端：1=开 0=关
VPNSHARE=0
# VPN 白名单：留空=所有连接设备走 VPN；填 MAC 则只有这些设备走（MAC;MAC）
# VPN_MODE：all=全部设备（按网段） / some=只走白名单（按设备）
VPN_DEVS=66:14:63:9e:a2:ef
VPN_MODE=some
# 开热点时提醒：off=不提醒 / notify=只发通知 / open=直接打开 KSU 本体
# 通知的点击跳转在本机做不了（android 16 拒绝 shell 域建 PendingIntent），详见 README 坑位记录
# 一键进入改用下拉栏磁贴（bin/tile.sh），所以默认不再抢前台
HOTOPEN=off
# 同一提醒的冷却时间（秒），0 = 不节流
HOTCOOLDOWN=600
APP_RULES=
NET_MODE=off
