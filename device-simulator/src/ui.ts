export function renderControlPage(): string {
  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>设备模拟器控制台</title>
<style>
  :root {
    --bg: #f3f6fa;
    --surface: #ffffff;
    --border: #dfe6ef;
    --text: #1b2735;
    --muted: #64748b;
    --accent: #2563eb;
    --accent-dark: #1d4ed8;
    --ok-bg: #e7f7ee;
    --ok-text: #146c43;
    --warn-bg: #fff5df;
    --warn-text: #8a5a00;
    --bad-bg: #fdeaea;
    --bad-text: #a61b1b;
    --muted-bg: #eef2f7;
    --mono: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    font-family: "Noto Sans SC", "PingFang SC", "Microsoft YaHei", system-ui, -apple-system, sans-serif;
    background: var(--bg);
    color: var(--text);
    line-height: 1.5;
  }
  header {
    background: linear-gradient(135deg, #12233d, #1e3a5f);
    color: #fff;
    padding: 24px 20px;
  }
  .header-inner, main {
    max-width: 1180px;
    margin: 0 auto;
  }
  h1 { margin: 0 0 4px; font-size: 22px; font-weight: 600; }
  .subtitle { margin: 0; color: #c8d8ea; font-size: 13px; }
  .header-row { display: flex; justify-content: space-between; align-items: center; gap: 16px; flex-wrap: wrap; }
  .poll-box { display: flex; align-items: center; gap: 8px; font-size: 13px; color: #dbe7f5; }
  .dot { width: 9px; height: 9px; border-radius: 50%; background: #7f8ea3; display: inline-block; }
  .dot.online { background: #4ade80; }
  .dot.offline { background: #f87171; }
  main { padding: 20px; }
  .message {
    display: none;
    margin-bottom: 16px;
    padding: 10px 14px;
    border-radius: 8px;
    border: 1px solid var(--border);
    background: var(--surface);
    font-size: 14px;
  }
  .message.show { display: block; }
  .message.error { background: var(--bad-bg); color: var(--bad-text); border-color: #f3c4c4; }
  .message.ok { background: var(--ok-bg); color: var(--ok-text); border-color: #b9e4cc; }
  section { margin-bottom: 26px; }
  .section-head { display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 12px; }
  h2 { margin: 0; font-size: 17px; font-weight: 600; }
  .section-note { color: var(--muted); font-size: 12px; }
  .grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(340px, 1fr)); gap: 14px; }
  .card {
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: 10px;
    padding: 14px 16px;
    box-shadow: 0 1px 2px rgba(15, 23, 42, 0.04);
  }
  .card-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 10px; margin-bottom: 10px; }
  .card-title { font-size: 15px; font-weight: 600; margin: 0; word-break: break-word; }
  .card-sub { color: var(--muted); font-size: 12px; margin-top: 2px; word-break: break-all; font-family: var(--mono); }
  .badges { display: flex; flex-wrap: wrap; gap: 6px; margin: 8px 0 10px; }
  .badge {
    display: inline-flex; align-items: center;
    padding: 2px 8px; border-radius: 999px;
    font-size: 12px; font-weight: 500; white-space: nowrap;
    background: var(--muted-bg); color: var(--muted);
  }
  .badge.ok { background: var(--ok-bg); color: var(--ok-text); }
  .badge.warn { background: var(--warn-bg); color: var(--warn-text); }
  .badge.bad { background: var(--bad-bg); color: var(--bad-text); }
  .badge.info { background: #e8efff; color: var(--accent-dark); }
  .facts { display: grid; grid-template-columns: 1fr 1fr; gap: 6px 12px; font-size: 13px; margin-bottom: 12px; }
  .fact-label { color: var(--muted); }
  .fact-value { word-break: break-all; }
  .mono { font-family: var(--mono); font-size: 12px; }
  .actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 4px; }
  button {
    font: inherit; font-size: 13px; cursor: pointer;
    border: 1px solid var(--border); border-radius: 7px;
    background: #fff; color: var(--text); padding: 6px 12px;
    transition: background 0.15s ease, border-color 0.15s ease;
  }
  button:hover:not(:disabled) { background: #f1f5fb; border-color: #c3d0e2; }
  button:disabled { opacity: 0.55; cursor: wait; }
  button.primary { background: var(--accent); border-color: var(--accent); color: #fff; }
  button.primary:hover:not(:disabled) { background: var(--accent-dark); border-color: var(--accent-dark); }
  button.active { background: #e8efff; border-color: #9db8ee; color: var(--accent-dark); font-weight: 600; }
  button.danger { color: var(--bad-text); border-color: #efc4c4; }
  button.danger:hover:not(:disabled) { background: var(--bad-bg); }
  .empty { color: var(--muted); font-size: 14px; padding: 16px; background: var(--surface); border: 1px dashed var(--border); border-radius: 10px; }
  .subhead { font-size: 13px; font-weight: 600; margin: 10px 0 6px; }
  @media (max-width: 560px) {
    .grid { grid-template-columns: 1fr; }
    .facts { grid-template-columns: 1fr; }
    main { padding: 14px; }
    header { padding: 18px 14px; }
  }
</style>
</head>
<body>
<header>
  <div class="header-inner header-row">
    <div>
      <h1>设备模拟器控制台</h1>
      <p class="subtitle">环境传感器, 喷淋器与摄像头推流状态 / 运行时控制</p>
    </div>
    <div class="poll-box">
      <span id="control-dot" class="dot"></span>
      <span id="control-state">正在连接控制服务</span>
      <span id="last-updated"></span>
    </div>
  </div>
</header>
<main>
  <div id="message" class="message" role="status"></div>
  <section>
    <div class="section-head">
      <h2>设备</h2>
      <span class="section-note">状态每 2 秒自动刷新</span>
    </div>
    <div id="devices" class="grid"></div>
  </section>
  <section>
    <div class="section-head">
      <h2>摄像头</h2>
      <span class="section-note">FFmpeg 循环推流</span>
    </div>
    <div id="cameras" class="grid"></div>
  </section>
</main>
<script>
(function () {
  'use strict';
  var deviceBox = document.getElementById('devices');
  var cameraBox = document.getElementById('cameras');
  var messageBox = document.getElementById('message');
  var dot = document.getElementById('control-dot');
  var controlState = document.getElementById('control-state');
  var lastUpdated = document.getElementById('last-updated');
  var messageTimer = null;
  var pollBusy = false;

  function el(tag, className, text) {
    var node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function badge(text, kind) {
    return el('span', 'badge' + (kind ? ' ' + kind : ''), text);
  }

  function formatTime(ms) {
    if (ms === null || ms === undefined) return '-';
    var date = new Date(ms);
    if (Number.isNaN(date.getTime())) return '-';
    return date.toLocaleString('zh-CN', { hour12: false });
  }

  function shortId(id) {
    if (!id) return '-';
    return id;
  }

  function showMessage(text, isError) {
    messageBox.textContent = text;
    messageBox.className = 'message show ' + (isError ? 'error' : 'ok');
    if (messageTimer) clearTimeout(messageTimer);
    messageTimer = setTimeout(function () {
      messageBox.className = 'message';
      messageBox.textContent = '';
    }, 5000);
  }

  function addFact(parent, label, value, mono) {
    parent.appendChild(el('div', 'fact-label', label));
    parent.appendChild(el('div', 'fact-value' + (mono ? ' mono' : ''), value));
  }

  function postAction(button, path, body, okText) {
    button.disabled = true;
    fetch(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    }).then(function (res) {
      return res.json().catch(function () { return {}; }).then(function (data) {
        if (!res.ok) {
          throw new Error(data && data.message ? data.message : '请求失败 (' + res.status + ')');
        }
        showMessage(okText, false);
        return refresh();
      });
    }).catch(function (err) {
      showMessage(err && err.message ? err.message : '操作失败', true);
    }).finally(function () {
      button.disabled = false;
    });
  }

  function renderDevice(device) {
    var card = el('article', 'card');
    var head = el('div', 'card-head');
    var titleWrap = el('div');
    titleWrap.appendChild(el('h3', 'card-title', device.name));
    var typeLabel = device.type === 'ENV_SENSOR' ? '环境传感器' : (device.type === 'SPRINKLER' ? '喷淋器' : device.type);
    titleWrap.appendChild(el('div', 'card-sub', typeLabel + ' / ' + shortId(device.id)));
    head.appendChild(titleWrap);

    var badges = el('div', 'badges');
    badges.appendChild(device.connected ? badge('TCP 已连接', 'ok') : badge('TCP 未连接', 'bad'));
    badges.appendChild(device.authenticated ? badge('已认证', 'ok') : badge('未认证', 'warn'));
    if (device.simulateDown) badges.appendChild(badge('模拟断网', 'warn'));
    card.appendChild(head);
    card.appendChild(badges);

    var facts = el('div', 'facts');
    addFact(facts, '最近 ACK', device.lastAckCode === null ? '-' : ('code=' + device.lastAckCode + ' / ' + formatTime(device.lastAckAt)), false);
    addFact(facts, '重试次数', device.retries, false);
    addFact(facts, '重连次数', device.reconnects, false);
    addFact(facts, '待确认请求', device.pendingRequestId || '-', true);
    card.appendChild(facts);

    if (device.scenario) {
      var scenarioRow = el('div', 'badges');
      var mode = device.scenario.pm10Mode;
      scenarioRow.appendChild(badge('PM10 模式: ' + (mode === 'EXCEEDED' ? '超限注入' : '正常基线'), mode === 'EXCEEDED' ? 'bad' : 'ok'));
      card.appendChild(scenarioRow);

      var scenarioActions = el('div', 'actions');
      scenarioActions.appendChild(el('div', 'subhead', 'PM10 场景'));

      var normalButton = el('button', mode === 'NORMAL' ? 'active' : '', '正常基线 60-100');
      normalButton.type = 'button';
      normalButton.addEventListener('click', function () {
        postAction(normalButton, '/control/devices/' + encodeURIComponent(device.id) + '/scenario', { pm10Mode: 'NORMAL' }, '已切换为正常 PM10 基线');
      });
      var exceededButton = el('button', mode === 'EXCEEDED' ? 'active danger' : '', '注入超限 160-200');
      exceededButton.type = 'button';
      exceededButton.addEventListener('click', function () {
        postAction(exceededButton, '/control/devices/' + encodeURIComponent(device.id) + '/scenario', { pm10Mode: 'EXCEEDED' }, '已注入 PM10 超限场景');
      });
      scenarioActions.appendChild(normalButton);
      scenarioActions.appendChild(exceededButton);
      card.appendChild(scenarioActions);
    }

    if (device.actuator) {
      var actuatorFacts = el('div', 'facts');
      addFact(actuatorFacts, '执行器状态', device.actuator.state === 'SPRAYING' ? '正在喷淋 (SPRAYING)' : '空闲 (IDLE)', false);
      addFact(actuatorFacts, '预计停止时间', formatTime(device.actuator.stopAt), false);
      card.appendChild(actuatorFacts);
    }

    var connectionActions = el('div', 'actions');
    var connectionLabel = device.simulateDown ? '恢复连接' : '模拟断网';
    var connectionButton = el('button', device.simulateDown ? 'primary' : 'danger', connectionLabel);
    connectionButton.type = 'button';
    connectionButton.addEventListener('click', function () {
      var nextConnected = device.simulateDown;
      postAction(
        connectionButton,
        '/control/devices/' + encodeURIComponent(device.id) + '/connection',
        { connected: nextConnected },
        nextConnected ? '已恢复网络连接' : '已模拟断网并暂停重连'
      );
    });
    connectionActions.appendChild(connectionButton);
    card.appendChild(connectionActions);
    return card;
  }

  function renderCamera(camera) {
    var card = el('article', 'card');
    var titleWrap = el('div');
    titleWrap.appendChild(el('h3', 'card-title', camera.name));
    titleWrap.appendChild(el('div', 'card-sub', '摄像头 / ' + shortId(camera.id)));
    card.appendChild(titleWrap);

    var badges = el('div', 'badges');
    badges.appendChild(camera.pushing ? badge('正在推流', 'ok') : badge('未推流', 'bad'));
    card.appendChild(badges);

    var facts = el('div', 'facts');
    addFact(facts, '自动重启次数', camera.restarts, false);
    addFact(facts, '最近退出码', camera.lastExitCode === null ? '-' : camera.lastExitCode, false);
    card.appendChild(facts);

    var actions = el('div', 'actions');
    var button = el('button', camera.pushing ? 'danger' : 'primary', camera.pushing ? '停止推流' : '开始推流');
    button.type = 'button';
    button.addEventListener('click', function () {
      var nextEnabled = !camera.pushing;
      postAction(
        button,
        '/control/cameras/' + encodeURIComponent(camera.id) + '/push',
        { enabled: nextEnabled },
        nextEnabled ? '已启动摄像头推流' : '已停止摄像头推流'
      );
    });
    actions.appendChild(button);
    card.appendChild(actions);
    return card;
  }

  function render(data) {
    deviceBox.textContent = '';
    cameraBox.textContent = '';
    var devices = data.devices || [];
    var cameras = data.cameras || [];

    if (devices.length === 0) {
      deviceBox.appendChild(el('div', 'empty', '配置文件中没有 TCP 设备'));
    } else {
      devices.forEach(function (device) { deviceBox.appendChild(renderDevice(device)); });
    }
    if (cameras.length === 0) {
      cameraBox.appendChild(el('div', 'empty', '配置文件中没有摄像头'));
    } else {
      cameras.forEach(function (camera) { cameraBox.appendChild(renderCamera(camera)); });
    }
    lastUpdated.textContent = '更新于 ' + formatTime(Date.now());
  }

  function setReachable(reachable) {
    dot.className = 'dot ' + (reachable ? 'online' : 'offline');
    controlState.textContent = reachable ? '控制服务正常' : '控制服务不可达, 自动重试中';
  }

  function refresh() {
    if (pollBusy) return Promise.resolve();
    pollBusy = true;
    return fetch('/control/status', { cache: 'no-store' })
      .then(function (res) {
        if (!res.ok) throw new Error('HTTP ' + res.status);
        return res.json();
      })
      .then(function (data) {
        setReachable(true);
        render(data);
      })
      .catch(function () {
        setReachable(false);
      })
      .finally(function () {
        pollBusy = false;
      });
  }

  refresh();
  setInterval(refresh, 2000);
})();
</script>
</body>
</html>`;
}
