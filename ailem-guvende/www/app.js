(function () {
  const N = window.AilemNative || null;
  let state = null;
  let activeTab = 'lock';
  let selectedRole = 'master';
  let userManuallyPickedRole = false;
  let selectedTargetId = 'ALL';
  let lastAppsRenderKey = '';
  let pollTick = 0;
  let toastTimer = null;

  let setupNumericKbd = false;
  let gateNumericManual = null;
  let chgOldNumericManual = null;
  let chgNewNumericKbd = false;
  let appPinNumericKbd = false;
  let modalNumericMode = false;
  let modalOnConfirm = null;

  const $ = (id) => document.getElementById(id);

  function applyKbdInputMode(el, numeric, masked = true, toggleBtn = null) {
    if (!el) return;
    const wantType = numeric ? 'tel' : (masked ? 'password' : 'text');
    const hadMask = el.classList.contains('pin-masked');
    const wantMask = !!(numeric && masked);
    if (el.type !== wantType || hadMask !== wantMask) {
      const wasFocused = document.activeElement === el;
      const val = el.value;
      el.type = wantType;
      if (numeric) {
        el.setAttribute('inputmode', 'numeric');
        el.setAttribute('pattern', '[0-9]*');
      } else {
        el.removeAttribute('inputmode');
        el.removeAttribute('pattern');
      }
      el.classList.toggle('pin-masked', wantMask);
      el.value = val;
      if (wasFocused) {
        try { el.blur(); setTimeout(() => el.focus(), 40); } catch (e) { }
      }
    }
    if (toggleBtn) {
      toggleBtn.textContent = numeric ? '🔢 Rakam (Harfe Geç)' : '⌨️ Harf/Rakam (Rakama Geç)';
      toggleBtn.classList.toggle('active', !!numeric);
    }
  }

  function openPinPromptModal(title, message, onConfirm) {
    const modal = $('pinPromptModal');
    if (!modal) return;
    $('pinModalTitle').textContent = title || 'Ana Yönetici Şifresi';
    $('pinModalMessage').textContent = message || '';
    $('pinModalInput').value = '';
    modalNumericMode = !!(state && state.masterPassNumericOnly);
    applyKbdInputMode($('pinModalInput'), modalNumericMode, true, $('btnModalKbdToggle'));
    modalOnConfirm = onConfirm;
    modal.classList.remove('hidden');
    setTimeout(() => { try { $('pinModalInput').focus(); } catch (e) { } }, 60);
  }

  function closePinPromptModal() {
    const modal = $('pinPromptModal');
    if (modal) modal.classList.add('hidden');
    modalOnConfirm = null;
  }

  function showToast(msg) {
    const el = $('toast');
    if (!el) return;
    el.textContent = msg;
    el.classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.add('hidden'), 3600);
  }

  function esc(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function formatDuration(sec) {
    if (sec < 0) return 'Süresiz';
    const h = Math.floor(sec / 3600);
    const m = Math.floor((sec % 3600) / 60);
    const s = sec % 60;
    if (h > 0) return `${h} sa ${m} dk`;
    if (m > 0) return `${m} dk ${s} sn`;
    return `${s} sn`;
  }

  function timeAgo(ts) {
    if (!ts) return 'Bilinmiyor';
    const diff = Math.max(0, Math.floor((Date.now() - ts) / 1000));
    if (diff < 60) return `${diff} sn önce`;
    if (diff < 3600) return `${Math.floor(diff / 60)} dk önce`;
    return `${Math.floor(diff / 3600)} sa önce`;
  }

  function loadState() {
    if (!N) return;
    try {
      state = JSON.parse(N.getDashboardState());
      render();
    } catch (e) {
      showToast('Durum okuma hatası: ' + e.message);
    }
  }

  function getLanMasters() {
    if (!state || !Array.isArray(state.lanMasters)) return [];
    return state.lanMasters;
  }

  function render() {
    if (!state) return;

    $('headerSub').textContent = `v${state.versionName || '1.0.0'} • ${state.deviceName || 'Cihaz'}`;
    ['viewSetup', 'viewMasterGate', 'viewTarget', 'viewMaster'].forEach((v) => $(v).classList.add('hidden'));

    const badge = $('roleBadge');
    if (!state.configured) {
      badge.textContent = 'Kurulum';
      badge.className = 'pill pill-sky';
      $('viewSetup').classList.remove('hidden');
      renderSetup();
      return;
    }

    if (state.role === 'master') {
      if (!state.masterSessionActive) {
        badge.textContent = 'Ana • Kilitli';
        badge.className = 'pill pill-warn';
        $('gateFamilyId').textContent = state.familyId || '-';
        $('gateDeviceName').textContent = state.deviceName || '-';
        $('viewMasterGate').classList.remove('hidden');
        renderMasterGate();
        return;
      }
      badge.textContent = 'Ana Cihaz';
      badge.className = 'pill pill-ok';
      $('viewMaster').classList.remove('hidden');
      renderMaster();
    } else {
      badge.textContent = state.screenLocked ? 'KİLİTLİ' : 'Hedef Cihaz';
      badge.className = state.screenLocked ? 'pill pill-danger' : 'pill pill-sky';
      $('viewTarget').classList.remove('hidden');
      renderTarget();
    }
  }

  function renderSetup() {
    const masters = getLanMasters();
    const hasMasterOnLan = masters.length > 0;
    const primaryMaster = hasMasterOnLan ? masters[0] : null;
    const isTv = !!state.isTvDevice;

    const discBox = $('discoveredMasterBox');
    const noMasterBox = $('noMasterNotice');
    const masterRoleBtn = $('pickRoleMaster');

    if (hasMasterOnLan && primaryMaster) {
      discBox.classList.remove('hidden');
      noMasterBox.classList.add('hidden');
      $('discMasterTitle').textContent = `${primaryMaster.deviceName || 'Ana Cihaz'} (${primaryMaster.ip})`;
      $('discMasterFamily').textContent = primaryMaster.familyId || 'Aile Ağı';
      $('discMasterMeta').textContent = `Model: ${primaryMaster.model || '-'} • Sürüm: v${primaryMaster.versionName || '1.0.0'}`;

      if (!$('lanPairDeviceName').value) {
        $('lanPairDeviceName').value = state.deviceName || (isTv ? 'Android TV' : 'Hedef Cihaz');
      }
      if (!$( 'setupFamilyInput' ).value && primaryMaster.familyId) {
        $('setupFamilyInput').value = primaryMaster.familyId;
      }

      // Ağda zaten Ana Cihaz varken ikinci cihaz Ana Cihaz olamaz (feragat edilir)
      selectedRole = 'target';
      masterRoleBtn.disabled = true;
      masterRoleBtn.classList.add('disabled-role');
      $('pickRoleMasterTitle').textContent = 'Ana Cihaz (Devre Dışı)';
      $('pickRoleMasterSub').textContent = `Ağda zaten ${primaryMaster.deviceName} var — feragat edildi`;

      // Devam eden veya sonuçlanan eşleşme durumunu göster
      const out = state.outboundPairState || {};
      const pendBox = $('lanPairPendingBox');
      if (out.active || out.status === 'rejected' || out.status === 'error') {
        pendBox.classList.remove('hidden');
        $('lanPairStatusText').textContent = out.message || 'Ana cihazdan onay bekleniyor…';
        $('lanPairPinDisplay').textContent = out.pairPin ? `KOD: ${out.pairPin}` : '';
        $('btnRequestLanPair').disabled = !!out.active;
      } else {
        pendBox.classList.add('hidden');
        $('btnRequestLanPair').disabled = false;
      }
    } else {
      discBox.classList.add('hidden');
      noMasterBox.classList.remove('hidden');
      masterRoleBtn.disabled = false;
      masterRoleBtn.classList.remove('disabled-role');
      $('pickRoleMasterTitle').textContent = 'Ana Cihaz (Yönetici)';
      $('pickRoleMasterSub').textContent = 'İlk kurulum cihazı: şifre ile yönetir';

      if (!userManuallyPickedRole) {
        selectedRole = isTv ? 'target' : 'master';
      }
    }

    syncRoleUi();
  }

  function syncRoleUi() {
    $('pickRoleMaster').classList.toggle('active', selectedRole === 'master');
    $('pickRoleTarget').classList.toggle('active', selectedRole === 'target');

    const hasMasterOnLan = getLanMasters().length > 0;
    const isMaster = selectedRole === 'master';

    if (isMaster) {
      $('setupMasterNotice').innerHTML =
        '<strong>Başlangıç Şifresi Zorunludur:</strong> Bu şifre girilmedikçe Ana Cihaz yetkisi açılmaz. Sonraki cihazlar bu cihazı ağda otomatik görecektir.';
      $('setupFamLabel').textContent = 'Aile Eşleştirme Kodu (Boş bırakılırsa otomatik üretilir)';
      $('setupPass1Label').textContent = 'Başlangıç Ana Şifresi (En az 4 karakter)';
      $('setupPass2Field').classList.remove('hidden');
      $('manualSetupForm').classList.remove('hidden');
    } else {
      if (hasMasterOnLan) {
        $('setupMasterNotice').innerHTML =
          '<strong>İsterseniz Şifresiz (Yukarıdaki Tek Tıkla)</strong> bağlanabilir veya elle Ana Şifre girerek Hedef Cihaz kurulumunu tamamlayabilirsiniz.';
      } else {
        $('setupMasterNotice').innerHTML =
          '<strong>Hedef Cihaz Kurulumu:</strong> Ana Cihazda belirlenen Aile Kodunu ve Ana Şifreyi girin (Aynı Wi-Fi\'daysanız yukarıdan "Ağı Tara" ile şifresiz de bağlanabilirsiniz).';
      }
      $('setupFamLabel').textContent = 'Ana Cihazdaki Aile / Eşleştirme Kodu';
      $('setupPass1Label').textContent = 'Ana Cihazda Belirlenen Şifre (Elle Bağlanacaksanız)';
      $('setupPass2Field').classList.add('hidden');
      $('manualSetupForm').classList.remove('hidden');
    }
  }

  function renderMasterGate() {
    const useNum = gateNumericManual !== null ? gateNumericManual : !!(state && state.masterPassNumericOnly);
    applyKbdInputMode($('gatePasswordInput'), useNum, true, $('btnGateKbdToggle'));

    const reqs = state.inboundPairRequests || [];
    const notice = $('gatePairNotice');
    if (reqs.length > 0) {
      notice.classList.remove('hidden');
      notice.innerHTML = `🔔 <strong>${reqs.length} yeni cihaz</strong> (${esc(reqs[0].deviceName)}) Hedef Cihaz olarak bağlanmak için onay bekliyor. Onaylamak için Ana Şifrenizi girin.`;
    } else {
      notice.classList.add('hidden');
    }

    const otherMasters = getLanMasters();
    const dupBox = $('gateDuplicateMasterBox');
    if (otherMasters.length > 0) {
      const m = otherMasters[0];
      dupBox.classList.remove('hidden');
      $('gateDuplicateMasterText').textContent =
        `Ağda "${m.deviceName}" (${m.ip}) zaten Ana Cihaz olarak görünüyor. İki yönetici olmamalı; yukarıya bu cihazın şifresini yazıp aşağıdaki butonla Hedef Cihaza çevirebilirsiniz.`;
    } else {
      dupBox.classList.add('hidden');
    }
  }

  function renderTarget() {
    const h = state.health || {};
    $('targetMyTitle').textContent = `${state.deviceName || 'Hedef Cihaz'} (${h.deviceOwner ? 'Tam Yetkili Mod' : 'Standart Mod'})`;
    $('targetHealthRing').textContent = `%${h.score || 0}`;

    const banner = $('targetModeBanner');
    if (h.deviceOwner) {
      banner.className = 'alert alert-ok';
      banner.innerHTML = '<strong>Tam Yetkili Koruma Aktif:</strong> Bu cihaz yalnızca yönetilen <strong>Hedef Cihazdır</strong>; uygulama kesinlikle silinemez ve planlı APK güncellemeleri sessiz yüklenir.';
    } else if (h.deviceAdmin && h.accessibility && h.overlay) {
      banner.className = 'alert alert-info';
      banner.innerHTML = '<strong>Standart Silme Koruması Aktif:</strong> Bu cihaz yönetilen <strong>Hedef Cihazdır</strong>. Kilit/silme koruma yetkileri açık; kesin silinmezlik için aşağıdan Cihaz Sahibi kurabilirsiniz.';
    } else {
      banner.className = 'alert alert-warn';
      banner.innerHTML = '<strong>Eksik Koruma Yetkileri Var!</strong> Bu cihaz <strong>Hedef Cihazdır</strong>; kilitleme ve silme koruması için aşağıdaki yetkileri etkinleştirin.';
    }

    const maint = $('targetMaintBanner');
    if (state.maintenanceActive) {
      maint.classList.remove('hidden');
      maint.textContent = `Yönetici Bakım İzni Açık (${formatDuration(state.maintenanceRemainingSec)} kaldı) — Ayarları düzenleyebilirsiniz.`;
      $('btnTargetMaintToggle').textContent = 'Korumayı Şimdi Kilitle';
    } else {
      maint.classList.add('hidden');
      $('btnTargetMaintToggle').textContent = 'Yönetici Bakım İzni (Şifre)';
    }

    $('ownerStatePill').textContent = h.deviceOwner ? 'Aktif' : 'Kurulmadı';
    $('ownerStatePill').className = h.deviceOwner ? 'pill pill-ok' : 'pill pill-warn';
    $('adbCmdBox').textContent = state.adbDeviceOwnerCommand || '';

    const perms = [
      { key: 'deviceAdmin', title: 'Cihaz Yöneticisi Yetkisi (Kilit & Koruma)', desc: 'Sadece ekran kilitleme/silme engeli yetkisidir (Ana Cihaz yapmaz)', fn: () => N.requestDeviceAdmin() },
      {
        key: 'accessibility',
        title: (h.accessibilityInSettings && !h.accessibility)
          ? 'Erişilebilirlik Servisi (Android Bağlamadı!)'
          : 'Erişilebilirlik Servisi',
        desc: (h.accessibilityInSettings && !h.accessibility)
          ? 'Ayarda açık görünüyor ama Android servisi çalıştırmıyor — Uygulama Bilgisi > ⋮ > Kısıtlı ayarlara izin ver deyip kapat-aç yapın'
          : 'Ayarları koruma, uygulama kilitleme & 3 sn oto-güncelleme',
        fn: () => N.openAccessibilitySettings()
      },
      { key: 'overlay', title: 'Üstte Gösterme (Overlay)', desc: 'Kilit ve şifre penceresi gösterimi', fn: () => N.requestOverlayPermission() },
      { key: 'usageStats', title: 'Kullanım İstatistikleri', desc: 'Günlük kota ve yedek kilit kontrolü', fn: () => N.requestUsageStatsPermission() },
      { key: 'batteryExempt', title: 'Pil Optimizasyonu Muafiyeti', desc: h.hasBattery === false ? 'Fişli TV/Box cihazda pil yok (otomatik tam)' : 'Arka planda kesintisiz çalışma', fn: () => N.requestBatteryExemption(), autoOk: h.hasBattery === false },
      { key: 'allFilesAccess', title: 'Tüm Dosyalara Erişim', desc: 'Ortak talimat.json klasörünü izleme', fn: () => N.requestAllFilesPermission() },
      { key: 'canInstallApk', title: 'APK Yükleme İzni', desc: 'Uzaktan sürüm güncellemesi için', fn: () => N.requestInstallPermission() },
      { key: 'notifications', title: 'Bildirim İzni', desc: 'Kilit ve uyarı bildirimleri için', fn: () => N.requestNotificationPermission() }
    ];

    const list = $('permList');
    list.innerHTML = '';
    perms.forEach((p) => {
      const ok = !!h[p.key];
      const autoOk = !ok && !!p.autoOk;
      const div = document.createElement('div');
      div.className = 'perm-item';
      div.innerHTML = `
        <div>
          <strong>${esc(p.title)}</strong>
          <div class="muted small">${esc(p.desc)}</div>
        </div>
        <div>
          ${ok
            ? '<span class="pill pill-ok">Aktif</span>'
            : (autoOk
              ? '<span class="pill pill-ok">Fişli / Oto</span>'
              : '<button type="button" class="btn btn-primary btn-sm">Etkinleştir</button>')}
        </div>`;
      if (!ok && !autoOk) {
        div.querySelector('button').onclick = p.fn;
      }
      list.appendChild(div);
    });

    const helpBox = $('targetRestrictedSettingsHelp');
    if (helpBox) {
      const allMainOk = !!(h.accessibility && h.overlay && (h.batteryExempt || h.hasBattery === false));
      helpBox.classList.toggle('hidden', allMainOk);
    }

    const conn = state.connectionConfig || {};
    $('targetCmdPath').textContent = conn.localCommandPath || '-';
    $('targetLocalIp').textContent = conn.localIp || 'Wi-Fi bağlı değil';
    $('targetFamilyId').textContent = state.familyId || '-';
    const otaParts = [state.lastUpdateStatus || '-'];
    if (state.accessibilityConnected === false) {
      otaParts.push(state.accessibilityInSettings
        ? '⚠️ Erişilebilirlik ayarda açık ama Android bağlamadı (oto-onay çalışmaz)'
        : '⚠️ Erişilebilirlik bağlı değil (oto-onay için açın)');
    } else if (state.otaDiagnostic) {
      otaParts.push(state.otaDiagnostic);
    }
    $('targetOtaStatus').textContent = otaParts.join(' • ');

    renderLogs($('targetLogs'), state.tamperLogs || []);
  }

  function renderMaster() {
    // 1) Bekleyen LAN Eşleşme İstekleri (TV / Yeni Telefon onayı)
    const reqs = state.inboundPairRequests || [];
    const reqBox = $('inboundPairRequestsBox');
    const reqList = $('inboundPairRequestsList');
    if (reqs.length > 0) {
      reqBox.classList.remove('hidden');
      reqList.innerHTML = '';
      reqs.forEach((r) => {
        const row = document.createElement('div');
        row.className = 'perm-item';
        row.style.flexDirection = 'column';
        row.style.alignItems = 'stretch';
        row.innerHTML = `
          <div class="row-between">
            <div>
              <strong>📱 ${esc(r.deviceName)}</strong>
              <div class="muted small">${esc(r.model)} • ${esc(r.ip)}</div>
            </div>
            <span class="pill pill-sky" style="font-size:13px">Doğrulama: ${esc(r.pairPin)}</span>
          </div>
          <div class="btn-row">
            <button type="button" class="btn btn-primary btn-sm flex-1 act-approve">✅ Onayla ve Hedef Yap</button>
            <button type="button" class="btn btn-danger-soft btn-sm act-reject">Reddet</button>
          </div>`;
        row.querySelector('.act-approve').onclick = () => {
          const res = JSON.parse(N.approvePairRequest(r.requestId));
          showToast(res.ok ? `${r.deviceName} Hedef Cihaz olarak onaylandı!` : (res.error || 'Onay hatası'));
          setTimeout(() => { N.refreshTargetsNow(); loadState(); }, 1000);
        };
        row.querySelector('.act-reject').onclick = () => {
          N.rejectPairRequest(r.requestId);
          loadState();
        };
        reqList.appendChild(row);
      });
    } else {
      reqBox.classList.add('hidden');
    }

    // 2) Ağda başka Ana Cihaz varsa uyar ("İki horoz olmaz")
    const otherMasters = getLanMasters();
    const conflictBanner = $('masterConflictBanner');
    if (otherMasters.length > 0) {
      const m = otherMasters[0];
      conflictBanner.classList.remove('hidden');
      $('masterConflictText').textContent =
        `Ağda "${m.deviceName}" (${m.ip}) de Ana Cihaz görünüyor. Bir cihazı Hedef Cihaza çevirin.`;
    } else {
      conflictBanner.classList.add('hidden');
    }

    // 3) Hedef Cihaz Seçici & Durum (en son aktif olan üstte)
    const targets = [...(state.pairedTargets || [])].sort((a, b) => (b.lastSeenAt || 0) - (a.lastSeenAt || 0));
    const sel = $('masterTargetSelect');
    const prevVal = selectedTargetId;
    sel.innerHTML = `<option value="ALL">Tüm Eşleşen Hedef Cihazlar (${targets.length})</option>`;
    targets.forEach((t) => {
      const opt = document.createElement('option');
      opt.value = t.deviceId;
      const ipTag = t.localIp ? ` • ${t.localIp}` : '';
      const shortId = (t.deviceId || '').slice(0, 4);
      const permTag = t.isDeviceOwner ? 'Tam Koruma Yetkili' : (t.isAdminActive ? 'Yetkiler Aktif' : 'Yetki Eksik');
      opt.textContent = `${t.deviceName || t.model || 'Hedef'}${ipTag} (${permTag} • ${timeAgo(t.lastSeenAt)} • #${shortId})`;
      sel.appendChild(opt);
    });
    if ([...sel.options].some((o) => o.value === prevVal)) {
      sel.value = prevVal;
    } else {
      sel.value = 'ALL';
    }
    selectedTargetId = sel.value;

    const currentTarget = targets.find((t) => t.deviceId === selectedTargetId) || targets[0] || null;
    const statusGrid = $('selectedTargetStatus');
    const missingBar = $('targetMissingPermsBar');
    const manageBar = $('targetManageBar');
    const editPanel = $('targetEditPanel');
    const delBox = $('targetDeleteConfirmBox');
    if (!currentTarget) {
      missingBar.classList.add('hidden');
      manageBar.classList.add('hidden');
      editPanel.classList.add('hidden');
      delBox.classList.add('hidden');
      manageBar.dataset.tid = '';
      statusGrid.innerHTML = `
        <div class="stat-box" style="grid-column:span 2">
          <small>Durum</small>
          <strong>Henüz hedef cihaz raporu gelmedi. Diğer cihazda uygulamayı açtığınızda bu cihazı otomatik görecektir; aynı ağda değilseniz "Eşleştirme Kodu"nu kullanın.</strong>
        </div>`;
      if ($('audioLiveBadge')) {
        $('audioLiveBadge').className = 'pill pill-muted';
        $('audioLiveBadge').textContent = 'Hedef Bekleniyor';
      }
      if (!$('adbTargetIp').dataset.dirty && !$('adbTargetIp').value) {
        const lanTarget = (state.lanPeers || []).find((p) => p.role === 'target');
        if (lanTarget && lanTarget.ip) $('adbTargetIp').value = lanTarget.ip;
      }
    } else {
      manageBar.classList.remove('hidden');
      manageBar.dataset.tid = currentTarget.deviceId;
      manageBar.dataset.tname = currentTarget.deviceName || currentTarget.model || 'Hedef';
      manageBar.dataset.tip = currentTarget.localIp || '';
      manageBar.dataset.tseen = timeAgo(currentTarget.lastSeenAt);
      if (editPanel.dataset.loadedTid !== currentTarget.deviceId) {
        editPanel.dataset.loadedTid = currentTarget.deviceId;
        $('editTargetNameInput').value = currentTarget.deviceName || '';
        $('editTargetIpInput').value = currentTarget.localIp || '';
        $('targetRepairResult').className = 'alert hidden';
        delBox.classList.add('hidden');
      }

      const h = currentTarget.health || {};
      const lockTxt = currentTarget.screenLocked
        ? `KİLİTLİ (${formatDuration(currentTarget.lockRemainingSec)})`
        : (currentTarget.inSleepSchedule ? 'Uyku Kilidi' : 'Açık');
      const audioPol = currentTarget.audioPolicy || {};
      const audioMode = audioPol.mode || 'none';
      const audioMax = Number.isFinite(audioPol.maxVolumePct)
        ? audioPol.maxVolumePct
        : (audioMode === 'mute' ? 0 : 100);
      const effectiveAudioPct = audioMode === 'mute' ? 0 : (audioMode === 'none' ? 100 : audioMax);
      const curMusicPct = (typeof currentTarget.currentMusicVolumePct === 'number' && currentTarget.currentMusicVolumePct >= 0)
        ? currentTarget.currentMusicVolumePct
        : null;
      const curVolTxt = curMusicPct !== null ? `%${curMusicPct}` : '?';
      const audioStatTxt = audioMode === 'mute'
        ? `🔇 Sessiz (Medya: ${curVolTxt})`
        : (audioMode === 'limit' ? `🔉 Ses Sınırı %${audioMax} (Medya: ${curVolTxt})` : `🔊 Ses Serbest (Medya: ${curVolTxt})`);

      const allBanner = targets.length > 1
        ? `<div class="stat-box" style="grid-column:span 2">
             <small>Kayıtlı Hedefler (${targets.length} cihaz — eskisini 🗑️ ile silebilir, yenisini seçip ✏️/🔧 düzeltebilirsiniz)</small>
             <div class="btn-row" style="margin-top:6px;flex-wrap:wrap;gap:6px">
               ${targets.map((t) => {
                 const sid = (t.deviceId || '').slice(0, 4);
                 const activeCls = t.deviceId === currentTarget.deviceId ? 'btn-secondary' : 'btn-ghost';
                 return `<div style="display:inline-flex;gap:4px;align-items:center">
                   <button type="button" class="btn ${activeCls} btn-sm act-pick-tgt" data-tid="${esc(t.deviceId)}">${esc(t.deviceName || 'Hedef')} (${esc(t.localIp || 'İnternet')} • ${esc(timeAgo(t.lastSeenAt))} • #${esc(sid)})</button>
                   <button type="button" class="btn btn-danger-soft btn-sm act-del-tgt" data-tid="${esc(t.deviceId)}" data-tname="${esc(t.deviceName || 'Hedef')}" data-tip="${esc(t.localIp || '')}" data-tseen="${esc(timeAgo(t.lastSeenAt))}" title="Bu kaydı sil">🗑️</button>
                 </div>`;
               }).join('')}
             </div>
           </div>`
        : '';
      const permHealthLabel = currentTarget.isDeviceOwner
        ? 'Tam Koruma (Cihaz Sahibi)'
        : (currentTarget.isAdminActive ? 'Koruma Yetkileri Verildi' : 'Koruma Yetkisi Eksik');
      statusGrid.innerHTML = allBanner + `
        <div class="stat-box"><small>Kilit &amp; Ses (${esc(currentTarget.deviceName || 'Hedef')})</small><strong style="color:${currentTarget.screenLocked ? '#f87171' : '#34d399'}">${esc(lockTxt)} • ${esc(audioStatTxt)}</strong></div>
        <div class="stat-box"><small>Koruma Sağlığı (Hedef Yetkileri)</small><strong>%${h.score || 0} • ${permHealthLabel}</strong></div>
        <div class="stat-box"><small>Pil &amp; Sürüm</small><strong>${h.hasBattery === false ? 'Fişli TV' : `%${currentTarget.batteryPct ?? '?'} ${currentTarget.isCharging ? '⚡' : ''}`} • v${esc(currentTarget.versionName || '1.0')}</strong></div>
        <div class="stat-box"><small>Son Bağlantı &amp; IP</small><strong>${esc(currentTarget.lastChannel || '-')}${currentTarget.localIp ? ' • ' + esc(currentTarget.localIp) : ''} (${timeAgo(currentTarget.lastSeenAt)})</strong></div>
      `;
      statusGrid.querySelectorAll('.act-pick-tgt').forEach((btn) => {
        btn.onclick = () => {
          selectedTargetId = btn.dataset.tid;
          delete $('adbTargetIp').dataset.dirty;
          delete $('audioMaxSlider').dataset.dirty;
          delete editPanel.dataset.loadedTid;
          renderMaster();
        };
      });
      statusGrid.querySelectorAll('.act-del-tgt').forEach((btn) => {
        btn.onclick = () => {
          editPanel.classList.add('hidden');
          delBox.dataset.tid = btn.dataset.tid;
          $('targetDeleteConfirmText').textContent =
            `"${btn.dataset.tname}" (${btn.dataset.tip || 'İnternet'} • #${btn.dataset.tid.slice(0, 4)} • Son: ${btn.dataset.tseen}) kaydını listeden silmek istiyor musunuz?`;
          delBox.classList.remove('hidden');
        };
      });
      const keyMismatch = !!(currentTarget.keyCheck && state.keyCheck && currentTarget.keyCheck !== state.keyCheck);
      const missing = [];
      if (!h.deviceAdmin && !h.deviceOwner) missing.push('Cihaz Yöneticisi');
      if (!h.accessibility) {
        missing.push(h.accessibilityInSettings
          ? 'Erişilebilirlik (Ayarda açık ama Android bağlamamış — Kısıtlı Ayara izin verip kapat-aç yapın)'
          : 'Erişilebilirlik');
      }
      if (!h.overlay) missing.push('Üstte Gösterme');
      if (keyMismatch) {
        missingBar.classList.remove('hidden');
        $('targetMissingPermsText').textContent = `⚠️ ${currentTarget.deviceName || 'Hedef'} farklı şifre/anahtarla eşleşmiş görünüyor (komutlar bu yüzden çalışmayabilir). O cihazda "Ana Cihaza Bağlan" ile yeniden eşleştirin.`;
      } else if (missing.length > 0) {
        missingBar.classList.remove('hidden');
        $('targetMissingPermsText').textContent = `${currentTarget.deviceName || 'Hedef'} eksik kritik yetkiler: ${missing.join(', ')}.`;
      } else {
        missingBar.classList.add('hidden');
      }
      if (!$('adbTargetIp').dataset.dirty) {
        const lanMatch = (state.lanPeers || []).find((p) => p.deviceId && p.deviceId === currentTarget.deviceId);
        const autoIp = currentTarget.localIp || (lanMatch && lanMatch.ip) || '';
        if (autoIp) $('adbTargetIp').value = autoIp;
      }
      if (currentTarget.sleepSchedule && !$('sleepEnabled').dataset.dirty) {
        $('sleepEnabled').checked = !!currentTarget.sleepSchedule.enabled;
        $('sleepStart').value = currentTarget.sleepSchedule.startHHMM || '22:00';
        $('sleepEnd').value = currentTarget.sleepSchedule.endHHMM || '07:30';
      }
      const badge = $('audioLiveBadge');
      if (badge) {
        if (audioMode === 'mute') {
          badge.className = 'pill pill-danger';
          badge.textContent = `🔇 Sessiz (Medya: ${curVolTxt})`;
        } else if (audioMode === 'limit') {
          badge.className = 'pill pill-warn';
          badge.textContent = `🔉 Maks %${audioMax} (Medya: ${curVolTxt})`;
        } else {
          badge.className = 'pill pill-muted';
          badge.textContent = `🔊 Sınırsız (Medya: ${curVolTxt})`;
        }
      }
      if (!$('audioMaxSlider').dataset.dirty) {
        $('audioMaxSlider').value = String(effectiveAudioPct);
        $('audioSliderPctLabel').textContent = effectiveAudioPct <= 0
          ? 'Sessiz (%0)'
          : (effectiveAudioPct >= 100 ? 'Sınırsız (%100)' : `%${effectiveAudioPct}`);
        if (typeof audioPol.muteOnLock === 'boolean') {
          $('audioMuteOnLock').checked = audioPol.muteOnLock;
        }
        document.querySelectorAll('.audio-preset-btn').forEach((b) => {
          const ds = b.dataset || {};
          const raw = ds.pct ?? ds.vol ?? ds.max ?? ds.volume ?? ds.limit;
          const m = (b.textContent || '').match(/\d+/);
          const bpct = raw !== undefined && raw !== ''
            ? parseInt(raw, 10)
            : (ds.mode === 'mute' ? 0 : (ds.mode === 'none' ? 100 : (m ? parseInt(m[0], 10) : -1)));
          const match = (ds.mode && ds.mode === audioMode) || bpct === effectiveAudioPct;
          b.classList.toggle('active', !!match);
        });
      }
      if (currentTarget.lastUpdateStatus) {
        $('otaProgressBox').textContent = `Hedef OTA: ${currentTarget.lastUpdateStatus}`;
      }
    }
    const otaBox = $('otaProgressBox');
    if (otaBox) {
      const otaLines = [];
      if (state.accessibilityConnected === true) {
        otaLines.push('🟢 Bu cihazda Erişilebilirlik bağlı (3 sn oto-onay hazır)');
      } else if (state.accessibilityInSettings) {
        otaLines.push('🔴 Bu cihazda Erişilebilirlik ayarda açık görünüyor AMA Android bağlamamış — Uygulama Bilgisi > ⋮ > Kısıtlı ayarlara izin ver deyip Erişilebilirliği kapat-aç yapın');
      } else {
        otaLines.push('⚠️ Bu cihazda Erişilebilirlik kapalı (oto-onay için Ayarlardan açın)');
      }
      if (state.lastUpdateStatus) otaLines.push(`Bu cihaz OTA: ${state.lastUpdateStatus}`);
      if (state.otaDiagnostic) otaLines.push(`Tanı: ${state.otaDiagnostic}`);
      if (currentTarget && currentTarget.lastUpdateStatus) {
        otaLines.push(`Hedef OTA (${currentTarget.deviceName || 'Hedef'}): ${currentTarget.lastUpdateStatus}`);
      }
      if (currentTarget && currentTarget.permissionsHealth) {
        const th = currentTarget.permissionsHealth;
        if (!th.accessibility) {
          otaLines.push(th.accessibilityInSettings
            ? `🔴 Hedefte Erişilebilirlik ayarda açık AMA Android bağlamamış (${currentTarget.deviceName || 'Hedef'})`
            : `⚠️ Hedefte Erişilebilirlik bağlı değil (${currentTarget.deviceName || 'Hedef'})`);
        }
      }
      otaBox.innerHTML = '';
      otaLines.forEach((txt) => {
        const row = document.createElement('div');
        row.textContent = txt;
        otaBox.appendChild(row);
      });
      if (state.accessibilityConnected !== true && typeof N !== 'undefined' && N.openAccessibilitySettings) {
        const accBtn = document.createElement('button');
        accBtn.type = 'button';
        accBtn.className = 'btn btn-ghost btn-sm';
        accBtn.style.marginTop = '6px';
        accBtn.textContent = 'Bu Cihazda Erişilebilirlik Ayarını Aç';
        accBtn.onclick = () => N.openAccessibilitySettings();
        otaBox.appendChild(accBtn);
      }
    }

    renderAppsTab(currentTarget);
    renderConnectionTab();
    renderLogs($('masterTargetLogs'), (currentTarget && currentTarget.tamperLogs) || state.tamperLogs || []);
  }

  function renderAppsTab(targetObj) {
    const list = $('appsList');
    const q = ($('appSearchInput').value || '').trim().toLowerCase();
    const filter = $('appFilterSelect').value;

    const installed = targetObj && Array.isArray(targetObj.installedApps) ? targetObj.installedApps : [];
    const rules = targetObj && Array.isArray(targetObj.appLocks) ? targetObj.appLocks : [];
    const wl = new Set(targetObj && Array.isArray(targetObj.whitelistPackages) ? targetObj.whitelistPackages : []);

    $('targetAppsMeta').textContent = targetObj
      ? `${targetObj.deviceName || 'Hedef Cihaz'} • ${installed.length} uygulama`
      : 'Hedef cihaz raporu bekleniyor';

    if (!targetObj) {
      lastAppsRenderKey = '';
      list.innerHTML = '<div class="muted small">Hedef cihaz henüz bağlanmadı veya rapor göndermedi. Ana cihazın kendi uygulamaları karışmaması için yalnızca seçili hedef cihazın uygulamaları burada listelenir.</div>';
      return;
    }

    const ruleMap = new Map();
    rules.forEach((r) => ruleMap.set(r.packageName, r));

    const combined = [...installed];
    const seen = new Set(installed.map((x) => x.packageName));
    rules.forEach((r) => {
      if (!seen.has(r.packageName)) {
        combined.push({ packageName: r.packageName, appName: r.appName || r.packageName, isSystem: false });
      }
    });

    const filtered = combined.filter((app) => {
      const rule = ruleMap.get(app.packageName);
      const isLocked = !!(rule && rule.locked);
      const isWl = wl.has(app.packageName);
      if (filter === 'locked' && !isLocked) return false;
      if (filter === 'whitelist' && !isWl) return false;
      if (filter === 'user' && app.isSystem) return false;
      if (q && !(app.appName || '').toLowerCase().includes(q) && !app.packageName.toLowerCase().includes(q)) return false;
      return true;
    }).slice(0, 120);

    const getChosenAppAudioPct = () => {
      const cEl = $('appAudioCustomPctInput');
      const rawC = cEl ? (cEl.value || '').trim() : '';
      if (rawC !== '') {
        const parsed = parseInt(rawC, 10);
        if (!Number.isNaN(parsed)) return Math.max(0, Math.min(100, parsed));
      }
      const sEl = $('appAudioLimitSelect');
      const selV = parseInt((sEl && sEl.value) || '-1', 10);
      return Number.isNaN(selV) ? -1 : selV;
    };
    const chosenAppAudio = getChosenAppAudioPct();
    const renderKey = JSON.stringify({
      targetId: targetObj.deviceId || '',
      q, filter, chosenAppAudio,
      wl: [...wl].sort(),
      rules: rules.map((r) => [r.packageName, r.locked, r.tempUnlockUntilMs, r.dailyLimitMin, r.maxVolumePct ?? -1]),
      pkgs: filtered.map((a) => a.packageName)
    });
    if (renderKey === lastAppsRenderKey) return;
    lastAppsRenderKey = renderKey;

    list.innerHTML = '';
    if (filtered.length === 0) {
      list.innerHTML = installed.length === 0
        ? '<div class="muted small">Hedef cihazın uygulama listesi henüz gelmedi. Sağ üstteki "🔄 Uygulamaları Çek" düğmesine dokunun veya hedefte uygulamayı bir kez açın.</div>'
        : `<div class="muted small">Arama / filtreye uyan uygulama bulunamadı (hedef cihazda toplam ${installed.length} uygulama var).</div>`;
      return;
    }

    const quickLimitPct = chosenAppAudio > 0 ? chosenAppAudio : 30;
    const quickLimitText = chosenAppAudio === 0 ? '🔇 %0 Sessiz Uygula' : `🔉 %${quickLimitPct} Sınır`;
    const quickLimitVal = chosenAppAudio >= 0 ? chosenAppAudio : 30;

    filtered.forEach((app) => {
      const rule = ruleMap.get(app.packageName);
      const isLocked = !!(rule && rule.locked);
      const isWl = wl.has(app.packageName);
      const tempActive = rule && rule.tempUnlockUntilMs > Date.now();
      const appMaxVol = (rule && typeof rule.maxVolumePct === 'number') ? rule.maxVolumePct : -1;

      const item = document.createElement('div');
      item.className = 'app-item';

      let statusHtml = '<span class="pill pill-muted">Serbest</span>';
      if (isWl) statusHtml = '<span class="pill pill-sky">Muaf (Beyaz Liste)</span>';
      else if (tempActive) statusHtml = '<span class="pill pill-warn">Geçici Çözüldü</span>';
      else if (isLocked) statusHtml = `<span class="pill pill-danger">Şifreli${rule.hasCustomPin ? ' (Özel PIN)' : ''}</span>`;

      let audioBadgeHtml = '';
      if (appMaxVol === 0) audioBadgeHtml = '<span class="pill pill-danger">🔇 Sessiz</span>';
      else if (appMaxVol > 0) audioBadgeHtml = `<span class="pill pill-warn">🔉 Maks %${appMaxVol}</span>`;

      const audioSubTxt = appMaxVol === 0
        ? ' • 🔇 Ses: Sessiz'
        : (appMaxVol > 0 ? ` • 🔉 Ses: Maks %${appMaxVol}` : '');
      const defaultRowNum = appMaxVol >= 0 ? appMaxVol : (chosenAppAudio >= 0 ? chosenAppAudio : 10);

      item.innerHTML = `
        <div class="row-between">
          <div>
            <strong>${esc(app.appName)}</strong>
            <div class="muted small">${esc(app.packageName)}${rule && rule.dailyLimitMin > 0 ? ` • Kota: ${rule.dailyLimitMin} dk/gün` : ''}${audioSubTxt}</div>
          </div>
          <div style="display:flex;gap:4px;flex-wrap:wrap;justify-content:flex-end">${statusHtml}${audioBadgeHtml}</div>
        </div>
        <div class="app-actions">
          ${isLocked
            ? `<button type="button" class="btn btn-primary btn-sm act-unlock-1tap">🔓 Tek Tuşla Şifreyi Çöz</button>
               <button type="button" class="btn btn-secondary btn-sm act-unlock-30">⏱ 30 dk Aç</button>`
            : `<button type="button" class="btn btn-danger-soft btn-sm act-lock">🔒 Şifrele</button>`}
          ${appMaxVol !== 0 ? `<button type="button" class="btn btn-secondary btn-sm act-app-mute">🔇 Sessiz</button>` : ''}
          <button type="button" class="btn btn-secondary btn-sm act-app-limit">${quickLimitText}</button>
          <button type="button" class="btn btn-ghost btn-sm act-app-audio-num">🎛️ % Yaz</button>
          ${appMaxVol >= 0 ? `<button type="button" class="btn btn-ghost btn-sm act-app-audio-clear">🔊 Sesi Aç</button>` : ''}
          <button type="button" class="btn btn-ghost btn-sm act-wl">${isWl ? 'Muafiyetten Çıkar' : '★ Muaf Yap (Beyaz Liste)'}</button>
        </div>
        <div class="app-audio-custom-row" style="display:none;gap:6px;align-items:center;margin-top:6px">
          <input type="number" min="0" max="100" step="1" class="app-audio-row-input" value="${defaultRowNum}" placeholder="0–100 (örn: 10)" style="max-width:155px" />
          <button type="button" class="btn btn-primary btn-sm act-app-audio-apply">✅ % Uygula</button>
        </div>
      `;

      const lockBtn = item.querySelector('.act-lock');
      if (lockBtn) {
        lockBtn.onclick = () => {
          const pin = ($('customAppPinInput').value || '').trim();
          const lim = parseInt($('appDailyLimitInput').value || '0', 10) || 0;
          const vol = getChosenAppAudioPct();
          sendCmd('SET_APP_LOCK', {
            packageName: app.packageName,
            appName: app.appName,
            locked: true,
            customPin: pin,
            dailyLimitMin: lim,
            maxVolumePct: vol
          }, `${app.appName} şifrelendi`);
        };
      }

      const u1 = item.querySelector('.act-unlock-1tap');
      if (u1) {
        u1.onclick = () => sendCmd('UNLOCK_APP_ONE_TAP', { packageName: app.packageName, tempMinutes: 0 }, `${app.appName} şifresi tek tuşla çözüldü`);
      }

      const u30 = item.querySelector('.act-unlock-30');
      if (u30) {
        u30.onclick = () => sendCmd('UNLOCK_APP_ONE_TAP', { packageName: app.packageName, tempMinutes: 30 }, `${app.appName} 30 dk serbest bırakıldı`);
      }

      const muteBtn = item.querySelector('.act-app-mute');
      if (muteBtn) {
        muteBtn.onclick = () => {
          sendCmd('SET_APP_AUDIO', { packageName: app.packageName, appName: app.appName, maxVolumePct: 0 }, `${app.appName} sessize alındı`);
        };
      }

      const limBtn = item.querySelector('.act-app-limit');
      if (limBtn) {
        limBtn.onclick = () => {
          const curPct = getChosenAppAudioPct();
          const targetVol = curPct >= 0 ? curPct : quickLimitVal;
          sendCmd('SET_APP_AUDIO', { packageName: app.packageName, appName: app.appName, maxVolumePct: targetVol },
            targetVol === 0 ? `${app.appName} sessize alındı (%0)` : `${app.appName} ses sınırı %${targetVol} yapıldı`);
        };
      }

      const numToggleBtn = item.querySelector('.act-app-audio-num');
      const numRow = item.querySelector('.app-audio-custom-row');
      const numInput = item.querySelector('.app-audio-row-input');
      const numApplyBtn = item.querySelector('.act-app-audio-apply');
      if (numToggleBtn && numRow) {
        numToggleBtn.onclick = () => {
          const open = numRow.style.display === 'flex';
          numRow.style.display = open ? 'none' : 'flex';
          if (!open && numInput) numInput.focus();
        };
      }
      if (numApplyBtn && numInput) {
        numApplyBtn.onclick = () => {
          const raw = (numInput.value || '').trim();
          const val = parseInt(raw, 10);
          if (raw === '' || Number.isNaN(val)) {
            return showToast('Lütfen 0 ile 100 arasında bir ses yüzdesi yazın (ör. 10)');
          }
          const clamped = Math.max(0, Math.min(100, val));
          numRow.style.display = 'none';
          sendCmd('SET_APP_AUDIO', { packageName: app.packageName, appName: app.appName, maxVolumePct: clamped },
            clamped === 0 ? `${app.appName} sessize alındı (%0)` : `${app.appName} ses sınırı %${clamped} yapıldı`);
        };
      }

      const clearAudioBtn = item.querySelector('.act-app-audio-clear');
      if (clearAudioBtn) {
        clearAudioBtn.onclick = () => {
          sendCmd('SET_APP_AUDIO', { packageName: app.packageName, appName: app.appName, maxVolumePct: -1 }, `${app.appName} ses sınırı kaldırıldı`);
        };
      }

      item.querySelector('.act-wl').onclick = () => {
        sendCmd('SET_WHITELIST', { packageName: app.packageName, exempt: !isWl }, `${app.appName} ${!isWl ? 'muaf listeye eklendi' : 'muafiyetten çıkarıldı'}`);
      };

      list.appendChild(item);
    });
  }

  function renderConnectionTab() {
    const useOldNum = chgOldNumericManual !== null ? chgOldNumericManual : !!(state && state.masterPassNumericOnly);
    applyKbdInputMode($('chgOldPass'), useOldNum, true, $('btnChgOldKbdToggle'));

    const conn = state.connectionConfig || {};
    if (!$('cfgLocalFolder').dataset.dirty) {
      $('cfgLocalFolder').value = conn.localFolderPath || '';
      $('cfgLanEnabled').checked = conn.lanEnabled !== false;
      $('cfgTunnelEnabled').checked = conn.tunnelEnabled !== false;
      $('cfgTunnelBase').value = conn.tunnelBaseUrl || 'https://ntfy.sh';
      $('cfgCustomCmdUrl').value = conn.customFileUrl || '';
      $('cfgCustomStatusUrl').value = conn.customStatusUrl || '';
      $('cfgCustomAuth').value = conn.customFileAuth || '';
      $('cfgDeviceName').value = state.deviceName || '';
    }

    const peers = state.lanPeers || [];
    const pairedSet = new Set((state.pairedTargets || []).map((t) => t.deviceId));
    const myFam = (state.familyId || '').trim().toUpperCase();
    const box = $('lanPeersList');
    box.innerHTML = '';
    if (peers.length === 0) {
      box.innerHTML = '<div class="muted small">Aynı Wi-Fi ağında cihaz henüz keşfedilmedi. (Yerel IP: ' + esc(conn.localIp || '-') + ')</div>';
    } else {
      peers.forEach((p) => {
        const sameFam = myFam && (p.familyId || '').trim().toUpperCase() === myFam;
        const isPaired = pairedSet.has(p.deviceId);
        const keyBad = !!(sameFam && p.keyCheck && state.keyCheck && p.keyCheck !== state.keyCheck);
        const roleTr = p.role === 'master' ? 'Ana Yönetici' : (p.role === 'target' ? 'Hedef Cihaz' : 'Kurulmamış');
        let statusTag = '<span class="pill pill-warn">Farklı Aile</span>';
        let hintTxt = 'Eşleşmek için bu cihazdaki Eşleştirme Kodu ile Hedef Cihaz kurulumu yapın.';
        if (keyBad) {
          statusTag = '<span class="pill pill-danger">Şifre / Anahtar Uyuşmuyor!</span>';
          hintTxt = 'Bu cihaz aynı Aile Kodunda ama farklı şifreyle kurulmuş; komutları reddeder. O cihazda Ana Cihaza Bağlan ile yeniden eşleştirin.';
        } else if (isPaired) {
          statusTag = '<span class="pill pill-ok">Eşleşmiş Hedef</span>';
          hintTxt = 'Bu cihaz Hedef Cihazdır; komutlar ve durum senkronizasyonu aktif.';
        } else if (p.role === 'target' && sameFam) {
          statusTag = '<span class="pill pill-sky">Aynı Aile • Hazır</span>';
          hintTxt = 'Durum çekmek için "Durum Çek" düğmesine basın.';
        } else if (p.role === 'unconfigured') {
          statusTag = '<span class="pill pill-warn">Kurulum Bekliyor</span>';
          hintTxt = 'O cihazda Ailem Güvende içinde "Ana Cihaza Bağlan"a dokunun.';
        } else if (p.role === 'master') {
          statusTag = '<span class="pill pill-danger">İkinci Ana Cihaz!</span>';
          hintTxt = 'İki yönetici çalışmaz; o cihazı Hedef Cihaz moduna geçirin.';
        }

        const div = document.createElement('div');
        div.className = 'log-item';
        div.innerHTML = `
          <div class="log-top">
            <span><strong>${esc(p.deviceName)}</strong> (${esc(roleTr)})</span>
            ${statusTag}
          </div>
          <div class="muted small">${esc(p.ip)}:${p.httpPort || 48922} • Model: ${esc(p.model)} • Aile: ${esc(p.familyId || '-')} • v${esc(p.versionName)}</div>
          <div class="muted small" style="margin-top:4px">${esc(hintTxt)}</div>
          <div class="btn-row" style="margin-top:6px">
            ${isPaired ? '<button type="button" class="btn btn-primary btn-sm act-select-peer">🎯 Seç &amp; Yönet</button>' : ''}
            <button type="button" class="btn btn-ghost btn-sm act-probe-peer">🔄 Durum Çek / Duyur</button>
          </div>`;
        const selBtn = div.querySelector('.act-select-peer');
        if (selBtn) {
          selBtn.onclick = () => {
            selectedTargetId = p.deviceId;
            delete $('adbTargetIp').dataset.dirty;
            activeTab = 'lock';
            document.querySelectorAll('.tab').forEach((x) => x.classList.toggle('active', x.dataset.tab === 'lock'));
            document.querySelectorAll('.tab-panel').forEach((pan) => pan.classList.add('hidden'));
            $('tab-lock').classList.remove('hidden');
            renderMaster();
          };
        }
        div.querySelector('.act-probe-peer').onclick = () => {
          N.probeManualLanIp(p.ip + ':' + (p.httpPort || 48922));
          showToast(p.ip + ' taranıyor ve eşleştirme yenileniyor…');
        };
        box.appendChild(div);
      });
    }
  }

  function renderLogs(container, logs) {
    container.innerHTML = '';
    if (!logs || logs.length === 0) {
      container.innerHTML = '<div class="muted small">Henüz kayıt yok.</div>';
      return;
    }
    logs.slice(0, 25).forEach((l) => {
      const d = document.createElement('div');
      d.className = 'log-item';
      d.innerHTML = `<div class="log-top"><span>${esc(l.type || 'OLAY')}</span><span>${esc(l.time || '')}</span></div>
        <div>${esc(l.message || '')}</div>`;
      container.appendChild(d);
    });
  }

  function sendCmd(cmd, params, okMsg) {
    if (!N) return;
    const res = JSON.parse(N.sendMasterCommand(selectedTargetId || 'ALL', cmd, JSON.stringify(params || {})));
    if (!res.ok) {
      showToast(res.error || 'Komut gönderilemedi');
      if (res.requireAuth) loadState();
      return false;
    }
    showToast(okMsg || 'Talimat tüm kanallara gönderildi');
    setTimeout(loadState, 350);
    return true;
  }

  // ---------------- Event Bağlantıları ----------------

  function bindEvents() {
    $('btnRefreshTop').onclick = () => {
      if (N) {
        N.discoverLanMastersNow();
        N.refreshTargetsNow();
      }
      loadState();
      showToast('Ağ ve durum yenilendi');
    };

    $('btnScanLanSetup').onclick = () => {
      if (N) N.discoverLanMastersNow();
      showToast('Ağdaki Ana Cihaz taranıyor…');
      setTimeout(loadState, 1500);
    };

    $('btnRequestLanPair').onclick = () => {
      const masters = getLanMasters();
      if (masters.length === 0) return showToast('Ağda Ana Cihaz bulunamadı');
      const m = masters[0];
      const name = $('lanPairDeviceName').value.trim() || state.deviceName || 'Hedef Cihaz';
      const res = JSON.parse(N.requestPairingWithMaster(m.ip, m.httpPort || 48922, name));
      if (!res.ok) return showToast(res.error || 'Eşleşme isteği gönderilemedi');
      showToast(`Onay isteği gönderildi! Kod: ${res.pairPin}`);
      loadState();
    };

    document.querySelectorAll('.role-btn').forEach((btn) => {
      btn.onclick = () => {
        if (btn.disabled) {
          return showToast('Ağda zaten Ana Cihaz var. İkinci cihaz otomatik Hedef Cihaz olur.');
        }
        userManuallyPickedRole = true;
        selectedRole = btn.dataset.role;
        syncRoleUi();
      };
    });

    const syncSetupKbdUi = (num) => {
      setupNumericKbd = !!num;
      $('btnSetupKbdNum').classList.toggle('active', setupNumericKbd);
      $('btnSetupKbdText').classList.toggle('active', !setupNumericKbd);
      applyKbdInputMode($('setupPass1'), setupNumericKbd, true);
      applyKbdInputMode($('setupPass2'), setupNumericKbd, true);
    };
    if ($('btnSetupKbdNum')) $('btnSetupKbdNum').onclick = () => syncSetupKbdUi(true);
    if ($('btnSetupKbdText')) $('btnSetupKbdText').onclick = () => syncSetupKbdUi(false);

    if ($('btnGateKbdToggle')) {
      $('btnGateKbdToggle').onclick = () => {
        const cur = gateNumericManual !== null ? gateNumericManual : !!(state && state.masterPassNumericOnly);
        gateNumericManual = !cur;
        applyKbdInputMode($('gatePasswordInput'), gateNumericManual, true, $('btnGateKbdToggle'));
      };
    }
    if ($('gatePasswordInput')) {
      $('gatePasswordInput').addEventListener('keydown', (ev) => {
        if (ev.key === 'Enter') $('btnUnlockMaster').click();
      });
    }

    $('btnFinishSetup').onclick = () => {
      const p1 = $('setupPass1').value;
      if (p1.length < 4) return showToast('Ana şifre en az 4 karakter olmalıdır.');
      if (selectedRole === 'master') {
        const p2 = $('setupPass2').value;
        if (p1 !== p2) return showToast('Girilen şifreler uyuşmuyor.');
      }
      const fam = $('setupFamilyInput').value.trim();
      if (selectedRole === 'target' && !fam) {
        return showToast('Hedef cihaz kurulumu için Ana Cihazdaki Aile/Eşleştirme kodunu girin.');
      }
      const res = JSON.parse(N.setupDevice(selectedRole, fam, p1, $('setupDeviceName').value.trim()));
      if (!res.ok) return showToast(res.error || 'Kurulum başarısız');
      gateNumericManual = null;
      chgOldNumericManual = null;
      showToast('Kurulum tamamlandı!');
      loadState();
    };

    $('btnUnlockMaster').onclick = () => {
      const res = JSON.parse(N.unlockMasterSession($('gatePasswordInput').value));
      if (!res.ok) return showToast(res.error || 'Şifre hatalı');
      $('gatePasswordInput').value = '';
      gateNumericManual = null;
      loadState();
    };

    $('btnDemoteFromGate').onclick = () => {
      const pass = $('gatePasswordInput').value;
      if (!pass) return showToast('Önce bu cihazdaki mevcut şifreyi yukarıya yazın.');
      const masters = getLanMasters();
      if (masters.length === 0) return showToast('Ağdaki Ana Cihaz bulunamadı.');
      const m = masters[0];
      const res = JSON.parse(N.demoteDuplicateMasterAndPair(pass, m.ip, m.httpPort || 48922, state.deviceName || 'Hedef Cihaz'));
      if (!res.ok) return showToast(res.error || 'İşlem başarısız');
      showToast(`Ana Cihaza onay isteği gönderildi (Kod: ${res.pairPin}). Diğer telefondan onaylayın!`);
    };

    $('btnYieldMasterFromDash').onclick = () => {
      const masters = getLanMasters();
      if (masters.length === 0) return showToast('Ağdaki Ana Cihaz bulunamadı.');
      const m = masters[0];
      const res = JSON.parse(N.requestPairingWithMaster(m.ip, m.httpPort || 48922, state.deviceName || 'Hedef Cihaz'));
      if (!res.ok) return showToast(res.error || 'İstek gönderilemedi');
      showToast(`"${m.deviceName}" cihazına onay isteği gönderildi (Kod: ${res.pairPin}). Onaylanınca Hedef Cihaza geçecek!`);
    };

    $('btnSwitchTargetFromGate').onclick = () => {
      const pass = $('gatePasswordInput').value;
      if (!pass) return showToast('Önce Ana Şifreyi yazın');
      const res = JSON.parse(N.switchRole('target', pass));
      if (!res.ok) return showToast(res.error || 'Şifre hatalı');
      loadState();
    };

    // Hedef cihaz butonları
    $('btnTargetMaintToggle').onclick = () => {
      if (state.maintenanceActive) {
        N.lockMaintenanceNow();
        showToast('Bakım izni kapatıldı, tam koruma devrede');
        loadState();
        return;
      }
      openPinPromptModal('Yönetici Bakım İzni (5 dk)', 'Bakım izni açmak için Ana Yönetici şifresini girin:', (pass) => {
        const res = JSON.parse(N.unlockMaintenance(pass, 5));
        showToast(res.ok ? '5 dk bakım izni açıldı' : (res.error || 'Hatalı şifre'));
        loadState();
      });
    };

    $('btnTargetSyncNow').onclick = () => {
      N.refreshTargetsNow();
      showToast('Güncel durum gönderildi');
    };

    $('btnCopyAdb').onclick = () => {
      N.copyText(state.adbDeviceOwnerCommand || '');
      showToast('ADB Device Owner komutu kopyalandı');
    };

    $('btnTargetPickFolder').onclick = () => N.pickSafCommandFolder();
    $('btnTargetAllFiles').onclick = () => N.requestAllFilesPermission();
    $('btnOpenAppDetails').onclick = () => N.openAppDetailsSettings();
    $('btnRecheckTargetPerms').onclick = () => {
      if (N) N.refreshTargetsNow();
      loadState();
      showToast('Yetkiler ve bağlantı yenilendi');
    };

    $('btnTargetToMaster').onclick = () => {
      if (getLanMasters().length > 0) {
        return showToast('Ağda zaten başka bir Ana Cihaz var. İki yönetici kurulamaz.');
      }
      openPinPromptModal('Ana Cihaz Moduna Geçiş', 'Ana Cihaz moduna geçmek için Başlangıç Ana Şifresini girin:', (pass) => {
        const res = JSON.parse(N.switchRole('master', pass));
        showToast(res.ok ? 'Ana Cihaz moduna geçildi' : (res.error || 'Şifre hatalı'));
        loadState();
      });
    };

    // Ana cihaz üst & sekmeler
    $('masterTargetSelect').onchange = () => {
      selectedTargetId = $('masterTargetSelect').value;
      delete $('adbTargetIp').dataset.dirty;
      delete $('audioMaxSlider').dataset.dirty;
      delete $('targetEditPanel').dataset.loadedTid;
      $('targetDeleteConfirmBox').classList.add('hidden');
      renderMaster();
    };

    $('btnToggleEditTarget').onclick = () => {
      $('targetDeleteConfirmBox').classList.add('hidden');
      $('targetEditPanel').classList.toggle('hidden');
    };

    $('btnSaveTargetRename').onclick = () => {
      const tid = $('targetManageBar').dataset.tid;
      const newName = $('editTargetNameInput').value.trim();
      if (!tid) return showToast('Önce hedef cihaz seçin');
      if (!newName) return showToast('Yeni cihaz adını yazın');
      const res = JSON.parse(N.renamePairedTarget(tid, newName));
      if (!res.ok) return showToast(res.error || 'Yeniden adlandırılamadı');
      showToast(`Cihaz "${newName}" olarak adlandırıldı`);
      delete $('targetEditPanel').dataset.loadedTid;
      loadState();
    };

    $('btnRepairTarget').onclick = () => {
      const tid = $('targetManageBar').dataset.tid;
      const ip = $('editTargetIpInput').value.trim();
      if (!tid) return showToast('Önce hedef cihaz seçin');
      const box = $('targetRepairResult');
      box.className = 'alert alert-info';
      box.textContent = 'Cihaz bağlantısı test ediliyor, bilgiler ve uygulama listesi yenileniyor…';
      $('btnRepairTarget').disabled = true;
      N.repairPairedTarget(tid, ip);
    };

    $('btnAskDeleteTarget').onclick = () => {
      const bar = $('targetManageBar');
      const tid = bar.dataset.tid;
      if (!tid) return;
      $('targetEditPanel').classList.add('hidden');
      const delBox = $('targetDeleteConfirmBox');
      delBox.dataset.tid = tid;
      $('targetDeleteConfirmText').textContent =
        `"${bar.dataset.tname || 'Hedef'}" (${bar.dataset.tip || 'İnternet'} • #${tid.slice(0, 4)} • Son: ${bar.dataset.tseen || '-'}) kaydını listeden silmek istiyor musunuz?`;
      delBox.classList.remove('hidden');
    };

    $('btnConfirmDeleteTarget').onclick = () => {
      const delBox = $('targetDeleteConfirmBox');
      const tid = delBox.dataset.tid || $('targetManageBar').dataset.tid;
      if (!tid) return;
      const res = JSON.parse(N.removePairedTarget(tid));
      delBox.classList.add('hidden');
      $('targetEditPanel').classList.add('hidden');
      delete $('targetEditPanel').dataset.loadedTid;
      if (selectedTargetId === tid) selectedTargetId = 'ALL';
      showToast(res.ok ? 'Hedef cihaz kaydı silindi' : (res.error || 'Silinemedi'));
      loadState();
    };

    $('btnCancelDeleteTarget').onclick = () => {
      $('targetDeleteConfirmBox').classList.add('hidden');
    };

    $('btnCopyPairCode').onclick = () => {
      N.copyText(state.pairingCode || state.familyId || '');
      showToast('Eşleştirme kodu panoya kopyalandı (Şifre içermez)');
    };

    $('btnLockSession').onclick = () => {
      N.lockMasterSession();
      loadState();
    };

    document.querySelectorAll('.tab').forEach((t) => {
      t.onclick = () => {
        activeTab = t.dataset.tab;
        document.querySelectorAll('.tab').forEach((x) => x.classList.remove('active'));
        t.classList.add('active');
        document.querySelectorAll('.tab-panel').forEach((p) => p.classList.add('hidden'));
        $('tab-' + activeTab).classList.remove('hidden');
      };
    });

    // Kilit & Süre sekmesi
    document.querySelectorAll('.preset-btn').forEach((b) => {
      b.onclick = () => {
        document.querySelectorAll('.preset-btn').forEach((x) => x.classList.remove('active'));
        b.classList.add('active');
        $('lockCustomMins').value = b.dataset.mins;
      };
    });

    $('btnSendLock').onclick = () => {
      const mins = parseInt($('lockCustomMins').value || '0', 10) || 0;
      const msg = $('lockMessageInput').value.trim();
      sendCmd('LOCK_SCREEN', { durationMinutes: mins, message: msg },
        mins > 0 ? `Cihaz ${mins} dk kilitlendi` : 'Cihaz süresiz kilitlendi');
    };

    $('btnSendUnlock').onclick = () => {
      sendCmd('UNLOCK_SCREEN', { reason: 'Ana cihazdan erken açıldı' }, 'Erken kilit açma talimatı gönderildi');
    };

    $('btnPlus15').onclick = () => sendCmd('EXTEND_LOCK', { deltaMinutes: 15 }, '+15 dk süre eklendi');
    $('btnMinus15').onclick = () => sendCmd('EXTEND_LOCK', { deltaMinutes: -15 }, '15 dk süre azaltıldı');

    ['sleepEnabled', 'sleepStart', 'sleepEnd'].forEach((id) => {
      $(id).addEventListener('change', () => { $('sleepEnabled').dataset.dirty = '1'; });
    });

    $('btnSaveSleep').onclick = () => {
      delete $('sleepEnabled').dataset.dirty;
      sendCmd('SET_SCHEDULE', {
        enabled: $('sleepEnabled').checked,
        startHHMM: $('sleepStart').value || '22:00',
        endHHMM: $('sleepEnd').value || '07:30'
      }, 'Uyku zamanlaması güncellendi');
    };

    $('btnGenOfflineCode').onclick = () => {
      const opt = parseInt($('offlineCodeOption').value || '0', 10);
      const res = JSON.parse(N.generateOfflineCode(opt));
      if (!res.ok) return showToast(res.error || 'Kod üretilemedi');
      const raw = res.code;
      $('offlineCodeOut').textContent = raw.slice(0, 4) + ' ' + raw.slice(4);
      $('offlineCodeOut').classList.remove('hidden');
      N.copyText(raw);
      showToast('8 haneli çevrimdışı kod üretildi ve kopyalandı');
    };

    function parseAudioPresetBtn(btn) {
      const ds = btn.dataset || {};
      const mode = ds.mode || '';
      const raw = ds.pct ?? ds.vol ?? ds.max ?? ds.volume ?? ds.limit;
      if (raw !== undefined && raw !== '') {
        const n = parseInt(raw, 10);
        if (!Number.isNaN(n)) return { pct: Math.max(0, Math.min(100, n)), mode };
      }
      if (mode === 'mute') return { pct: 0, mode: 'mute' };
      if (mode === 'none') return { pct: 100, mode: 'none' };
      const m = (btn.textContent || '').match(/\d+/);
      return { pct: m ? Math.max(0, Math.min(100, parseInt(m[0], 10))) : 100, mode };
    }

    function updateAudioSliderUi(pct, markDirty) {
      const clamped = Math.max(0, Math.min(100, pct));
      $('audioMaxSlider').value = String(clamped);
      $('audioSliderPctLabel').textContent = clamped <= 0
        ? 'Sessiz (%0)'
        : (clamped >= 100 ? 'Sınırsız (%100)' : `%${clamped}`);
      if (markDirty) $('audioMaxSlider').dataset.dirty = '1';
      document.querySelectorAll('.audio-preset-btn').forEach((b) => {
        const parsed = parseAudioPresetBtn(b);
        b.classList.toggle('active', parsed.pct === clamped);
      });
    }

    document.querySelectorAll('.audio-preset-btn').forEach((b) => {
      b.onclick = () => {
        const parsed = parseAudioPresetBtn(b);
        updateAudioSliderUi(parsed.pct, true);
      };
    });

    $('audioMaxSlider').oninput = () => {
      const pct = parseInt($('audioMaxSlider').value || '100', 10);
      updateAudioSliderUi(Number.isNaN(pct) ? 100 : pct, true);
    };

    $('audioMuteOnLock').onchange = () => {
      $('audioMaxSlider').dataset.dirty = '1';
    };

    $('btnSaveAudioPolicy').onclick = () => {
      delete $('audioMaxSlider').dataset.dirty;
      const raw = parseInt($('audioMaxSlider').value || '100', 10);
      const pct = Number.isNaN(raw) ? 100 : Math.max(0, Math.min(100, raw));
      const muteOnLock = !!$('audioMuteOnLock').checked;
      const mode = pct <= 0 ? 'mute' : (pct >= 100 ? 'none' : 'limit');
      sendCmd('SET_AUDIO_POLICY', { mode, maxVolumePct: pct, muteOnLock },
        mode === 'mute' ? 'Cihaz sessize alındı' : (mode === 'limit' ? `Ses sınırı %${pct} uygulandı` : 'Ses sınırı kaldırıldı'));
    };

    $('btnQuickMute').onclick = () => {
      delete $('audioMaxSlider').dataset.dirty;
      const muteOnLock = !!$('audioMuteOnLock').checked;
      updateAudioSliderUi(0, false);
      sendCmd('SET_AUDIO_POLICY', { mode: 'mute', maxVolumePct: 0, muteOnLock }, 'Hedef cihaz tamamen sessize alındı');
    };

    $('btnQuickAudioFree').onclick = () => {
      delete $('audioMaxSlider').dataset.dirty;
      const muteOnLock = !!$('audioMuteOnLock').checked;
      updateAudioSliderUi(100, false);
      sendCmd('SET_AUDIO_POLICY', { mode: 'none', maxVolumePct: 100, muteOnLock }, 'Ses sınırı kaldırıldı (Sınırsız)');
    };

    // Uygulama & Beyaz Liste
    $('btnUnlockAllAppsPerm').onclick = () => {
      sendCmd('UNLOCK_APP_ONE_TAP', { packageName: '*', tempMinutes: 0 }, 'Tüm uygulama şifreleri tek tuşla çözüldü');
    };
    $('btnUnlockAllApps30').onclick = () => {
      sendCmd('UNLOCK_APP_ONE_TAP', { packageName: '*', tempMinutes: 30 }, 'Tüm uygulamalar 30 dk serbest bırakıldı');
    };
    $('appSearchInput').oninput = () => renderMaster();
    $('appFilterSelect').onchange = () => renderMaster();
    $('appAudioLimitSelect').onchange = () => {
      const v = $('appAudioLimitSelect').value;
      if ($('appAudioCustomPctInput')) {
        $('appAudioCustomPctInput').value = v === '-1' ? '' : v;
      }
      renderMaster();
    };
    if ($('appAudioCustomPctInput')) {
      $('appAudioCustomPctInput').oninput = () => {
        const raw = ($('appAudioCustomPctInput').value || '').trim();
        if (raw === '') {
          $('appAudioLimitSelect').value = '-1';
        }
        renderMaster();
      };
    }

    // Bağlantı & Dosya Yolu sekmesi
    ['cfgLocalFolder', 'cfgTunnelBase', 'cfgCustomCmdUrl', 'cfgCustomStatusUrl', 'cfgCustomAuth', 'cfgDeviceName'].forEach((id) => {
      $(id).addEventListener('input', () => { $('cfgLocalFolder').dataset.dirty = '1'; });
    });

    $('btnMasterPickSaf').onclick = () => N.pickSafCommandFolder();
    $('btnMasterClearSaf').onclick = () => N.clearSafCommandFolder();

    $('btnSaveConnCfg').onclick = () => {
      N.setConnectionConfig(
        $('cfgLanEnabled').checked,
        $('cfgTunnelEnabled').checked,
        $('cfgTunnelBase').value.trim(),
        $('cfgCustomCmdUrl').value.trim(),
        $('cfgCustomStatusUrl').value.trim(),
        $('cfgCustomAuth').value.trim(),
        $('cfgLocalFolder').value.trim(),
        $('cfgDeviceName').value.trim()
      );
      delete $('cfgLocalFolder').dataset.dirty;
      showToast('Bağlantı ve dosya yolu ayarları kaydedildi');
      loadState();
    };

    $('btnProbeLanIp').onclick = () => {
      const ip = $('manualLanIpInput').value.trim();
      if (!ip) return showToast('IP adresi yazın');
      const box = $('probeResultBox');
      if (box) {
        box.className = 'alert alert-info';
        box.textContent = `${ip} adresine bağlanılıyor ve eşleştirme kontrol ediliyor…`;
      }
      N.probeManualLanIp(ip);
      showToast(ip + ' taranıyor…');
    };

    const syncAppPinKbd = (num) => {
      appPinNumericKbd = !!num;
      if ($('btnAppPinKbdNum')) $('btnAppPinKbdNum').classList.toggle('active', appPinNumericKbd);
      if ($('btnAppPinKbdText')) $('btnAppPinKbdText').classList.toggle('active', !appPinNumericKbd);
      applyKbdInputMode($('customAppPinInput'), appPinNumericKbd, false);
    };
    if ($('btnAppPinKbdNum')) $('btnAppPinKbdNum').onclick = () => syncAppPinKbd(true);
    if ($('btnAppPinKbdText')) $('btnAppPinKbdText').onclick = () => syncAppPinKbd(false);

    if ($('btnChgOldKbdToggle')) {
      $('btnChgOldKbdToggle').onclick = () => {
        const cur = chgOldNumericManual !== null ? chgOldNumericManual : !!(state && state.masterPassNumericOnly);
        chgOldNumericManual = !cur;
        applyKbdInputMode($('chgOldPass'), chgOldNumericManual, true, $('btnChgOldKbdToggle'));
      };
    }

    const syncChgNewKbd = (num) => {
      chgNewNumericKbd = !!num;
      if ($('btnChgNewKbdNum')) $('btnChgNewKbdNum').classList.toggle('active', chgNewNumericKbd);
      if ($('btnChgNewKbdText')) $('btnChgNewKbdText').classList.toggle('active', !chgNewNumericKbd);
      applyKbdInputMode($('chgNewPass'), chgNewNumericKbd, true);
    };
    if ($('btnChgNewKbdNum')) $('btnChgNewKbdNum').onclick = () => syncChgNewKbd(true);
    if ($('btnChgNewKbdText')) $('btnChgNewKbdText').onclick = () => syncChgNewKbd(false);

    $('btnChangePass').onclick = () => {
      const o = $('chgOldPass').value;
      const n = $('chgNewPass').value;
      const res = JSON.parse(N.changeMasterPassword(o, n));
      if (!res.ok) return showToast(res.error || 'Şifre değiştirilemedi');
      $('chgOldPass').value = '';
      $('chgNewPass').value = '';
      chgOldNumericManual = null;
      gateNumericManual = null;
      showToast('Ana şifre güncellendi (Hedef cihazlara yeni şifreyi de tanıtmayı unutmayın)');
      loadState();
    };

    $('btnMasterToTarget').onclick = () => {
      openPinPromptModal('Hedef Cihaz Moduna Geçiş', 'Bu cihazı Hedef Cihaza çevirmek için Ana Şifreyi girin:', (pass) => {
        const res = JSON.parse(N.switchRole('target', pass));
        showToast(res.ok ? 'Hedef Cihaz moduna geçildi' : (res.error || 'Şifre hatalı'));
        loadState();
      });
    };

    if ($('btnModalKbdToggle')) {
      $('btnModalKbdToggle').onclick = () => {
        modalNumericMode = !modalNumericMode;
        applyKbdInputMode($('pinModalInput'), modalNumericMode, true, $('btnModalKbdToggle'));
      };
    }
    if ($('btnPinModalCancel')) {
      $('btnPinModalCancel').onclick = () => closePinPromptModal();
    }
    if ($('btnPinModalOk')) {
      $('btnPinModalOk').onclick = () => {
        const val = ($('pinModalInput') && $('pinModalInput').value) || '';
        if (!val) return showToast('Şifre girin');
        const cb = modalOnConfirm;
        closePinPromptModal();
        if (cb) cb(val);
      };
    }
    if ($('pinModalInput')) {
      $('pinModalInput').addEventListener('keydown', (ev) => {
        if (ev.key === 'Enter' && $('btnPinModalOk')) $('btnPinModalOk').click();
      });
    }

    // OTA & Güvenlik sekmesi
    $('btnCheckGithub').onclick = () => {
      $('githubReleaseInfo').textContent = 'GitHub kontrol ediliyor…';
      N.checkLatestGithubRelease();
    };

    $('btnUseLanApk').onclick = () => {
      const url = state.connectionConfig && state.connectionConfig.localApkUrl;
      if (!url) return showToast('Yerel Wi-Fi APK adresi henüz hazır değil');
      $('otaUrlInput').value = url;
      showToast('Yerel Wi-Fi APK adresi seçildi');
    };

    $('btnSendOtaScheduled').onclick = () => {
      const hhmm = $('otaScheduleTime').value || '03:00';
      const url = $('otaUrlInput').value.trim() || 'github';
      sendCmd('UPDATE_APK', { apkUrl: url, mode: 'scheduled', scheduledTime: hhmm },
        `Saat ${hhmm} için otomatik güncelleme talimatı gönderildi`);
    };

    $('btnSendOtaNow').onclick = () => {
      const url = $('otaUrlInput').value.trim() || 'github';
      sendCmd('UPDATE_APK', { apkUrl: url, mode: 'now', scheduledTime: '' },
        'Hedef cihaza anında güncelleme talimatı gönderildi');
    };

    $('btnSelfUpdate').onclick = () => {
      const url = $('otaUrlInput').value.trim() || 'github';
      $('btnSelfUpdate').disabled = true;
      $('btnSelfUpdate').textContent = '⬇️ Hazırlanıyor…';
      $('otaProgressBox').textContent = 'Bu cihaz için güncelleme başlatılıyor…';
      N.selfUpdateApk(url);
    };

    $('btnSavePolicies').onclick = () => {
      sendCmd('SET_PROTECTION', {
        blockSettingsTamper: $('polSettings').checked,
        blockUninstall: $('polUninstall').checked,
        blockFactoryResetIfOwner: $('polReset').checked
      }, 'Koruma politikaları güncellendi');
    };

    $('btnFetchTargetApps').onclick = () => {
      sendCmd('REQUEST_STATUS', {}, 'Hedef cihazdan güncel uygulama listesi isteniyor…');
      if (N) N.refreshTargetsNow();
      setTimeout(loadState, 1800);
    };

    $('btnCopyPcAdb').onclick = () => {
      N.copyText($('pcAdbCmdBox').textContent || '');
      showToast('PC ADB komutları kopyalandı');
    };

    $('adbTargetIp').addEventListener('input', () => { $('adbTargetIp').dataset.dirty = '1'; });

    $('btnGoRemoteAdb').onclick = () => {
      activeTab = 'ota';
      document.querySelectorAll('.tab').forEach((x) => x.classList.toggle('active', x.dataset.tab === 'ota'));
      document.querySelectorAll('.tab-panel').forEach((p) => p.classList.add('hidden'));
      $('tab-ota').classList.remove('hidden');
      $('adbTargetIp').scrollIntoView({ behavior: 'smooth', block: 'center' });
    };

    $('btnProvisionAdb').onclick = () => {
      const ip = $('adbTargetIp').value.trim();
      const port = parseInt($('adbTargetPort').value || '5555', 10) || 5555;
      if (!ip) return showToast('Önce hedef TV/cihazın Wi-Fi IP adresini yazın.');
      $('btnProvisionAdb').disabled = true;
      $('btnProvisionAdb').textContent = '⏳ TV\'ye bağlanılıyor (TV ekranında onay çıkarsa İzin Ver\'e basın)…';
      $('adbProvisionResult').innerHTML = '<div class="log-item">Wi-Fi ADB bağlantısı deneniyor: ' + esc(ip + ':' + port) + '…</div>';
      N.provisionTargetViaAdb(ip, port);
    };
  }

  // Native Callback Köprüleri
  window.onAilemStateChanged = () => loadState();
  window.onAilemPeersChanged = () => loadState();
  window.onAilemSettingsError = (msg) => showToast(msg);
  window.onAilemPairingResult = (ok, message) => {
    showToast(message || (ok ? 'Eşleşme tamamlandı!' : 'Eşleşme başarısız'));
    loadState();
  };
  window.onAilemProbeResult = (jsonStr) => {
    try {
      const r = JSON.parse(jsonStr);
      const box = $('probeResultBox');
      const txt = r.ok ? (r.message || 'Cihaz tarandı') : (r.error || 'Tarama başarısız');
      if (box) {
        box.className = 'alert ' + (r.matched ? 'alert-ok' : 'alert-warn');
        box.textContent = txt;
      }
      showToast(txt);
      loadState();
    } catch (e) { }
  };
  window.onAilemRepairResult = (jsonStr) => {
    $('btnRepairTarget').disabled = false;
    try {
      const r = JSON.parse(jsonStr);
      const box = $('targetRepairResult');
      const txt = r.ok ? (r.message || 'Bağlantı onarıldı') : (r.error || 'Onarım başarısız');
      if (box) {
        box.className = 'alert ' + (r.matched ? 'alert-ok' : 'alert-warn');
        box.textContent = txt;
      }
      showToast(txt);
      delete $('targetEditPanel').dataset.loadedTid;
      loadState();
    } catch (e) { }
  };
  window.onAilemAdbProvisionResult = (jsonStr) => {
    $('btnProvisionAdb').disabled = false;
    $('btnProvisionAdb').textContent = '⚡ Tüm İzinleri ve Silme Korumasını Telefondan Aktifleştir';
    try {
      const r = JSON.parse(jsonStr);
      const box = $('adbProvisionResult');
      box.innerHTML = '';
      if (r.error) {
        box.innerHTML += `<div class="log-item" style="border-color:#ef4444;color:#fca5a5"><strong>Hata:</strong> ${esc(r.error)}</div>`;
        showToast('ADB hatası: ' + r.error);
      } else {
        showToast(r.deviceOwnerGranted ? 'TV Device Owner ve tüm izinler aktifleştirildi!' : 'TV izinleri uzaktan verildi!');
      }
      (r.steps || []).forEach((st) => {
        const d = document.createElement('div');
        d.className = 'log-item';
        d.textContent = st;
        box.appendChild(d);
      });
      setTimeout(() => { N.refreshTargetsNow(); loadState(); }, 800);
    } catch (e) { }
  };
  window.onAilemCommandDispatched = (cmd, wroteFile, lanSent, tunnelSent, lanErr) => {
    if (lanErr && !lanSent) {
      showToast('Hedef reddetti: ' + lanErr);
      return;
    }
    const channels = [];
    if (wroteFile) channels.push('Dosya');
    if (lanSent) channels.push('Wi-Fi');
    if (tunnelSent) channels.push('İnternet');
    if (channels.length > 0) {
      showToast(`${cmd} gönderildi (${channels.join(' + ')})`);
    }
  };
  window.onAilemGithubRelease = (jsonStr) => {
    try {
      const r = JSON.parse(jsonStr);
      if (!r.ok) {
        $('githubReleaseInfo').textContent = 'GitHub: ' + (r.error || 'Sürüm bulunamadı');
        return;
      }
      const mb = r.size ? (r.size / (1024 * 1024)).toFixed(1) + ' MB' : '';
      $('githubReleaseInfo').textContent = `${r.releaseTitle} (${mb}) • Mevcut: v${r.currentVersionName}`;
      if (r.apkUrl) $('otaUrlInput').value = r.apkUrl;
    } catch (e) { }
  };
  window.onAilemOtaProgress = (pct, msg) => {
    $('otaProgressBox').textContent = `%${pct} — ${msg}`;
    if ($('btnSelfUpdate') && $('btnSelfUpdate').disabled) {
      $('btnSelfUpdate').textContent = pct < 100 ? `⬇️ %${pct} İndiriliyor…` : '⏳ Kurulum Açılıyor…';
    }
  };
  window.onAilemSelfUpdateResult = (jsonStr) => {
    if ($('btnSelfUpdate')) {
      $('btnSelfUpdate').disabled = false;
      $('btnSelfUpdate').textContent = 'Bu Cihazı Güncelle';
    }
    try {
      const r = JSON.parse(jsonStr);
      $('otaProgressBox').textContent = r.ok
        ? (r.silent ? 'Sessiz kurulum tamamlanıyor…' : 'Kurulum penceresi açıldı (Erişilebilirlik açıksa 3 sn sonra otomatik onaylanır)')
        : ('Hata: ' + (r.error || 'Bilinmeyen hata'));
    } catch (e) { }
  };

  document.addEventListener('DOMContentLoaded', () => {
    bindEvents();
    if (N) N.discoverLanMastersNow();
    loadState();

    setInterval(() => {
      if (!N || !state) return;
      pollTick++;
      if (!state.configured || !state.masterSessionActive || (state.outboundPairState && state.outboundPairState.active)) {
        loadState();
      } else if (state.role === 'master' && state.masterSessionActive && pollTick % 5 === 0) {
        N.refreshTargetsNow();
      }
    }, 3000);
  });
})();
