(function () {
  'use strict';

  var S = window.OtoSchedule;
  var hasNative = typeof window.AndroidBridge !== 'undefined';
  var LOCAL_KEY = 'oto_sms_web_state_v1';

  var GROUP_COLORS = ['#10b981', '#38bdf8', '#f59e0b', '#a855f7', '#ec4899', '#ef4444', '#14b8a6', '#6366f1'];

  var appState = defaultState();
  var currentTab = 'tasks';
  var currentTaskFilter = 'all';
  var currentPeopleSubtab = 'groups';
  var permissions = {
    sms: !hasNative,
    contacts: !hasNative,
    phoneState: !hasNative,
    notifications: !hasNative,
    exactAlarm: !hasNative,
    batteryIgnored: !hasNative,
    allFiles: !hasNative,
    sdkInt: 34,
    manufacturer: ''
  };
  var simCards = [];
  var deviceContacts = [];
  var contactsLoading = false;

  // Düzenleme geçici durumları
  var editingTaskId = null;
  var draftTaskRecipients = []; // [{name, phone, source}]
  var draftTaskGroupIds = [];
  var draftScheduleType = 'once';
  var draftWeekDays = [1, 3, 5];

  var editingContactId = null;

  var editingGroupId = null;
  var draftGroupColor = GROUP_COLORS[0];
  var draftGroupMembers = []; // [{name, phone}]

  // Rehber seçici bağlamı: 'task' | 'group' | 'contacts'
  var phonePickerTarget = 'task';
  var phonePickerSelected = {}; // key -> {name, phone}

  var toastTimer = null;

  function defaultState() {
    return {
      version: 1,
      updatedAt: Date.now(),
      settings: {
        keepAliveService: true,
        notifyOnSend: true,
        defaultSimId: -1
      },
      contacts: [],
      groups: [],
      tasks: [],
      logs: []
    };
  }

  function escapeHtml(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  function uid(prefix) {
    return prefix + '_' + Date.now() + '_' + Math.random().toString(36).slice(2, 7);
  }

  function haptic() {
    try {
      if (hasNative && window.AndroidBridge.hapticTick) {
        window.AndroidBridge.hapticTick();
      }
    } catch (e) {}
  }

  function showToast(msg) {
    var el = document.getElementById('toast');
    if (!el) return;
    el.textContent = msg;
    el.classList.add('show');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () {
      el.classList.remove('show');
    }, 2800);
  }

  function todayIso() {
    var d = new Date();
    return d.getFullYear() + '-' + S.pad2(d.getMonth() + 1) + '-' + S.pad2(d.getDate());
  }

  function defaultNextHourTime() {
    var d = new Date(Date.now() + 5 * 60 * 1000);
    return S.pad2(d.getHours()) + ':' + S.pad2(d.getMinutes());
  }

  // ==================== DEPOLAMA ====================
  function loadAppState() {
    try {
      var raw = '';
      if (hasNative && window.AndroidBridge.loadState) {
        raw = window.AndroidBridge.loadState();
      } else {
        raw = localStorage.getItem(LOCAL_KEY) || '';
      }
      if (raw) {
        var parsed = JSON.parse(raw);
        appState = normalizeState(parsed);
        return;
      }
    } catch (e) {}
    appState = defaultState();
  }

  function normalizeState(obj) {
    var base = defaultState();
    if (!obj || typeof obj !== 'object') return base;
    base.version = obj.version || 1;
    base.updatedAt = obj.updatedAt || Date.now();
    if (obj.settings && typeof obj.settings === 'object') {
      base.settings.keepAliveService = obj.settings.keepAliveService !== false;
      base.settings.notifyOnSend = obj.settings.notifyOnSend !== false;
      base.settings.defaultSimId = typeof obj.settings.defaultSimId === 'number' ? obj.settings.defaultSimId : -1;
    }
    base.contacts = Array.isArray(obj.contacts) ? obj.contacts : [];
    base.groups = Array.isArray(obj.groups) ? obj.groups : [];
    base.tasks = Array.isArray(obj.tasks) ? obj.tasks : [];
    base.logs = Array.isArray(obj.logs) ? obj.logs : [];
    return base;
  }

  function persistState() {
    appState.updatedAt = Date.now();
    var json = JSON.stringify(appState);
    try {
      if (hasNative && window.AndroidBridge.saveState) {
        window.AndroidBridge.saveState(json);
      } else {
        localStorage.setItem(LOCAL_KEY, json);
      }
    } catch (e) {}
  }

  function refreshPermissions() {
    if (!hasNative || !window.AndroidBridge.getPermissionStatus) return;
    try {
      var raw = window.AndroidBridge.getPermissionStatus();
      if (raw) {
        permissions = JSON.parse(raw);
      }
    } catch (e) {}
  }

  function refreshSimCards() {
    if (!hasNative || !window.AndroidBridge.getSimCards) return;
    try {
      var raw = window.AndroidBridge.getSimCards();
      if (raw) {
        simCards = JSON.parse(raw);
      }
    } catch (e) {
      simCards = [];
    }
  }

  // ==================== MODAL YÖNETİMİ ====================
  function openModal(id) {
    var el = document.getElementById(id);
    if (el) el.classList.add('open');
  }

  function closeModal(id) {
    var el = document.getElementById(id);
    if (el) el.classList.remove('open');
  }

  function getOpenModalIds() {
    var ids = ['phonePickerModal', 'taskModal', 'groupModal', 'contactModal'];
    return ids.filter(function (id) {
      var el = document.getElementById(id);
      return el && el.classList.contains('open');
    });
  }

  window.handleAndroidBack = function () {
    var open = getOpenModalIds();
    if (open.length > 0) {
      closeModal(open[0]);
      return true;
    }
    if (currentTab !== 'tasks') {
      switchTab('tasks');
      return true;
    }
    return false;
  };

  // ==================== SEKME GEÇİŞİ ====================
  function switchTab(tab) {
    currentTab = tab;
    var panels = document.querySelectorAll('.tab-panel');
    for (var i = 0; i < panels.length; i++) {
      panels[i].classList.toggle('active', panels[i].id === 'tab-' + tab);
    }
    var navs = document.querySelectorAll('.nav-item');
    for (var j = 0; j < navs.length; j++) {
      navs[j].classList.toggle('active', navs[j].getAttribute('data-tab') === tab);
    }
    var fab = document.getElementById('fabNewTask');
    if (fab) fab.classList.toggle('hidden', tab !== 'tasks');

    if (tab === 'backup') {
      refreshPermissions();
      refreshSimCards();
      renderBackupTab();
    } else if (tab === 'people') {
      renderPeopleTab();
    } else if (tab === 'logs') {
      renderLogsTab();
    } else {
      renderTasksTab();
    }
  }

  // ==================== ÜST DURUM & İZİN ŞERİDİ ====================
  function renderTopAndBanner() {
    var pill = document.getElementById('topStatusPill');
    var banner = document.getElementById('permBanner');
    var desc = document.getElementById('permBannerDesc');
    var actions = document.getElementById('permBannerActions');

    var missing = [];
    if (!permissions.sms) missing.push('SMS gönderme');
    if (!permissions.exactAlarm) missing.push('Tam zamanlı alarm');
    if (!permissions.batteryIgnored) missing.push('Pil optimizasyonu muafiyeti');

    if (missing.length === 0) {
      pill.textContent = '✓ Pil Kısıtsız Aktif';
      pill.classList.remove('warn');
      banner.classList.add('hidden');
    } else {
      pill.textContent = '⚠️ ' + missing.length + ' İzin Eksik';
      pill.classList.add('warn');
      banner.classList.remove('hidden');
      desc.textContent = 'Uygulama kapalıyken kesin saatinde SMS gönderimi için eksik: ' + missing.join(', ') + '.';
      var btns = '';
      if (!permissions.sms || !permissions.contacts || !permissions.notifications) {
        btns += '<button class="btn btn-primary btn-sm" id="bannerBtnCore">SMS &amp; Rehber İzni Ver</button>';
      }
      if (!permissions.batteryIgnored) {
        btns += '<button class="btn btn-amber btn-sm" id="bannerBtnBattery">🔋 Pil Kısıtını Kaldır</button>';
      }
      if (!permissions.exactAlarm) {
        btns += '<button class="btn btn-accent btn-sm" id="bannerBtnAlarm">⏰ Tam Zamanlı Alarm</button>';
      }
      actions.innerHTML = btns;

      var bCore = document.getElementById('bannerBtnCore');
      if (bCore) bCore.onclick = function () {
        if (hasNative) window.AndroidBridge.requestCorePermissions();
      };
      var bBat = document.getElementById('bannerBtnBattery');
      if (bBat) bBat.onclick = function () {
        if (hasNative) window.AndroidBridge.requestBatteryExemption();
      };
      var bAlarm = document.getElementById('bannerBtnAlarm');
      if (bAlarm) bAlarm.onclick = function () {
        if (hasNative) window.AndroidBridge.requestExactAlarmPermission();
      };
    }
  }

  // ==================== SEKME 1: ZAMANLI SMS ====================
  function renderTasksTab() {
    renderTopAndBanner();

    var activeCount = 0;
    var totalSent = 0;
    for (var i = 0; i < appState.tasks.length; i++) {
      var t = appState.tasks[i];
      if (t.enabled && t.status !== 'completed' && t.status !== 'paused') activeCount++;
      totalSent += (t.sentCount || 0);
    }

    document.getElementById('statActive').textContent = activeCount;
    document.getElementById('statContacts').textContent = appState.contacts.length + ' / ' + appState.groups.length;
    document.getElementById('statSent').textContent = totalSent;

    var container = document.getElementById('tasksContainer');
    var list = appState.tasks.filter(function (t) {
      if (currentTaskFilter === 'all') return true;
      var st = getEffectiveStatus(t);
      return st === currentTaskFilter;
    });

    // Yaklaşan aktifler en üstte, sonra duraklatılanlar, sonra tamamlananlar
    list.sort(function (a, b) {
      var sa = getEffectiveStatus(a);
      var sb = getEffectiveStatus(b);
      var order = { scheduled: 0, paused: 1, completed: 2 };
      if (order[sa] !== order[sb]) return order[sa] - order[sb];
      if (sa === 'scheduled') {
        return (a.nextTriggerAt || 9e15) - (b.nextTriggerAt || 9e15);
      }
      return (b.updatedAt || 0) - (a.updatedAt || 0);
    });

    if (list.length === 0) {
      container.innerHTML =
        '<div class="empty-state">' +
        '<div class="empty-icon">📨</div>' +
        '<div style="font-weight:700;color:#e2e8f0;margin-bottom:4px;">Henüz zamanlı SMS görevi yok</div>' +
        '<div>Sağ alttaki <b>+ Yeni SMS Planla</b> butonuna dokunarak tekli veya çoklu alıcıya günlük, haftalık, aylık, yıllık ya da belirli tarih-saatli SMS oluşturabilirsiniz.</div>' +
        '</div>';
      return;
    }

    var now = Date.now();
    var html = '';
    for (var k = 0; k < list.length; k++) {
      var task = list[k];
      var status = getEffectiveStatus(task);
      var recipients = S.resolveTaskRecipients(appState, task);
      var typeLabel = S.TYPE_LABELS[task.scheduleType] || 'Tek Sefer';
      var schedDesc = S.describeSchedule(task);

      var groupNames = [];
      if (Array.isArray(task.groupIds)) {
        for (var g = 0; g < task.groupIds.length; g++) {
          var grp = findGroupById(task.groupIds[g]);
          if (grp) groupNames.push(grp.name);
        }
      }

      var recPreviewNames = recipients.slice(0, 4).map(function (r) { return r.name || r.phone; }).join(', ');
      if (recipients.length > 4) {
        recPreviewNames += ' +' + (recipients.length - 4) + ' kişi daha';
      }

      var cdBoxClass = status === 'paused' ? 'paused' : (status === 'completed' ? 'completed' : '');
      var cdLabel = status === 'scheduled'
        ? ('Sonraki: ' + S.formatDateTime(task.nextTriggerAt))
        : (status === 'paused' ? 'Görev duraklatıldı' : ('Tamamlandı • ' + S.formatDateTime(task.lastSentAt)));
      var cdVal = status === 'scheduled'
        ? S.formatCountdown(task.nextTriggerAt, now)
        : (status === 'paused' ? 'DURAKLATILDI' : 'GÖNDERİLDİ');

      var typeBadgeClass = task.scheduleType === 'once' ? 'emerald'
        : (task.scheduleType === 'daily' ? '' : (task.scheduleType === 'weekly' ? 'amber' : (task.scheduleType === 'monthly' ? 'purple' : 'danger')));

      html +=
        '<div class="card task-card ' + cdBoxClass + '">' +
          '<div class="task-head">' +
            '<div style="min-width:0;flex:1;">' +
              '<div class="task-title">' + escapeHtml(task.title || 'Zamanlı SMS') + '</div>' +
              '<div class="task-badges">' +
                '<span class="badge ' + typeBadgeClass + '">' + escapeHtml(typeLabel) + '</span>' +
                '<span class="badge muted">' + escapeHtml(schedDesc) + '</span>' +
                '<span class="badge emerald">👥 ' + recipients.length + ' alıcı</span>' +
                (task.sentCount > 0 ? '<span class="badge muted">✓ ' + task.sentCount + ' kez atıldı</span>' : '') +
              '</div>' +
            '</div>' +
            '<label class="switch" title="Aktif / Duraklat">' +
              '<input type="checkbox" data-toggle-task="' + escapeHtml(task.id) + '" ' + (status === 'scheduled' ? 'checked' : '') + ' />' +
              '<span class="slider"></span>' +
            '</label>' +
          '</div>' +
          '<div class="countdown-box ' + cdBoxClass + '">' +
            '<div class="countdown-label">' + escapeHtml(cdLabel) + '</div>' +
            '<div class="countdown-time" ' + (status === 'scheduled' ? ('data-countdown-ts="' + (task.nextTriggerAt || 0) + '"') : '') + '>' + escapeHtml(cdVal) + '</div>' +
          '</div>' +
          '<div class="task-msg">' + escapeHtml(task.message || '') + '</div>' +
          '<div class="task-recipients">' +
            (groupNames.length ? ('<b>Gruplar:</b> ' + escapeHtml(groupNames.join(', ')) + '<br/>') : '') +
            '<b>Alıcılar:</b> ' + escapeHtml(recPreviewNames || 'Alıcı seçilmedi') +
          '</div>' +
          '<div class="task-actions">' +
            '<button class="btn btn-ghost btn-sm" data-edit-task="' + escapeHtml(task.id) + '">✏️ Düzenle</button>' +
            '<button class="btn btn-accent btn-sm" data-send-now="' + escapeHtml(task.id) + '">🚀 Şimdi Gönder</button>' +
            '<button class="btn btn-danger btn-sm" data-delete-task="' + escapeHtml(task.id) + '">🗑️ Sil</button>' +
          '</div>' +
        '</div>';
    }

    container.innerHTML = html;
    bindTaskCardEvents();
  }

  function getEffectiveStatus(task) {
    if (!task) return 'paused';
    if (task.status === 'completed' && !task.enabled) return 'completed';
    if (!task.enabled || task.status === 'paused') return 'paused';
    return 'scheduled';
  }

  function bindTaskCardEvents() {
    var toggles = document.querySelectorAll('[data-toggle-task]');
    for (var i = 0; i < toggles.length; i++) {
      toggles[i].onchange = function () {
        var id = this.getAttribute('data-toggle-task');
        toggleTaskEnabled(id, this.checked);
      };
    }
    var edits = document.querySelectorAll('[data-edit-task]');
    for (var j = 0; j < edits.length; j++) {
      edits[j].onclick = function () {
        openTaskModal(this.getAttribute('data-edit-task'));
      };
    }
    var sends = document.querySelectorAll('[data-send-now]');
    for (var s = 0; s < sends.length; s++) {
      sends[s].onclick = function () {
        triggerManualSend(this.getAttribute('data-send-now'));
      };
    }
    var dels = document.querySelectorAll('[data-delete-task]');
    for (var d = 0; d < dels.length; d++) {
      dels[d].onclick = function () {
        deleteTask(this.getAttribute('data-delete-task'));
      };
    }
  }

  function toggleTaskEnabled(taskId, checked) {
    haptic();
    var task = findTaskById(taskId);
    if (!task) return;

    if (checked) {
      var now = Date.now();
      var next = S.computeNextTriggerAt(task, now);
      if (task.scheduleType === 'once' && next <= now) {
        showToast('Tarih geçmişte! Yeniden aktif etmek için görevi düzenleyip yeni tarih/saat seçin.');
        renderTasksTab();
        return;
      }
      task.enabled = true;
      task.status = 'scheduled';
      task.nextTriggerAt = next;
      task.updatedAt = now;
      persistState();
      showToast('Görev aktif edildi • ' + S.formatDateTime(next));
    } else {
      task.enabled = false;
      task.status = 'paused';
      task.updatedAt = Date.now();
      persistState();
      showToast('Görev duraklatıldı');
    }
    renderTasksTab();
  }

  function triggerManualSend(taskId) {
    var task = findTaskById(taskId);
    if (!task) return;
    var recs = S.resolveTaskRecipients(appState, task);
    if (recs.length === 0) {
      showToast('Bu görevde gönderilecek alıcı bulunmuyor');
      return;
    }
    if (!confirm('"' + (task.title || 'Zamanlı SMS') + '" mesajı şimdi ' + recs.length + ' alıcıya gönderilsin mi?')) {
      return;
    }
    haptic();
    if (hasNative && window.AndroidBridge.sendTaskNow) {
      showToast('SMS gönderiliyor...');
      window.AndroidBridge.sendTaskNow(taskId);
    } else {
      // Tarayıcı simülasyonu
      var logEntry = {
        id: uid('l'),
        taskId: task.id,
        taskTitle: task.title || 'Zamanlı SMS',
        message: task.message,
        sentAt: Date.now(),
        manual: true,
        totalCount: recs.length,
        successCount: recs.length,
        failCount: 0,
        results: recs.map(function (r) {
          return { name: r.name, phone: r.phone, status: 'sent_ok', detail: 'Önizleme simülasyonu' };
        })
      };
      task.sentCount = (task.sentCount || 0) + 1;
      task.lastSentAt = Date.now();
      appState.logs.unshift(logEntry);
      persistState();
      renderTasksTab();
      showToast('Tarayıcı önizleme: ' + recs.length + ' alıcı loga kaydedildi');
    }
  }

  function deleteTask(taskId) {
    var task = findTaskById(taskId);
    if (!task) return;
    if (!confirm('"' + (task.title || 'Zamanlı SMS') + '" görevini silmek istiyor musunuz?')) return;
    haptic();
    appState.tasks = appState.tasks.filter(function (t) { return t.id !== taskId; });
    persistState();
    renderTasksTab();
    showToast('Görev silindi ve alarm iptal edildi');
  }

  // ==================== GÖREV OLUŞTUR / DÜZENLE MODALI ====================
  function initYearMonthOptions() {
    var sel = document.getElementById('taskYearMonthSelect');
    if (!sel || sel.options.length > 0) return;
    for (var i = 0; i < S.MONTH_NAMES.length; i++) {
      var opt = document.createElement('option');
      opt.value = String(i + 1);
      opt.textContent = S.MONTH_NAMES[i];
      sel.appendChild(opt);
    }
  }

  function openTaskModal(taskId) {
    haptic();
    initYearMonthOptions();
    refreshSimCards();

    editingTaskId = taskId || null;
    var existing = taskId ? findTaskById(taskId) : null;

    document.getElementById('taskModalTitle').textContent = existing ? 'Zamanlı SMS Düzenle' : 'Yeni Zamanlı SMS';
    document.getElementById('taskTitleInput').value = existing ? (existing.title || '') : '';
    document.getElementById('taskMessageInput').value = existing ? (existing.message || '') : '';
    document.getElementById('taskManualBox').style.display = 'none';
    document.getElementById('taskManualInput').value = '';

    draftTaskRecipients = existing && Array.isArray(existing.recipients)
      ? existing.recipients.map(function (r) { return { name: r.name, phone: r.phone, source: r.source || 'direct' }; })
      : [];
    draftTaskGroupIds = existing && Array.isArray(existing.groupIds) ? existing.groupIds.slice() : [];
    draftScheduleType = existing ? (existing.scheduleType || 'once') : 'once';
    draftWeekDays = existing && Array.isArray(existing.weekDays) && existing.weekDays.length > 0
      ? existing.weekDays.slice()
      : [1, 2, 3, 4, 5];

    var now = new Date();
    document.getElementById('taskDateInput').value = existing && existing.startDate ? existing.startDate : todayIso();
    document.getElementById('taskTimeInput').value = existing && existing.time ? existing.time : defaultNextHourTime();
    document.getElementById('taskMonthDayInput').value = existing && existing.monthDay ? existing.monthDay : now.getDate();
    document.getElementById('taskYearMonthSelect').value = String(existing && existing.yearMonth ? existing.yearMonth : (now.getMonth() + 1));
    document.getElementById('taskYearDayInput').value = existing && existing.yearDay ? existing.yearDay : now.getDate();

    // Çift SIM seçici
    var simWrap = document.getElementById('fieldTaskSim');
    var simSel = document.getElementById('taskSimSelect');
    if (simCards.length > 1) {
      simWrap.style.display = 'block';
      var simOpts = '<option value="-1">Varsayılan SIM</option>';
      for (var s = 0; s < simCards.length; s++) {
        simOpts += '<option value="' + simCards[s].id + '">' + escapeHtml(simCards[s].label) + '</option>';
      }
      simSel.innerHTML = simOpts;
      simSel.value = String(existing && typeof existing.simId === 'number' ? existing.simId : -1);
    } else {
      simWrap.style.display = 'none';
    }

    renderTaskRecipientSelectors();
    updateScheduleTypeUI();
    updateSmsCharCounter();
    updateTaskSchedulePreview();
    openModal('taskModal');
  }

  function renderTaskRecipientSelectors() {
    // Gruplar
    var gWrap = document.getElementById('taskSavedGroupsWrap');
    var gChips = document.getElementById('taskGroupChips');
    if (appState.groups.length > 0) {
      gWrap.style.display = 'block';
      gChips.innerHTML = appState.groups.map(function (g) {
        var sel = draftTaskGroupIds.indexOf(g.id) !== -1;
        return '<button type="button" class="chip selectable ' + (sel ? 'selected' : '') + '" data-pick-group="' + escapeHtml(g.id) + '">' +
          '<span style="width:8px;height:8px;border-radius:50%;background:' + escapeHtml(g.color || '#10b981') + ';display:inline-block;"></span> ' +
          escapeHtml(g.name) + ' (' + (g.members ? g.members.length : 0) + ')' +
          '</button>';
      }).join('');
      var btns = gChips.querySelectorAll('[data-pick-group]');
      for (var i = 0; i < btns.length; i++) {
        btns[i].onclick = function () {
          var gid = this.getAttribute('data-pick-group');
          var idx = draftTaskGroupIds.indexOf(gid);
          if (idx === -1) draftTaskGroupIds.push(gid);
          else draftTaskGroupIds.splice(idx, 1);
          renderTaskRecipientSelectors();
        };
      }
    } else {
      gWrap.style.display = 'none';
    }

    // Kayıtlı tekil kişiler
    var cWrap = document.getElementById('taskSavedContactsWrap');
    var cChips = document.getElementById('taskSavedContactChips');
    if (appState.contacts.length > 0) {
      cWrap.style.display = 'block';
      cChips.innerHTML = appState.contacts.map(function (c) {
        var key = S.phoneKey(c.phone);
        var sel = draftTaskRecipients.some(function (r) { return S.phoneKey(r.phone) === key; });
        return '<button type="button" class="chip selectable ' + (sel ? 'selected' : '') + '" data-pick-saved-contact="' + escapeHtml(c.id) + '">' +
          escapeHtml(c.name) +
          '</button>';
      }).join('');
      var cBtns = cChips.querySelectorAll('[data-pick-saved-contact]');
      for (var j = 0; j < cBtns.length; j++) {
        cBtns[j].onclick = function () {
          var cid = this.getAttribute('data-pick-saved-contact');
          var contact = findContactById(cid);
          if (!contact) return;
          var k = S.phoneKey(contact.phone);
          var existsIdx = -1;
          for (var x = 0; x < draftTaskRecipients.length; x++) {
            if (S.phoneKey(draftTaskRecipients[x].phone) === k) {
              existsIdx = x;
              break;
            }
          }
          if (existsIdx === -1) {
            draftTaskRecipients.push({ name: contact.name, phone: S.normalizePhone(contact.phone), source: 'saved' });
          } else {
            draftTaskRecipients.splice(existsIdx, 1);
          }
          renderTaskRecipientSelectors();
        };
      }
    } else {
      cWrap.style.display = 'none';
    }

    // Seçili toplam alıcı özeti (gruplar + direkt birleşimi)
    var resolved = S.resolveTaskRecipients(appState, {
      recipients: draftTaskRecipients,
      groupIds: draftTaskGroupIds
    });

    document.getElementById('taskSelectedRecipientsSummary').textContent =
      resolved.length > 0
        ? ('Toplam ' + resolved.length + ' benzersiz alıcıya gönderilecek:')
        : 'Henüz alıcı seçilmedi (Rehberden, gruplardan veya elle ekleyin)';

    var selChips = document.getElementById('taskSelectedRecipientsChips');
    selChips.innerHTML = draftTaskRecipients.map(function (r, idx) {
      return '<span class="chip">' +
        escapeHtml(r.name !== r.phone ? (r.name + ' (' + r.phone + ')') : r.phone) +
        '<button type="button" class="chip-x" data-remove-draft-rec="' + idx + '">×</button>' +
        '</span>';
    }).join('') + draftTaskGroupIds.map(function (gid) {
      var g = findGroupById(gid);
      if (!g) return '';
      return '<span class="chip" style="border-color:rgba(56,189,248,0.45);background:rgba(56,189,248,0.14);color:#bae6fd;">' +
        '👥 ' + escapeHtml(g.name) + ' (' + (g.members ? g.members.length : 0) + ')' +
        '<button type="button" class="chip-x" data-remove-draft-grp="' + escapeHtml(gid) + '">×</button>' +
        '</span>';
    }).join('');

    var remRecs = selChips.querySelectorAll('[data-remove-draft-rec]');
    for (var m = 0; m < remRecs.length; m++) {
      remRecs[m].onclick = function () {
        var idx = parseInt(this.getAttribute('data-remove-draft-rec'), 10);
        draftTaskRecipients.splice(idx, 1);
        renderTaskRecipientSelectors();
      };
    }
    var remGrps = selChips.querySelectorAll('[data-remove-draft-grp]');
    for (var n = 0; n < remGrps.length; n++) {
      remGrps[n].onclick = function () {
        var gid = this.getAttribute('data-remove-draft-grp');
        draftTaskGroupIds = draftTaskGroupIds.filter(function (x) { return x !== gid; });
        renderTaskRecipientSelectors();
      };
    }
  }

  function updateScheduleTypeUI() {
    var btns = document.querySelectorAll('#scheduleTypeGrid .type-btn');
    for (var i = 0; i < btns.length; i++) {
      btns[i].classList.toggle('active', btns[i].getAttribute('data-type') === draftScheduleType);
    }

    var isOnce = draftScheduleType === 'once';
    var isDaily = draftScheduleType === 'daily';
    var isWeekly = draftScheduleType === 'weekly';
    var isMonthly = draftScheduleType === 'monthly';
    var isYearly = draftScheduleType === 'yearly';

    document.getElementById('fieldStartDate').style.display = (isOnce || isDaily || isWeekly) ? 'block' : 'none';
    document.getElementById('labelStartDate').textContent = isOnce ? 'Gönderim Tarihi' : 'Başlangıç Tarihi';
    document.getElementById('fieldWeekDays').style.display = isWeekly ? 'block' : 'none';
    document.getElementById('fieldMonthDay').style.display = isMonthly ? 'block' : 'none';
    document.getElementById('fieldYearly').style.display = isYearly ? 'grid' : 'none';

    var dayBtns = document.querySelectorAll('#weekDayGrid .day-btn');
    for (var d = 0; d < dayBtns.length; d++) {
      var val = parseInt(dayBtns[d].getAttribute('data-day'), 10);
      dayBtns[d].classList.toggle('active', draftWeekDays.indexOf(val) !== -1);
    }
  }

  function buildDraftTaskForCalc() {
    return {
      scheduleType: draftScheduleType,
      startDate: document.getElementById('taskDateInput').value,
      time: document.getElementById('taskTimeInput').value || '09:00',
      weekDays: draftWeekDays.slice(),
      monthDay: parseInt(document.getElementById('taskMonthDayInput').value, 10) || 1,
      yearMonth: parseInt(document.getElementById('taskYearMonthSelect').value, 10) || 1,
      yearDay: parseInt(document.getElementById('taskYearDayInput').value, 10) || 1
    };
  }

  function updateTaskSchedulePreview() {
    var preview = document.getElementById('taskSchedulePreview');
    var draft = buildDraftTaskForCalc();
    var now = Date.now();
    var next = S.computeNextTriggerAt(draft, now);
    if (draft.scheduleType === 'once' && next <= now) {
      preview.innerHTML = '⚠️ <b>Seçilen tarih ve saat geçmişte!</b> Lütfen ileri bir tarih/saat seçin.';
      return;
    }
    preview.innerHTML =
      '📅 <b>' + escapeHtml(S.describeSchedule(draft)) + '</b><br/>' +
      '⏱️ İlk gönderim: <b>' + escapeHtml(S.formatDateTime(next)) + '</b> (' + escapeHtml(S.formatCountdown(next, now)) + ' sonra)';
  }

  function updateSmsCharCounter() {
    var msg = document.getElementById('taskMessageInput').value;
    var info = S.countSmsParts(msg);
    document.getElementById('smsCharCounter').textContent =
      info.length + ' karakter • ' + info.parts + ' SMS parçası' + (info.unicode ? ' (Türkçe/Unicode)' : ' (Standart GSM)');
  }

  function saveTaskFromModal() {
    var title = document.getElementById('taskTitleInput').value.trim();
    var message = document.getElementById('taskMessageInput').value.trim();
    var resolved = S.resolveTaskRecipients(appState, {
      recipients: draftTaskRecipients,
      groupIds: draftTaskGroupIds
    });

    if (resolved.length === 0) {
      showToast('En az 1 alıcı veya grup seçmelisiniz');
      return;
    }
    if (!message) {
      showToast('SMS metnini boş bırakamazsınız');
      return;
    }

    var calcTask = buildDraftTaskForCalc();
    if (calcTask.scheduleType === 'weekly' && calcTask.weekDays.length === 0) {
      showToast('Haftalık gönderim için en az 1 gün seçin');
      return;
    }

    var now = Date.now();
    var nextTriggerAt = S.computeNextTriggerAt(calcTask, now);
    if (calcTask.scheduleType === 'once' && nextTriggerAt <= now) {
      showToast('Tek seferlik gönderim için ileri bir tarih ve saat seçin');
      return;
    }

    var simId = -1;
    if (simCards.length > 1) {
      simId = parseInt(document.getElementById('taskSimSelect').value, 10);
      if (isNaN(simId)) simId = -1;
    }

    haptic();
    if (editingTaskId) {
      var existing = findTaskById(editingTaskId);
      if (existing) {
        existing.title = title || (resolved[0].name + (resolved.length > 1 ? (' +' + (resolved.length - 1)) : ''));
        existing.message = message;
        existing.recipients = draftTaskRecipients.slice();
        existing.groupIds = draftTaskGroupIds.slice();
        existing.scheduleType = calcTask.scheduleType;
        existing.startDate = calcTask.startDate;
        existing.time = calcTask.time;
        existing.weekDays = calcTask.weekDays;
        existing.monthDay = calcTask.monthDay;
        existing.yearMonth = calcTask.yearMonth;
        existing.yearDay = calcTask.yearDay;
        existing.simId = simId;
        existing.enabled = true;
        existing.status = 'scheduled';
        existing.nextTriggerAt = nextTriggerAt;
        existing.lastSentTriggerAt = 0;
        existing.updatedAt = now;
      }
      showToast('Görev güncellendi • ' + S.formatDateTime(nextTriggerAt));
    } else {
      appState.tasks.unshift({
        id: uid('t'),
        title: title || (resolved[0].name + (resolved.length > 1 ? (' +' + (resolved.length - 1)) : '')),
        message: message,
        recipients: draftTaskRecipients.slice(),
        groupIds: draftTaskGroupIds.slice(),
        scheduleType: calcTask.scheduleType,
        startDate: calcTask.startDate,
        time: calcTask.time,
        weekDays: calcTask.weekDays,
        monthDay: calcTask.monthDay,
        yearMonth: calcTask.yearMonth,
        yearDay: calcTask.yearDay,
        simId: simId,
        enabled: true,
        status: 'scheduled',
        nextTriggerAt: nextTriggerAt,
        lastSentAt: 0,
        lastSentTriggerAt: 0,
        sentCount: 0,
        createdAt: now,
        updatedAt: now
      });
      showToast('Zamanlı SMS planlandı • ' + S.formatDateTime(nextTriggerAt));
    }

    persistState();
    closeModal('taskModal');
    renderTasksTab();
  }

  // ==================== SEKME 2: KİŞİLER & GRUPLAR ====================
  function renderPeopleTab() {
    document.getElementById('subtabGroupsBtn').classList.toggle('active', currentPeopleSubtab === 'groups');
    document.getElementById('subtabContactsBtn').classList.toggle('active', currentPeopleSubtab === 'contacts');
    document.getElementById('groupsView').style.display = currentPeopleSubtab === 'groups' ? 'block' : 'none';
    document.getElementById('contactsView').style.display = currentPeopleSubtab === 'contacts' ? 'block' : 'none';

    renderGroupsList();
    renderContactsList();
  }

  function renderGroupsList() {
    var container = document.getElementById('groupsContainer');
    if (appState.groups.length === 0) {
      container.innerHTML =
        '<div class="empty-state">' +
        '<div class="empty-icon">👥</div>' +
        '<div style="font-weight:700;color:#e2e8f0;margin-bottom:4px;">Henüz grup oluşturulmadı</div>' +
        '<div>Aile, Ekip veya Müşteriler gibi alıcı grupları kaydedip tek dokunuşla toplu SMS planlayabilirsiniz.</div>' +
        '</div>';
      return;
    }

    container.innerHTML = appState.groups.map(function (g) {
      var members = Array.isArray(g.members) ? g.members : [];
      var names = members.slice(0, 5).map(function (m) { return m.name || m.phone; }).join(', ');
      if (members.length > 5) names += ' +' + (members.length - 5) + ' kişi daha';
      return (
        '<div class="card">' +
          '<div class="task-head">' +
            '<div style="display:flex;align-items:center;gap:10px;min-width:0;">' +
              '<span style="width:14px;height:14px;border-radius:50%;background:' + escapeHtml(g.color || '#10b981') + ';flex-shrink:0;"></span>' +
              '<div>' +
                '<div class="task-title">' + escapeHtml(g.name) + '</div>' +
                '<div class="helper-note" style="margin:0;">' + members.length + ' üye</div>' +
              '</div>' +
            '</div>' +
          '</div>' +
          '<div class="task-recipients" style="margin-top:4px;">' + escapeHtml(names || 'Üye eklenmemiş') + '</div>' +
          '<div class="task-actions">' +
            '<button class="btn btn-ghost btn-sm" data-edit-group="' + escapeHtml(g.id) + '">✏️ Düzenle</button>' +
            '<button class="btn btn-danger btn-sm" data-delete-group="' + escapeHtml(g.id) + '">🗑️ Sil</button>' +
          '</div>' +
        '</div>'
      );
    }).join('');

    var edits = container.querySelectorAll('[data-edit-group]');
    for (var i = 0; i < edits.length; i++) {
      edits[i].onclick = function () { openGroupModal(this.getAttribute('data-edit-group')); };
    }
    var dels = container.querySelectorAll('[data-delete-group]');
    for (var j = 0; j < dels.length; j++) {
      dels[j].onclick = function () { deleteGroup(this.getAttribute('data-delete-group')); };
    }
  }

  function renderContactsList() {
    var container = document.getElementById('contactsContainer');
    var q = (document.getElementById('savedContactSearch').value || '').trim().toLowerCase();
    var list = appState.contacts.filter(function (c) {
      if (!q) return true;
      return (c.name || '').toLowerCase().indexOf(q) !== -1 ||
        (c.phone || '').toLowerCase().indexOf(q) !== -1 ||
        (c.note || '').toLowerCase().indexOf(q) !== -1;
    });

    if (list.length === 0) {
      container.innerHTML =
        '<div class="empty-state">' +
        '<div class="empty-icon">👤</div>' +
        '<div style="font-weight:700;color:#e2e8f0;margin-bottom:4px;">' + (q ? 'Eşleşen kişi bulunamadı' : 'Henüz kayıtlı kişi yok') + '</div>' +
        '<div>Telefon rehberinden tek/çoklu kişi aktarabilir veya elle ekleyebilirsiniz.</div>' +
        '</div>';
      return;
    }

    container.innerHTML = list.map(function (c) {
      return (
        '<div class="card" style="padding:12px 14px;">' +
          '<div class="task-head" style="margin-bottom:4px;">' +
            '<div style="min-width:0;">' +
              '<div class="task-title" style="font-size:15px;">' + escapeHtml(c.name) + '</div>' +
              '<div class="contact-phone">' + escapeHtml(c.phone) + (c.note ? (' • ' + escapeHtml(c.note)) : '') + '</div>' +
            '</div>' +
            '<div style="display:flex;gap:6px;flex-shrink:0;">' +
              '<button class="btn btn-ghost btn-sm" data-edit-contact="' + escapeHtml(c.id) + '">✏️</button>' +
              '<button class="btn btn-danger btn-sm" data-delete-contact="' + escapeHtml(c.id) + '">🗑️</button>' +
            '</div>' +
          '</div>' +
        '</div>'
      );
    }).join('');

    var edits = container.querySelectorAll('[data-edit-contact]');
    for (var i = 0; i < edits.length; i++) {
      edits[i].onclick = function () { openContactModal(this.getAttribute('data-edit-contact')); };
    }
    var dels = container.querySelectorAll('[data-delete-contact]');
    for (var j = 0; j < dels.length; j++) {
      dels[j].onclick = function () { deleteContact(this.getAttribute('data-delete-contact')); };
    }
  }

  function openContactModal(contactId) {
    haptic();
    editingContactId = contactId || null;
    var existing = contactId ? findContactById(contactId) : null;
    document.getElementById('contactModalTitle').textContent = existing ? 'Kişiyi Düzenle' : 'Yeni Kişi Kaydet';
    document.getElementById('contactNameInput').value = existing ? (existing.name || '') : '';
    document.getElementById('contactPhoneInput').value = existing ? (existing.phone || '') : '';
    document.getElementById('contactNoteInput').value = existing ? (existing.note || '') : '';
    openModal('contactModal');
  }

  function saveContactFromModal() {
    var name = document.getElementById('contactNameInput').value.trim();
    var phone = S.normalizePhone(document.getElementById('contactPhoneInput').value);
    var note = document.getElementById('contactNoteInput').value.trim();
    if (!phone || phone.length < 3) {
      showToast('Geçerli bir telefon numarası girin');
      return;
    }
    if (!name) name = phone;

    haptic();
    if (editingContactId) {
      var existing = findContactById(editingContactId);
      if (existing) {
        existing.name = name;
        existing.phone = phone;
        existing.note = note;
      }
      showToast('Kişi güncellendi');
    } else {
      var key = S.phoneKey(phone);
      var dup = appState.contacts.find(function (c) { return S.phoneKey(c.phone) === key; });
      if (dup) {
        dup.name = name;
        dup.phone = phone;
        dup.note = note;
        showToast('Aynı numara zaten kayıtlıydı, güncellendi');
      } else {
        appState.contacts.unshift({
          id: uid('c'),
          name: name,
          phone: phone,
          note: note,
          createdAt: Date.now()
        });
        showToast('Kişi kaydedildi');
      }
    }
    persistState();
    closeModal('contactModal');
    renderPeopleTab();
  }

  function deleteContact(contactId) {
    var c = findContactById(contactId);
    if (!c) return;
    if (!confirm('"' + c.name + '" kişisini silmek istiyor musunuz?')) return;
    haptic();
    appState.contacts = appState.contacts.filter(function (x) { return x.id !== contactId; });
    persistState();
    renderPeopleTab();
    showToast('Kişi silindi');
  }

  // ==================== GRUP MODALI ====================
  function openGroupModal(groupId) {
    haptic();
    editingGroupId = groupId || null;
    var existing = groupId ? findGroupById(groupId) : null;
    document.getElementById('groupModalTitle').textContent = existing ? 'Grubu Düzenle' : 'Yeni Grup Oluştur';
    document.getElementById('groupNameInput').value = existing ? (existing.name || '') : '';
    draftGroupColor = existing && existing.color ? existing.color : GROUP_COLORS[0];
    draftGroupMembers = existing && Array.isArray(existing.members)
      ? existing.members.map(function (m) { return { name: m.name, phone: m.phone }; })
      : [];
    document.getElementById('groupManualBox').style.display = 'none';
    document.getElementById('groupManualInput').value = '';

    renderGroupColorDots();
    renderGroupMembersUI();
    openModal('groupModal');
  }

  function renderGroupColorDots() {
    var wrap = document.getElementById('groupColorDots');
    wrap.innerHTML = GROUP_COLORS.map(function (col) {
      return '<button type="button" class="color-dot ' + (col === draftGroupColor ? 'active' : '') + '" style="background:' + col + ';" data-gcolor="' + col + '"></button>';
    }).join('');
    var dots = wrap.querySelectorAll('[data-gcolor]');
    for (var i = 0; i < dots.length; i++) {
      dots[i].onclick = function () {
        draftGroupColor = this.getAttribute('data-gcolor');
        renderGroupColorDots();
      };
    }
  }

  function renderGroupMembersUI() {
    var cWrap = document.getElementById('groupSavedContactsWrap');
    var cChips = document.getElementById('groupSavedContactChips');
    if (appState.contacts.length > 0) {
      cWrap.style.display = 'block';
      cChips.innerHTML = appState.contacts.map(function (c) {
        var key = S.phoneKey(c.phone);
        var sel = draftGroupMembers.some(function (m) { return S.phoneKey(m.phone) === key; });
        return '<button type="button" class="chip selectable ' + (sel ? 'selected' : '') + '" data-grp-pick-contact="' + escapeHtml(c.id) + '">' + escapeHtml(c.name) + '</button>';
      }).join('');
      var btns = cChips.querySelectorAll('[data-grp-pick-contact]');
      for (var i = 0; i < btns.length; i++) {
        btns[i].onclick = function () {
          var contact = findContactById(this.getAttribute('data-grp-pick-contact'));
          if (!contact) return;
          var key = S.phoneKey(contact.phone);
          var idx = -1;
          for (var x = 0; x < draftGroupMembers.length; x++) {
            if (S.phoneKey(draftGroupMembers[x].phone) === key) { idx = x; break; }
          }
          if (idx === -1) draftGroupMembers.push({ name: contact.name, phone: S.normalizePhone(contact.phone) });
          else draftGroupMembers.splice(idx, 1);
          renderGroupMembersUI();
        };
      }
    } else {
      cWrap.style.display = 'none';
    }

    document.getElementById('groupMembersSummary').textContent =
      draftGroupMembers.length > 0 ? ('Grupta ' + draftGroupMembers.length + ' üye var:') : 'Henüz üye eklenmedi';

    var chips = document.getElementById('groupMembersChips');
    chips.innerHTML = draftGroupMembers.map(function (m, idx) {
      return '<span class="chip">' +
        escapeHtml(m.name !== m.phone ? (m.name + ' (' + m.phone + ')') : m.phone) +
        '<button type="button" class="chip-x" data-rem-grp-mem="' + idx + '">×</button>' +
        '</span>';
    }).join('');
    var rems = chips.querySelectorAll('[data-rem-grp-mem]');
    for (var r = 0; r < rems.length; r++) {
      rems[r].onclick = function () {
        draftGroupMembers.splice(parseInt(this.getAttribute('data-rem-grp-mem'), 10), 1);
        renderGroupMembersUI();
      };
    }
  }

  function saveGroupFromModal() {
    var name = document.getElementById('groupNameInput').value.trim();
    if (!name) {
      showToast('Grup adı girin');
      return;
    }
    if (draftGroupMembers.length === 0) {
      showToast('Gruba en az 1 kişi ekleyin');
      return;
    }
    haptic();
    if (editingGroupId) {
      var g = findGroupById(editingGroupId);
      if (g) {
        g.name = name;
        g.color = draftGroupColor;
        g.members = draftGroupMembers.slice();
      }
      showToast('Grup güncellendi');
    } else {
      appState.groups.unshift({
        id: uid('g'),
        name: name,
        color: draftGroupColor,
        members: draftGroupMembers.slice(),
        createdAt: Date.now()
      });
      showToast('Grup oluşturuldu');
    }
    persistState();
    closeModal('groupModal');
    renderPeopleTab();
  }

  function deleteGroup(groupId) {
    var g = findGroupById(groupId);
    if (!g) return;
    if (!confirm('"' + g.name + '" grubunu silmek istiyor musunuz?')) return;
    haptic();
    appState.groups = appState.groups.filter(function (x) { return x.id !== groupId; });
    for (var i = 0; i < appState.tasks.length; i++) {
      if (Array.isArray(appState.tasks[i].groupIds)) {
        appState.tasks[i].groupIds = appState.tasks[i].groupIds.filter(function (gid) { return gid !== groupId; });
      }
    }
    persistState();
    renderPeopleTab();
    showToast('Grup silindi');
  }

  // ==================== REHBERDEN ÇOKLU SEÇİCİ ====================
  function openPhoneContactPicker(target) {
    haptic();
    phonePickerTarget = target;
    phonePickerSelected = {};

    // Mevcut seçimleri işaretle
    var preset = [];
    if (target === 'task') preset = draftTaskRecipients;
    else if (target === 'group') preset = draftGroupMembers;
    for (var i = 0; i < preset.length; i++) {
      var k = S.phoneKey(preset[i].phone);
      if (k) phonePickerSelected[k] = { name: preset[i].name, phone: S.normalizePhone(preset[i].phone) };
    }

    document.getElementById('phonePickerSearch').value = '';
    openModal('phonePickerModal');

    if (hasNative && window.AndroidBridge.loadDeviceContactsAsync) {
      contactsLoading = true;
      document.getElementById('phonePickerList').innerHTML =
        '<div class="empty-state" style="padding:24px;">📱 Telefon rehberi yükleniyor...</div>';
      window.AndroidBridge.loadDeviceContactsAsync();
    } else {
      // Tarayıcı test demo rehberi
      deviceContacts = [
        { name: 'Ahmet Yılmaz', phone: '+905551112233' },
        { name: 'Ayşe Demir', phone: '+905324445566' },
        { name: 'Mehmet Kaya', phone: '+905447778899' }
      ];
      contactsLoading = false;
      renderPhonePickerList();
    }
  }

  function renderPhonePickerList() {
    var listEl = document.getElementById('phonePickerList');
    var q = (document.getElementById('phonePickerSearch').value || '').trim().toLowerCase();

    var selectedCount = Object.keys(phonePickerSelected).length;
    document.getElementById('phonePickerCount').textContent = selectedCount + ' kişi seçildi';

    if (contactsLoading) return;

    if (!permissions.contacts && hasNative) {
      listEl.innerHTML =
        '<div class="empty-state" style="padding:24px;">' +
        '<div style="margin-bottom:10px;">Rehberinizi listeleyebilmek için Rehber Okuma izni gerekiyor.</div>' +
        '<button type="button" class="btn btn-primary btn-sm" id="btnGrantContactsInline">📱 Rehber İzni Ver</button>' +
        '</div>';
      var b = document.getElementById('btnGrantContactsInline');
      if (b) b.onclick = function () { window.AndroidBridge.requestCorePermissions(); };
      return;
    }

    var filtered = deviceContacts.filter(function (c) {
      if (!q) return true;
      return (c.name || '').toLowerCase().indexOf(q) !== -1 ||
        (c.phone || '').toLowerCase().indexOf(q) !== -1;
    });

    if (filtered.length === 0) {
      listEl.innerHTML = '<div class="empty-state" style="padding:24px;">Rehberde eşleşen kişi bulunamadı.</div>';
      return;
    }

    var limit = Math.min(filtered.length, 300);
    var html = '';
    for (var i = 0; i < limit; i++) {
      var c = filtered[i];
      var key = S.phoneKey(c.phone);
      var checked = !!phonePickerSelected[key];
      html +=
        '<label class="contact-row">' +
          '<input type="checkbox" data-pcontact-key="' + escapeHtml(key) + '" data-pcontact-name="' + escapeHtml(c.name) + '" data-pcontact-phone="' + escapeHtml(c.phone) + '" ' + (checked ? 'checked' : '') + ' />' +
          '<div class="contact-meta">' +
            '<div class="contact-name">' + escapeHtml(c.name) + '</div>' +
            '<div class="contact-phone">' + escapeHtml(c.phone) + '</div>' +
          '</div>' +
        '</label>';
    }
    if (filtered.length > limit) {
      html += '<div class="helper-note" style="padding:10px;text-align:center;">Toplam ' + filtered.length + ' kişiden ilk ' + limit + ' gösteriliyor. Arama yaparak filtreleyin.</div>';
    }
    listEl.innerHTML = html;

    var boxes = listEl.querySelectorAll('input[type="checkbox"]');
    for (var bIdx = 0; bIdx < boxes.length; bIdx++) {
      boxes[bIdx].onchange = function () {
        var key = this.getAttribute('data-pcontact-key');
        if (this.checked) {
          phonePickerSelected[key] = {
            name: this.getAttribute('data-pcontact-name'),
            phone: this.getAttribute('data-pcontact-phone')
          };
        } else {
          delete phonePickerSelected[key];
        }
        document.getElementById('phonePickerCount').textContent = Object.keys(phonePickerSelected).length + ' kişi seçildi';
      };
    }
  }

  function confirmPhonePickerSelection() {
    var keys = Object.keys(phonePickerSelected);
    if (keys.length === 0) {
      showToast('En az bir kişi seçin');
      return;
    }
    haptic();
    var chosen = keys.map(function (k) { return phonePickerSelected[k]; });

    if (phonePickerTarget === 'task') {
      mergeUniqueIntoList(draftTaskRecipients, chosen, 'phonebook');
      renderTaskRecipientSelectors();
      showToast(chosen.length + ' kişi alıcılara eklendi');
    } else if (phonePickerTarget === 'group') {
      mergeUniqueIntoList(draftGroupMembers, chosen, 'phonebook');
      renderGroupMembersUI();
      showToast(chosen.length + ' kişi gruba eklendi');
    } else if (phonePickerTarget === 'contacts') {
      var added = 0;
      for (var i = 0; i < chosen.length; i++) {
        var k = S.phoneKey(chosen[i].phone);
        var exists = appState.contacts.some(function (c) { return S.phoneKey(c.phone) === k; });
        if (!exists) {
          appState.contacts.unshift({
            id: uid('c'),
            name: chosen[i].name,
            phone: S.normalizePhone(chosen[i].phone),
            note: 'Rehber',
            createdAt: Date.now()
          });
          added++;
        }
      }
      persistState();
      renderPeopleTab();
      showToast(added > 0 ? (added + ' kişi kayıtlı kişilere aktarıldı') : 'Seçilen kişiler zaten kayıtlı');
    }
    closeModal('phonePickerModal');
  }

  function mergeUniqueIntoList(targetList, incoming, source) {
    var existingKeys = {};
    for (var i = 0; i < targetList.length; i++) {
      existingKeys[S.phoneKey(targetList[i].phone)] = true;
    }
    for (var j = 0; j < incoming.length; j++) {
      var phone = S.normalizePhone(incoming[j].phone);
      var key = S.phoneKey(phone);
      if (phone && key && !existingKeys[key]) {
        existingKeys[key] = true;
        targetList.push({ name: incoming[j].name || phone, phone: phone, source: source });
      }
    }
  }

  // ==================== SEKME 3: GEÇMİŞ ====================
  function renderLogsTab() {
    var container = document.getElementById('logsContainer');
    if (appState.logs.length === 0) {
      container.innerHTML =
        '<div class="empty-state">' +
        '<div class="empty-icon">📋</div>' +
        '<div style="font-weight:700;color:#e2e8f0;margin-bottom:4px;">Gönderim geçmişi boş</div>' +
        '<div>Otomatik veya manuel gönderilen SMS kayıtları kişi bazlı sonuçlarıyla burada görünür.</div>' +
        '</div>';
      return;
    }

    container.innerHTML = appState.logs.map(function (log) {
      var results = Array.isArray(log.results) ? log.results : [];
      var rows = results.map(function (r) {
        var isErr = r.status === 'failed';
        return (
          '<div class="log-rec-row">' +
            '<div style="min-width:0;">' +
              '<div style="font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + escapeHtml(r.name || r.phone) + '</div>' +
              '<div class="contact-phone">' + escapeHtml(r.phone) + '</div>' +
            '</div>' +
            '<span class="badge ' + (isErr ? 'danger' : 'emerald') + '">' + escapeHtml(r.detail || (isErr ? 'Hata' : 'Gönderildi')) + '</span>' +
          '</div>'
        );
      }).join('');

      return (
        '<div class="card">' +
          '<div class="task-head">' +
            '<div>' +
              '<div class="task-title" style="font-size:15px;">' + escapeHtml(log.taskTitle || 'Zamanlı SMS') + '</div>' +
              '<div class="task-badges">' +
                '<span class="badge muted">' + escapeHtml(S.formatDateTime(log.sentAt)) + '</span>' +
                (log.manual ? '<span class="badge amber">Manuel</span>' : '<span class="badge">Otomatik</span>') +
                '<span class="badge emerald">✓ ' + (log.successCount || 0) + '</span>' +
                ((log.failCount || 0) > 0 ? '<span class="badge danger">✕ ' + log.failCount + '</span>' : '') +
              '</div>' +
            '</div>' +
          '</div>' +
          '<div class="task-msg" style="margin-bottom:6px;">' + escapeHtml(log.message || '') + '</div>' +
          '<div class="log-details">' + rows + '</div>' +
        '</div>'
      );
    }).join('');
  }

  // ==================== SEKME 4: YEDEK & İZİNLER ====================
  function renderBackupTab() {
    renderPermissionsCard();

    document.getElementById('chkKeepAlive').checked = appState.settings.keepAliveService !== false;
    document.getElementById('chkNotifyOnSend').checked = appState.settings.notifyOnSend !== false;

    var simRow = document.getElementById('defaultSimRow');
    var simSel = document.getElementById('defaultSimSelect');
    if (simCards.length > 1) {
      simRow.style.display = 'flex';
      var opts = '<option value="-1">Sistem Varsayılanı</option>';
      for (var i = 0; i < simCards.length; i++) {
        opts += '<option value="' + simCards[i].id + '">' + escapeHtml(simCards[i].label) + '</option>';
      }
      simSel.innerHTML = opts;
      simSel.value = String(appState.settings.defaultSimId != null ? appState.settings.defaultSimId : -1);
    } else {
      simRow.style.display = 'none';
    }

    var pathText = (hasNative && window.AndroidBridge.getStoragePath)
      ? window.AndroidBridge.getStoragePath()
      : 'Dahili Depolama / Documents/OtoSMS/oto_sms_verisi.json';
    document.getElementById('storagePathBox').textContent = pathText;

    renderBackupFilesList();
  }

  function renderPermissionsCard() {
    var list = [
      {
        title: 'SMS Gönderme İzni',
        sub: 'Zamanı gelince mesajları otomatik göndermek için zorunlu',
        ok: permissions.sms,
        action: 'core'
      },
      {
        title: 'Pil Optimizasyonu Muafiyeti',
        sub: 'Uygulama kapalı ve ekran kilitliyken pil kısıtını kapatır',
        ok: permissions.batteryIgnored,
        action: 'battery'
      },
      {
        title: 'Tam Zamanlı Alarm İzni',
        sub: 'Android Doze modunda tam dakikasında SMS tetiklemek için',
        ok: permissions.exactAlarm,
        action: 'alarm'
      },
      {
        title: 'Rehber Okuma İzni',
        sub: 'Telefon rehberinden tekli veya çoklu kişi seçimi için',
        ok: permissions.contacts,
        action: 'core'
      },
      {
        title: 'Bildirim İzni',
        sub: 'Arka plan zamanlayıcı ve SMS gönderim rapor bildirimi',
        ok: permissions.notifications,
        action: 'core'
      },
      {
        title: 'Kalıcı Klasör Doğrudan Erişimi (İsteğe Bağlı)',
        sub: 'Documents/OtoSMS klasörüne kesintisiz kalıcı dosya yazma',
        ok: permissions.allFiles,
        action: 'files'
      }
    ];

    var el = document.getElementById('permissionsList');
    el.innerHTML = list.map(function (p) {
      return (
        '<div class="perm-row">' +
          '<div style="min-width:0;flex:1;">' +
            '<div class="perm-info-title">' + escapeHtml(p.title) + '</div>' +
            '<div class="perm-info-sub">' + escapeHtml(p.sub) + '</div>' +
          '</div>' +
          (p.ok
            ? '<span class="badge emerald">✓ Aktif</span>'
            : '<button class="btn btn-amber btn-sm" data-perm-action="' + p.action + '">İzin Ver</button>') +
        '</div>'
      );
    }).join('');

    var btns = el.querySelectorAll('[data-perm-action]');
    for (var i = 0; i < btns.length; i++) {
      btns[i].onclick = function () {
        if (!hasNative) {
          showToast('İzin ayarları yalnızca Android APK üzerinde çalışır');
          return;
        }
        var act = this.getAttribute('data-perm-action');
        if (act === 'core') window.AndroidBridge.requestCorePermissions();
        else if (act === 'battery') window.AndroidBridge.requestBatteryExemption();
        else if (act === 'alarm') window.AndroidBridge.requestExactAlarmPermission();
        else if (act === 'files') window.AndroidBridge.requestAllFilesAccess();
      };
    }
  }

  function renderBackupFilesList() {
    var container = document.getElementById('backupFilesContainer');
    var files = [];
    if (hasNative && window.AndroidBridge.listBackupFiles) {
      try {
        files = JSON.parse(window.AndroidBridge.listBackupFiles() || '[]');
      } catch (e) {
        files = [];
      }
    }

    if (!files || files.length === 0) {
      container.innerHTML =
        '<div class="helper-note" style="padding:8px 0;">Henüz kayıtlı yedek dosyası bulunamadı. Yukarıdaki <b>Anında Yedek Al</b> butonuyla telefonunuza yedek oluşturabilirsiniz.</div>';
      return;
    }

    container.innerHTML = files.map(function (f) {
      var kb = Math.max(1, Math.round((f.size || 0) / 1024));
      return (
        '<div class="backup-item">' +
          '<div class="backup-item-top">' +
            '<div>' +
              '<div class="backup-name">' + escapeHtml(f.name) + (f.isPrimary ? ' <span class="badge emerald">Ana Veri</span>' : '') + '</div>' +
              '<div class="backup-meta">' + escapeHtml(f.date || '') + ' • ' + kb + ' KB</div>' +
            '</div>' +
          '</div>' +
          '<div style="display:flex;gap:8px;flex-wrap:wrap;">' +
            '<button class="btn btn-amber btn-sm" data-restore-file="' + escapeHtml(f.name) + '" data-restore-merge="0">♻️ Geri Yükle</button>' +
            '<button class="btn btn-ghost btn-sm" data-restore-file="' + escapeHtml(f.name) + '" data-restore-merge="1">🔀 Birleştir</button>' +
          '</div>' +
        '</div>'
      );
    }).join('');

    var btns = container.querySelectorAll('[data-restore-file]');
    for (var i = 0; i < btns.length; i++) {
      btns[i].onclick = function () {
        var name = this.getAttribute('data-restore-file');
        var merge = this.getAttribute('data-restore-merge') === '1';
        var msg = merge
          ? ('"' + name + '" yedeği mevcut verilerle birleştirilsin mi?')
          : ('Mevcut tüm veriler "' + name + '" yedeği ile değiştirilsin mi?');
        if (!confirm(msg)) return;
        haptic();
        var restored = window.AndroidBridge.restoreBackupFile(name, merge);
        if (restored) {
          appState = normalizeState(JSON.parse(restored));
          renderAll();
          showToast(merge ? 'Yedek verileri birleştirildi ve alarmlar güncellendi' : 'Yedek geri yüklendi ve alarmlar kuruldu');
        } else {
          showToast('Yedek dosyası okunamadı');
        }
      };
    }
  }

  // ==================== YARDIMCILAR ====================
  function findTaskById(id) {
    for (var i = 0; i < appState.tasks.length; i++) {
      if (appState.tasks[i].id === id) return appState.tasks[i];
    }
    return null;
  }

  function findGroupById(id) {
    for (var i = 0; i < appState.groups.length; i++) {
      if (appState.groups[i].id === id) return appState.groups[i];
    }
    return null;
  }

  function findContactById(id) {
    for (var i = 0; i < appState.contacts.length; i++) {
      if (appState.contacts[i].id === id) return appState.contacts[i];
    }
    return null;
  }

  function renderAll() {
    renderTasksTab();
    renderPeopleTab();
    renderLogsTab();
    renderBackupTab();
  }

  // ==================== CANLI GERİ SAYIM TİCK ====================
  function startCountdownLoop() {
    setInterval(function () {
      var now = Date.now();
      var nodes = document.querySelectorAll('[data-countdown-ts]');
      for (var i = 0; i < nodes.length; i++) {
        var ts = parseInt(nodes[i].getAttribute('data-countdown-ts'), 10);
        if (ts > 0) {
          nodes[i].textContent = S.formatCountdown(ts, now);
        }
      }
      var taskModal = document.getElementById('taskModal');
      if (taskModal && taskModal.classList.contains('open')) {
        updateTaskSchedulePreview();
      }
    }, 1000);
  }

  // ==================== NATIVE CALLBACK'LER ====================
  window.onNativeStateChanged = function () {
    loadAppState();
    renderAll();
  };

  window.onNativePermissionsUpdated = function (json) {
    try {
      if (json) permissions = JSON.parse(json);
    } catch (e) {}
    refreshSimCards();
    renderTopAndBanner();
    if (currentTab === 'backup') renderBackupTab();
    var picker = document.getElementById('phonePickerModal');
    if (picker && picker.classList.contains('open') && permissions.contacts && deviceContacts.length === 0) {
      window.AndroidBridge.loadDeviceContactsAsync();
    }
  };

  window.onNativeContactsLoaded = function (json) {
    contactsLoading = false;
    try {
      var parsed = JSON.parse(json || '{}');
      if (parsed.permissionDenied) {
        permissions.contacts = false;
      } else {
        permissions.contacts = true;
        deviceContacts = Array.isArray(parsed.contacts) ? parsed.contacts : [];
      }
    } catch (e) {
      deviceContacts = [];
    }
    renderPhonePickerList();
  };

  window.onNativeManualSendDone = function (json) {
    loadAppState();
    renderAll();
    try {
      var res = JSON.parse(json || '{}');
      if (res.ok) {
        showToast('Gönderim tamamlandı: ' + res.successCount + ' başarılı, ' + res.failCount + ' hatalı');
      } else {
        showToast('Gönderilemedi: ' + (res.reason || 'Bilinmeyen hata'));
      }
    } catch (e) {
      showToast('Gönderim işlemi tamamlandı');
    }
  };

  window.onNativeDataImported = function (json) {
    try {
      appState = normalizeState(JSON.parse(json));
      renderAll();
      showToast('Yedek başarıyla geri yüklendi ve alarmlar kuruldu');
    } catch (e) {
      showToast('Yedek verisi işlenemedi');
    }
  };

  window.onNativeToast = function (msg) {
    if (msg) showToast(msg);
  };

  // ==================== OLAY BAĞLANTILARI ====================
  function bindEvents() {
    // Alt menü
    var navs = document.querySelectorAll('.nav-item');
    for (var i = 0; i < navs.length; i++) {
      navs[i].onclick = function () {
        haptic();
        switchTab(this.getAttribute('data-tab'));
      };
    }

    // Görev filtreleri
    var filters = document.querySelectorAll('#taskFilters .pill-btn');
    for (var f = 0; f < filters.length; f++) {
      filters[f].onclick = function () {
        haptic();
        currentTaskFilter = this.getAttribute('data-filter');
        for (var x = 0; x < filters.length; x++) {
          filters[x].classList.toggle('active', filters[x] === this);
        }
        renderTasksTab();
      };
    }

    // FAB
    document.getElementById('fabNewTask').onclick = function () {
      openTaskModal(null);
    };

    // Modal kapatma
    var closes = document.querySelectorAll('[data-close]');
    for (var c = 0; c < closes.length; c++) {
      closes[c].onclick = function () {
        closeModal(this.getAttribute('data-close'));
      };
    }
    var overlays = document.querySelectorAll('.modal-overlay');
    for (var o = 0; o < overlays.length; o++) {
      overlays[o].onclick = function (e) {
        if (e.target === this) closeModal(this.id);
      };
    }

    // Görev modal içi
    document.getElementById('btnTaskPickPhoneContacts').onclick = function () {
      openPhoneContactPicker('task');
    };
    document.getElementById('btnTaskToggleManual').onclick = function () {
      var box = document.getElementById('taskManualBox');
      box.style.display = box.style.display === 'none' ? 'block' : 'none';
    };
    document.getElementById('btnTaskAddManual').onclick = function () {
      var raw = document.getElementById('taskManualInput').value;
      var parsed = S.parseManualPhones(raw);
      if (parsed.length === 0) {
        showToast('Geçerli telefon numarası yazın');
        return;
      }
      mergeUniqueIntoList(draftTaskRecipients, parsed, 'manual');
      document.getElementById('taskManualInput').value = '';
      renderTaskRecipientSelectors();
      showToast(parsed.length + ' numara eklendi');
    };

    document.getElementById('taskMessageInput').oninput = updateSmsCharCounter;

    var typeBtns = document.querySelectorAll('#scheduleTypeGrid .type-btn');
    for (var t = 0; t < typeBtns.length; t++) {
      typeBtns[t].onclick = function () {
        haptic();
        draftScheduleType = this.getAttribute('data-type');
        updateScheduleTypeUI();
        updateTaskSchedulePreview();
      };
    }

    var dayBtns = document.querySelectorAll('#weekDayGrid .day-btn');
    for (var d = 0; d < dayBtns.length; d++) {
      dayBtns[d].onclick = function () {
        haptic();
        var day = parseInt(this.getAttribute('data-day'), 10);
        var idx = draftWeekDays.indexOf(day);
        if (idx === -1) draftWeekDays.push(day);
        else draftWeekDays.splice(idx, 1);
        updateScheduleTypeUI();
        updateTaskSchedulePreview();
      };
    }

    ['taskDateInput', 'taskTimeInput', 'taskMonthDayInput', 'taskYearMonthSelect', 'taskYearDayInput'].forEach(function (id) {
      var el = document.getElementById(id);
      if (el) {
        el.onchange = updateTaskSchedulePreview;
        el.oninput = updateTaskSchedulePreview;
      }
    });

    document.getElementById('btnSaveTask').onclick = saveTaskFromModal;

    // Kişi & Grup alt sekmeleri
    document.getElementById('subtabGroupsBtn').onclick = function () {
      currentPeopleSubtab = 'groups';
      renderPeopleTab();
    };
    document.getElementById('subtabContactsBtn').onclick = function () {
      currentPeopleSubtab = 'contacts';
      renderPeopleTab();
    };
    document.getElementById('btnNewGroup').onclick = function () { openGroupModal(null); };
    document.getElementById('btnNewContact').onclick = function () { openContactModal(null); };
    document.getElementById('btnImportContactsFromPhone').onclick = function () { openPhoneContactPicker('contacts'); };
    document.getElementById('savedContactSearch').oninput = renderContactsList;
    document.getElementById('btnSaveContact').onclick = saveContactFromModal;

    // Grup modal içi
    document.getElementById('btnGroupPickPhoneContacts').onclick = function () { openPhoneContactPicker('group'); };
    document.getElementById('btnGroupToggleManual').onclick = function () {
      var box = document.getElementById('groupManualBox');
      box.style.display = box.style.display === 'none' ? 'block' : 'none';
    };
    document.getElementById('btnGroupAddManual').onclick = function () {
      var parsed = S.parseManualPhones(document.getElementById('groupManualInput').value);
      if (parsed.length === 0) {
        showToast('Geçerli telefon numarası yazın');
        return;
      }
      mergeUniqueIntoList(draftGroupMembers, parsed, 'manual');
      document.getElementById('groupManualInput').value = '';
      renderGroupMembersUI();
      showToast(parsed.length + ' üye eklendi');
    };
    document.getElementById('btnSaveGroup').onclick = saveGroupFromModal;

    // Rehber seçici modal içi
    document.getElementById('phonePickerSearch').oninput = renderPhonePickerList;
    document.getElementById('btnPhonePickerSelectVisible').onclick = function () {
      var boxes = document.querySelectorAll('#phonePickerList input[type="checkbox"]');
      for (var i = 0; i < boxes.length; i++) {
        boxes[i].checked = true;
        var k = boxes[i].getAttribute('data-pcontact-key');
        phonePickerSelected[k] = {
          name: boxes[i].getAttribute('data-pcontact-name'),
          phone: boxes[i].getAttribute('data-pcontact-phone')
        };
      }
      document.getElementById('phonePickerCount').textContent = Object.keys(phonePickerSelected).length + ' kişi seçildi';
    };
    document.getElementById('btnPhonePickerClear').onclick = function () {
      phonePickerSelected = {};
      renderPhonePickerList();
    };
    document.getElementById('btnPhonePickerConfirm').onclick = confirmPhonePickerSelection;

    // Geçmiş temizle
    document.getElementById('btnClearLogs').onclick = function () {
      if (appState.logs.length === 0) return;
      if (!confirm('Tüm gönderim geçmişi temizlensin mi?')) return;
      haptic();
      appState.logs = [];
      persistState();
      renderLogsTab();
      showToast('Geçmiş temizlendi');
    };

    // Ayarlar & Yedekleme
    document.getElementById('chkKeepAlive').onchange = function () {
      appState.settings.keepAliveService = this.checked;
      persistState();
      showToast(this.checked ? 'Arka plan zamanlayıcı servisi açıldı' : 'Arka plan zamanlayıcı servisi kapatıldı');
    };
    document.getElementById('chkNotifyOnSend').onchange = function () {
      appState.settings.notifyOnSend = this.checked;
      persistState();
    };
    document.getElementById('defaultSimSelect').onchange = function () {
      appState.settings.defaultSimId = parseInt(this.value, 10);
      persistState();
      showToast('Varsayılan SIM güncellendi');
    };

    document.getElementById('btnCopyPath').onclick = function () {
      var txt = document.getElementById('storagePathBox').textContent;
      if (hasNative && window.AndroidBridge.copyToClipboard) {
        window.AndroidBridge.copyToClipboard(txt);
      } else if (navigator.clipboard) {
        navigator.clipboard.writeText(txt);
      }
      showToast('Kalıcı dosya yolu kopyalandı');
    };

    document.getElementById('btnBackupNow').onclick = function () {
      haptic();
      var payload = JSON.stringify(appState);
      if (hasNative && window.AndroidBridge.createManualBackup) {
        var path = window.AndroidBridge.createManualBackup(payload);
        if (path) {
          showToast('Yedek oluşturuldu: ' + path);
          renderBackupFilesList();
        } else {
          showToast('Yedek oluşturulamadı');
        }
      } else {
        downloadJsonWeb(payload);
      }
    };

    document.getElementById('btnExportFile').onclick = function () {
      haptic();
      var payload = JSON.stringify(appState);
      if (hasNative && window.AndroidBridge.openExportFilePicker) {
        window.AndroidBridge.openExportFilePicker(payload);
      } else {
        downloadJsonWeb(payload);
      }
    };

    document.getElementById('btnShareBackup').onclick = function () {
      haptic();
      if (hasNative && window.AndroidBridge.shareBackupFile) {
        window.AndroidBridge.shareBackupFile(JSON.stringify(appState));
      } else {
        showToast('Paylaşım yalnızca Android APK üzerinde çalışır');
      }
    };

    document.getElementById('btnImportReplace').onclick = function () {
      if (!confirm('Seçeceğiniz yedek dosyası mevcut tüm görev, kişi ve grupların üzerine yazılacak. Devam edilsin mi?')) return;
      if (hasNative && window.AndroidBridge.openImportFilePicker) {
        window.AndroidBridge.openImportFilePicker(false);
      } else {
        importJsonWeb(false);
      }
    };

    document.getElementById('btnImportMerge').onclick = function () {
      if (hasNative && window.AndroidBridge.openImportFilePicker) {
        window.AndroidBridge.openImportFilePicker(true);
      } else {
        importJsonWeb(true);
      }
    };

    document.getElementById('btnRefreshBackups').onclick = function () {
      haptic();
      renderBackupFilesList();
      showToast('Yedek listesi yenilendi');
    };
  }

  function downloadJsonWeb(payload) {
    var blob = new Blob([payload], { type: 'application/json' });
    var a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = 'oto_sms_yedek_' + todayIso() + '.json';
    a.click();
    showToast('Yedek indirildi');
  }

  function importJsonWeb(merge) {
    var inp = document.createElement('input');
    inp.type = 'file';
    inp.accept = '.json,application/json';
    inp.onchange = function () {
      var file = inp.files && inp.files[0];
      if (!file) return;
      var reader = new FileReader();
      reader.onload = function () {
        try {
          var parsed = normalizeState(JSON.parse(String(reader.result || '')));
          if (merge) {
            appState.contacts = appState.contacts.concat(parsed.contacts);
            appState.groups = appState.groups.concat(parsed.groups);
            appState.tasks = appState.tasks.concat(parsed.tasks);
            appState.logs = appState.logs.concat(parsed.logs);
          } else {
            appState = parsed;
          }
          persistState();
          renderAll();
          showToast('Yedek yüklendi');
        } catch (e) {
          showToast('Geçersiz JSON dosyası');
        }
      };
      reader.readAsText(file);
    };
    inp.click();
  }

  // ==================== BAŞLATMA ====================
  function bootstrap() {
    loadAppState();
    refreshPermissions();
    refreshSimCards();
    bindEvents();
    renderAll();
    startCountdownLoop();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', bootstrap);
  } else {
    bootstrap();
  }
})();
