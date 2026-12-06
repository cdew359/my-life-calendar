import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { randomBytes, randomUUID } from "node:crypto";
import { execFileSync, spawn } from "node:child_process";

const root = fileURLToPath(new URL("../../", import.meta.url));
const context =
  process.env.GROWTH_REDIS_DOCKER_CONTEXT ??
  (process.platform === "win32" ? "desktop-linux" : "default");
const executable = process.env.DOCKER_EXE ?? "docker";
const suite = process.env.GROWTH_REDIS_IT_SUITE ?? "achievement-refresh";
if (!["achievement-refresh", "coin-claim"].includes(suite)) throw new Error("未知 Redis 验收套件");
const runId = randomUUID();
const container = "miji-growth-redis-it-" + runId.slice(0, 8);
const password = "test-only-" + randomBytes(24).toString("hex");
const environment = {
  ...process.env,
  REDISCLI_AUTH: password,
  GROWTH_REDIS_TEST_PASSWORD: password,
  GROWTH_REDIS_IT: "1",
};
const image = "redis:7.4@sha256:6b645a37f49b0546582468706b32e71a8b7fbb5ba4583d0f9e27a8004716b738";

/** 直接调用本机 Docker，参数分开传递，不使用 shell 或打印测试密码。 */
function docker(args) {
  return execFileSync(executable, ["--context", context, ...args], {
    cwd: root,
    env: environment,
    encoding: "utf8",
    timeout: 20000,
    windowsHide: true,
    stdio: ["ignore", "pipe", "pipe"],
  }).trim();
}

/** 显式运行 Redis IT，普通 Maven verify 不需要本机 Docker。 */
async function maven() {
  const home = process.env.MAVEN_HOME ?? process.env.M2_HOME;
  const javaHome = process.env.JAVA_HOME;
  if (!home || !javaHome) throw new Error("请设置 JAVA_HOME 和 MAVEN_HOME");
  const jars = fs
    .readdirSync(path.join(home, "boot"))
    .filter((name) => /^plexus-classworlds-.*\.jar$/.test(name));
  if (jars.length !== 1) throw new Error("MAVEN_HOME 无效");
  const args = [
    "-Dmaven.multiModuleProjectDirectory=" + path.join(root, "cloud"),
    "-Dmaven.home=" + home,
    "-Dclassworlds.conf=" + path.join(home, "bin", "m2.conf"),
    "-classpath",
    path.join(home, "boot", jars[0]),
    "org.codehaus.plexus.classworlds.launcher.Launcher",
    "--batch-mode",
    "--no-transfer-progress",
    "-f",
    "cloud/pom.xml",
    "-pl",
    "growth-service",
    "-am",
    suite === "coin-claim" ? "-Dtest=CoinClaimRedisIT" : "-Dtest=AchievementRefreshRedisIT",
    "-Dsurefire.failIfNoSpecifiedTests=false",
    "test",
  ];
  if (process.env.GROWTH_REDIS_IT_OFFLINE === "1") args.push("-o");
  if (process.env.MAVEN_REPO_LOCAL) args.push("-Dmaven.repo.local=" + process.env.MAVEN_REPO_LOCAL);
  await new Promise((resolve, reject) => {
    const child = spawn(
      path.join(javaHome, "bin", process.platform === "win32" ? "java.exe" : "java"),
      args,
      { cwd: root, env: environment, stdio: "inherit", windowsHide: true },
    );
    child.once("error", reject);
    child.once("close", (code) =>
      code === 0 ? resolve() : reject(new Error("Redis 验收退出码：" + code)),
    );
  });
}

/** 创建仅绑定本机的隔离容器，完成并发验收后按所有权标签清理本次容器与卷。 */
async function run() {
  const endpoint = docker([
    "context",
    "inspect",
    context,
    "--format",
    "{{.Endpoints.docker.Host}}",
  ]);
  if (!/^(npipe|unix):\/\//.test(endpoint)) throw new Error("仅允许本机 Docker");
  let created = false;
  try {
    docker([
      "run",
      "--detach",
      "--name",
      container,
      "--label",
      "miji.growth-test=" + runId,
      "--memory",
      "96m",
      "--cpus",
      "1",
      "--pids-limit",
      "128",
      "--publish",
      "127.0.0.1::6379",
      image,
      "redis-server",
      "--save",
      "",
      "--appendonly",
      "no",
      "--requirepass",
      password,
    ]);
    created = true;
    let ready = false;
    for (let attempt = 0; attempt < 30; attempt++) {
      try {
        ready =
          docker(["exec", "--env", "REDISCLI_AUTH", container, "redis-cli", "PING"]) === "PONG";
        if (ready) break;
      } catch {
        // 不输出启动期间的连接诊断或凭据。
      }
      await new Promise((resolve) => setTimeout(resolve, 1000));
    }
    if (!ready) throw new Error("临时 Redis 未就绪");
    const version = docker([
      "exec",
      "--env",
      "REDISCLI_AUTH",
      container,
      "redis-cli",
      "INFO",
      "server",
    ]).match(/^redis_version:(7\.4\.[0-9]+)\r?$/m)?.[1];
    if (!version) throw new Error("需要 Redis 7.4");
    const port = /^127\.0\.0\.1:([0-9]+)$/.exec(docker(["port", container, "6379/tcp"]))?.[1];
    if (!port) throw new Error("Redis 必须只绑定本机随机端口");
    environment.GROWTH_REDIS_TEST_PORT = port;
    console.log("Redis " + version + " 已就绪，开始双客户端并发冷却验收。");
    await maven();
  } finally {
    if (created) {
      const owner = docker([
        "inspect",
        container,
        "--format",
        '{{index .Config.Labels "miji.growth-test"}}',
      ]);
      if (owner !== runId) throw new Error("所有权不符，拒绝清理");
      docker(["rm", "--force", "--volumes", container]);
      console.log("本次临时 Redis 容器与卷已清理。");
    }
  }
}

run().catch((failure) => {
  console.error(failure.message);
  process.exitCode = 1;
});
