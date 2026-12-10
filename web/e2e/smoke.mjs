import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import fs from 'node:fs'
import net from 'node:net'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const repoRoot = path.resolve(__dirname, '../..')
const jarPath = path.join(repoRoot, 'target', 'tokenpulse.jar')
const chromePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function getFreePort() {
  return new Promise((resolve, reject) => {
    const srv = net.createServer()
    srv.listen(0, '127.0.0.1', () => {
      const addr = srv.address()
      const port = addr && typeof addr === 'object' ? addr.port : 0
      srv.close(() => resolve(port))
    })
    srv.on('error', reject)
  })
}

async function waitForHttp(url, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      const res = await fetch(url)
      if (res.ok) {
        return
      }
    } catch {
      // keep polling
    }
    await sleep(200)
  }
  throw new Error(`Timed out waiting for ${url}`)
}

async function connectCdp(debugPort) {
  await waitForHttp(`http://127.0.0.1:${debugPort}/json/list`, 10_000)
  const targets = await (await fetch(`http://127.0.0.1:${debugPort}/json/list`)).json()
  const page = targets.find((t) => t.type === 'page')
  assert.ok(page && page.webSocketDebuggerUrl, 'No Chrome page target found')

  const ws = new WebSocket(page.webSocketDebuggerUrl)
  await new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve, { once: true })
    ws.addEventListener('error', reject, { once: true })
  })

  let seq = 1
  const pending = new Map()
  const runtimeErrors = []

  ws.addEventListener('message', (evt) => {
    const msg = JSON.parse(evt.data)
    if (msg.id && pending.has(msg.id)) {
      pending.get(msg.id)(msg)
      pending.delete(msg.id)
    } else if (msg.method === 'Runtime.exceptionThrown') {
      runtimeErrors.push(JSON.stringify(msg.params.exceptionDetails))
    }
  })

  function send(method, params) {
    return new Promise((resolve) => {
      const id = seq++
      pending.set(id, resolve)
      ws.send(JSON.stringify({ id, method, params: params || {} }))
    })
  }

  async function evaluate(expression) {
    const res = await send('Runtime.evaluate', {
      expression,
      returnByValue: true,
      awaitPromise: true
    })
    if (res.result && res.result.exceptionDetails) {
      throw new Error(`Eval error: ${JSON.stringify(res.result.exceptionDetails)}`)
    }
    return res.result && res.result.result ? res.result.result.value : undefined
  }

  async function waitForCondition(expression, timeoutMs = 8_000) {
    const deadline = Date.now() + timeoutMs
    while (Date.now() < deadline) {
      const ok = await evaluate(expression)
      if (ok) {
        return ok
      }
      await sleep(150)
    }
    throw new Error(`Condition timed out: ${expression}`)
  }

  await send('Page.enable')
  await send('Runtime.enable')
  return { ws, send, evaluate, waitForCondition, runtimeErrors }
}

async function run() {
  assert.ok(fs.existsSync(jarPath), `Missing ${jarPath}; run ./mvnw package first`)
  assert.ok(fs.existsSync(chromePath), `Chrome not found at ${chromePath}`)

  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'tokenpulse-e2e-'))
  const dataDir = path.join(tmpDir, 'data')
  const claudeDir = path.join(tmpDir, 'claude-projects', '-Users-e2e-demo')
  const chromeProfile = path.join(tmpDir, 'chrome-profile')
  fs.mkdirSync(dataDir, { recursive: true })
  fs.mkdirSync(claudeDir, { recursive: true })
  fs.mkdirSync(chromeProfile, { recursive: true })

  // Synthetic sanitized fixture with 1 unpriced model (triggers anomaly) and sensitive body text
  const nowIso = new Date().toISOString()
  const fixtureLines = [
    JSON.stringify({
      type: 'assistant',
      timestamp: nowIso,
      sessionId: 'e2e-session-01',
      cwd: '/Users/e2e/TokenPulseDemo',
      requestId: 'req-e2e-001',
      message: {
        id: 'msg-e2e-001',
        role: 'assistant',
        model: 'e2e-unpriced-model-v1',
        content: [{ type: 'text', text: 'SECRET_E2E_BODY_SHOULD_BE_MASKED' }],
        usage: {
          input_tokens: 1500,
          cache_read_input_tokens: 4500,
          cache_creation_input_tokens: 500,
          output_tokens: 600
        }
      }
    })
  ]
  fs.writeFileSync(path.join(claudeDir, 'session.jsonl'), `${fixtureLines.join('\n')}\n`, 'utf8')

  const serverPort = await getFreePort()
  const debugPort = await getFreePort()

  const javaProc = spawn('java', [
    '-Xmx512m',
    '-jar', jarPath,
    `--server.port=${serverPort}`,
    '--tokenpulse.open-browser=false',
    `--tokenpulse.data-dir=${dataDir}`,
    `--sources.claude-code.roots[0]=${path.join(tmpDir, 'claude-projects')}`,
    '--sources.codex.enabled=false',
    '--sources.antigravity.enabled=false',
    '--sources.claude-desktop.enabled=false'
  ], { stdio: 'pipe' })

  const chromeProc = spawn(chromePath, [
    '--headless=new',
    '--disable-gpu',
    `--remote-debugging-port=${debugPort}`,
    `--user-data-dir=${chromeProfile}`,
    '--window-size=1440,1000',
    'about:blank'
  ], { stdio: 'ignore' })

  try {
    const baseUrl = `http://127.0.0.1:${serverPort}`
    await waitForHttp(`${baseUrl}/api/v1/health`, 20_000)

    // Wait until fixture event is ingested and anomaly is persisted
    for (let i = 0; i < 40; i++) {
      const ov = await (await fetch(`${baseUrl}/api/v1/overview`)).json()
      const an = await (await fetch(`${baseUrl}/api/v1/anomalies`)).json()
      if (ov.metrics && ov.metrics.requests && ov.metrics.requests.value >= 1 && an.items && an.items.length >= 1) {
        break
      }
      await sleep(250)
    }

    const cdp = await connectCdp(debugPort)

    // 1. Open overview page and verify real KPI + anomaly card rendered
    await cdp.send('Page.navigate', { url: `${baseUrl}/overview` })
    await cdp.waitForCondition(`
      (() => {
        const vals = Array.from(document.querySelectorAll('.kpi-value')).map(el => el.textContent.trim());
        const anoms = document.querySelectorAll('.anomaly-item').length;
        return vals.length >= 4 && vals[0] === '7.1K' && anoms >= 1;
      })()
    `)
    console.log('✓ Overview KPIs (7.1K tokens) and Anomaly card rendered')

    // 2. Dismiss anomaly from UI and verify it disappears
    const beforeAnom = await cdp.evaluate('document.querySelectorAll(".anomaly-item").length')
    await cdp.evaluate('document.querySelector(".anomaly-item .dismiss-btn")?.click()')
    await cdp.waitForCondition(`document.querySelectorAll('.anomaly-item').length === ${beforeAnom - 1}`)
    console.log('✓ Anomaly dismissed via UI and persisted')

    // 3. Navigate to requests view, click first row to open DrillDrawer, verify raw log is masked by default
    await cdp.send('Page.navigate', { url: `${baseUrl}/requests` })
    await cdp.waitForCondition('document.querySelectorAll(".vtable-row").length >= 1')
    await cdp.evaluate('document.querySelector(".vtable-row")?.click()')
    await cdp.waitForCondition(`
      (() => {
        const pre = document.querySelector('.raw-pre');
        return pre && pre.textContent.includes('<已隐藏') && !pre.textContent.includes('SECRET_E2E_BODY_SHOULD_BE_MASKED');
      })()
    `)
    console.log('✓ DrillDrawer opened with masked raw JSONL line')

    // 4. Click "显示原文" and verify original text is loaded from disk on demand
    await cdp.evaluate(`
      (() => {
        const btn = Array.from(document.querySelectorAll('.raw-btn')).find(b => b.textContent.includes('显示原文'));
        btn && btn.click();
      })()
    `)
    await cdp.waitForCondition(`
      (() => {
        const pre = document.querySelector('.raw-pre');
        return pre && pre.textContent.includes('SECRET_E2E_BODY_SHOULD_BE_MASKED');
      })()
    `)
    console.log('✓ Raw log reveal loaded full line on demand')

    assert.equal(cdp.runtimeErrors.length, 0, `Unexpected console exceptions: ${cdp.runtimeErrors.join('; ')}`)
    console.log('✓ Zero browser runtime exceptions')

    cdp.ws.close()
  } finally {
    chromeProc.kill('SIGTERM')
    javaProc.kill('SIGTERM')
    await sleep(400)
    fs.rmSync(tmpDir, { recursive: true, force: true })
  }
}

run().catch((err) => {
  console.error('E2E smoke failed:', err)
  process.exit(1)
})
