# TokenPulse

**TokenPulse** 是一款面向 macOS 的**纯本地** LLM Token 用量与成本监控仪表盘。它以只读方式增量采集本机 AI 编程与对话客户端的日志，通过内置 DuckDB 提供毫秒级多维分析、实时日志流、下钻到原始日志行以及 6 条可解释统计异常检测，所有内容与统计绝不离开本机。

## 核心特性

- **多数据源只读采集**
  - `claude-code`：`~/.claude/projects/**/*.jsonl`（macOS FSEvents 监听 + 去重 + 5m/1h 缓存写区分 + 子代理识别）
  - `codex`：`~/.codex/sessions/**/*.jsonl` 与 `~/.codex/archived_sessions/**/*.jsonl.zst`（流式解压）
  - `antigravity`：`~/.gemini/antigravity/brain/**/transcript.jsonl`（跳过 `transcript_full.jsonl`）
  - `claude-desktop`（可选，默认关闭）：只读查询 `~/.cc-switch/cc-switch.db` 的 `proxy_request_logs` 表，不触碰任何配置/密钥表
- **本地单文件交付**：Spring Boot 3 + 内嵌 DuckDB + Vue 3 / ECharts 前端静态资源打成单一可执行 `tokenpulse.jar`。
- **多维交互与多主题**：支持白色（默认）/ 暖白 / 深色三套主题；所有筛选状态与 URL 查询参数双向同步；固定北京时间（`Asia/Shanghai`）。
- **下钻与实时**：任意趋势柱、7×24 热力格、模型/模块/项目条均可下钻至请求详情、会话时间线与原始日志行；SSE `/api/v1/stream` 2 秒内推送新事件；支持 `⌘K` 全局命令与检索面板。
- **6 条统计异常检测**：小时突增（72h 冷启动）、周同比（8d 冷启动）、单请求 30 天 p99×3 离群、缓存命中率骤降、解析错误率/不可读目录、新的未定价模型；支持一键下钻排查与幂等忽略。
- **本地隐私与安全**
  - 严格监听 `127.0.0.1`（禁止非本机地址），`LocalOnlyFilter` 拦截非本机 `Host`、跨站 `Origin` 与缺失 `X-TokenPulse` 头的写请求，不开启 CORS。
  - DuckDB 仅存计数与文件偏移，不存对话正文；原始行查看默认打码敏感字段（`<已隐藏 N 字符>`），仅点击“显示原文”时按偏移临时从磁盘读取。
  - 数据目录 `~/.tokenpulse/` 权限 `700`，数据库与配置文件权限 `600`。

## 环境要求

- macOS（Apple Silicon / Intel）
- Java 17+（内置 `./mvnw` Wrapper 与 Maven 自动管理的 Node.js，无需手动全局安装 Maven 或 Node）

## 构建与运行

```bash
# 一键全量构建（前端 Vite 构建 + 后端测试 + 打成可执行 jar）
./mvnw package

# 启动（监听 http://127.0.0.1:7788，自动打开默认浏览器）
java -Xmx512m -jar target/tokenpulse.jar
```

常用启动参数：

```bash
# 启动但不自动打开浏览器
java -Xmx512m -jar target/tokenpulse.jar --tokenpulse.open-browser=false

# 启用 claude-desktop (cc-switch 代理日志)
java -Xmx512m -jar target/tokenpulse.jar --sources.claude-desktop.enabled=true
```

### 低内存启动参数

常驻使用时推荐用下面这组参数，后端常驻内存约 175–195 MB（默认 G1 加 `-Xmx512m` 约 230–275 MB；数据来自 90 天、259 MB 合成日志的实测）：

```bash
java -XX:+UseSerialGC -Xms16m -Xmx128m -Xss512k \
     -XX:MaxMetaspaceSize=96m -XX:ReservedCodeCacheSize=48m \
     -XX:CICompilerCount=2 -XX:TieredStopAtLevel=1 \
     -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 \
     -jar target/tokenpulse.jar
```

日志目录很大时，首次回填可以先用 `-Xmx256m`。内嵌 DuckDB 也可以限制内存和线程（默认不限制）：

```bash
--tokenpulse.duckdb.memory-limit=256MB --tokenpulse.duckdb.threads=2
```

### App 模式（供 macOS 原生外壳使用）

由原生外壳以子进程方式拉起后端时使用：

```bash
java <低内存参数> -jar tokenpulse.jar \
     --tokenpulse.app.enabled=true \
     --tokenpulse.app.parent-pid=<外壳进程 PID>
```

- 不自动打开浏览器。
- 启动完成后写入 `~/.tokenpulse/app.json`（权限 `600`），内容为 `pid`、实际 `port`、本次启动的 `token` 和 `startedAt`；退出时删除。外壳看到这个文件即表示后端已就绪。
- 所有请求都要带令牌：原生调用用请求头 `X-TokenPulse-Token: <token>`，WebView 里的页面用 Cookie `tp_token=<token>`。写请求仍需 `X-TokenPulse` 头。
- 7788 被占用时自动改用随机空闲端口（`--tokenpulse.app.port-fallback=false` 可关闭）。
- 外壳进程退出后，后端在约 2 秒内自行退出（`--tokenpulse.app.parent-check-seconds` 可调）。
- `GET /api/v1/app/state` 返回前台 / 后台状态和堆内存；`POST /api/v1/app/state`，请求体 `{"foreground": false}`，表示窗口已关闭：对账扫描间隔从 30 秒放宽到 120 秒（`--tokenpulse.app.background-reconcile-seconds`），并触发一次 GC 归还空闲堆。切回前台时立即扫描一次。

## macOS 开机自启（LaunchAgent）

```bash
# 安装并加载 ~/Library/LaunchAgents/dev.tokenpulse.plist
java -jar target/tokenpulse.jar install-agent

# 卸载并移除 LaunchAgent
java -jar target/tokenpulse.jar uninstall-agent
```

若需要指定绝对路径：

```bash
java -jar target/tokenpulse.jar install-agent --jar=/abs/path/to/tokenpulse.jar
```

## macOS App（开发中）

`macos/` 是一个 Swift 写的菜单栏外壳：菜单栏显示今日费用，点开是原生面板（今日和近 7 天的 Token、费用、请求数），仪表盘窗口用 WKWebView 打开，关窗即释放。后端以 app 模式作为子进程运行，用的是本机已装的 Java 17+，app 里不内置 JRE。

```bash
# 需要 Xcode 命令行工具和本机 JDK 17+；只支持 Apple Silicon、macOS 13+
scripts/build-app.sh             # 产物在 build/TokenPulse.app
scripts/build-app.sh --install   # 同时替换 /Applications/TokenPulse.app 并重新打开
```

- 体积：构建时 `scripts/slim_jar.py` 会去掉 jar 里其他平台的原生库（DuckDB、sqlite、zstd、JNA 只留 macOS arm64），后端 jar 从约 124 MB 降到约 42 MB。
- 签名：不做公证，只供本机使用。没有证书时用 ad-hoc 签名，但每次重新构建签名都会变，系统可能把它当成新 app，重新询问通知权限、登录项也可能失效。建议建一张固定的自签名证书（只需做一次）：
  1. 打开“钥匙串访问”，菜单栏选 钥匙串访问 → 证书助理 → 创建证书…
  2. 名称填 `TokenPulse Local`，身份类型选“自签名根证书”，证书类型选“代码签名”，点创建。
  3. 之后 `scripts/build-app.sh` 会自动用这张证书签名（第一次签名时钥匙串会弹窗，选“始终允许”）。想用别的证书名，设置 `TP_SIGN_IDENTITY="证书名"`。
  4. 检查：`security find-identity -p codesigning` 能看到这张证书（显示 not trusted 不影响本机使用），`codesign -dv /Applications/TokenPulse.app` 的 Authority 是 `TokenPulse Local`。
- 找 Java 的顺序：上次保存的路径、`/usr/libexec/java_home -v 17+`、Homebrew `openjdk*`、`~/Library/Java/JavaVirtualMachines`、`/Library/Java/JavaVirtualMachines`、SDKMAN。找不到时在菜单栏面板里点“选择 Java…”。
- 后端日志：`~/.tokenpulse/logs/backend.log`。
- 如果之前装过 LaunchAgent（`~/Library/LaunchAgents/dev.tokenpulse.plist`），app 启动时会提示停用并把 plist 移到废纸篓；它会和 app 里的后端抢单实例锁。也可以手动运行 `java -jar target/tokenpulse.jar uninstall-agent`。
- 设置（菜单栏面板右下角齿轮，或打开仪表盘时按 ⌘,）：登录时启动（系统“登录项”，建议 app 放在“应用程序”里）、异常通知、Java 路径、端口、各数据源开关。端口和数据源保存在 app 里，以启动参数传给后端，优先于 `~/.tokenpulse/config.yml`，保存后后端自动重启。
- 异常通知：每分钟检查一次，出现“警告”或“严重”级别的新异常时发系统通知，点通知打开仪表盘并直接下钻到这条异常。第一次运行只记录已有异常，不补发；时间窗口结束超过 26 小时的旧异常（比如回填历史时检出的）也不通知。

## 数据目录与价格表

运行时数据存放在 `~/.tokenpulse/`：

- `tokenpulse.duckdb`：本地明细与预聚合数据库（删除即可自动从源文件重新回填）
- `pricing.json`：本地模型单价表（USD / 百万 Token；首次启动若检测到 `cc-switch` 会自动导入作为种子，之后可在界面「价格表」页编辑并一键重算历史成本）
- `.lock`：单实例文件锁（重复启动时自动唤起已有实例浏览器页面并退出）

## 测试与性能压测

```bash
# 后端单元测试（JUnit 5 + MockMvc）
./mvnw test -Dskip.frontend=true

# 前端单元测试（Vitest）
PATH="$PWD/target/frontend/node:$PATH" npm --prefix web test

# 端到端冒烟测试（启动 jar + 本机 Chrome 校验概览、异常忽略与原始行打码/原文）
npm --prefix web run test:e2e

# 1 GB 合成日志性能基准测试（强制 -Xmx512m，验证第 12 节全部性能目标）
./mvnw test -Pbenchmark -Dskip.frontend=true
```

### 1 GB 合成日志实测结果（Apple Silicon · `-Xmx512m`）

| 指标 | 目标 | 实测 |
|---|---:|---:|
| 前 5 秒内可见最近一天数据 | ≤ 5,000 ms | ~1.0 s |
| 1.01 GiB 全量回填（90 文件 / 124,830 事件） | ≤ 60,000 ms | ~5.6 s |
| 90 天趋势 / 热力图 / 拆分 / 概览 p95 | < 100 ms | 2–4 ms |
| 请求明细游标翻页 p95 | < 150 ms | ~4 ms |
| 堆内存占用 | ≤ 512 MB | ~118 MB |
