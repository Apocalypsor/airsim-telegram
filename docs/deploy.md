# 部署

服务端是一个 Docker 镜像：`ghcr.io/apocalypsor/airsim-telegram`，支持 amd64 和 arm64。

## 准备

1. 在 [@BotFather](https://t.me/BotFather) 发 `/newbot` 建一个机器人，记下 token。
2. 给机器人发一条 `/start`。机器人不能主动找没说过话的人。
3. 查到自己的 Telegram 数字 ID，例如问 [@userinfobot](https://t.me/userinfobot)。
4. 准备一个域名，例如 `sim.example.com`。

## 启动

仓库是私有的，镜像也是。服务器第一次拉取前要登录，token 需要 `read:packages` 权限：

```sh
docker login ghcr.io -u <GitHub 用户名>
```

把 `compose.yaml` 和 `.env.example` 放到服务器的一个目录里：

```sh
cp .env.example .env
chmod 600 .env          # 填好三个变量
mkdir -p data && sudo chown 1000:1000 data
docker compose up -d
curl http://127.0.0.1:8787/healthz
```

数据都在 `data/`，包括短信正文和通话记录。

## 公网入口

服务端自己不提供 https，前面要有反向代理或 Cloudflare Tunnel，把整个域名转到 `8787` 端口。要求：

- 支持 WebSocket，并且占用整个域名，不能放在子路径下。
- 不能挡住 `/v1`、`/v2` 和 `/api`。不要给这个域名加 Cloudflare Access 之类的登录页，手机和 Telegram 都过不去；服务端自己会验证身份。
- WebSocket 空闲超时大于 60 秒。服务端每 30 秒内会发一次心跳。

`cloudflared` 的规则示例：

```yaml
ingress:
  - hostname: sim.example.com
    service: http://airsim-telegram:8787
```

用容器名访问时，要让 `cloudflared` 和这个容器在同一个 Docker 网络里，此时可以删掉 `compose.yaml` 里的 `ports`。

启动后机器人左下角会出现“电话短信”按钮。发 `/pair` 绑定手机，安卓端步骤见 [安卓说明](../android-standalone/README.md)。

## 环境变量

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `TELEGRAM_BOT_TOKEN` | 是 | 机器人 token |
| `TELEGRAM_OWNER_ID` | 是 | 唯一能使用的 Telegram 账号 |
| `PUBLIC_URL` | 是 | 公网地址，`https://` 开头，不带路径 |
| `TELEGRAM_API_URL` | 否 | 自建 Bot API 服务器时填写 |
| `PORT` | 否 | 默认 `8787` |
| `DATA_DIR` | 否 | 镜像内默认 `/data` |

## 更新、备份、回退

- 更新：`docker compose pull && docker compose up -d`。数据库会自动升级。正在通话时更新会断开声音，20 秒内没恢复就会挂断。
- 备份：停掉容器再复制 `data/`，或者用 `sqlite3 data/airsim-telegram.sqlite ".backup backup.sqlite"`。运行时直接复制文件可能得到不完整的数据库。
- 回退：把镜像标签换成旧的版本号，并恢复更新前的备份。

## 排查

| 现象 | 检查 |
| --- | --- |
| 容器反复重启 | `docker compose logs`，多半是 token 不对，或同一个 token 有另一个程序在用 |
| 手机提示连不上 | 手机浏览器打开 `https://域名/healthz`，应显示 `{"ok":true}` |
| 小程序提示登录失效 | `TELEGRAM_OWNER_ID` 不是当前账号，或页面开了超过 24 小时 |
| 能打通但没声音 | 见 [真机验收](device-checklist.md) 里的声音部分 |

日志不包含号码、正文和密钥，可以直接发出来排查。
