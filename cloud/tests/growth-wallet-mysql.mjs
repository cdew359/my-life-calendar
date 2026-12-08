import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { randomBytes, randomUUID } from "node:crypto";
import { execFileSync, spawn } from "node:child_process";

const root = fileURLToPath(new URL("../../", import.meta.url));
const context =
  process.env.GROWTH_MYSQL_DOCKER_CONTEXT ??
  (process.platform === "win32" ? "desktop-linux" : "default");
const dockerExe = process.env.DOCKER_EXE ?? "docker";
const suite = process.env.GROWTH_MYSQL_IT_SUITE ?? "wallet";
if (!["wallet", "coin-pool", "coin-claim", "badge-shop", "badge-purchase"].includes(suite))
  throw new Error("未知 MySQL 验收套件");
const image = "mysql:8.4@sha256:dda33f32f0a2dce4cdbf3ffc3ea4db2a99d8f3fa4f22ad41986995f5b9fa46e5";
const runId = randomUUID();
const container = "miji-growth-mysql-it-" + runId.slice(0, 8);
const password = "test-only-" + randomBytes(24).toString("hex");
const environment = {
  ...process.env,
  MYSQL_ROOT_PASSWORD: "test-only-" + randomBytes(24).toString("hex"),
  MYSQL_DATABASE: "growth_wallet_it",
  MYSQL_USER: "growth_it",
  MYSQL_PASSWORD: password,
  MYSQL_PWD: password,
  GROWTH_MYSQL_TEST_USER: "growth_it",
  GROWTH_MYSQL_TEST_PASSWORD: password,
};

/** 仅调用已选择的本机 Docker，上下文、参数和环境分开传递，不拼接 shell 命令。 */
function docker(args) {
  return execFileSync(dockerExe, ["--context", context, ...args], {
    cwd: root,
    env: environment,
    encoding: "utf8",
    timeout: 20000,
    windowsHide: true,
    stdio: ["ignore", "pipe", "pipe"],
  }).trim();
}

/** 直接启动 Maven 的 Java 入口，兼容 Windows 且避免通过 shell 传递参数或凭据。 */
async function maven() {
  const home = process.env.MAVEN_HOME ?? process.env.M2_HOME;
  const javaHome = process.env.JAVA_HOME;
  if (!home || !javaHome) throw new Error("请设置 JAVA_HOME 和 MAVEN_HOME 后运行隔离验收");
  const boot = path.join(home, "boot");
  const jars = fs.readdirSync(boot).filter((name) => /^plexus-classworlds-.*\.jar$/.test(name));
  if (jars.length !== 1) throw new Error("MAVEN_HOME 未指向可用 Maven 安装目录");
  const args = [
    "-Dmaven.multiModuleProjectDirectory=" + path.join(root, "cloud"),
    "-Dmaven.home=" + home,
    "-Dclassworlds.conf=" + path.join(home, "bin", "m2.conf"),
    "-classpath",
    path.join(boot, jars[0]),
    "org.codehaus.plexus.classworlds.launcher.Launcher",
    "--batch-mode",
    "--no-transfer-progress",
    "-f",
    "cloud/pom.xml",
    "-pl",
    "growth-service",
    "-am",
    suite === "badge-purchase"
      ? "-Dtest=BadgePurchaseMySqlIT"
      : suite === "badge-shop"
        ? "-Dtest=BadgeShopMySqlIT"
        : suite === "coin-claim"
          ? "-Dtest=CoinClaimMySqlIT"
          : suite === "coin-pool"
            ? "-Dtest=CoinPoolMySqlIT"
            : "-Dtest=WalletMySqlIT",
    "-Dsurefire.failIfNoSpecifiedTests=false",
    "test",
  ];
  if (process.env.GROWTH_MYSQL_IT_OFFLINE === "1") args.push("-o");
  if (process.env.MAVEN_REPO_LOCAL) args.push("-Dmaven.repo.local=" + process.env.MAVEN_REPO_LOCAL);
  await new Promise((resolve, reject) => {
    const child = spawn(
      path.join(javaHome, "bin", process.platform === "win32" ? "java.exe" : "java"),
      args,
      { cwd: root, env: environment, stdio: "inherit", windowsHide: true },
    );
    child.once("error", reject);
    child.once("close", (code) =>
      code === 0 ? resolve() : reject(new Error("MySQL 验收退出码：" + code)),
    );
  });
}

/** 只启动独立容器并绑定本机随机端口，随机密码只存在于进程环境中。 */
async function run() {
  const endpoint = docker([
    "context",
    "inspect",
    context,
    "--format",
    "{{.Endpoints.docker.Host}}",
  ]);
  if (!/^(npipe|unix):\/\//.test(endpoint)) throw new Error("验收只允许本机 Docker 上下文");
  let created = false;
  try {
    docker([
      "run",
      "--detach",
      "--rm",
      "--name",
      container,
      "--label",
      "miji.growth-test=" + runId,
      "--memory",
      "512m",
      "--cpus",
      "1",
      "--pids-limit",
      "256",
      "--publish",
      "127.0.0.1::3306",
      "--env",
      "MYSQL_ROOT_PASSWORD",
      "--env",
      "MYSQL_DATABASE",
      "--env",
      "MYSQL_USER",
      "--env",
      "MYSQL_PASSWORD",
      image,
      "--innodb-buffer-pool-size=64M",
      "--max-connections=20",
      "--performance-schema=OFF",
    ]);
    created = true;
    console.log("临时 MySQL 容器已启动，等待初始化；不访问现有 MySQL 或服务器。");
    const deadline = Date.now() + 120000;
    let version;
    while (Date.now() < deadline) {
      try {
        version = docker([
          "exec",
          "--env",
          "MYSQL_PWD",
          container,
          "mysql",
          "--protocol=TCP",
          "--host=127.0.0.1",
          "--user=growth_it",
          "--database=growth_wallet_it",
          "--batch",
          "--skip-column-names",
          "--execute",
          "SELECT VERSION()",
        ]);
        if (version.startsWith("8.4.")) break;
      } catch {
        // 初始化阶段拒绝连接是预期状态，不输出连接诊断或环境变量。
      }
      await new Promise((resolve) => setTimeout(resolve, 2000));
    }
    if (!version?.startsWith("8.4.")) throw new Error("临时 MySQL 未在限定时间内就绪");
    const binding = docker(["port", container, "3306/tcp"]);
    const port = /^127\.0\.0\.1:([0-9]+)$/.exec(binding)?.[1];
    if (!port) throw new Error("MySQL 必须只绑定本机随机端口");
    environment.GROWTH_MYSQL_TEST_URL =
      "jdbc:mysql://127.0.0.1:" +
      port +
      "/growth_wallet_it?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=15000";
    console.log("MySQL " + version + " 已就绪，开始两应用上下文并发与事务验收。");
    await maven();
  } finally {
    if (created) {
      let owner;
      try {
        owner = docker([
          "inspect",
          container,
          "--format",
          '{{index .Config.Labels "miji.growth-test"}}',
        ]);
      } catch {
        throw new Error("无法确认临时容器是否仍存在；未执行未验证的清理，请核对本次测试资源。");
      }
      if (owner === runId) {
        docker(["rm", "--force", "--volumes", container]);
        console.log("本次临时 MySQL 容器与匿名数据卷已清理。");
      } else if (owner) {
        throw new Error("容器所有者标签不匹配，拒绝清理");
      }
    }
  }
}

run().catch((failure) => {
  console.error(failure.message);
  process.exitCode = 1;
});
