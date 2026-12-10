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
