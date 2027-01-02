import { findOwner, openAccount } from "@server/caller/account";

const POLL_MS = 3_000;

/** Run once by hand: logs the second account in and introduces the owner. */
const login = async () => {
  const { telegram, ownerId } = openAccount(process.env);
  const self = await telegram.start({
    phone: () => telegram.input("小号的手机号（带国家代码，如 +1…）："),
    code: () => telegram.input("小号在 Telegram 里收到的验证码："),
    password: () => telegram.input("小号的两步验证密码（会显示出来）："),
  });

  if (self.id === ownerId) {
    await telegram.logOut();
    throw new Error("这是主号，已经退出。请用小号登录");
  }
  console.log(`已登录小号：${self.displayName}`);

  if (!(await findOwner(telegram, ownerId))) {
    const link = self.username ? `https://t.me/${self.username}` : "小号";
    console.log(`请用主号给 ${link} 发一条消息，随便写什么……`);
    while (!(await findOwner(telegram, ownerId))) await Bun.sleep(POLL_MS);
  }

  console.log("已找到主号。服务端几分钟内会自动用上，想马上用就重启它。");
  await telegram.destroy();
};

login().then(
  () => process.exit(0),
  (error) => {
    console.error(error instanceof Error ? error.message : "登录失败");
    process.exit(1);
  },
);
