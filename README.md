# Eta 应用限速

Android 上的按应用限速 + 热点网络控制工具。

用本地 `VpnService` 接管指定应用的流量，在用户态按 uid 限速、加延迟、丢包；
同时把 KernelSU 模块那套热点限速、拉黑、VPN 共享、WiFi 计费搬进了同一个 App。

不需要 Xposed，不需要改系统文件。

---

## 三个功能

### 应用限速（不需要 root）

- 只接管你选中的应用，其他应用完全不受影响
- 下载 / 上传速率、延迟、抖动、丢包，五项独立
- 五套预设：轻度 / 游戏 / 弱网 / 极限 / 高延迟
- 支持 IPv4 和 IPv6
- 限速开着时改数值会立刻生效，不用重连 VPN
- 三态标识：`待生效`（配好了但没开）/ `限速中`（正在接管）

### 热点网络（需要 root）

- 开 / 关热点，SSID 和密码沿用系统里已保存的那套
- 逐设备限速（按 MAC 记，换 IP 不影响）
- 备注名、拉黑、踢下线、删除设备
- 共享本机 VPN：全部设备 / 仅选中设备两种模式

### WiFi 计费（需要 root）

- 把某个 WiFi 标成「按流量计费」，App 会以为在用移动数据：
  后台同步受限、自动更新关闭、视频码率下降
- 不改真实带宽，不产生任何费用
- 列出所有已保存的网络，不在信号范围的折叠显示

---

## 系统要求

| 项 | 要求 |
|---|---|
| Android | 7.0 及以上（minSdk 24），targetSdk 35 |
| 架构 | 通用（纯 Java，无 native 库） |
| Root | 应用限速不需要；热点和 WiFi 计费需要 KernelSU / Magisk / APatch |
| 权限 | VPN 授权（系统弹窗，只需一次）；热点部分需要 root |

---

## 为什么不用 iptables

这个 App 最早是 KernelSU 模块 `eta_hotspot_qos` 的一部分，用
`iptables -m owner --uid-owner` 打 mark 再交给 tc 限速。在 Android 16 上实测两处硬伤：

**1. `-m owner` 只对连接握手包生效**

上传 5 MB，规则只命中 5 个包。后续数据包匹配不上，uid 拿不到。

**2. mark 撞 netd 的 fwmark 网络号段**

`0x1E1` 落在 `skb->mark` 低 16 位。而 `ip rule` 里：

```
31000: from all fwmark 0/0xffff iif lo lookup <当前网络表>
32000: from all lookup unspec unreachable
```

31000 是「未打标走当前网络」的兜底，条件是 `mark & 0xffff == 0`。
打上 0x1E1 后兜底失效，包一路落到 `32000 unreachable`，内核直接丢。

握手包被丢 → 连接根本建不起来 → 表现为「一点限速就断网」。

改走 `VpnService` 后，包进用户态，uid 用 `ConnectivityManager.getConnectionOwnerUid()`
反查，全程不碰 `skb->mark`、不碰 tc、不碰 iptables。

试过但走不通的还有：cgroup 匹配（内核没编 `xt_cgroup`）、
INPUT 链按 uid（内核只允许 OUTPUT/POSTROUTING）、
`tc action connmark`（没编）、`CLASSIFY` 分流（class 收 0 包）。

---

## 编译

全离线，不需要 Gradle。

```sh
cd limiter_src
cp ../tile_src/eta.jks .    # 首次需要，或者换成你自己的签名
sh build.sh                 # 版本读 VERSION
sh build.sh 1.2.3 57        # 也可以直接指定 versionName / versionCode
```

依赖：

- `/opt/android-sdk/build-tools/35.0.0`（aapt2 / d8 / zipalign / apksigner）
- `/opt/android-sdk/platforms/android-35/android.jar`
- `javac`

`build.sh` 的关键点：`aapt2 link` 必须带 `-A assets`，否则 `assets/mod/` 里的
shell 脚本不会被打进 APK。

---

## 代码结构

```
src/com/eta/limiter/
  MainActivity.java       三个页签的容器 + 应用限速页
  HotspotPage.java        热点页：设备列表、限速、拉黑、VPN 共享
  WifiPage.java           WiFi 计费页
  LimiterVpnService.java  VpnService 主体：tun 读写、前台服务、桶管理
  Packet.java             IPv4/IPv6 + TCP/UDP 解析与构造，含校验和
  TcpForwarder.java       TCP 透明中继（序列号翻译）
  UdpForwarder.java       UDP 中继
  TokenBucket.java        按 uid 的令牌桶
  UidResolver.java        getConnectionOwnerUid 反查 uid
  Shell.java              assets 解压 + su 执行 + 批量执行
  Theme.java              深浅两套颜色
assets/mod/
  bin/*.sh                热点相关脚本（见下）
  config.sh               配置
```

热点部分用的是 shell 脚本，不是 Java 重写 —— 里面那些 tc 参数是反复调出来的
（类号跳过 30、netem limit、ifb0 上行、拉黑规则顺序），原样保留。

---

## 踩过的坑

- `VpnService.protect(Socket)` 对未连接的 Socket 返回 `false`。
  Java 的 Socket 在 `connect()` 前没有底层 fd。必须先 `bind(new InetSocketAddress(0))`
  再 protect。`DatagramSocket` 一创建就 bind，所以 UDP 没这个问题。
- `skb->mark` 低 16 位是 netd 的地盘，碰了就断网。
- `Runtime.exec(["su", ...])` 依赖 PATH，要按绝对路径逐个试。
- KSU 授权按包名，模块卸载会连带清掉。
- 白底按钮放在白色卡片上等于没画，次级按钮必须有底色和边框。

---

## 已知限制

- 应用限速占用系统唯一的 VPN，与其他 VPN 软件互斥
- 开应用限速时，热点「共享本机 VPN」对客户端无效
- 热点白名单按 MAC 存，但铺规则要按当时解析到的 IP，离线设备要连回来才生效
- 延迟是逐包排队，延迟值很大时包会在内存堆积，只适合短时模拟
- IPv6 已接管，但测试用的应用只走 IPv4，v6 转发路径未被真实触发验证

---

## 致谢

- 参考了 [FlowCap](https://github.com/ali-ahmed-14/FlowCap)（MIT）的架构思路：
  `VpnService` + NIO + 令牌桶 + `getConnectionOwnerUid`
- [app-throttler](https://github.com/RAN-GAN/app-throttler) 的功能设计
- [NetGuard](https://github.com/M66B/NetGuard)、[PCAPdroid](https://github.com/emanuele-f/PCAPdroid)
  的 uid 归属判定方式

---

## License

MIT
