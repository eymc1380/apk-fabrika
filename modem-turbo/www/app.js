(function () {
  const N = window.ModemTurboNative || null;

  const state = {
    snap: null,
    channels: null,
    dnsBench: null,
    modem: null,
    lastBoost: null,
    bestCh24: 6,
    bestCh5: 36,
    bestDns1: '1.1.1.1',
    bestDns2: '1.0.0.1',
    runningTurbo: false
  };

  const $ = (id) => document.getElementById(id);

  function toast(msg, ms = 3200) {
    const el = $('toast');
    el.textContent = msg;
    el.classList.remove('hidden');
    clearTimeout(toast._t);
    toast._t = setTimeout(() => el.classList.add('hidden'), ms);
  }

  function esc(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function switchTab(tabId) {
    document.querySelectorAll('.tab-pane').forEach((p) => {
      p.classList.toggle('hidden', p.id !== tabId);
    });
    document.querySelectorAll('.nav-item').forEach((b) => {
      b.classList.toggle('active', b.dataset.tab === tabId);
    });
    if (tabId === 'tabAnalyze' && !state.channels && N) {
      triggerChannelScan(false);
    }
    if (tabId === 'tabModem' && !state.modem && N) {
      triggerModemDetect();
    }
  }

  function refreshQuickSnapshot() {
    if (!N) {
      renderMockPreview();
      return;
    }
    try {
      const raw = N.getQuickSnapshot();
      state.snap = JSON.parse(raw);
      renderSnapshot(state.snap);
    } catch (e) {
      toast('Durum okunamadı: ' + e.message);
    }
  }

  function renderSnapshot(s) {
    if (!s || !s.network) return;
    const net = s.network;
    const pdns = s.privateDns || {};

    $('headerSub').textContent = net.connectedWifi
      ? `${net.band} • Kanal ${net.channel || '-'} • ${net.localIp || ''}`
      : (net.transportLabel || 'Bağlı Değil');

    const topBadge = $('topBandBadge');
    topBadge.textContent = net.connectedWifi ? (net.band !== '-' ? net.band : 'Wi-Fi') : net.transportLabel;
    topBadge.className = 'pill ' + (net.connectedWifi ? ('5 GHz' === net.band ? 'pill-ok' : 'pill-sky') : 'pill-warn');

    $('permCard').classList.toggle('hidden', !!net.canScanChannels);

    $('netTransportEyebrow').textContent = net.connectedWifi ? 'BAĞLI EV WI-FI AĞI' : 'AKTİF BAĞLANTI';
    $('netSsid').textContent = net.ssid || net.transportLabel || '-';
    $('signalRing').textContent = net.rssiDbm > -120 ? `${net.rssiDbm} dBm (%${net.signalPct})` : net.transportLabel;

    $('mBandCh').textContent = net.connectedWifi ? `${net.band} / Knl ${net.channel || '-'}` : '-';
    $('mLinkSpeed').textContent = net.linkSpeedMbps > 0 ? `${net.linkSpeedMbps} Mbps` : '-';
    $('mGatewayIp').textContent = net.gatewayIp || '-';
    $('mPrivateDns').textContent = pdns.active ? (pdns.serverName || 'Aktif') : 'Kapalı / Otomatik';

    const hintsEl = $('diagHintsList');
    const hints = Array.isArray(net.hints) ? net.hints : [];
    hintsEl.innerHTML = hints.length
      ? hints.map((h) => `
          <div class="hint-item ${esc(h.level)}">
            <strong>${esc(h.title)}</strong>
            <div class="muted small">${esc(h.detail)}</div>
          </div>`).join('')
      : '<div class="muted small">Bağlantı incelemesi için ağa bağlanın.</div>';

    // Modem kimlik formu durumu
    const creds = s.modemCreds || {};
    const badge = $('credSavedBadge');
    const pwEl = $('inModemPass');
    const pwHintEl = $('modemPassHint');
    if (creds.hasCredentials) {
      badge.textContent = creds.verifiedOk ? 'Doğrulandı • Kayıtlı' : 'Şifreli Kayıtlı';
      badge.className = 'pill pill-ok';
      pwEl.placeholder = '•••••••• (Şifreli kayıtlı — değiştirmek için yazın)';
      pwHintEl.textContent = creds.verifiedOk
        ? '✅ Doğrulanmış şifre cihazda şifreli saklıdır; tekrar girmenize gerek yoktur.'
        : 'ℹ️ Şifre cihazda kayıtlı (boş bırakırsanız mevcut kayıtlı şifre kullanılır).';
    } else {
      badge.textContent = 'Kayıtlı Değil';
      badge.className = 'pill pill-muted';
      pwEl.placeholder = 'Modem arayüz şifresi';
      pwHintEl.textContent = 'Şifreyi yalnızca 1 kez girmeniz yeterlidir; sonrasında otomatik kullanılır.';
    }
    if (creds.gatewayUrl && !$('inModemUrl').value) $('inModemUrl').value = creds.gatewayUrl;
    else if (net.gatewayIp && !$('inModemUrl').value) $('inModemUrl').value = 'http://' + net.gatewayIp;
    if (creds.brandDriver && creds.brandDriver !== 'generic') $('inModemDriver').value = creds.brandDriver;
    if (creds.username) $('inModemUser').value = creds.username;

    if (s.lastModemProof) {
      renderModemProofCard(s.lastModemProof);
    }

    renderLogs(s.logs || []);
  }

  function renderLogs(logs) {
    const el = $('optLogsList');
    if (!logs || !logs.length) {
      el.innerHTML = '<div class="muted small">Henüz optimizasyon kaydı yok.</div>';
      return;
    }
    el.innerHTML = logs.map((l) => {
      const dt = new Date(l.ts || Date.now());
      const timeStr = dt.toLocaleTimeString('tr-TR', { hour: '2-digit', minute: '2-digit' });
      return `
        <div class="list-row">
          <div class="row-between">
            <strong>${l.ok ? '✅' : 'ℹ️'} ${esc(l.title)}</strong>
            <span class="muted small">${timeStr}</span>
          </div>
          <div class="muted small" style="margin-top:4px">${esc(l.detail)}</div>
        </div>`;
    }).join('');
  }

  // ==================== TEK DOKUNUŞ TURBO ====================

  function startOneTapTurbo() {
    if (!N) {
      toast('Bu özellik Android cihazdaki gerçek ağ donanımıyla çalışır.');
      return;
    }
    if (state.runningTurbo) return;
    state.runningTurbo = true;
    $('btnOneTapTurbo').classList.add('running');
    $('turboBtnTitle').textContent = 'OPTİMİZE EDİLİYOR…';
    $('turboProgressWrap').classList.remove('hidden');
    $('turboMiniSummary').classList.add('hidden');
    $('turboProgressFill').style.width = '5%';
    $('turboProgressText').textContent = 'Ağ taraması başlatılıyor…';

    const refreshWifi = $('chkRefreshWifi').checked;
    const applyModem = $('chkApplyModem').checked;
    N.runOneTapTurboAsync(refreshWifi, applyModem);
  }

  window.onModemTurboBoostStep = function (pct, msg) {
    $('turboProgressFill').style.width = Math.max(4, Math.min(100, pct)) + '%';
    $('turboProgressText').textContent = msg || '';
  };

  window.onModemTurboBoostComplete = function (jsonStr) {
    state.runningTurbo = false;
    $('btnOneTapTurbo').classList.remove('running');
    $('turboBtnTitle').textContent = 'TEKRAR HIZLANDIR';
    try {
      const r = JSON.parse(jsonStr);
      state.lastBoost = r;
      if (r.channels && r.channels.ok) {
        state.channels = r.channels;
        state.bestCh24 = r.channels.bestChannel24 || 6;
        state.bestCh5 = r.channels.bestChannel5 || 36;
        renderChannels(r.channels);
      }
      if (r.dnsBenchmark && r.dnsBenchmark.ok) {
        state.dnsBench = r.dnsBenchmark;
        renderDnsBench(r.dnsBenchmark);
      }
      if (r.recommendedDns && r.recommendedDns.primary) {
        state.bestDns1 = r.recommendedDns.primary;
        state.bestDns2 = r.recommendedDns.secondary || '1.0.0.1';
      }
      if (r.modemInfo && r.modemInfo.ok) {
        state.modem = r.modemInfo;
        renderModemInfo(r.modemInfo);
      }
      renderBoostReport(r);
      refreshQuickSnapshot();
      setTimeout(() => {
        const card = $('turboResultCard');
        if (card && !card.classList.contains('hidden')) {
          card.scrollIntoView({ behavior: 'smooth', block: 'start' });
        }
      }, 120);
    } catch (e) {
      toast('Rapor işlenemedi: ' + e.message);
    }
  };

  function renderBoostReport(r) {
    const card = $('turboResultCard');
    card.classList.remove('hidden');

    const lb = r.latencyBefore || {};
    const la = r.latencyAfter || {};
    const ch = r.channels || {};
    const dns = r.recommendedDns || {};
    const modemApply = r.modemApply || {};
    const modemInfo = r.modemInfo || {};
    const pdns = r.privateDns || {};
    const net = r.network || {};

    const lanB = lb.lanAvgMs >= 0 ? lb.lanAvgMs + ' ms' : '-';
    const lanA = la.lanAvgMs >= 0 ? la.lanAvgMs + ' ms' : '-';
    const wanB = lb.wanAvgMs >= 0 ? lb.wanAvgMs + ' ms' : '-';
    const wanA = la.wanAvgMs >= 0 ? la.wanAvgMs + ' ms' : '-';

    const mini = $('turboMiniSummary');
    mini.classList.remove('hidden');
    if (modemApply.apiAutomated && modemApply.ok) {
      mini.className = 'alert alert-ok';
      mini.textContent = `✅ Modem doğrulandı • Ping: ${wanA} • En hızlı DNS: ${dns.name || 'Cloudflare'} (${state.bestDns1})`;
    } else {
      mini.className = 'alert alert-warn';
      mini.textContent = `⚠️ ${modemApply.message ? modemApply.message.split('\n')[0] : 'Modem ayarı uygulanmadı'} • En hızlı DNS: ${dns.name || 'Cloudflare'} (${dns.avgMs || '-'} ms)`;
    }

    $('beforeAfterGrid').innerHTML = `
      <div class="cmp-card">
        <div class="cmp-title">Modem (Wi-Fi) Gecikmesi</div>
        <div class="cmp-vals">${esc(lanB)} → ${esc(lanA)}</div>
        <div class="cmp-sub">Jitter: ${esc(la.lanJitterMs ?? '-')} ms</div>
      </div>
      <div class="cmp-card">
        <div class="cmp-title">İnternet Çıkış Pingi</div>
        <div class="cmp-vals">${esc(wanB)} → ${esc(wanA)}</div>
        <div class="cmp-sub">Kayıp: %${esc(la.wanLossPct ?? 0)}</div>
      </div>
      <div class="cmp-card">
        <div class="cmp-title">En Boş Kanal Önerisi</div>
        <div class="cmp-vals">2.4G: Knl ${esc(state.bestCh24)} • 5G: Knl ${esc(state.bestCh5)}</div>
        <div class="cmp-sub">${ch.ok ? esc(ch.summary) : 'Konum izniyle ölçülür'}</div>
      </div>
      <div class="cmp-card">
        <div class="cmp-title">En Hızlı DNS Kazananı</div>
        <div class="cmp-vals">${esc(dns.name || 'Cloudflare')} (${esc(state.bestDns1)})</div>
        <div class="cmp-sub">${dns.avgMs ? (dns.avgMs + ' ms ortalama yanıt') : 'Hazır'}</div>
      </div>
    `;

    const proofBox = $('turboModemProofBox');
    const proofHtml = buildModemProofHtml(modemApply);
    if (proofHtml) {
      proofBox.classList.remove('hidden');
      proofBox.innerHTML = proofHtml;
      renderModemProofCard(modemApply);
    } else {
      proofBox.classList.add('hidden');
    }

    const extraAdvice = [];
    if (pdns.active && pdns.serverName && r.recommendedDotHost && pdns.serverName !== r.recommendedDotHost) {
      extraAdvice.push(`Telefonunuzda şu an "${pdns.serverName}" Özel DNS aktif; testte "${r.recommendedDotHost}" (${state.bestDns1}) daha hızlı yanıt verdi.`);
    }
    if (net.band === '5 GHz' && net.linkSpeedMbps >= 400 && net.signalPct >= 80) {
      extraAdvice.push(`Wi-Fi bağlantınız ${net.linkSpeedMbps} Mbps (%${net.signalPct}) ile yüksek hızda; gerçek hat darboğazı yoksa gecikme/DNS/bufferbloat odaklanılır.`);
    }
    if (net.band === '5 GHz' && net.channel >= 52 && net.channel <= 144) {
      const modem5 = modemApply.telemetryAfter && modemApply.telemetryAfter.ch5;
      if (modemApply.ok && modem5 && modem5 < 52) {
        extraAdvice.push(`Modemin 5 GHz kanalı ${modem5}'ya geçirildi; telefonunuz hala Knl ${net.channel} önbelleğindeyse telefon Wi-Fi'ını 1 kez kapatıp açın.`);
      } else {
        extraAdvice.push(`Kanal ${net.channel} DFS radar kanalıdır; modemde ${state.bestCh5} (36/40/44/48) kanalına geçmek kopmaları azaltır.`);
      }
    }

    const notice = $('turboModemActionNotice');
    if (modemApply.apiAutomated && modemApply.ok) {
      $('turboResultBadge').textContent = modemApply.verified ? 'Modem Doğruladı ✓' : 'Modeme Uygulandı';
      $('turboResultBadge').className = 'pill pill-ok';
      notice.className = 'alert alert-ok';
      notice.innerHTML = '✅ ' + esc(modemApply.message)
        + (extraAdvice.length ? '<br/><br/>' + extraAdvice.map(esc).join('<br/>') : '');
    } else {
      $('turboResultBadge').textContent = modemApply.authRejected ? 'Şifre Doğrulaması Gerekli' : 'Modem İşlenmedi';
      $('turboResultBadge').className = 'pill pill-warn';
      notice.className = 'alert alert-warn';
      let extraAuthHint = '';
      if (modemApply.authRejected) {
        extraAuthHint = '<br/><br/>🔑 <strong>Çözüm:</strong> Kayıtlı şifre modeme uymadı. Aşağıdaki <em>Modem Arayüzünü Aç</em> butonundan 1 kez giriş yapmanız (otomatik kaydedilir) veya <strong>Modem</strong> sekmesinden şifreyi güncellemeniz yeterlidir.';
      } else if (modemApply.duplicateSession) {
        extraAuthHint = '<br/><br/>ℹ️ <strong>Bilgi:</strong> Modem arayüzünde başka bir oturum açık; tarayıcıdaki modem sekmesini kapatıp 5-10 sn sonra tekrar dokunun.';
      }
      notice.innerHTML = '⚠️ <strong>Modem yanıtı:</strong> '
        + (modemInfo.brandName ? `${esc(modemInfo.brandName)} algılandı. ` : '')
        + esc(modemApply.message || 'Modem sekmesinden şifrenizi 1 kez kaydedip test edin.')
        + extraAuthHint
        + (extraAdvice.length ? '<br/><br/>💡 ' + extraAdvice.map(esc).join('<br/>💡 ') : '');
    }
  }

  // ==================== KANALLAR & DNS & HIZ ====================

  function triggerChannelScan(activeScan) {
    if (!N) return;
    $('channelSummary').textContent = 'Çevredeki Wi-Fi kanalları taranıyor…';
    N.scanChannelsAsync(!!activeScan);
  }

  window.onModemTurboChannels = function (jsonStr) {
    try {
      const res = JSON.parse(jsonStr);
      state.channels = res;
      renderChannels(res);
    } catch (e) {
      toast('Kanal tarama hatası: ' + e.message);
    }
  };

  function renderChannels(res) {
    if (!res.ok) {
      $('channelSummary').textContent = res.error || 'Kanal taraması yapılamadı.';
      if (res.needsPermission) {
        $('permCard').classList.remove('hidden');
      }
      return;
    }
    state.bestCh24 = res.bestChannel24 || 6;
    state.bestCh5 = res.bestChannel5 || 36;

    $('channelSummary').textContent = `${res.summary} (Toplam ${res.totalNeighbors} komşu ağ tespit edildi)`;
    $('best24Pill').textContent = `Önerilen: Kanal ${state.bestCh24}`;
    $('best5Pill').textContent = `Önerilen: Kanal ${state.bestCh5}`;

    const bars24 = res.bars24 || [];
    $('bars24Chart').innerHTML = bars24.map((b) => {
      const h = Math.max(8, Math.min(100, b.congestionPct || 8));
      const color = b.isRecommended ? '#10b981' : (b.isCurrent ? '#f59e0b' : (b.congestionPct > 55 ? '#ef4444' : '#38bdf8'));
      const cls = b.isRecommended ? 'rec' : (b.isCurrent ? 'cur' : '');
      return `
        <div class="ch-col" title="Kanal ${b.channel}: %${b.congestionPct} yoğun (${b.apCount} ağ)">
          <div class="ch-bar-wrap">
            <div class="ch-bar" style="height:${h}%;background:${color}"></div>
          </div>
          <span class="ch-lbl ${cls}">${b.channel}</span>
        </div>`;
    }).join('');

    const bars5 = res.bars5 || [];
    $('bars5Chart').innerHTML = bars5.map((b) => {
      const h = Math.max(8, Math.min(100, b.congestionPct || 8));
      const color = b.isRecommended ? '#10b981' : (b.isCurrent ? '#f59e0b' : (b.isDfs ? '#64748b' : '#38bdf8'));
      const cls = b.isRecommended ? 'rec' : (b.isCurrent ? 'cur' : '');
      return `
        <div class="ch-col" title="Kanal ${b.channel}: %${b.congestionPct} yoğun">
          <div class="ch-bar-wrap">
            <div class="ch-bar" style="height:${h}%;background:${color}"></div>
          </div>
          <span class="ch-lbl ${cls}">${b.channel}</span>
        </div>`;
    }).join('');

    const nbs = res.neighbors || [];
    $('neighborToggleWrap').classList.toggle('hidden', nbs.length === 0);
    $('neighborCountLabel').textContent = String(nbs.length);
    $('neighborsList').innerHTML = nbs.map((n) => `
      <div class="list-row row-between">
        <div>
          <strong>${n.isCurrent ? '📶 ' : ''}${esc(n.ssid)}</strong>
          <div class="muted small">${esc(n.band)} • Kanal ${esc(n.channel)} • ${esc(n.widthMhz)} MHz</div>
        </div>
        <span class="pill ${n.rssi > -65 ? 'pill-warn' : 'pill-muted'}">${esc(n.rssi)} dBm</span>
      </div>`).join('');
  }

  window.onModemTurboDnsResult = function (jsonStr) {
    try {
      const res = JSON.parse(jsonStr);
      state.dnsBench = res;
      renderDnsBench(res);
    } catch (e) {
      toast('DNS test hatası');
    }
  };

  function renderDnsBench(res) {
    const list = res.results || [];
    if (res.recommended && res.recommended.primary) {
      state.bestDns1 = res.recommended.primary;
      state.bestDns2 = res.recommended.secondary || '1.0.0.1';
    }
    $('dnsBenchList').innerHTML = list.map((d, idx) => `
      <div class="list-row">
        <div class="row-between">
          <div>
            <strong>${idx === 0 && d.reachable ? '🏆 ' : ''}${esc(d.name)}</strong>
            <div class="muted small">${esc(d.primary)} / ${esc(d.secondary)} • ${esc(d.tag)}</div>
          </div>
          <span class="pill ${d.reachable ? (idx === 0 ? 'pill-ok' : 'pill-sky') : 'pill-danger'}">
            ${d.reachable ? (d.avgMs + ' ms') : 'Erişilemedi'}
          </span>
        </div>
        ${d.id !== 'isp' && d.reachable ? `
          <div class="btn-row" style="margin-top:8px">
            <button class="btn btn-ghost btn-sm flex-1" type="button" onclick="window.__applyPrivateDns('${esc(d.primary)}')">🛡️ Telefonda Özel DNS Yap</button>
            <button class="btn btn-ghost btn-sm" type="button" onclick="window.__copyVal('${esc(d.primary)}')">📋 Kopyala</button>
          </div>` : ''}
      </div>`).join('');
  }

  window.__applyPrivateDns = function (ip) {
    if (!N) return;
    N.prepareAndOpenPrivateDns(ip);
    toast('Özel DNS adresi panoya kopyalandı! Açılan ayardan yapıştırın.');
  };

  window.__copyVal = function (val) {
    if (N) N.copyText(val);
    toast(val + ' kopyalandı');
  };

  window.onModemTurboLatency = function (jsonStr) {
    try {
      const l = JSON.parse(jsonStr);
      const box = $('latencySplitBox');
      box.classList.remove('hidden');
      box.innerHTML = `
        <div class="row-between">
          <strong>LAN (Modem): ${l.lanAvgMs >= 0 ? l.lanAvgMs + ' ms' : '-'}</strong>
          <strong>WAN (İnternet): ${l.wanAvgMs >= 0 ? l.wanAvgMs + ' ms' : '-'}</strong>
        </div>
        <div class="muted small" style="margin-top:5px">${esc(l.diagnosis)}</div>`;
    } catch (e) { }
  };

  window.onModemTurboSpeedProgress = function (phase, pct, detail) {
    const el = $('speedProgressLine');
    el.classList.remove('hidden');
    el.textContent = `%${pct} — ${detail}`;
  };

  window.onModemTurboSpeedResult = function (jsonStr) {
    $('btnRunSpeedTest').disabled = false;
    try {
      const s = JSON.parse(jsonStr);
      $('speedProgressLine').textContent = s.ok ? 'Ölçüm tamamlandı.' : ('Hata: ' + (s.error || 'Bilinmeyen'));
      $('spDown').textContent = s.downloadMbps > 0 ? `${s.downloadMbps} Mbps` : '-';
      $('spUp').textContent = s.uploadMbps > 0 ? `${s.uploadMbps} Mbps` : '-';
      $('spPing').textContent = s.idlePingMs > 0 ? `${s.idlePingMs} / ${s.loadedPingMs} ms` : '-';
      $('spBloat').textContent = s.bloatGrade ? `${s.bloatGrade} (+${s.bloatDeltaMs} ms)` : '-';
    } catch (e) { }
  };

  // ==================== MODEM KONTROL ====================

  function triggerModemDetect() {
    if (!N) return;
    $('modemBrandTitle').textContent = 'Modem Tanınıyor…';
    N.detectModemAsync();
  }

  window.onModemTurboDetected = function (jsonStr) {
    try {
      const m = JSON.parse(jsonStr);
      state.modem = m;
      renderModemInfo(m);
    } catch (e) { }
  };

  function renderModemInfo(m) {
    if (!m || !m.ok) {
      $('modemBrandTitle').textContent = 'Modem Bulunamadı';
      return;
    }
    $('modemBrandTitle').textContent = m.brandName || 'Modem';
    $('modemModelVal').textContent = m.modelName || '-';
    $('modemIspVal').textContent = m.ispHint || '-';
    $('modemUrlVal').textContent = m.gatewayUrl || '-';
    $('modemApiLevelVal').textContent = m.directApiSupport || '-';

    if (m.gatewayUrl && !$('inModemUrl').value) $('inModemUrl').value = m.gatewayUrl;
    const savedDrv = state.snap && state.snap.modemCreds && state.snap.modemCreds.brandDriver;
    if (m.driverId && (!savedDrv || savedDrv === 'generic')) {
      $('inModemDriver').value = m.driverId;
    }

    const hints = m.defaultCredsHints || [];
    const hintBox = $('modemHintsAlert');
    if (hints.length) {
      hintBox.classList.remove('hidden');
      hintBox.innerHTML = '<strong>Varsayılan Giriş İpuçları:</strong><br/>' + hints.map(esc).join('<br/>');
    }
  }

  function buildModemProofHtml(r) {
    if (!r) return '';
    const tel = r.telemetryAfter || r.telemetry;
    const items = Array.isArray(r.proofItems) ? r.proofItems : [];
    if (!tel && !items.length) return '';

    const ts = r.proofTimestamp || (tel && tel.timestamp) || '';
    const modelLine = tel
      ? `${esc(tel.model || 'Modem')}${tel.firmware ? ' (' + esc(tel.firmware) + ')' : ''}`
      : 'Modem Kanıtı';

    let rowsHtml = '';
    if (items.length) {
      rowsHtml += items.map((it) => `
        <div class="proof-row">
          <div>
            <strong>${it.ok ? '✅' : '⚠️'} ${esc(it.label)}</strong>
            ${it.note ? `<div class="proof-note">${esc(it.note)}</div>` : ''}
          </div>
          <div class="proof-vals">${esc(it.before)} → ${esc(it.after)}</div>
        </div>`).join('');
    }
    if (tel) {
      const ch24 = tel.hasWlan
        ? (tel.auto24 ? `Oto (${tel.ch24 || '?'})` : `Knl ${tel.ch24 || '-'}`)
        : '-';
      const ch5 = tel.hasWlan
        ? ((tel.auto5 ? `Oto (${tel.ch5 || '?'})` : `Knl ${tel.ch5 || '-'}`) + (tel.dfs5 ? ' DFS' : ''))
        : '-';
      const lanDns = tel.hasLan
        ? (String(tel.dnsType || '').toLowerCase() === 'static' && tel.dns1
          ? `Static: ${tel.dns1}${tel.dns2 ? ' / ' + tel.dns2 : ''}`
          : `${tel.dnsType || 'Otomatik'}${tel.dns1 ? ' (' + tel.dns1 + ')' : ''}`)
        : '-';
      rowsHtml += `
        <div class="proof-row">
          <div><strong>2.4 GHz (Modemde Kayıtlı)</strong><div class="proof-note">${esc(tel.ssid24 || 'Ana Ağ')}</div></div>
          <div class="proof-vals">${esc(ch24)}</div>
        </div>
        <div class="proof-row">
          <div><strong>5 GHz (Modemde Kayıtlı)</strong><div class="proof-note">${esc(tel.ssid5 || 'Ana Ağ')}</div></div>
          <div class="proof-vals">${esc(ch5)}</div>
        </div>
        <div class="proof-row">
          <div><strong>Modem LAN DHCP DNS</strong></div>
          <div class="proof-vals">${esc(lanDns)}</div>
        </div>`;
      if (tel.wanIp || tel.activeClients != null) {
        rowsHtml += `
          <div class="proof-row">
            <div><strong>WAN IP &amp; Aktif Cihaz</strong><div class="proof-note">${esc(tel.wanEncap || 'Aktif Hat')}</div></div>
            <div class="proof-vals">${esc(tel.wanIp || '-')} • ${esc(tel.activeClients ?? '-')} cihaz</div>
          </div>`;
      }
    }

    return `
      <div class="proof-head">
        <div>
          <div class="eyebrow">CANLI MODEMDEN OKUNAN VERİ</div>
          <strong>🧾 ${modelLine}</strong>
        </div>
        <span class="pill ${r.ok !== false ? 'pill-ok' : 'pill-warn'}">${ts ? ('Saat ' + esc(ts)) : 'Doğrulandı'}</span>
      </div>
      ${rowsHtml}`;
  }

  function renderModemProofCard(r) {
    const html = buildModemProofHtml(r);
    const body = $('modemLiveProofBody');
    const ph = $('modemLivePlaceholder');
    if (html) {
      body.innerHTML = html;
      body.classList.remove('hidden');
      ph.classList.add('hidden');
    } else if (r && (r.message || r.error)) {
      body.classList.add('hidden');
      ph.classList.remove('hidden');
      ph.textContent = r.message || r.error;
    }
  }

  window.onModemTurboLoginTest = function (jsonStr) {
    $('btnTestSaveModem').disabled = false;
    try {
      const r = JSON.parse(jsonStr);
      const fb = $('modemTestFeedback');
      fb.classList.remove('hidden');
      fb.className = 'alert ' + (r.ok ? 'alert-ok' : 'alert-warn');
      fb.textContent = r.message || r.error || 'Test tamamlandı.';
      if (r.telemetry) renderModemProofCard(r);
      refreshQuickSnapshot();
    } catch (e) { }
  };

  window.onModemTurboLiveTelemetry = function (jsonStr) {
    $('btnReadModemLive').disabled = false;
    try {
      const r = JSON.parse(jsonStr);
      if (r.telemetry) {
        renderModemProofCard(r);
        toast('Modem ayarları canlı okundu ✓');
      } else {
        const ph = $('modemLivePlaceholder');
        ph.classList.remove('hidden');
        ph.textContent = r.message || 'Modem verisi okunamadı.';
        toast(r.message || 'Modem okunamadı', 4000);
      }
      refreshQuickSnapshot();
    } catch (e) { }
  };

  window.onModemTurboApplyResult = function (jsonStr) {
    $('btnApplyToModemNow').disabled = false;
    try {
      const r = JSON.parse(jsonStr);
      const box = $('modemApplyProofBox');
      box.classList.remove('hidden');
      box.className = 'alert ' + (r.ok ? 'alert-ok' : 'alert-warn');
      box.textContent = r.message || 'İşlem tamamlandı.';
      if (r.telemetry || (r.proofItems && r.proofItems.length)) {
        renderModemProofCard(r);
      }
      toast(r.ok ? 'Modemden doğrulandı ✓' : (r.message || 'Uygulanamadı'), 4200);
      refreshQuickSnapshot();
    } catch (e) { }
  };

  window.onModemTurboRebootResult = function (jsonStr) {
    $('btnRebootModem').disabled = false;
    try {
      const r = JSON.parse(jsonStr);
      const box = $('modemApplyProofBox');
      box.classList.remove('hidden');
      box.className = 'alert ' + (r.ok ? 'alert-ok' : 'alert-warn');
      box.textContent = r.message || 'Yeniden başlatma sonucu alındı.';
      toast(r.message || 'Yeniden başlatma sonucu alındı', 4500);
    } catch (e) { }
  };

  function openAssistantNow() {
    if (!N) return;
    const url = $('inModemUrl').value.trim() || (state.modem && state.modem.gatewayUrl) || 'http://192.168.1.1';
    const title = (state.modem && state.modem.brandName) ? `${state.modem.brandName} Paneli` : 'Modem Arayüzü';
    N.openModemWebAssistant(url, title, state.bestCh24, state.bestCh5, state.bestDns1, state.bestDns2);
  }

  // ==================== LAN CİHAZ TARAMASI ====================

  window.onModemTurboLanDevices = function (jsonStr) {
    $('btnScanLan').disabled = false;
    try {
      const r = JSON.parse(jsonStr);
      if (!r.ok) {
        $('lanScanSub').textContent = r.error || 'Tarama tamamlanamadı.';
        return;
      }
      $('lanScanSub').textContent = `${r.subnet} ağında ${r.count} aktif cihaz bulundu.`;
      const devs = r.devices || [];
      $('lanDevicesList').innerHTML = devs.map((d) => {
        const ico = d.type === 'router' ? '🌐'
          : d.type === 'apple' ? '📱'
          : d.type === 'tv' ? '📺'
          : d.type === 'pc' ? '💻'
          : d.type === 'camera' ? '📷'
          : '📡';
        return `
          <div class="list-row row-between">
            <div>
              <strong>${ico} ${esc(d.name)}</strong>
              <div class="muted small">${esc(d.ip)}${d.mac ? ' • ' + esc(d.mac) : ''}${d.vendor ? ' (' + esc(d.vendor) + ')' : ''}</div>
            </div>
            <span class="pill ${d.isGateway ? 'pill-ok' : 'pill-muted'}">${d.rttMs} ms</span>
          </div>`;
      }).join('');
    } catch (e) { }
  };

  // ==================== OLAY BAĞLANTILARI ====================

  function bindEvents() {
    document.querySelectorAll('.nav-item').forEach((b) => {
      b.addEventListener('click', () => switchTab(b.dataset.tab));
    });
    $('btnRefreshTop').addEventListener('click', () => {
      refreshQuickSnapshot();
      toast('Ağ verileri yenilendi');
    });
    $('btnGrantPerm').addEventListener('click', () => N && N.requestWifiPermissions());
    $('btnOneTapTurbo').addEventListener('click', startOneTapTurbo);
    $('btnRunQuickLatency').addEventListener('click', () => {
      if (!N) return;
      toast('LAN/WAN gecikmesi ölçülüyor…');
      N.measureLatencyAsync();
    });
    $('btnResultOpenWebAssist').addEventListener('click', openAssistantNow);
    $('btnResultOpenPrivateDns').addEventListener('click', () => {
      if (!N) return;
      N.prepareAndOpenPrivateDns(state.bestDns1);
      toast('Önerilen Özel DNS panoya kopyalandı, ağ ayarları açılıyor…');
    });
    $('btnResultQuickSpeed').addEventListener('click', () => {
      switchTab('tabAnalyze');
      setTimeout(() => {
        const el = $('speedMetricsGrid');
        if (el) el.scrollIntoView({ behavior: 'smooth', block: 'center' });
        $('btnRunSpeedTest').click();
      }, 120);
    });

    $('btnScanChannels').addEventListener('click', () => triggerChannelScan(true));
    $('btnBenchDns').addEventListener('click', () => {
      if (!N) return;
      $('dnsBenchList').innerHTML = '<div class="muted small">DNS sunucuları yarıştırılıyor…</div>';
      N.benchmarkDnsAsync();
    });
    $('btnRunSpeedTest').addEventListener('click', () => {
      if (!N) return;
      $('btnRunSpeedTest').disabled = true;
      $('speedProgressLine').classList.remove('hidden');
      $('speedProgressLine').textContent = 'Test başlatılıyor…';
      N.runSpeedTestAsync();
    });

    $('btnDetectModem').addEventListener('click', triggerModemDetect);
    $('btnTestSaveModem').addEventListener('click', () => {
      if (!N) return;
      const url = $('inModemUrl').value.trim() || 'http://192.168.1.1';
      const drv = $('inModemDriver').value;
      const u = $('inModemUser').value.trim() || 'admin';
      const p = $('inModemPass').value;
      $('btnTestSaveModem').disabled = true;
      const fb = $('modemTestFeedback');
      fb.classList.remove('hidden');
      fb.className = 'alert alert-info';
      fb.textContent = '⏳ Modem bağlantısı doğrulanıyor ve canlı veri okunuyor…';
      if (p && p.length > 0) {
        N.saveModemCredentials(url, drv, u, p);
      }
      N.testModemLoginAsync(url, drv, u, p);
    });
    $('btnReadModemLive').addEventListener('click', () => {
      if (!N) return;
      const url = $('inModemUrl').value.trim() || 'http://192.168.1.1';
      const drv = $('inModemDriver').value;
      const u = $('inModemUser').value.trim() || 'admin';
      const p = $('inModemPass').value;
      if (p && p.length > 0) {
        N.saveModemCredentials(url, drv, u, p);
      }
      $('btnReadModemLive').disabled = true;
      const ph = $('modemLivePlaceholder');
      ph.classList.remove('hidden');
      ph.textContent = '⏳ EX3501/modemden kanal, LAN DNS, WAN IP ve istemci bilgisi canlı okunuyor…';
      N.readModemLiveAsync(url, drv);
    });
    $('btnClearModemCreds').addEventListener('click', () => {
      if (!N) return;
      $('inModemPass').value = '';
      N.clearModemCredentials();
      toast('Kayıtlı modem kimliği silindi.');
    });
    $('btnApplyToModemNow').addEventListener('click', () => {
      if (!N) return;
      $('btnApplyToModemNow').disabled = true;
      const url = $('inModemUrl').value.trim() || 'http://192.168.1.1';
      const drv = $('inModemDriver').value;
      const u = $('inModemUser').value.trim() || 'admin';
      const p = $('inModemPass').value;
      if (p && p.length > 0) {
        N.saveModemCredentials(url, drv, u, p);
      }
      const box = $('modemApplyProofBox');
      box.classList.remove('hidden');
      box.className = 'alert alert-info';
      box.textContent = `⏳ 2.4G Knl ${state.bestCh24}, 5G Knl ${state.bestCh5} ve DNS ${state.bestDns1} modeme yazılıp geri okunarak doğrulanıyor…`;
      N.applyModemSettingsAsync(url, drv, state.bestCh24, state.bestCh5, state.bestDns1, state.bestDns2, true, true);
    });
    $('btnOpenWebAssist').addEventListener('click', openAssistantNow);
    $('btnRebootModem').addEventListener('click', () => {
      if (!N) return;
      if (!confirm('Modem yeniden başlatılırsa evdeki internet bağlantısı 60-90 saniye kesilecektir. Devam edilsin mi?')) return;
      $('btnRebootModem').disabled = true;
      const url = $('inModemUrl').value.trim() || 'http://192.168.1.1';
      const drv = $('inModemDriver').value;
      const u = $('inModemUser').value.trim() || 'admin';
      const p = $('inModemPass').value;
      if (p && p.length > 0) {
        N.saveModemCredentials(url, drv, u, p);
      }
      N.rebootModemAsync(url, drv);
    });
    $('btnScanLan').addEventListener('click', () => {
      if (!N) return;
      $('btnScanLan').disabled = true;
      $('lanScanSub').textContent = 'Ev ağı (/24) taranıyor, birkaç saniye sürebilir…';
      N.scanLanDevicesAsync();
    });
  }

  function renderMockPreview() {
    renderSnapshot({
      network: {
        connectedWifi: true, canScanChannels: true, transportLabel: 'Wi-Fi',
        ssid: 'Ev-Fiber-Önizleme', band: '5 GHz', channel: 36, rssiDbm: -54, signalPct: 75,
        linkSpeedMbps: 433, gatewayIp: '192.168.1.1', localIp: '192.168.1.42',
        hints: [{ level: 'ok', title: 'Web Önizleme Modu', detail: 'Gerçek cihaz ölçümleri Android APK üzerinde ModemTurboNative ile çalışır.' }]
      },
      privateDns: { active: false },
      modemCreds: { hasCredentials: false },
      logs: []
    });
  }

  window.onModemTurboPermResult = refreshQuickSnapshot;
  window.onModemTurboStateRefresh = refreshQuickSnapshot;

  document.addEventListener('DOMContentLoaded', () => {
    bindEvents();
    refreshQuickSnapshot();
    if (N) {
      N.detectModemAsync();
    }
  });
})();
