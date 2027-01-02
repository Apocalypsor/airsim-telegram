# 部署

服务端是一个公开的 Docker 镜像：`ghcr.io/apocalypsor/telesim`，支持 amd64 和 arm64，不用登录就能拉取。

## 准备

1. 在 [@BotFather](https://t.me/BotFather) 发 `/newbot` 建一个机器人，记下 token。
2. 给机器人发一条 `/start`。机器人不能主动找没说过话的人。
3. 查到自己的 Telegram 数字 ID，例如问 [@userinfobot](https://t.me/userinfobot)。
4. 准备一个域名，例如 `sim.example.com`。

## 启动

把 [`deploy`](../deploy) 里的 `compose.yaml` 和 `.env.example` 放到服务器的一个目录里：

```sh
cp .env.example .env
chmod 600 .env          # 填好前三个变量
mkdir -p data && sudo chown 1000:1000 data
docker compose up -d
curl http://127.0.0.1:8787/healthz
```

数据都在 `data/`，包括短信正文和通话记录。

## https 入口

服务端不需要暴露在公网：它主动去连 Telegram，只有安卓手机和打开小程序的设备要能访问它。但地址必须是证书有效的 https。

服务端自己不提供 https，前面要有 Tailscale、反向代理或 Cloudflare Tunnel，把整个域名转到 `8787` 端口。要求：

- 支持 WebSocket，并且占用整个域名，不能放在子路径下。
- 不能挡住 `/v1`、`/v2` 和 `/api`。不要给这个域名加 Cloudflare Access 之类的登录页，手机和 Telegram 都过不去；服务端自己会验证身份。
- WebSocket 空闲超时大于 30 秒。服务端每 10 秒发一次心跳。

### 只在内网：Tailscale

用 Tailscale Service，它有自己的名字和 IP。按这个顺序做，先登记后定义的话，后台收不到申请：

1. 在 [后台的 Services 页](https://login.tailscale.com/admin/services) 定义一个服务，例如 `telesim`，端口 `tcp:443`。
2. 在运行服务端的主机上登记，这台主机要有标签（tag）：

   ```sh
   tailscale serve --service=svc:telesim --https=443 http://127.0.0.1:8787
   ```

3. 没有设置自动批准的话，在后台批准这台主机。
4. `PUBLIC_URL` 填 `https://telesim.<tailnet 名>.ts.net`。第一次访问要等十几秒签发证书。

打开小程序的设备要连着 Tailscale，接电话时也一样。这台主机如果就是家里的路由器，局域网里的安卓手机不装 Tailscale 也能连上。不要用 `tailscale serve --https=…` 直接挂在主机自己的名字上，那样局域网设备连不上。

### 公网：Cloudflare Tunnel

`cloudflared` 的规则示例：

```yaml
ingress:
  - hostname: sim.example.com
    service: http://telesim:8787
```

用容器名访问时，要让 `cloudflared` 和这个容器在同一个 Docker 网络里，此时可以删掉 `compose.yaml` 里的 `ports`。

启动后机器人左下角会出现“面板”按钮。发 `/pair` 绑定手机，安卓端步骤见 [安卓说明](../apps/android/README.md)。

## 锁屏来电（可选）

机器人不能打电话，要再用一个 Telegram 账号（小号）呼叫你。有电话打进来时，iPhone 会弹出系统来电界面，锁屏也能接。

小号可能被 Telegram 限制或封号，新注册的号风险更高。不要用主号，也不要用丢不起的号。

1. 用小号登录 [my.telegram.org](https://my.telegram.org)，在 “API development tools” 里申请，把 `TELEGRAM_API_ID` 和 `TELEGRAM_API_HASH` 填进 `.env`，再运行 `docker compose up -d`。
2. 登录小号，按提示输入手机号和验证码，再用主号给它发一条消息：

   ```sh
   docker exec -it telesim bun apps/server/src/caller/login.ts
   docker restart telesim
   ```

3. 在 iPhone 上用主号打开“隐私与安全 → 通话”，把小号加到“始终允许”，并打开“iOS 通话集成”。
4. 不要把小号存进通讯录，否则来电界面只显示你存的名字，看不出是谁打的。

小号响铃时会临时改名为来电人，通话结束后改回来。登录状态在 `data/caller.session`，拿到它就等于登录了小号，备份时也要当密码保管。不想用了，在小号的“设备”里注销这次登录，再清空那两个变量。

## 按联系人分话题（可选）

默认所有短信和来电都在机器人的私聊里。也可以放进一个群，每个联系人一个话题：短信、来电和通话记录都在一起，在话题里直接写字就是给对方发短信。

1. 在 @BotFather 里给机器人启用 Main Mini App，地址填 `PUBLIC_URL`。群里的按钮要靠它打开小程序。
2. 建一个只有你自己的群，在群的编辑页里打开“话题”。
3. 给机器人发 `/topics`，点“把我加进群”，保留“管理话题”权限。机器人会回复能不能用，缺什么也会说明；改好后再发一次 `/topics`。

话题标题是 `[SIM 卡名称] 发件人`。名称是你在安卓 App 里给卡起的，没起就用这张卡的号码；改名后标题会自动跟着变。同一个人先后发到一台手机的两张卡，仍在同一个话题里，标题显示最近用的那张，在话题里写字也从那张卡发出。

在 General 里发 `/start`，会得到和私聊里一样的“打开”按钮。

群里只能有你和机器人。有别人进来，或者你自己退了群，短信和来电会自动改发私聊。绑定手机、掉线提醒这些和联系人无关的消息一直在私聊里。

小号的来电照旧弹出系统来电界面，话题里只有通话记录，因为 Telegram 的通话不能属于某个话题。

不想用了，把机器人移出群就行。

## 环境变量

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `TELEGRAM_BOT_TOKEN` | 是 | 机器人 token |
| `TELEGRAM_OWNER_ID` | 是 | 唯一能使用的 Telegram 账号 |
| `PUBLIC_URL` | 是 | 手机和小程序访问的地址，`https://` 开头，不带路径 |
| `TELEGRAM_API_ID`、`TELEGRAM_API_HASH` | 否 | 小号的密钥，见[锁屏来电](#锁屏来电可选)。要么都填，要么都不填 |
| `TELEGRAM_API_URL` | 否 | 自建 Bot API 服务器时填写 |
| `PORT` | 否 | 默认 `8787` |
| `DATA_DIR` | 否 | 镜像内默认 `/data` |

## 更新、备份、回退

- 更新：`docker compose pull && docker compose up -d`。数据库会自动升级。正在通话时更新会断开声音，20 秒内没恢复就会挂断。
- 备份：停掉容器再复制 `data/`，或者用 `sqlite3 data/telesim.sqlite ".backup backup.sqlite"`。运行时直接复制文件可能得到不完整的数据库。
- 回退：把镜像标签换成旧的版本号，并恢复更新前的备份。

## 排查

| 现象 | 检查 |
| --- | --- |
| 容器反复重启 | `docker compose logs`，多半是 token 不对，或同一个 token 有另一个程序在用 |
| 手机提示连不上 | 手机浏览器打开 `https://域名/healthz`，应显示 `{"ok":true}` |
| 小程序提示登录失效 | `TELEGRAM_OWNER_ID` 不是当前账号，或页面开了超过 24 小时 |
| 来电只有消息，iPhone 不响 | 机器人会说明原因；也可以在日志里找 `caller_trouble` 和 `caller_refused` |
| 短信没进话题，发到了私聊 | 给机器人发 `/topics`，它会说明原因；也可以在日志里找 `topics_group` 和 `telegram_failed` |
| 能打通但没声音 | 见 [真机验收](device-checklist.md) 里的声音部分 |

日志不包含号码、正文和密钥，可以直接发出来排查。
