/**
 * SimplePlane Desktop — Full Frontend Application
 * 通过 Tauri IPC (window.__TAURI__.core.invoke) 与 Rust 后端通信
 */
const App = (function () {
  'use strict';

  const { invoke } = window.__TAURI__.core;

  let localConfig = null;
  let originalConfigJson = '';
  let hasChanges = false;
  let currentSection = 'dashboard';
  let currentLogService = 'proxy-local';
  let startupEntry = null;
  let statusInterval = null;
  let logs = { 'proxy-local': [], 'tun-adapter': [], 'system': [] };
  let presets = [];

  const $ = (sel, ctx = document) => ctx.querySelector(sel);
  const $$ = (sel, ctx = document) => [...ctx.querySelectorAll(sel)];

  // ============================================================
  // Init
  // ============================================================
  async function init() {
    bindNavigation();
    bindActions();
    bindSubscription();
    bindGlobalKeys();
    // 视觉层用：首屏也要把页面的识别色与导航高亮条写好。
    switchSection(currentSection);
    await loadConfig();
    await loadTunConfig();
    await loadPresets();
    await loadUpdateServerConfig();
    startStatusPolling();
    try {
      const version = await invoke('plugin:app|version');
      $('.version').textContent = 'v' + version;
      startupEntry = { level: 'info', timestamp: Date.now(), service: 'system', message: `SimplePlane Desktop v${version} 已启动` };
      appendLogLine(startupEntry);
    } catch (e) {
      addLog('warning', `读取应用版本失败：${e}`);
    }
    setTimeout(() => checkForUpdates(), 3000);
  }

  // ============================================================
  // Update-server config (local override)
  // ============================================================
  let savedUpdateServerUrl = '';
  let updateConfigBusy = false;
  let updateConfigLoaded = false;
  let updateConfigRequest = 0;

  function showUpdateConfig(res, replaceInput = true) {
    savedUpdateServerUrl = res.override_url || '';
    updateConfigLoaded = true;
    if (replaceInput) $('#updateServerUrlInput').value = savedUpdateServerUrl;
    $('#updateServerStatus').textContent = res.using_override
      ? `自定义服务器 · ${res.override_url}`
      : res.last_bootstrap_url ? `自动发现 · ${res.last_bootstrap_url}` : '默认更新服务 · 自动发现';
    updateServerDirtyState();
  }

  function updateServerDirtyState() {
    $('#updateServerDirty').hidden = !updateConfigLoaded || $('#updateServerUrlInput').value.trim() === savedUpdateServerUrl;
  }

  async function loadUpdateServerConfig() {
    if (updateConfigBusy) return;
    const request = ++updateConfigRequest;
    const initialValue = $('#updateServerUrlInput').value;
    const wasDirty = updateConfigLoaded && initialValue.trim() !== savedUpdateServerUrl;
    try {
      const res = await invoke('get_update_config');
      if (request !== updateConfigRequest) return;
      showUpdateConfig(res, !wasDirty && $('#updateServerUrlInput').value === initialValue);
    } catch (e) {
      if (request === updateConfigRequest) $('#updateServerStatus').textContent = `读取失败：${e}。可重新进入设置页重试。`;
    }
  }

  async function saveUpdateServerConfig(reset = false) {
    if (updateConfigBusy) return;
    const input = $('#updateServerUrlInput');
    const error = $('#updateServerError');
    let url = reset ? '' : input.value.trim();
    error.hidden = true;
    input.removeAttribute('aria-invalid');
    if (url) {
      try {
        const parsed = new URL(url);
        if (!['http:', 'https:'].includes(parsed.protocol) || !parsed.hostname || parsed.username || parsed.password || parsed.search || parsed.hash) throw new Error();
        url = parsed.href.replace(/\/+$/, '');
      } catch {
        error.textContent = '请输入有效的 HTTP 或 HTTPS 服务器地址，不包含账号、查询参数或片段。';
        error.hidden = false;
        input.setAttribute('aria-invalid', 'true');
        input.focus();
        return;
      }
    }
    updateConfigBusy = true;
    ++updateConfigRequest; // Discard reads started before this write.
    const buttons = [$('#btnSaveUpdateServer'), $('#btnResetUpdateServer'), $('#btnCheckUpdate')];
    buttons.forEach(button => { button.disabled = true; });
    input.disabled = true;
    const action = reset ? $('#btnResetUpdateServer') : $('#btnSaveUpdateServer');
    const label = action.textContent;
    action.textContent = reset ? '正在恢复…' : '正在保存…';
    try {
      const res = await invoke('set_update_config', { overrideUrl: url });
      showUpdateConfig(res);
      $('#updateCheckStatus').textContent = '使用已保存的更新服务器检查可用版本。';
      toast(reset ? '已恢复默认更新服务' : '已保存，下次检查更新时生效', 'success');
    } catch (e) {
      error.textContent = `保存失败：${e}。请重试。`;
      error.hidden = false;
    } finally {
      updateConfigBusy = false;
      buttons.forEach(button => { button.disabled = false; });
      $('#btnCheckUpdate').disabled = isCheckingUpdate;
      input.disabled = false;
      action.textContent = label;
    }
  }

  function bindUpdateServerActions() {
    $('#updateServerForm').addEventListener('submit', e => {
      e.preventDefault();
      saveUpdateServerConfig();
    });
    $('#btnResetUpdateServer').addEventListener('click', () => saveUpdateServerConfig(true));
    $('#btnCheckUpdate').addEventListener('click', () => checkForUpdates(true));
    $('#updateServerUrlInput').addEventListener('input', () => {
      $('#updateServerError').hidden = true;
      $('#updateServerUrlInput').removeAttribute('aria-invalid');
      updateServerDirtyState();
    });
  }

  // ============================================================
  // Navigation
  // ============================================================
  function bindNavigation() {
    $$('.nav-item').forEach(item => {
      item.addEventListener('click', () => {
        const section = item.dataset.section;
        switchSection(section);
      });
    });
  }

  function switchSection(name) {
    currentSection = name;
    let activeIndex = 0;
    $$('.nav-item').forEach((item, index) => {
      const active = item.dataset.section === name;
      item.classList.toggle('active', active);
      if (active) {
        activeIndex = index;
        item.setAttribute('aria-current', 'page');
      } else {
        item.removeAttribute('aria-current');
      }
    });
    $$('.section').forEach(s => {
      s.classList.toggle('active', s.dataset.section === name);
    });
    // 视觉层用：当前页的识别色写在 body 上，导航高亮条写在索引上。
    document.body.dataset.page = name;
    const navList = $('.nav-list');
    if (navList) {
      navList.dataset.activeIndex = String(activeIndex);
      navList.style.setProperty('--active-index', String(activeIndex));
    }
    // 切换到日志页时自动加载
    if (name === 'logs') refreshLogView();
    if (name === 'settings') loadUpdateServerConfig();
  }

  // ============================================================
  // Status Polling
  // ============================================================
  function startStatusPolling() {
    pollStatus();
    statusInterval = setInterval(pollStatus, 3000);
  }

  let lastStatus = null;
  let connectionBusy = false;
  let statusRequest = 0;

  async function pollStatus() {
    if (connectionBusy) return;
    const request = ++statusRequest;
    try {
      const st = await invoke('status');
      if (request !== statusRequest) return;
      lastStatus = st;
      updateServiceUI('proxy-local', st.proxy_status, st.proxy_uptime_secs);
      updateServiceUI('tun-adapter', st.tun_status, st.tun_uptime_secs);
      $('#info-proxy-port').textContent = st.proxy_port;
      $('#info-http-port').textContent = st.http_port;
      $('#info-mode').textContent = st.proxy_mode === 'tun' ? 'TUN 模式' : '系统代理';
      $('#info-port-status').textContent = st.proxy_port_listening ? '监听中' : '未监听';
      $('#info-transport').textContent = (localConfig?.remote?.transport || 'http3').toLowerCase();
      const node = st.node_status;
      $('#nodeApplyStatus').textContent = !node ? '代理未运行或尚未确认节点配置'
        : node.error || (node.savedRevision !== node.appliedRevision ? '配置已保存，尚未应用'
        : `${node.mode === 'auto' ? '自动模式 · 首选：' + node.preferredNodeId : '手动模式'} · 当前生效节点：${node.currentNodeId || '无'} · ${nodeStateLabel(node.nodeStatus)} · 活跃流：${node.activeStreams} · 配置已应用${(node.nodes || []).map(n => ' · ' + n.nodeId + '：' + (n.connecting ? '连接中' : n.circuit === 'OPEN' ? '熔断，约 ' + Math.ceil(n.retryAfterMs / 1000) + ' 秒后检查' : n.circuit === 'HALF_OPEN' ? '恢复检查中' : n.available ? '连接可用' : '未连接') + (n.reason ? '（' + n.reason + '）' : '')).join('')}`);

      // 系统代理状态
      const systemProxyRunning = st.proxy_status === 'running' && st.proxy_mode === 'system';
      $('#systemProxyToggle').checked = systemProxyRunning;
      $('#systemProxyStatus').textContent = systemProxyRunning ? '已开启' : '已关闭';
    } catch (e) {
      if (request !== statusRequest) return;
      lastStatus = null;
      updateServiceUI('proxy-local', 'unknown');
      updateServiceUI('tun-adapter', 'unknown');
      $('#systemProxyToggle').checked = false;
      $('#systemProxyStatus').textContent = '状态未知';
    } finally {
      if (request === statusRequest) updateConnectionControls();
    }
  }

  function updateServiceUI(name, status, uptime) {
    const statusEl = $(`#status-${name}`);
    if (!statusEl) return;
    const indicator = $('.status-indicator', statusEl);
    const label = $('.status-label', statusEl);
    const card = $(`#card-${name}`);

    const labels = { running: '运行中', starting: '启动中', stopped: '已停止', stopping: '停止中', error: '异常', unknown: '状态未知' };
    indicator.className = 'status-indicator ' + status;
    label.textContent = labels[status];
    card.className = 'service-card card-' + status;
    const duration = status === 'running' && Number.isFinite(uptime)
      ? [Math.floor(uptime / 3600), Math.floor(uptime / 60) % 60, uptime % 60]
        .map(value => String(value).padStart(2, '0')).join(':') : '';
    $(`#uptime-${name}`).textContent = duration ? '已运行 ' + duration : '';
    if (name === 'proxy-local') {
      const badge = $('#statusBadge');
      badge.className = 'status-badge ' + status;
      $('.status-text', badge).textContent = ({ running: '已连接', starting: '连接中', stopped: '未连接' })[status] || labels[status];
    }
  }

  function nodeStateLabel(state) {
    return ({ idle: '等待建连', connecting: '连接中', available: '连接可用', unavailable: '节点不可用', stopped: '已停止' })[state] || '状态未知';
  }

  // ============================================================
  // Service Control
  // ============================================================
  function needsDisconnect() {
    return lastStatus && (lastStatus.proxy_status !== 'stopped' || lastStatus.tun_status !== 'stopped');
  }

  function updateConnectionControls() {
    const active = needsDisconnect();
    const busy = connectionBusy || [lastStatus?.proxy_status, lastStatus?.tun_status]
      .some(status => status === 'starting' || status === 'stopping');
    const mode = $('#connectionMode');
    if (active) mode.value = lastStatus.proxy_mode;
    mode.disabled = !lastStatus || busy || active;
    $('#connectionAction').textContent = active ? '断开连接' : '连接';
    $('#connectionAction').disabled = !lastStatus || busy;
    $('#restartConnection').disabled = !active || busy;
    $('.action-reset').disabled = busy;
    $('#systemProxyToggle').disabled = !lastStatus || busy || (active && lastStatus.proxy_mode !== 'system');
  }

  async function changeConnection(action, mode = $('#connectionMode').value) {
    if (connectionBusy || (!lastStatus && action !== 'reset')) return;
    if (action === 'reset' && !confirm('确认恢复网络？将还原 DNS、路由并关闭系统代理。')) return;
    connectionBusy = true;
    ++statusRequest;
    updateConnectionControls();
    const transition = status => {
      updateServiceUI('proxy-local', status);
      if (mode === 'tun' || lastStatus?.tun_status === 'running') updateServiceUI('tun-adapter', status);
    };
    try {
      let message;
      let warning = false;
      if (action === 'reset') {
        await invoke('reset_network');
        message = '网络已恢复';
      } else {
        if (action === 'disconnect' || action === 'restart') {
          transition('stopping');
          await invoke('disconnect');
          message = '连接已断开';
        }
        if (action === 'connect' || action === 'restart') {
          transition('starting');
          const result = await invoke('connect', { mode });
          warning = !!result && result !== 'connected';
          message = warning ? result : '连接已启动';
        }
      }
      toast(message, warning ? 'warning' : 'success');
      addLog(warning ? 'warning' : 'info', message);
    } catch (err) {
      toast(`操作失败：${err}`, 'error');
      addLog('error', `连接操作失败：${err}`);
    } finally {
      connectionBusy = false;
      lastStatus = null;
      await pollStatus();
    }
  }

  // ============================================================
  // Config
  // ============================================================
  async function loadConfig() {
    try {
      const config = await invoke('get_config');
      localConfig = config;
      originalConfigJson = JSON.stringify(config);
      populateConfigForm(config);
    } catch (e) {
      addLog('warning', `加载配置失败: ${e}`);
    }
  }

  function populateConfigForm(c) {
    if (!c) return;
    setVal('#localPort', c.local.port);
    $('#httpProxyEnabled').checked = c.local.http_proxy_enabled;
    setVal('#nodeSelectionMode', c.node_selection_mode || 'manual');

    // 远端服务器
    renderServerCards(c.nodes?.length ? c.nodes : [c.remote]);
    const manualHttp3 = (c.nodes?.length ? c.nodes : [c.remote]).every(node => node.transport === 'http3');
    ['cluster', 'loadBalance', 'timeoutMs', 'connectionsPerNode'].forEach(id => {
      $(`#${id}`).closest('.form-row').hidden = manualHttp3;
    });

    // 路由
    if (c.route) {
      setVal('#defaultRoute', c.route.default_route);
      $('#proxyList').value = (c.route.proxy_list || []).join('\n');
      $('#directList').value = (c.route.direct_list || []).join('\n');
      updateRouteCounts();
    }
  }

  function collectConfig() {
    if (!localConfig) localConfig = {};
    localConfig.local = {
      port: intVal('#localPort', 1080),
      http_proxy_enabled: $('#httpProxyEnabled').checked,
      http_proxy_port: intVal('#localPort', 1080), // HTTP 与 SOCKS5 共用端口
    };

    // 收集服务器卡片
    const cards = $$('.server-card', $('#remoteServers'));
    localConfig.nodes = cards.map(card => {
      return {
        ...card.nodeConfig,
        id: card.dataset.nodeId,
        name: val($('[data-key="name"]', card)),
        host: val($('[data-key="host"]', card)),
        port: parseInt(val($('[data-key="port"]', card))) || 9090,
        cipher: val($('[data-key="cipher"]', card)),
        key: val($('[data-key="key"]', card)),
        transport: val($('[data-key="transport"]', card)) || 'http3',
        http3: {
          ...card.nodeConfig.http3,
          server_name: val($('[data-key="server_name"]', card)).trim(),
          ca_file: val($('[data-key="ca_file"]', card)),
        },
      };
    });
    const selected = cards.find(card => $('[data-key="selected"]', card).checked);
    localConfig.selected_node_id = selected?.dataset.nodeId || '';
    localConfig.node_selection_mode = val('#nodeSelectionMode') || 'manual';
    const preferred = cards.find(card => $('[data-key="preferred"]', card).checked);
    localConfig.preferred_node_id = preferred?.dataset.nodeId || localConfig.selected_node_id;
    if (selected) localConfig.remote = { ...localConfig.nodes.find(node => node.id === localConfig.selected_node_id) };
    if (localConfig.nodes.length === 1 && localConfig.remote.transport === 'http2') {
      localConfig.nodes = [];
      localConfig.selected_node_id = '';
    }

    localConfig.route = {
      ...localConfig.route,
      default_route: val('#defaultRoute'),
      proxy_list: parseLines('#proxyList'),
      direct_list: parseLines('#directList'),
    };

    return localConfig;
  }

  async function saveAll() {
    try {
      if (!$('#remoteServers [data-key="selected"]:checked')) throw new Error('请至少添加并选择一个节点');
      const configData = collectConfig();
      await invoke('save_config', { configData });
      originalConfigJson = JSON.stringify(configData);
      updateChangeState();
      toast('配置已保存', 'success');
      $('#nodeApplyStatus').textContent = '配置已保存，等待运行时确认切换';
      addLog('success', '配置已保存');
    } catch (e) {
      toast(`保存失败: ${e}`, 'error');
      addLog('error', `保存配置失败: ${e}`);
    }
  }

  // ============================================================
  // Server Cards
  // ============================================================
  function renderServerCards(servers) {
    const container = $('#remoteServers');
    container.innerHTML = '';
    (servers || []).forEach((srv, i) => container.appendChild(createServerCard(srv, i)));
    if (!$('[data-key="selected"]:checked', container) && $('[data-key="selected"]', container)) {
      $('[data-key="selected"]', container).checked = true;
    }
  }

  function createServerCard(srv, index) {
    const card = document.createElement('div');
    card.className = 'server-card';
    card.dataset.nodeId = srv.id || (crypto.randomUUID ? crypto.randomUUID() : `node-${Date.now()}-${index}`);
    const tlsId = encodeURIComponent(card.dataset.nodeId);
    card.nodeConfig = { ...srv };
    card.innerHTML = `
      <div class="server-card-header">
        <label><input type="radio" name="selected-node" data-key="selected" ${localConfig?.selected_node_id === card.dataset.nodeId || (!localConfig?.selected_node_id && index === 0) ? 'checked' : ''}> 使用此节点</label>
        <label><input type="radio" name="preferred-node" data-key="preferred" ${(localConfig?.preferred_node_id || localConfig?.selected_node_id) === card.dataset.nodeId || (!localConfig?.selected_node_id && index === 0) ? 'checked' : ''}> 自动模式首选</label>
        <span class="server-card-title"><span class="server-index">#${index + 1}</span> ${esc(srv.host || '?')}:${srv.port || '?'}</span>
        <button class="btn-sm btn-danger btn-remove btn-icon" title="删除" aria-label="删除节点">
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
            <line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>
          </svg>
        </button>
      </div>
      <div class="server-fields">
        <div class="server-field"><label>节点名称</label><input class="input" value="${escAttr(srv.name || '')}" data-key="name"></div>
        <div class="server-field"><label>Host</label><input class="input" value="${escAttr(srv.host || '')}" data-key="host"></div>
        <div class="server-field"><label>Port</label><input class="input" type="number" value="${srv.port || 9090}" data-key="port"></div>
        <div class="server-field"><label>Transport</label>
          <select class="select" data-key="transport">
            <option value="http3" ${(!srv.transport || srv.transport === 'http3') ? 'selected' : ''}>HTTP/3 QUIC</option>
            <option value="http2" ${srv.transport === 'http2' ? 'selected' : ''}>HTTP/2</option>
          </select>
        </div>
        <div class="server-field"><label>Cipher</label>
          <select class="select" data-key="cipher">
            <option value="chacha20-poly1305-v2" ${srv.cipher === 'chacha20-poly1305-v2' ? 'selected' : ''}>chacha20-poly1305-v2</option>
            <option value="aes-gcm-v2" ${srv.cipher === 'aes-gcm-v2' ? 'selected' : ''}>aes-gcm-v2</option>
            <option value="none" ${srv.cipher === 'none' ? 'selected' : ''}>none</option>
            <option value="aes-gcm" ${srv.cipher === 'aes-gcm' ? 'selected' : ''}>aes-gcm</option>
            <option value="chacha20" ${srv.cipher === 'chacha20' ? 'selected' : ''}>chacha20</option>
            <option value="aes-ctr-hmac" ${srv.cipher === 'aes-ctr-hmac' ? 'selected' : ''}>aes-ctr-hmac</option>
          </select>
        </div>
        <div class="server-field"><label>Key</label><input class="input" value="${escAttr(srv.key || '')}" data-key="key" type="password"></div>
      </div>
      <div class="node-tls" ${srv.transport === 'http2' ? 'hidden' : ''}>
        <div class="server-field">
          <label for="tls-name-${tlsId}">证书服务器名称</label>
          <input id="tls-name-${tlsId}" class="input" data-key="server_name" value="${escAttr(srv.http3?.server_name || '')}" placeholder="留空使用节点 Host；证书为域名时填写域名">
        </div>
        <div class="server-field">
          <label for="tls-ca-${tlsId}">信任证书</label>
          <div class="node-certificate">
            <input id="tls-ca-${tlsId}" class="input" data-key="ca_file" value="${escAttr(srv.http3?.ca_file || '')}" placeholder="未指定，使用系统信任" readonly>
            <button type="button" class="btn-sm btn-import-ca">导入证书</button>
            <button type="button" class="btn-sm btn-clear-ca">清除</button>
            <input type="file" class="node-certificate-file" accept=".pem,.crt,.cer" hidden>
          </div>
        </div>
        <p class="node-tls-hint">自签名证书：向服务端管理员获取 PEM 格式的公开证书，导入后保存配置。无需私钥。</p>
      </div>`;
    $('[data-key="transport"]', card).addEventListener('change', () => {
      $('.node-tls', card).hidden = $('[data-key="transport"]', card).value !== 'http3';
    });
    const certificateFile = $('.node-certificate-file', card);
    $('.btn-import-ca', card).addEventListener('click', () => certificateFile.click());
    certificateFile.addEventListener('change', async () => {
      const file = certificateFile.files[0];
      if (!file) return;
      const button = $('.btn-import-ca', card);
      button.disabled = true;
      try {
        if (file.size > 262144) throw new Error('证书文件不能超过 256 KiB');
        const path = await invoke('import_node_certificate', { pem: await file.text() });
        $('[data-key="ca_file"]', card).value = path;
        markChanged();
        toast('证书已导入，请保存配置后使用该节点', 'success');
      } catch (e) {
        toast(`证书导入失败: ${e}`, 'error');
      } finally {
        button.disabled = false;
        certificateFile.value = '';
      }
    });
    $('.btn-clear-ca', card).addEventListener('click', () => {
      $('[data-key="ca_file"]', card).value = '';
      markChanged();
    });
    $$('input, select', card).forEach(el => {
      el.addEventListener('input', markChanged);
      el.addEventListener('change', markChanged);
    });
    $('.btn-remove', card).addEventListener('click', async () => {
      const name = $('[data-key="name"]', card).value.trim() || $('.server-card-title', card).textContent.trim();
      if (!await confirmNodeChange(`删除节点「${name}」？`)) return;
      card.remove();
      if (!$('#remoteServers [data-key="selected"]:checked') && $('#remoteServers [data-key="selected"]')) {
        $('#remoteServers [data-key="selected"]').checked = true;
      }
      markChanged();
    });
    return card;
  }

  // ============================================================
  // TUN Config (Raw TOML Editor)
  // ============================================================
  async function loadTunConfig() {
    try {
      const text = await invoke('get_tun_config_raw');
      $('#tunConfigEditor').value = text;
    } catch (e) {
      // 降级：从结构化接口生成文本
      try {
        const config = await invoke('get_tun_config');
        $('#tunConfigEditor').value = tunConfigToToml(config);
      } catch (e2) {
        $('#tunConfigEditor').value = '# 加载 TUN 配置失败: ' + e2;
      }
    }
  }

  function tunConfigToToml(c) {
    let t = '# TUN Adapter 配置\n\n[tun]\n';
    t += `name = "${c.tun.name}"\n`;
    t += `address = "${c.tun.address}"\n`;
    if (c.tun.netmask) t += `netmask = "${c.tun.netmask}"\n`;
    t += `mtu = ${c.tun.mtu}\n`;
    t += `enabled = ${c.tun.enabled}\n\n`;
    t += '[dns]\n';
    t += `listen = "${c.dns.listen}"\n`;
    t += `upstream = "${c.dns.upstream}"\n\n`;
    t += '[proxy]\n';
    if (c.proxy.socks5) t += `socks5 = "${c.proxy.socks5}"\n`;
    if (c.proxy.socks5_addr) t += `socks5_addr = "${c.proxy.socks5_addr}"\n`;
    if (c.routing) {
      t += '\n[routing]\n';
      t += `default_action = "${c.routing.default_action}"\n`;
      if (c.routing.rules && c.routing.rules.length > 0) {
        t += '\n';
        c.routing.rules.forEach(r => {
          t += `[[routing.rules]]\ntype = "${r.rule_type || r.type}"\nvalue = "${r.value}"\naction = "${r.action}"\n\n`;
        });
      }
    }
    if (c.bypass) {
      t += '[bypass]\n';
      if (c.bypass.proxy_remote_ips && c.bypass.proxy_remote_ips.length > 0) {
        t += `proxy_remote_ips = [${c.bypass.proxy_remote_ips.map(s => `"${s}"`).join(', ')}]\n`;
      }
      if (c.bypass.extra_cidrs && c.bypass.extra_cidrs.length > 0) {
        t += `extra_cidrs = [${c.bypass.extra_cidrs.map(s => `"${s}"`).join(', ')}]\n`;
      }
      if (c.bypass.dns_bypass_ips && c.bypass.dns_bypass_ips.length > 0) {
        t += `dns_bypass_ips = [${c.bypass.dns_bypass_ips.map(s => `"${s}"`).join(', ')}]\n`;
      }
    }
    return t;
  }

  async function saveTunConfig() {
    const content = $('#tunConfigEditor').value;
    try {
      await invoke('save_tun_config_raw', { content });
      toast('TUN 配置已保存', 'success');
      addLog('success', 'TUN 配置已保存');
    } catch (e) {
      toast(`保存失败: ${e}`, 'error');
      addLog('error', `TUN 配置保存失败: ${e}`);
    }
  }

  // ============================================================
  // Presets (Backend-managed)
  // ============================================================
  async function loadPresets() {
    try {
      presets = await invoke('get_presets');
      renderPresets();
    } catch (e) {
      // 降级到本地存储
      try {
        const stored = localStorage.getItem('simpleplane-presets');
        if (stored) presets = JSON.parse(stored);
      } catch {}
      renderPresets();
    }
  }

  function renderPresets() {
    const container = $('#presetList');
    if (!container) return;
    if (presets.length === 0) {
      container.innerHTML = '<div class="preset-empty">暂无预设，点击上方按钮保存当前配置</div>';
      return;
    }
    container.innerHTML = '';
    presets.forEach((p, i) => {
      const el = document.createElement('div');
      el.className = 'preset-item';
      const cfg = p.config || p;
      const remote = cfg.remote || {};
      el.innerHTML = `
        <div class="preset-info">
          <span class="preset-name">${esc(p.name)}</span>
          <span class="preset-desc">${esc(p.description || '')}</span>
          <span class="preset-meta">${remote.host || ''}:${remote.port || ''} | ${remote.cipher || 'chacha20'}</span>
        </div>
        <div class="preset-actions">
          <button class="btn-sm btn-start" data-action="apply" data-index="${i}">应用</button>
          <button class="btn-sm btn-danger" data-action="delete" data-index="${i}">删除</button>
        </div>`;
      container.appendChild(el);
    });
    // 绑定按钮事件
    $$('[data-action="apply"]', container).forEach(btn => {
      btn.addEventListener('click', () => applyPreset(parseInt(btn.dataset.index)));
    });
    $$('[data-action="delete"]', container).forEach(btn => {
      btn.addEventListener('click', () => deletePreset(parseInt(btn.dataset.index)));
    });
  }

  async function savePreset() {
    const name = prompt('预设名称:', `预设 ${presets.length + 1}`);
    if (!name) return;
    const description = prompt('预设描述 (可选):', '') || '';
    const config = collectConfig();
    const preset = { name, description, config };
    try {
      await invoke('save_preset', { preset });
      toast(`预设 "${name}" 已保存`, 'success');
      addLog('success', `预设已保存: ${name}`);
      await loadPresets();
    } catch (e) {
      // 降级到本地存储
      presets.push(preset);
      localStorage.setItem('simpleplane-presets', JSON.stringify(presets));
      renderPresets();
      toast(`预设 "${name}" 已保存(本地)`, 'success');
    }
  }

  async function applyPreset(index) {
    const p = presets[index];
    if (!p) return;
    try {
      await invoke('apply_preset', { name: p.name });
      await loadConfig();
      toast(`已加载预设 "${p.name}"`, 'success');
      addLog('info', `已加载预设: ${p.name}`);
    } catch (e) {
      // 降级到直接应用
      const cfg = p.config || p;
      localConfig = { ...cfg };
      populateConfigForm(localConfig);
      markChanged();
      toast(`已加载预设 "${p.name}" (本地)`, 'success');
    }
  }

  async function deletePreset(index) {
    const p = presets[index];
    if (!p) return;
    if (!confirm(`删除预设 "${p.name}"？`)) return;
    try {
      await invoke('delete_preset', { name: p.name });
      toast('预设已删除', 'success');
      await loadPresets();
    } catch (e) {
      presets.splice(index, 1);
      localStorage.setItem('simpleplane-presets', JSON.stringify(presets));
      renderPresets();
      toast('预设已删除 (本地)', 'success');
    }
  }

  // ============================================================
  // Route
  // ============================================================
  function updateRouteCounts() {
    const p = parseLines('#proxyList').length;
    const d = parseLines('#directList').length;
    const pc = $('#proxyListCount');
    const dc = $('#directListCount');
    if (pc) pc.textContent = `${p} 条`;
    if (dc) dc.textContent = `${d} 条`;
  }

  // ============================================================
  // Logs (实时日志流 —— 通过后端环形缓冲区增量拉取)
  // ============================================================
  let lastLogTimestamp = 0;
  let logPollInterval = null;

  function addLog(level, message) {
    const entry = { timestamp: Date.now(), level, message, service: 'system' };
    appendLogLine(entry);
  }

  function appendLogLine(entry) {
    const container = $('#logContent');
    if (!container) return;
    const line = document.createElement('div');
    line.className = 'log-line';
    const time = new Date(entry.timestamp).toLocaleTimeString();
    const levelClass = entry.level === 'error' ? 'log-error' : entry.level === 'warning' ? 'log-warning' : entry.level === 'success' ? 'log-success' : 'log-info';
    line.innerHTML = `<span class="log-time">${time}</span><span class="log-level ${levelClass}">[${entry.service || 'system'}]</span><span class="log-text ${levelClass}">${esc(entry.message)}</span>`;
    container.appendChild(line);
    autoScrollLog();

    // 限制显示条数
    while (container.children.length > 2000) container.removeChild(container.firstChild);
  }

  function autoScrollLog() {
    if ($('#logAutoScroll') && $('#logAutoScroll').checked) {
      const term = $('#logTerminal');
      if (term) term.scrollTop = term.scrollHeight;
    }
  }

  function switchLogService(service) {
    currentLogService = service;
    refreshLogView();
  }

  async function refreshLogView() {
    const container = $('#logContent');
    if (!container) return;
    container.innerHTML = '';
    if (startupEntry) appendLogLine(startupEntry);
    lastLogTimestamp = 0;

    try {
      const svc = currentLogService === 'all' ? null : currentLogService;
      const entries = await invoke('get_logs', { service: svc, count: 500 });
      entries.forEach(e => appendLogLine(e));
      if (entries.length > 0) {
        lastLogTimestamp = entries[entries.length - 1].timestamp;
      }
    } catch (e) {
      // 静默
    }

    // 启动增量轮询
    startLogPolling();
  }

  function startLogPolling() {
    if (logPollInterval) clearInterval(logPollInterval);
    logPollInterval = setInterval(pollNewLogs, 1000);
  }

  async function pollNewLogs() {
    if (currentSection !== 'logs') return;
    try {
      const svc = currentLogService === 'all' ? null : currentLogService;
      const entries = await invoke('get_logs_stream', { since: lastLogTimestamp, service: svc });
      if (entries && entries.length > 0) {
        entries.forEach(e => appendLogLine(e));
        lastLogTimestamp = entries[entries.length - 1].timestamp;
      }
    } catch (e) {
      // 静默
    }
  }

  async function clearLogs() {
    try {
      const svc = currentLogService === 'all' ? null : currentLogService;
      await invoke('clear_logs', { service: svc });
    } catch (e) {}
    const container = $('#logContent');
    if (container) container.innerHTML = '';
    lastLogTimestamp = 0;
    addLog('info', '日志已清空');
  }

  async function runDiagnose() {
    try {
      const results = await invoke('diagnose_tun');
      const container = $('#logContent');
      if (container) {
        results.forEach(line => {
          appendLogLine({ timestamp: Date.now(), level: 'info', service: 'diagnose', message: line });
        });
      }
      toast('诊断完成，结果见日志面板', 'info');
    } catch (e) {
      toast(`诊断失败: ${e}`, 'error');
    }
  }

  // ============================================================
  // Change Detection
  // ============================================================
  function markChanged() {
    collectConfig();
    updateChangeState();
  }

  function updateChangeState() {
    hasChanges = JSON.stringify(localConfig) !== originalConfigJson;
    const btn = $('#btnSave');
    const ind = $('#changeIndicator');
    if (btn) btn.disabled = !hasChanges;
    if (ind) ind.hidden = !hasChanges;
  }

  // ============================================================
  // Bindings
  // ============================================================
  function bindActions() {
    $('#connectionAction').addEventListener('click', () => changeConnection(needsDisconnect() ? 'disconnect' : 'connect'));
    $('#restartConnection').addEventListener('click', () => changeConnection('restart'));
    $('.action-reset').addEventListener('click', () => changeConnection('reset'));
    $('#systemProxyToggle').addEventListener('change', e => changeConnection(e.target.checked ? 'connect' : 'disconnect', 'system'));
    $('#btnSave')?.addEventListener('click', saveAll);
    $('#btnAddServer')?.addEventListener('click', () => {
      const idx = $$('.server-card', $('#remoteServers')).length;
      $('#remoteServers').appendChild(createServerCard({ host: '', port: 9090, transport: 'http3', cipher: 'chacha20', key: '' }, idx));
      markChanged();
    });

    // 导入服务器
    $('#btnImportServers')?.addEventListener('click', openImportModal);
    $('#chooseImportFile').addEventListener('click', () => $('#importFileInput').click());
    $('#importFileInput')?.addEventListener('change', handleImportFile);

    ['#proxyList', '#directList'].forEach(sel => {
      $(sel)?.addEventListener('input', () => { updateRouteCounts(); markChanged(); });
    });

    // 全局表单变更监测
    document.addEventListener('input', (e) => {
      if (e.target.closest('dialog')) return;
      if (e.target.closest('[data-section="proxy-config"]') || e.target.closest('[data-section="route"]')) markChanged();
    });
    document.addEventListener('change', (e) => {
      if (e.target.closest('dialog')) return;
      if (e.target.closest('[data-section="proxy-config"]') || e.target.closest('[data-section="route"]')) markChanged();
    });

    // Update-server settings
    bindUpdateServerActions();
  }

  function bindGlobalKeys() {
    document.addEventListener('keydown', (e) => {
      const dialog = e.target.closest?.('dialog[open]');
      if (dialog) {
        if (e.key === 'Tab') {
          const controls = $$('button:not(:disabled), textarea, input:not([hidden])', dialog)
            .filter(el => el.getClientRects().length);
          const first = controls[0], last = controls[controls.length - 1];
          if (!first || (e.shiftKey ? e.target === first : e.target === last)) {
            e.preventDefault();
            (e.shiftKey ? last : first)?.focus();
          }
        }
        if ((e.ctrlKey || e.metaKey) && e.key === 's') e.preventDefault();
        return;
      }
      if ((e.ctrlKey || e.metaKey) && e.key === 's') {
        e.preventDefault();
        if (currentSection === 'settings') saveUpdateServerConfig();
        else if (hasChanges) saveAll();
      }
    });
  }

  // ============================================================
  // Toast
  // ============================================================
  function toast(message, type = 'info') {
    const container = $('#toastContainer');
    if (!container) return;
    const el = document.createElement('div');
    el.className = `toast ${type}`;
    el.textContent = message;
    container.appendChild(el);
    setTimeout(() => { el.classList.add('leaving'); setTimeout(() => el.remove(), 200); }, 4000);
  }

  // ============================================================
  // Import Servers
  // ============================================================
  function confirmNodeChange(message) {
    const dialog = $('#nodeConfirmation');
    if (dialog.open) return Promise.resolve(false);
    $('#nodeConfirmationText').textContent = message;
    return new Promise(resolve => {
      const finish = event => {
        event.preventDefault();
        dialog.removeEventListener('submit', finish);
        dialog.removeEventListener('cancel', finish);
        dialog.close();
        resolve(event.submitter?.value === 'confirm');
      };
      dialog.addEventListener('submit', finish);
      dialog.addEventListener('cancel', finish);
      dialog.showModal();
    });
  }

  let importGeneration = 0;
  function openImportModal() {
    ++importGeneration;
    $('#importModal').showModal();
    $('#importYamlInput').value = '';
  }

  function closeImportModal() {
    $('#importModal').close();
  }

  function handleImportFile(e) {
    const generation = importGeneration;
    const file = e.target.files[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = (ev) => {
      if ($('#importModal').open && generation === importGeneration) $('#importYamlInput').value = ev.target.result;
    };
    reader.readAsText(file);
    e.target.value = ''; // 重置以允许重复选择同一文件
  }

  function bindSubscription() {
    const panel = $('#subscriptionPanel');
    if (!panel) return;
    const message = $('#subscriptionMessage');
    const qr = $('#subscriptionQr');
    const code = $('#subscriptionCode');
    const open = $('#subscriptionOpen');
    const copy = $('#subscriptionCopyLink');
    const logout = $('#subscriptionLogout');
    let generation = 0;
    let url = '';
    function hideVerification() { qr.hidden = open.hidden = copy.hidden = true; code.textContent = ''; url = ''; }
    async function synchronize(current) {
      const count = await invoke('subscription_sync');
      if (current !== generation) return;
      hideVerification();
      logout.hidden = false;
      message.textContent = '已同步 ' + count + ' 个订阅节点。';
      await loadConfig();
    }
    $('#btnSubscription').addEventListener('click', async () => {
      if (hasChanges) { toast('请先保存节点配置，再同步订阅。', 'warning'); return; }
      const current = ++generation;
      panel.hidden = false;
      hideVerification();
      logout.hidden = true;
      message.textContent = '正在连接订阅服务…';
      try {
        if (await invoke('subscription_bound')) {
          logout.hidden = false;
          await synchronize(current);
          return;
        }
        const pair = await invoke('subscription_start');
        if (current !== generation) return;
        url = pair.url;
        const scale = 4, margin = 4;
        qr.width = qr.height = (pair.width + margin * 2) * scale;
        const ctx = qr.getContext('2d');
        ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, qr.width, qr.height);
        ctx.fillStyle = '#13251e';
        pair.qr.forEach((on, i) => {
          if (on) ctx.fillRect((i % pair.width + margin) * scale, (Math.floor(i / pair.width) + margin) * scale, scale, scale);
        });
        qr.hidden = open.hidden = copy.hidden = false;
        code.textContent = pair.code;
        message.textContent = '用手机扫码或打开浏览器，核对下方授权码。';
        while (current === generation && Date.now() < pair.expiry * 1000) {
          await new Promise(resolve => setTimeout(resolve, 3000));
          if (current !== generation) return;
          const result = await invoke('subscription_poll');
          if (current !== generation) return;
          if (result === 'approved') { logout.hidden = false; await synchronize(current); return; }
          if (result !== 'pending') break;
        }
        if (current === generation) { hideVerification(); message.textContent = '本次授权已结束，可以重新登录。'; }
      } catch (error) { if (current === generation) { hideVerification(); message.textContent = String(error); } }
    });
    open.addEventListener('click', async () => {
      if (url) try { await invoke('plugin:shell|open', { path: url }); }
      catch (error) { message.textContent = String(error); }
    });
    copy.addEventListener('click', async () => {
      if (!url) return;
      try {
        await navigator.clipboard.writeText(url);
        message.textContent = '已复制确认链接。请粘贴到信任订阅站点证书的浏览器。';
      } catch {
        message.textContent = '无法复制链接，请打开浏览器或扫码确认。';
      }
    });
    logout.addEventListener('click', async () => {
      try {
        await invoke('subscription_logout');
        hideVerification(); logout.hidden = true; message.textContent = '已退出订阅账号。';
        await loadConfig();
      } catch (error) { message.textContent = String(error); }
    });
    $('#subscriptionClose').addEventListener('click', () => { generation++; hideVerification(); panel.hidden = true; });
  }

  async function doImportServers() {
    const generation = ++importGeneration;
    const yamlContent = val('#importYamlInput').trim();
    if (!yamlContent) {
      toast('请粘贴 YAML 内容或选择文件', 'warning');
      return;
    }
    try {
      const servers = await invoke('import_servers', { yamlContent });
      if (!servers || servers.length === 0) {
        toast('未解析到服务器配置', 'warning');
        return;
      }
      if (!$('#importModal').open || generation !== importGeneration) return;
      const count = $('#remoteServers').children.length;
      if (count && !await confirmNodeChange(`将替换现有 ${count} 个节点，是否继续？`)) return;
      if (!$('#importModal').open || generation !== importGeneration) return;
      renderServerCards(servers);
      markChanged();
      closeImportModal();
      toast(`成功导入 ${servers.length} 个服务器节点`, 'success');
      addLog('success', `导入了 ${servers.length} 个服务器节点`);
    } catch (err) {
      toast(`导入失败: ${err}`, 'error');
      addLog('error', `服务器导入失败: ${err}`);
    }
  }

  // ============================================================
  // Auto Updater
  // ============================================================
  let isCheckingUpdate = false;
  let isInstallingUpdate = false;

  async function checkForUpdates(manual = false) {
    if (isCheckingUpdate || isInstallingUpdate) return;
    isCheckingUpdate = true;
    const button = $('#btnCheckUpdate');
    const status = $('#updateCheckStatus');
    button.disabled = true;
    button.textContent = '正在检查…';
    if (manual) status.textContent = '正在连接更新服务器…';
    try {
      // Tauri exposes app configuration through IPC, not window.__TAURI__.config.
      const config = await invoke('get_update_bootstrap_urls');
      const result = await invoke('check_update_via_bootstrap', { bootstrapUrls: config });
      if (result.status === 'UpdateAvailable') {
        status.textContent = `发现新版本 v${result.version}`;
        showUpdateDialog({
          version: result.version,
          body: result.notes,
          endpoint: result.endpoint,
          pub_date: result.pub_date,
        }, manual);
      } else if (manual) {
        status.textContent = '当前已是最新版本。';
      }
    } catch (e) {
      if (manual) status.textContent = `检查失败：${e}。请重试。`;
      console.log('[updater] Check failed:', e);
    } finally {
      isCheckingUpdate = false;
      button.disabled = updateConfigBusy || isInstallingUpdate;
      button.textContent = '检查更新';
    }
  }

  function showUpdateDialog(update, manual = false) {
    // 防止重复弹出
    if ($('#updateOverlay')) return;

    const overlay = document.createElement('dialog');
    overlay.setAttribute('aria-labelledby', 'updateDialogTitle');
    overlay.setAttribute('aria-modal', 'true');
    overlay.id = 'updateOverlay';
    overlay.className = 'update-overlay';

    const version = esc(update.version || '未知');
    const body = esc(update.body || '无更新说明');

    overlay.innerHTML = `
      <div class="update-dialog">
        <div class="update-dialog-header">
          <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/>
            <polyline points="7 10 12 15 17 10"/>
            <line x1="12" y1="15" x2="12" y2="3"/>
          </svg>
          <h2 id="updateDialogTitle">发现新版本 v${version}</h2>
        </div>
        <div class="update-dialog-body">
          <p class="update-notes">${body}</p>
        </div>
        <div class="update-dialog-progress" id="updateProgress" hidden>
          <div class="update-progress-bar" role="progressbar" aria-label="安装包下载进度" aria-valuemin="0" aria-valuemax="100">
            <div class="update-progress-fill" id="updateProgressFill"></div>
          </div>
          <span class="update-progress-text" id="updateProgressText" tabindex="-1">0%</span>
        </div>
        <div class="update-dialog-actions" id="updateActions">
          <button class="btn-sm" id="btnUpdateLater">稍后提醒</button>
          <button class="btn-save" id="btnUpdateNow">立即更新</button>
        </div>
      </div>
    `;

    document.body.appendChild(overlay);
    const dismiss = event => {
      event.preventDefault();
      if (isInstallingUpdate) return;
      overlay.close();
      overlay.remove();
      if (manual) $('#btnCheckUpdate').focus();
    };
    overlay.addEventListener('cancel', dismiss);
    $('#btnUpdateLater').addEventListener('click', dismiss);
    overlay.showModal();

    $('#btnUpdateNow').addEventListener('click', async () => {
      if (isInstallingUpdate) return;
      isInstallingUpdate = true;
      $('#btnUpdateNow').disabled = true;
      $('#btnUpdateLater').disabled = true;
      $('#btnCheckUpdate').disabled = true;
      $('#updateActions').hidden = true;
      $('#updateProgress').hidden = false;
      const text = $('#updateProgressText');
      text.focus();
      const fill = $('#updateProgressFill');
      text.textContent = '正在连接下载服务器…';
      fill.style.width = '30%';
      fill.classList.add('indeterminate');
      let lastActivity = Date.now();
      let phase = 'connecting';
      let lastSummary = '';
      const stallTimer = setInterval(() => {
        if (['connecting', 'downloading'].includes(phase) && Date.now() - lastActivity > 15000) {
          text.textContent = `${lastSummary} 等待网络数据，请勿重复更新…`.trim();
        }
      }, 1000);

      try {
        const { invoke, Channel } = window.__TAURI__.core;
        const channel = new Channel();
        let contentLength = 0;
        let downloaded = 0;
        let startedAt = Date.now();
        const mb = bytes => (bytes / 1024 / 1024).toFixed(1);
        channel.onmessage = (msg) => {
          if (msg.event === 'Started') {
            contentLength = msg.data?.contentLength ?? msg.data?.content_length ?? 0;
            startedAt = Date.now();
            lastActivity = startedAt;
            phase = 'downloading';
            fill.classList.toggle('indeterminate', contentLength <= 0);
            fill.style.width = contentLength > 0 ? '0%' : '30%';
            fill.parentElement?.removeAttribute('aria-valuenow');
            text.textContent = '开始下载…';
          } else if (msg.event === 'Progress') {
            downloaded += msg.data?.chunkLength ?? msg.data?.chunk_length ?? 0;
            lastActivity = Date.now();
            const speed = downloaded / Math.max((lastActivity - startedAt) / 1000, 0.1);
            const percent = contentLength > 0 ? Math.min(100, Math.floor(downloaded / contentLength * 100)) : null;
            fill.style.width = percent === null ? '30%' : percent + '%';
            if (percent !== null) fill.parentElement?.setAttribute('aria-valuenow', String(percent));
            const remaining = contentLength > downloaded && speed > 0
              ? ` · 约 ${Math.ceil((contentLength - downloaded) / speed)} 秒` : '';
            lastSummary = `${percent === null ? '' : percent + '% · '}${mb(downloaded)}${contentLength > 0 ? ' / ' + mb(contentLength) : ''} MB · ${Math.round(speed / 1024)} KB/s${remaining}`;
            text.textContent = lastSummary;
          } else if (msg.event === 'Finished') {
            phase = 'verifying';
            fill.classList.remove('indeterminate');
            fill.style.width = '100%';
            text.textContent = '下载完成，正在校验安装包签名…';
          } else if (msg.event === 'Preparing') {
            phase = 'preparing';
            text.textContent = '校验通过，正在停止代理与 TUN、释放运行库…';
          } else if (msg.event === 'Installing') {
            phase = 'installing';
            text.textContent = '正在启动安装程序，请留意 Windows 权限确认窗口…';
          }
        };
        await invoke('install_update', {
          endpoint: update.endpoint,
          onEvent: channel,
        });
      } catch (e) {
        console.error('[updater] Download/install failed:', e);
        $('#updateProgress').hidden = true;
        $('#updateActions').hidden = false;
        isInstallingUpdate = false;
        $('#btnUpdateNow').disabled = false;
        $('#btnUpdateLater').disabled = false;
        $('#btnUpdateNow').focus();
        $('#btnCheckUpdate').disabled = updateConfigBusy;
        $('#updateCheckStatus').textContent = `更新失败：${e}。可重试。`;
        toast(`更新失败: ${e}`, 'error');
      } finally {
        clearInterval(stallTimer);
      }
    });
  }

  // ============================================================
  // Helpers
  // ============================================================
  function val(sel) { const el = typeof sel === 'string' ? $(sel) : sel; return el ? el.value : ''; }
  function intVal(sel, fb) { const v = parseInt(val(sel), 10); return isNaN(v) ? fb : v; }
  function setVal(sel, v) { const el = $(sel); if (el) el.value = v ?? ''; }
  function esc(s) { return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  function escAttr(s) { return String(s).replace(/"/g, '&quot;'); }
  function parseLines(sel) { return val(sel).split('\n').map(s => s.trim()).filter(s => s && !s.startsWith('#')); }

  // ============================================================
  // Boot
  // ============================================================
  document.addEventListener('DOMContentLoaded', init);

  // Public API
  return {
    saveTunConfig, switchLogService, clearLogs, runDiagnose,
    savePreset, applyPreset, deletePreset,
    closeImportModal, doImportServers,
    checkForUpdates,
  };
})();
